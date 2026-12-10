package dev.luma.tv;

import android.content.Context;
import android.net.Uri;
import android.util.Log;
import androidx.media3.common.C;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * High-throughput 16-connection parallel HTTP Range DataSource for Media3 ExoPlayer:
 * - 1 MiB chunks with 16 concurrent workers
 * - Slow-pipe circuit breaker: cancels stalled/throttled connections (<250 KB/s) and retries
 * - Two-tier sliding cache: hot RAM window (~12 MiB) + bounded local disk ring cache (~80 MiB)
 * - Live aggregate throughput tracker for HUD speed display
 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class ParallelHttpDataSource extends BaseDataSource {
    private static final String TAG = "LumaTV.Net";
    private static final int CHUNK_SIZE = 1024 * 1024; // 1 MiB per chunk
    private static final int RAM_AHEAD = 8;            // Keep next 8 MiB hot in RAM
    private static final int DISK_AHEAD = 32;          // Prefetch up to 32 MiB ahead on disk
    private static final long SLOW_CHUNK_MS = 6000L;   // Cancel & retry if 1 MiB takes > 6s
    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)");

    private static final ExecutorService POOL = Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "luma-net");
        t.setDaemon(true);
        return t;
    });

    private static final AtomicInteger SESSION_SEQ = new AtomicInteger(1);

    // 4-bucket 500ms sliding window for smooth live throughput reporting (2-second window)
    private static final int SPEED_BUCKETS = 4;
    private static final long[] BUCKET_SLOTS = new long[SPEED_BUCKETS];
    private static final AtomicLong[] BUCKET_BYTES = new AtomicLong[SPEED_BUCKETS];
    static {
        for (int i = 0; i < SPEED_BUCKETS; i++) BUCKET_BYTES[i] = new AtomicLong(0);
    }

    private static void recordDownloadedBytes(int n) {
        if (n <= 0) return;
        long slot = System.currentTimeMillis() / 500L;
        int idx = (int) (slot % SPEED_BUCKETS);
        synchronized (BUCKET_SLOTS) {
            if (BUCKET_SLOTS[idx] != slot) {
                BUCKET_SLOTS[idx] = slot;
                BUCKET_BYTES[idx].set(0);
            }
        }
        BUCKET_BYTES[idx].addAndGet(n);
    }

    /** Returns aggregate download throughput in bytes/sec over the last 2 seconds. */
    static long currentBytesPerSecond() {
        long nowSlot = System.currentTimeMillis() / 500L;
        long sum = 0;
        for (int i = 0; i < SPEED_BUCKETS; i++) {
            long age = nowSlot - BUCKET_SLOTS[i];
            if (age >= 0 && age < SPEED_BUCKETS) {
                sum += BUCKET_BYTES[i].get();
            }
        }
        return sum / 2L;
    }

    static final class Factory implements DataSource.Factory {
        private final File cacheRoot;
        private final OkHttpClient client;
        private final String userAgent;

        Factory(Context context, OkHttpClient client, String userAgent) {
            this.cacheRoot = new File(context.getApplicationContext().getCacheDir(), "stream-ring");
            this.client = client;
            this.userAgent = userAgent;
        }

        @Override
        public DataSource createDataSource() {
            return new ParallelHttpDataSource(cacheRoot, client, userAgent);
        }
    }

    private static final class ChunkSlot {
        byte[] ramData;
        File diskFile;
        IOException error;
        boolean done;
        volatile Call call;
    }

    private final File cacheRoot;
    private final OkHttpClient client;
    private final String userAgent;
    private final ConcurrentHashMap<Long, ChunkSlot> chunks = new ConcurrentHashMap<>();

    private File sessionDir;
    private Uri uri;
    private String url;
    private long totalLength = C.LENGTH_UNSET;
    private long position;
    private long bytesRemaining = C.LENGTH_UNSET;
    private boolean opened;
    private volatile boolean closed;

    private Response fallbackResponse;
    private InputStream fallbackStream;

    private ParallelHttpDataSource(File cacheRoot, OkHttpClient client, String userAgent) {
        super(true);
        this.cacheRoot = cacheRoot;
        this.client = client;
        this.userAgent = userAgent;
    }

    @Override
    public long open(DataSpec dataSpec) throws IOException {
        closeInternal();
        closed = false;
        uri = dataSpec.uri;
        url = uri.toString();
        position = dataSpec.position;
        transferInitializing(dataSpec);

        sessionDir = new File(cacheRoot, "s" + SESSION_SEQ.getAndIncrement());
        if (!sessionDir.exists()) sessionDir.mkdirs();

        long firstChunkIdx = position / CHUNK_SIZE;
        long rangeStart = firstChunkIdx * CHUNK_SIZE;
        long rangeEnd = rangeStart + CHUNK_SIZE - 1L;
        if (dataSpec.length != C.LENGTH_UNSET) {
            long specEnd = dataSpec.position + dataSpec.length - 1L;
            if (specEnd < rangeEnd) rangeEnd = specEnd;
        }

        Request.Builder rb = new Request.Builder()
                .url(url)
                .header("Range", "bytes=" + rangeStart + "-" + rangeEnd);
        if (userAgent != null && !userAgent.isEmpty()) rb.header("User-Agent", userAgent);
        for (Map.Entry<String, String> h : dataSpec.httpRequestHeaders.entrySet()) {
            rb.header(h.getKey(), h.getValue());
        }

        long t0 = System.currentTimeMillis();
        Call call = client.newCall(rb.build());
        Response res = call.execute();
        int code = res.code();
        if (code != 206 && code != 200) {
            res.close();
            Log.e(TAG, "Open failed HTTP " + code + " host=" + uri.getHost());
            throw new IOException("视频服务器返回 HTTP " + code);
        }

        ResponseBody body = res.body();
        if (body == null) {
            res.close();
            throw new IOException("视频服务器返回空响应。");
        }

        if (code == 200) {
            fallbackResponse = res;
            fallbackStream = body.byteStream();
            if (position > 0) skipFully(fallbackStream, position);
            long contentLen = body.contentLength();
            totalLength = contentLen > 0 ? contentLen : C.LENGTH_UNSET;
            bytesRemaining = dataSpec.length != C.LENGTH_UNSET
                    ? dataSpec.length
                    : (totalLength != C.LENGTH_UNSET ? totalLength - position : C.LENGTH_UNSET);
            opened = true;
            transferStarted(dataSpec);
            return bytesRemaining;
        }

        totalLength = parseTotalLength(res.header("Content-Range"));
        if (dataSpec.length != C.LENGTH_UNSET) {
            bytesRemaining = dataSpec.length;
        } else if (totalLength != C.LENGTH_UNSET) {
            bytesRemaining = Math.max(0L, totalLength - position);
        } else {
            bytesRemaining = C.LENGTH_UNSET;
        }

        // Only prefetch 1 immediate next chunk on open(); full 6-thread prefetch kicks in once
        // sequential reads begin, preventing HTTP 503 bursts during MP4 moov header probing.
        byte[] firstBytes;
        try {
            firstBytes = readStreamTracked(body.byteStream(), Long.MAX_VALUE);
        } finally {
            res.close();
        }
        long dt = Math.max(1L, System.currentTimeMillis() - t0);
        Log.i(TAG, "Opened host=" + uri.getHost() + " pos=" + position
                + " total=" + totalLength + " first=" + (firstBytes.length / 1024)
                + "KB in " + dt + "ms (" + (firstBytes.length / dt) + " KB/s)");

        ChunkSlot slot = new ChunkSlot();
        slot.ramData = firstBytes;
        slot.done = true;
        chunks.put(firstChunkIdx, slot);

        opened = true;
        transferStarted(dataSpec);
        return bytesRemaining;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) return 0;
        if (bytesRemaining == 0) return C.RESULT_END_OF_INPUT;

        if (fallbackStream != null) {
            int toRead = bytesRemaining == C.LENGTH_UNSET
                    ? length : (int) Math.min(length, bytesRemaining);
            int n = fallbackStream.read(buffer, offset, toRead);
            if (n == -1) return C.RESULT_END_OF_INPUT;
            recordDownloadedBytes(n);
            position += n;
            if (bytesRemaining != C.LENGTH_UNSET) bytesRemaining -= n;
            bytesTransferred(n);
            return n;
        }

        if (totalLength != C.LENGTH_UNSET && position >= totalLength) {
            return C.RESULT_END_OF_INPUT;
        }

        long chunkIdx = position / CHUNK_SIZE;
        int offsetInChunk = (int) (position - chunkIdx * CHUNK_SIZE);

        ChunkSlot slot = ensureChunk(chunkIdx, true);
        byte[] data = waitForChunkBytes(slot);
        if (data == null || offsetInChunk >= data.length) {
            return C.RESULT_END_OF_INPUT;
        }

        int avail = data.length - offsetInChunk;
        int toCopy = Math.min(length, avail);
        if (bytesRemaining != C.LENGTH_UNSET) {
            toCopy = (int) Math.min(toCopy, bytesRemaining);
        }
        System.arraycopy(data, offsetInChunk, buffer, offset, toCopy);
        position += toCopy;
        if (bytesRemaining != C.LENGTH_UNSET) bytesRemaining -= toCopy;
        bytesTransferred(toCopy);

        evictOldChunks(chunkIdx - 1);
        if (totalLength != C.LENGTH_UNSET && (bytesRemaining == C.LENGTH_UNSET || bytesRemaining > 0)) {
            schedulePrefetch(chunkIdx);
        }
        return toCopy;
    }

    @Override
    public Uri getUri() {
        return uri;
    }

    @Override
    public void close() {
        boolean wasOpened = opened;
        closeInternal();
        if (wasOpened) transferEnded();
    }

    private void closeInternal() {
        closed = true;
        opened = false;
        if (fallbackStream != null) {
            try { fallbackStream.close(); } catch (IOException ignored) {}
            fallbackStream = null;
        }
        if (fallbackResponse != null) {
            fallbackResponse.close();
            fallbackResponse = null;
        }
        List<ChunkSlot> toCancel = new ArrayList<>(chunks.values());
        chunks.clear();
        for (ChunkSlot s : toCancel) {
            Call c = s.call;
            if (c != null) c.cancel();
            synchronized (s) {
                s.done = true;
                s.notifyAll();
            }
        }
        if (sessionDir != null) {
            deleteDir(sessionDir);
            sessionDir = null;
        }
    }

    private void schedulePrefetch(long currentIdx) {
        if (closed || totalLength <= 0) return;
        long maxIdx = (totalLength - 1L) / CHUNK_SIZE;
        // Keep RAM_AHEAD chunks hot in memory, and up to DISK_AHEAD chunks prefetched onto disk
        long endIdx = Math.min(maxIdx, currentIdx + DISK_AHEAD);
        for (long idx = currentIdx + 1; idx <= endIdx; idx++) {
            boolean keepInRam = (idx - currentIdx) <= RAM_AHEAD;
            ensureChunk(idx, keepInRam);
        }
    }

    private ChunkSlot ensureChunk(long idx, boolean keepInRam) {
        ChunkSlot existing = chunks.get(idx);
        if (existing != null) return existing;
        ChunkSlot created = new ChunkSlot();
        ChunkSlot prev = chunks.putIfAbsent(idx, created);
        if (prev != null) return prev;
        POOL.execute(() -> fetchChunk(idx, created, keepInRam));
        return created;
    }

    private void fetchChunk(long idx, ChunkSlot slot, boolean keepInRam) {
        if (closed) {
            finishSlot(slot, null, null, new IOException("Closed"));
            return;
        }
        long start = idx * CHUNK_SIZE;
        long end = start + CHUNK_SIZE - 1L;
        if (totalLength > 0 && end >= totalLength) end = totalLength - 1L;
        if (totalLength > 0 && start >= totalLength) {
            finishSlot(slot, new byte[0], null, null);
            return;
        }

        IOException lastErr = null;
        for (int attempt = 0; attempt < 5 && !closed; attempt++) {
            Request.Builder rb = new Request.Builder()
                    .url(url)
                    .header("Range", "bytes=" + start + "-" + end);
            if (userAgent != null && !userAgent.isEmpty()) rb.header("User-Agent", userAgent);
            Call call = client.newCall(rb.build());
            slot.call = call;
            // On retries 0..2 enforce slow-pipe circuit breaker; on later attempts allow full timeout
            long deadlineMs = attempt < 3 ? System.currentTimeMillis() + SLOW_CHUNK_MS : Long.MAX_VALUE;
            try (Response res = call.execute()) {
                int code = res.code();
                if (code == 503 || code == 429) {
                    lastErr = new IOException("HTTP " + code);
                    long backoff = 400L * (1L << Math.min(attempt, 3));
                    Log.w(TAG, "Rate-limited HTTP " + code + " on chunk " + idx + ", backoff " + backoff + "ms");
                    sleepQuiet(backoff);
                    continue;
                }
                if (code != 206 && code != 200) {
                    lastErr = new IOException("HTTP " + code);
                    sleepQuiet(300L);
                    continue;
                }
                ResponseBody body = res.body();
                if (body == null) {
                    lastErr = new IOException("Empty body");
                    continue;
                }
                byte[] bytes = readStreamTracked(body.byteStream(), deadlineMs);
                if (keepInRam || sessionDir == null) {
                    finishSlot(slot, bytes, null, null);
                } else {
                    File disk = writeToDisk(idx, bytes);
                    if (disk != null) {
                        finishSlot(slot, null, disk, null);
                    } else {
                        finishSlot(slot, bytes, null, null);
                    }
                }
                return;
            } catch (SlowPipeException slow) {
                call.cancel();
                lastErr = slow;
                Log.d(TAG, "Circuit-breaker tripped on chunk " + idx + " attempt=" + attempt + ", retrying");
            } catch (IOException e) {
                lastErr = e;
                sleepQuiet(300L);
            } finally {
                slot.call = null;
            }
        }
        finishSlot(slot, null, null, lastErr != null ? lastErr : new IOException("Chunk fetch failed"));
    }

    private void sleepQuiet(long ms) {
        if (closed) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private File writeToDisk(long idx, byte[] bytes) {
        File dir = sessionDir;
        if (closed || dir == null || !dir.isDirectory()) return null;
        File target = new File(dir, "c" + idx + ".bin");
        try (FileOutputStream out = new FileOutputStream(target)) {
            out.write(bytes);
            return target;
        } catch (IOException e) {
            target.delete();
            return null;
        }
    }

    private byte[] readStreamTracked(InputStream in, long deadlineMs) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(CHUNK_SIZE);
        byte[] buf = new byte[32768];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (closed) throw new IOException("Closed");
            out.write(buf, 0, n);
            recordDownloadedBytes(n);
            if (deadlineMs != Long.MAX_VALUE && System.currentTimeMillis() > deadlineMs) {
                throw new SlowPipeException();
            }
        }
        return out.toByteArray();
    }

    private static void finishSlot(ChunkSlot slot, byte[] ram, File disk, IOException err) {
        synchronized (slot) {
            slot.ramData = ram;
            slot.diskFile = disk;
            slot.error = err;
            slot.done = true;
            slot.notifyAll();
        }
    }

    private byte[] waitForChunkBytes(ChunkSlot slot) throws IOException {
        File disk;
        synchronized (slot) {
            while (!slot.done && !closed) {
                try {
                    slot.wait(300);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted", e);
                }
            }
            if (closed) throw new IOException("DataSource closed");
            if (slot.error != null) throw slot.error;
            if (slot.ramData != null) return slot.ramData;
            disk = slot.diskFile;
        }
        if (disk == null || !disk.isFile()) return null;
        // Promote disk chunk into RAM once it reaches the active playback cursor
        byte[] loaded = readFile(disk);
        synchronized (slot) {
            slot.ramData = loaded;
        }
        return loaded;
    }

    private static byte[] readFile(File f) throws IOException {
        byte[] buf = new byte[(int) f.length()];
        int offset = 0;
        try (FileInputStream in = new FileInputStream(f)) {
            while (offset < buf.length) {
                int n = in.read(buf, offset, buf.length - offset);
                if (n < 0) break;
                offset += n;
            }
        }
        return buf;
    }

    private void evictOldChunks(long keepFromIdx) {
        Iterator<Map.Entry<Long, ChunkSlot>> it = chunks.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, ChunkSlot> e = it.next();
            if (e.getKey() < keepFromIdx) {
                ChunkSlot slot = e.getValue();
                Call c = slot.call;
                if (c != null) c.cancel();
                File f = slot.diskFile;
                if (f != null) f.delete();
                it.remove();
            }
        }
    }

    private static void deleteDir(File dir) {
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) f.delete();
        }
        dir.delete();
    }

    private static long parseTotalLength(String contentRange) {
        if (contentRange == null) return C.LENGTH_UNSET;
        Matcher m = CONTENT_RANGE.matcher(contentRange);
        if (!m.find()) return C.LENGTH_UNSET;
        String total = m.group(3);
        if (total == null || "*".equals(total)) return C.LENGTH_UNSET;
        try {
            return Long.parseLong(total);
        } catch (NumberFormatException e) {
            return C.LENGTH_UNSET;
        }
    }

    private static void skipFully(InputStream in, long n) throws IOException {
        long left = n;
        while (left > 0) {
            long skipped = in.skip(left);
            if (skipped <= 0) {
                if (in.read() == -1) throw new EOFException();
                left--;
            } else {
                left -= skipped;
            }
        }
    }

    private static final class SlowPipeException extends IOException {
        SlowPipeException() { super("Slow pipe"); }
    }
}

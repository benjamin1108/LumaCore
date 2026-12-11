package dev.luma.tv;

import android.content.Context;
import android.net.Uri;
import android.util.Log;
import androidx.media3.common.C;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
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
 * Parallel HTTP Range DataSource for Media3 ExoPlayer:
 * - 1 MiB chunks with 6 concurrent workers
 * - Slow-pipe circuit breaker for range reads
 * - Two-tier sliding cache with up to 32 MiB of read-ahead
 * - Live aggregate throughput tracker for HUD speed display
 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class ParallelHttpDataSource extends BaseDataSource {
    private static final String TAG = "LumaTV.Net";
    private static final int CHUNK_SIZE = 1024 * 1024; // 1 MiB per chunk
    private static final int RAM_AHEAD = 8;            // Keep next 8 MiB hot in RAM
    private static final int DISK_AHEAD = 32;          // Prefetch up to 32 MiB ahead on disk
    private static final long SLOW_CHUNK_MS = 6000L;   // Cancel & retry if 1 MiB takes > 6s
    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)", Pattern.CASE_INSENSITIVE);
    private static final Pattern UNSATISFIED_RANGE = Pattern.compile("bytes\\s+\\*/(\\d+)", Pattern.CASE_INSENSITIVE);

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
        final int startOffset;
        byte[] ramData;
        File diskFile;
        IOException error;
        boolean done;
        volatile Call call;
        volatile boolean cancelled;

        ChunkSlot(int startOffset) {
            this.startOffset = startOffset;
        }
    }

    private final File cacheRoot;
    private final OkHttpClient client;
    private final String userAgent;
    private final ConcurrentHashMap<Long, ChunkSlot> chunks = new ConcurrentHashMap<>();

    private File sessionDir;
    private Uri uri;
    private Request request;
    private long totalLength = C.LENGTH_UNSET;
    private long requestedEnd = C.LENGTH_UNSET;
    private long lastPrefetchIndex = -1;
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
        position = dataSpec.position;
        requestedEnd = dataSpec.length == C.LENGTH_UNSET ? C.LENGTH_UNSET : position + dataSpec.length;
        lastPrefetchIndex = -1;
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

        Request.Builder rb = new Request.Builder().url(uri.toString());
        if (userAgent != null && !userAgent.isEmpty()) rb.header("User-Agent", userAgent);
        for (Map.Entry<String, String> h : dataSpec.httpRequestHeaders.entrySet()) {
            rb.header(h.getKey(), h.getValue());
        }

        long t0 = System.currentTimeMillis();
        request = rb.header("Accept-Encoding", "identity").build();
        Call call = client.newCall(rangeRequest(request, rangeStart, rangeEnd));
        Response res = call.execute();
        int code = res.code();
        if (code == 416 && isEndOfInput(res, position)) {
            res.close();
            totalLength = position;
            bytesRemaining = 0;
            opened = true;
            transferStarted(dataSpec);
            return 0;
        }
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
            useSequentialResponse(res);
            long contentLen = body.contentLength();
            totalLength = contentLen >= 0 ? contentLen : C.LENGTH_UNSET;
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

        // Start prefetch only after Media3 consumes data. Header probes may close immediately.
        byte[] firstBytes;
        try (res) {
            firstBytes = readRange(res, rangeStart, rangeEnd, Long.MAX_VALUE);
        } catch (RangeUnavailableException e) {
            openSequential();
            opened = true;
            transferStarted(dataSpec);
            return bytesRemaining;
        }
        long dt = Math.max(1L, System.currentTimeMillis() - t0);
        Log.i(TAG, "Opened host=" + uri.getHost() + " pos=" + position
                + " total=" + totalLength + " first=" + (firstBytes.length / 1024)
                + "KB in " + dt + "ms (" + (firstBytes.length / dt) + " KB/s)");

        ChunkSlot slot = new ChunkSlot(0);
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
            return readSequential(buffer, offset, length);
        }

        if (totalLength != C.LENGTH_UNSET && position >= totalLength) {
            return C.RESULT_END_OF_INPUT;
        }

        long chunkIdx = position / CHUNK_SIZE;
        int offsetInChunk = (int) (position - chunkIdx * CHUNK_SIZE);

        ChunkSlot slot = ensureChunk(chunkIdx, 0, true);
        byte[] data;
        try {
            data = waitForChunkBytes(slot);
            // A short 206 with an unknown total may be a server-side cap. Ask for the
            // unread tail at the actual cursor; a 416 at that cursor confirms EOF.
            if (totalLength == C.LENGTH_UNSET && data != null && data.length > 0
                    && offsetInChunk >= slot.startOffset + data.length) {
                chunks.remove(chunkIdx, slot);
                slot = ensureChunk(chunkIdx, offsetInChunk, true);
                data = waitForChunkBytes(slot);
            }
        } catch (RangeUnavailableException e) {
            cancelChunks();
            openSequential();
            return readSequential(buffer, offset, length);
        }
        offsetInChunk -= slot.startOffset;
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
        if (lastPrefetchIndex != chunkIdx && totalLength != C.LENGTH_UNSET && bytesRemaining != 0) {
            lastPrefetchIndex = chunkIdx;
            schedulePrefetch(chunkIdx);
        }
        return toCopy;
    }

    @Override
    public Uri getUri() {
        return uri;
    }

    private void openSequential() throws IOException {
        Request fullRequest = request.newBuilder().removeHeader("Range").build();
        useSequentialResponse(client.newCall(fullRequest).execute());
    }

    private void useSequentialResponse(Response response) throws IOException {
        try {
            ResponseBody body = response.body();
            if (response.code() != 200 || body == null) {
                throw new IOException("视频服务器无法切换到连续下载（HTTP " + response.code() + "）");
            }
            if (body.contentLength() >= 0 && position > body.contentLength()) throw new EOFException();
            InputStream stream = body.byteStream();
            skipFully(stream, position);
            fallbackResponse = response;
            fallbackStream = stream;
        } catch (IOException e) {
            response.close();
            throw e;
        }
    }

    private int readSequential(byte[] buffer, int offset, int length) throws IOException {
        int toRead = bytesRemaining == C.LENGTH_UNSET ? length : (int) Math.min(length, bytesRemaining);
        int n = fallbackStream.read(buffer, offset, toRead);
        if (n == -1) return C.RESULT_END_OF_INPUT;
        recordDownloadedBytes(n);
        position += n;
        if (bytesRemaining != C.LENGTH_UNSET) bytesRemaining -= n;
        bytesTransferred(n);
        return n;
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
        cancelChunks();
        if (sessionDir != null) {
            deleteDir(sessionDir);
            sessionDir = null;
        }
    }

    private void cancelChunks() {
        List<ChunkSlot> toCancel = new ArrayList<>(chunks.values());
        chunks.clear();
        for (ChunkSlot s : toCancel) {
            synchronized (s) {
                s.cancelled = true;
                if (s.call != null) s.call.cancel();
                s.done = true;
                s.notifyAll();
            }
        }
    }

    private void schedulePrefetch(long currentIdx) {
        if (closed || totalLength <= 0) return;
        long end = requestedEnd == C.LENGTH_UNSET ? totalLength : Math.min(totalLength, requestedEnd);
        long maxIdx = (end - 1L) / CHUNK_SIZE;
        // Keep RAM_AHEAD chunks hot in memory, and up to DISK_AHEAD chunks prefetched onto disk
        long endIdx = Math.min(maxIdx, currentIdx + DISK_AHEAD);
        for (long idx = currentIdx + 1; idx <= endIdx; idx++) {
            boolean keepInRam = (idx - currentIdx) <= RAM_AHEAD;
            ensureChunk(idx, 0, keepInRam);
        }
    }

    private ChunkSlot ensureChunk(long idx, int startOffset, boolean keepInRam) {
        ChunkSlot existing = chunks.get(idx);
        if (existing != null) return existing;
        ChunkSlot created = new ChunkSlot(startOffset);
        ChunkSlot prev = chunks.putIfAbsent(idx, created);
        if (prev != null) return prev;
        Request base = request;
        File cacheDir = keepInRam ? null : sessionDir;
        long chunkStart = idx * CHUNK_SIZE;
        long start = chunkStart + startOffset;
        long end = chunkStart + CHUNK_SIZE - 1L;
        if (totalLength != C.LENGTH_UNSET) end = Math.min(end, totalLength - 1);
        if (requestedEnd != C.LENGTH_UNSET) end = Math.min(end, requestedEnd - 1);
        final long lastByte = end;
        POOL.execute(() -> fetchChunk(idx, created, base, start, lastByte, cacheDir));
        return created;
    }

    private static Request rangeRequest(Request base, long start, long end) {
        return base.newBuilder().header("Range", "bytes=" + start + "-" + end).build();
    }

    private void fetchChunk(long idx, ChunkSlot slot, Request base, long start, long end, File cacheDir) {
        IOException lastErr = null;
        for (int attempt = 0; attempt < 5 && !slot.cancelled; attempt++) {
            Call call = client.newCall(rangeRequest(base, start, end));
            synchronized (slot) {
                if (slot.cancelled) return;
                slot.call = call;
            }
            // On retries 0..2 enforce slow-pipe circuit breaker; on later attempts allow full timeout
            long deadlineMs = attempt < 3 ? System.currentTimeMillis() + SLOW_CHUNK_MS : Long.MAX_VALUE;
            try (Response res = call.execute()) {
                int code = res.code();
                if (code == 416 && isEndOfInput(res, start)) {
                    finishSlot(slot, new byte[0], null, null);
                    return;
                }
                if (code == 503 || code == 429) {
                    lastErr = new IOException("HTTP " + code);
                    long backoff = 400L * (1L << Math.min(attempt, 3));
                    Log.w(TAG, "Rate-limited HTTP " + code + " on chunk " + idx + ", backoff " + backoff + "ms");
                    waitForRetry(slot, backoff);
                    continue;
                }
                if (code == 200) {
                    lastErr = new RangeUnavailableException();
                    break;
                }
                if (code != 206) {
                    lastErr = new IOException("HTTP " + code);
                    if (code < 500) break;
                    waitForRetry(slot, 300L);
                    continue;
                }
                byte[] bytes = readRange(res, start, end, deadlineMs);
                if (cacheDir == null) {
                    finishSlot(slot, bytes, null, null);
                } else {
                    File disk = writeToDisk(cacheDir, idx, bytes);
                    if (disk != null) {
                        finishSlot(slot, null, disk, null);
                    } else {
                        finishSlot(slot, bytes, null, null);
                    }
                }
                return;
            } catch (RangeUnavailableException e) {
                lastErr = e;
                break;
            } catch (SlowPipeException slow) {
                call.cancel();
                lastErr = slow;
                Log.d(TAG, "Circuit-breaker tripped on chunk " + idx + " attempt=" + attempt + ", retrying");
            } catch (IOException e) {
                lastErr = e;
                waitForRetry(slot, 300L);
            } finally {
                slot.call = null;
            }
        }
        finishSlot(slot, null, null, lastErr != null ? lastErr : new IOException("Chunk fetch failed"));
    }

    private static void waitForRetry(ChunkSlot slot, long ms) {
        synchronized (slot) {
            if (slot.cancelled) return;
            try {
                slot.wait(ms);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private File writeToDisk(File dir, long idx, byte[] bytes) {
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

    private byte[] readRange(Response response, long start, long end, long deadlineMs) throws IOException {
        String header = response.header("Content-Range", "");
        Matcher match = CONTENT_RANGE.matcher(header);
        if (!match.matches()) throw new RangeUnavailableException();
        long first, last, total;
        try {
            first = Long.parseLong(match.group(1));
            last = Long.parseLong(match.group(2));
            total = "*".equals(match.group(3)) ? C.LENGTH_UNSET : Long.parseLong(match.group(3));
        } catch (NumberFormatException e) {
            throw new IOException("视频分段范围无效", e);
        }
        if (first != start || last < first || last > end
                || (total != C.LENGTH_UNSET && last != Math.min(total - 1L, end))) {
            throw new RangeUnavailableException();
        }
        ResponseBody body = response.body();
        if (body == null) throw new IOException("Empty body");
        byte[] data = new byte[(int) (last - first + 1)];
        InputStream in = body.byteStream();
        int offset = 0;
        while (offset < data.length) {
            if (closed) throw new IOException("Closed");
            int n = in.read(data, offset, Math.min(32768, data.length - offset));
            if (n < 0) throw new EOFException("视频分段传输中断");
            offset += n;
            recordDownloadedBytes(n);
            if (deadlineMs != Long.MAX_VALUE && System.currentTimeMillis() > deadlineMs) {
                throw new SlowPipeException();
            }
        }
        return data;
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

    private static boolean isEndOfInput(Response response, long position) {
        Matcher m = UNSATISFIED_RANGE.matcher(response.header("Content-Range", ""));
        return m.matches() && Long.toString(position).equals(m.group(1));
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

    private static final class RangeUnavailableException extends IOException {}
}

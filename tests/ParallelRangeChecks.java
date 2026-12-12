package dev.luma.tv;

import android.content.Context;
import android.content.ContextWrapper;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;
import okio.Okio;
import okio.Source;
import okio.Timeout;

/** Runs against the debug APK on Android. All HTTP responses are generated in-process. */
public final class ParallelRangeChecks {
    private static final int CHUNK = 1024 * 1024;
    private static final long MOVIE = 12L * 1024 * CHUNK;

    private enum Mode { BOUNDED, FULL, MIXED, CAPPED_UNKNOWN, EOF_416, PAST_EOF }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static byte value(long position) {
        return (byte) ((position / CHUNK * 13 + position * 7) % 251);
    }

    private static final class Server {
        final Mode mode;
        final AtomicLong delivered = new AtomicLong();
        final AtomicInteger opened = new AtomicInteger(), closed = new AtomicInteger();
        final CountDownLatch unexpectedPrefetch = new CountDownLatch(1);

        Server(Mode mode) { this.mode = mode; }

        Response reply(Request request) {
            String range = request.header("Range");
            long total = mode == Mode.CAPPED_UNKNOWN ? 2L * CHUNK + 17 : MOVIE;
            if (range == null || mode == Mode.FULL || mode == Mode.PAST_EOF) {
                return response(request, 200, 0, total, null);
            }
            String[] bounds = range.substring("bytes=".length()).split("-");
            long start = Long.parseLong(bounds[0]);
            long end = Math.min(total - 1, Long.parseLong(bounds[1]));
            if (start >= total) return response(request, 416, 0, MOVIE, "bytes */" + total);
            if (mode == Mode.MIXED && start > 0) return response(request, 200, 0, total, null);
            if (mode == Mode.BOUNDED && start > 0) unexpectedPrefetch.countDown();
            if (mode == Mode.CAPPED_UNKNOWN) end = Math.min(end, start + 65535);
            String length = mode == Mode.CAPPED_UNKNOWN ? "*" : Long.toString(total);
            return response(request, 206, start, end - start + 1, "bytes " + start + "-" + end + "/" + length);
        }

        Response response(Request request, int code, long first, long size, String range) {
            opened.incrementAndGet();
            Source source = new Source() {
                final byte[] block = new byte[8192];
                long read;

                public long read(Buffer sink, long count) throws IOException {
                    if (read == size) return -1;
                    // Fail promptly if a regression tries to buffer the synthetic film.
                    if (read >= 3L * CHUNK) throw new IOException("Whole response consumed as one range");
                    int n = (int) Math.min(Math.min(size - read, count), block.length);
                    for (int i = 0; i < n; i++) block[i] = value(first + read + i);
                    sink.write(block, 0, n);
                    delivered.addAndGet(n);
                    read += n;
                    return n;
                }

                public Timeout timeout() { return Timeout.NONE; }
                public void close() {
                    if (mode == Mode.CAPPED_UNKNOWN && code == 416) {
                        // Make completion-before-close reproducible even on faster devices.
                        try { Thread.sleep(60); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    }
                    closed.incrementAndGet();
                }
            };
            ResponseBody body = new ResponseBody() {
                final BufferedSource buffered = Okio.buffer(source);
                public MediaType contentType() { return null; }
                public long contentLength() { return size; }
                public BufferedSource source() { return buffered; }
            };
            Response.Builder response = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(code).message("local fixture").body(body);
            if (range != null) response.header("Content-Range", range);
            return response.build();
        }
    }

    private static void readBytes(DataSource source, long position, long count) throws IOException {
        byte[] buffer = new byte[256];
        long end = position + count;
        while (position < end) {
            int n = source.read(buffer, 0, (int) Math.min(end - position, buffer.length));
            check(n > 0, "Unexpected EOF at " + position);
            for (int i = 0; i < n; i++) {
                if (buffer[i] != value(position + i)) throw new AssertionError("Wrong byte at " + (position + i));
            }
            position += n;
        }
    }

    private static void run(Context context, Mode mode) throws Exception {
        Server server = new Server(mode);
        OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(chain -> server.reply(chain.request())).build();
        DataSource source = new ParallelHttpDataSource.Factory(context, client, "range-check").createDataSource();
        DataSpec.Builder spec = new DataSpec.Builder().setUri("https://fixture.invalid/movie");
        long start = 0, length = 1;
        switch (mode) {
            case BOUNDED: start = 4; length = 1024; spec.setLength(length); break;
            case MIXED: length = CHUNK + 17; spec.setLength(length); break;
            case CAPPED_UNKNOWN: length = 2L * CHUNK + 17; break;
            case EOF_416: start = MOVIE; length = 0; break;
            case PAST_EOF: start = MOVIE + 1; break;
            default: break;
        }

        try {
            DataSpec request = spec.setPosition(start).build();
            if (mode == Mode.PAST_EOF) {
                try {
                    source.open(request);
                    throw new AssertionError("Past-end seek succeeded");
                } catch (IOException expected) {
                    check(server.closed.get() == 1, "Failed open retained the response");
                }
            } else {
                long reported = source.open(request);
                if (mode == Mode.EOF_416) check(reported == 0, "Expected empty tail");
                readBytes(source, start, length);
                if (mode != Mode.FULL) check(source.read(new byte[1], 0, 1) == -1, "Missing EOF");
                if (mode == Mode.BOUNDED) {
                    check(!server.unexpectedPrefetch.await(200, TimeUnit.MILLISECONDS), "Prefetch exceeded DataSpec");
                }
            }
        } finally {
            source.close();
        }
        check(server.opened.get() == server.closed.get(), "Response leaked in " + mode);
        long fetched = server.delivered.get();
        if (mode == Mode.FULL) check(fetched <= 8192, "Whole-file response over-read");
        if (mode == Mode.MIXED) check(fetched < 3L * CHUNK, "Unbounded range fallback");
        if (mode == Mode.EOF_416 || mode == Mode.PAST_EOF) check(fetched == 0, "Read error response body");
        System.out.println("PASS " + mode + " (" + fetched + " source bytes)");
    }

    public static void main(String[] args) throws Exception {
        File cache = new File(args[0]);
        Context context = new ContextWrapper(null) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getCacheDir() { return cache; }
        };
        for (Mode mode : Mode.values()) run(context, mode);
    }
}

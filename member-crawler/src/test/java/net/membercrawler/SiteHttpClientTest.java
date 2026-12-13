package net.membercrawler;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.TreeMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

/** 使用内存中的响应验证传输层。 */
public final class SiteHttpClientTest {
    private static final String HOST = "movies.test";
    private static final URI START = URI.create("https://movies.test/start");

    @org.junit.Test public void scopedHttpRequests() throws Exception {
        followsSameHostAndUpdatesCookie();
        blocksForeignTargetsBeforeCookieLookup();
        boundsBodyAndHandlesCompression();
        honorsRetryAfter();
        limitsRequestRate();
        spacesSearchesAndCancelsDuringWait();
        System.out.println("SiteHttpClientTest 通过");
    }

    private static void followsSameHostAndUpdatesCookie() throws Exception {
        Stub start = new Stub(302);
        start.header("Location", "/films/new");
        start.header("Set-Cookie", "member=rotated; Path=/");
        Stub movie = new Stub(200);
        movie.body = "简介".getBytes(StandardCharsets.UTF_8);
        List<URI> requested = new ArrayList<>();
        SiteHttpClient.CookieProvider session = new SiteHttpClient.CookieProvider() {
            private String cookie = "member=first";
            public String cookieFor(URI uri) {
                requested.add(uri);
                return cookie;
            }
            public void acceptCookie(URI uri, String value) {
                cookie = value.split(";", 2)[0];
            }
        };
        SiteHttpClient client = client(session, new Queue(start, movie), 128);
        SiteHttpClient.Response page = client.get(START);
        check(page.uri.equals(START.resolve("/films/new")), "最终地址");
        check(requested.equals(Arrays.asList(START, page.uri)), "每一跳独立读取会话");
        check("member=first".equals(start.getRequestProperty("Cookie")), "首次 Cookie");
        check("member=rotated".equals(movie.getRequestProperty("Cookie")), "轮换 Cookie");
        check(Arrays.equals(page.body, movie.body), "保留页面原始字节");
        check(start.closed && movie.closed, "释放连接");
    }

    private static void blocksForeignTargetsBeforeCookieLookup() throws Exception {
        String[] forbidden = {"//foreign.test/film", "http://movies.test/x",
                "https://movies.test:8443/x", "https://name@movies.test/x",
                "https://movies.test.foreign.test/x"};
        for (String dest : forbidden) {
            Stub start = new Stub(302);
            start.header("Location", dest);
            List<URI> cookieCalls = new ArrayList<>();
            Queue queue = new Queue(start);
            SiteHttpClient client = client(uri -> {
                cookieCalls.add(uri);
                return "member=example";
            }, queue, 128);
            expectFailure(() -> client.get(START));
            check(cookieCalls.equals(Collections.singletonList(START)) && queue.calls == 1,
                    "越界地址不触发新连接或读取 Cookie");
        }
    }

    private static void boundsBodyAndHandlesCompression() throws Exception {
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        byte[] many = new byte[800];
        try (GZIPOutputStream gzip = new GZIPOutputStream(packed)) {
            gzip.write(many);
        }
        Stub good = new Stub(200);
        good.header("Content-Encoding", "gzip");
        good.body = packed.toByteArray();
        check(Arrays.equals(client(uri -> null, new Queue(good), 800).get(START).body, many),
                "gzip 解压");
        Stub tooLarge = new Stub(200);
        tooLarge.header("Content-Encoding", "gzip");
        tooLarge.body = packed.toByteArray();
        expectFailure(() -> client(uri -> null, new Queue(tooLarge), 799).get(START));
        check(tooLarge.closed, "超限后释放连接");
        Stub partial = new Stub(206);
        expectFailure(() -> client(uri -> null, new Queue(partial), 800).get(START));
    }

    private static void honorsRetryAfter() throws Exception {
        Stub rateLimit = new Stub(429);
        rateLimit.header("Retry-After", "60");
        Queue queue = new Queue(rateLimit);
        SiteHttpClient client = client(uri -> null, queue, 1024);
        for (int i = 0; i < 2; i++) {
            try {
                client.get(START);
                throw new AssertionError("应报告限流");
            } catch (SiteHttpClient.HttpStatusException e) {
                check(e.status == 429 && "60".equals(e.retryAfter), "保留退避信息");
            }
        }
        check(queue.calls == 1, "冷却期禁止发起新请求");
    }

    private static void limitsRequestRate() throws Exception {
        Queue queue = new Queue(new Stub(200), new Stub(200));
        SiteHttpClient client = new SiteHttpClient(HOST, uri -> null, "test", 35, 100,
                100, 1024, queue);
        long beforeFirst = System.nanoTime();
        client.get(START);
        client.get(START);
        check(System.nanoTime() - beforeFirst >= TimeUnit.MILLISECONDS.toNanos(35),
                "请求间隔");
    }

    private static void spacesSearchesAndCancelsDuringWait() throws Exception {
        SiteHttpClient client = client(uri -> null, new Queue(new Stub(200), new Stub(200)), 1024);
        long start = System.nanoTime();
        client.getSearch(START, 35);
        client.getSearch(START, 35);
        check(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(35), "独立搜索间隔");
        Thread.currentThread().interrupt();
        try {
            expectFailure(() -> client.getSearch(START, 6000));
            check(Thread.currentThread().isInterrupted(), "保留取消信号");
        } finally {
            Thread.interrupted();
        }
    }

    private static SiteHttpClient client(SiteHttpClient.CookieProvider session,
                                         Queue queue, int maxBytes) {
        return new SiteHttpClient(HOST, session, "test", 0, 100, 100, maxBytes, queue);
    }

    private interface ThrowingCall { void run() throws IOException; }

    private static void expectFailure(ThrowingCall call) throws Exception {
        try {
            call.run();
            throw new AssertionError("请求应失败");
        } catch (IOException expected) {
            // 已按预期拒绝请求。
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static final class Queue implements SiteHttpClient.ConnectionFactory {
        final Stub[] replies;
        int calls;

        Queue(Stub... replies) { this.replies = replies; }

        public HttpURLConnection open(URI ignored) {
            if (calls >= replies.length) throw new AssertionError("发出了多余请求");
            return replies[calls++];
        }
    }

    static final class Stub extends HttpURLConnection {
        private final Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        byte[] body = new byte[0];
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        boolean closed;

        Stub(int status) throws Exception {
            super(START.toURL());
            responseCode = status;
        }

        void header(String name, String value) { headers.put(name, Collections.singletonList(value)); }
        public Map<String,List<String>> getHeaderFields() { return headers; }
        public String getHeaderField(String name) {
            List<String> values = headers.get(name);
            return values == null ? null : values.get(0);
        }
        public int getResponseCode() { return responseCode; }
        public InputStream getInputStream() { return new ByteArrayInputStream(body); }
        public OutputStream getOutputStream() { return output; }
        public void disconnect() { closed = true; }
        public boolean usingProxy() { return false; }
        public void connect() {}
    }
}

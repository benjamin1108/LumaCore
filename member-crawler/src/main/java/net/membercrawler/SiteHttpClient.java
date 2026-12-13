package net.membercrawler;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

/** 每个实例服务一个 HTTPS 主机。可供该站点的多个抓取线程共用。 */
public final class SiteHttpClient {
    public interface CookieProvider {
        /** 返回当前地址的 Cookie 请求头值，缺省时返回 null。实现应支持并发调用。 */
        String cookieFor(URI uri) throws IOException;

        /** 可选：将服务端返回的每条 Set-Cookie 原样交给宿主会话管理器。 */
        default void acceptCookie(URI uri, String setCookie) throws IOException {}
    }

    public static final class Response {
        public final URI uri;
        public final byte[] body;
        public final String contentType;

        private Response(URI uri, byte[] body, String contentType) {
            this.uri = uri;
            this.body = body;
            this.contentType = contentType;
        }
    }

    public static final class HttpStatusException extends IOException {
        private static final long serialVersionUID = 1L;
        public final int status;
        public final String retryAfter;

        private HttpStatusException(String host, int status, String retryAfter) {
            super(host + " 返回 HTTP " + status);
            this.status = status;
            this.retryAfter = retryAfter;
        }
    }

    static final class RedirectException extends IOException {
        private static final long serialVersionUID = 1L;
        RedirectException() { super("站点跳转异常"); }
    }

    interface ConnectionFactory {
        HttpURLConnection open(URI uri) throws IOException;
    }

    private final String host;
    private final CookieProvider session;
    private final String userAgent;
    private final long intervalNanos;
    private final int connectTimeoutMillis;
    private final int readTimeoutMillis;
    private final int maxBytes;
    private final ConnectionFactory connections;

    private boolean started;
    private long lastStartNanos;
    private final Object searchLock = new Object();
    private long lastSearchEnd;
    private long cooldownStartNanos;
    private long cooldownNanos;
    private int cooldownStatus;
    private String cooldownHeader;

    public SiteHttpClient(String host, CookieProvider session) {
        this(host, session, "MemberMovieCrawler/1.0", 750, 10000, 20000, 4 * 1024 * 1024);
    }

    public SiteHttpClient(String host, CookieProvider session, String userAgent, int minIntervalMillis,
                          int connectTimeoutMillis, int readTimeoutMillis, int maxBytes) {
        this(host, session, userAgent, minIntervalMillis, connectTimeoutMillis, readTimeoutMillis,
                maxBytes, uri -> (HttpURLConnection) uri.toURL().openConnection());
    }

    SiteHttpClient(String host, CookieProvider session, String userAgent, int minIntervalMillis,
                   int connectTimeoutMillis, int readTimeoutMillis, int maxBytes,
                   ConnectionFactory connections) {
        if (host == null || host.isEmpty() || session == null || userAgent == null ||
                userAgent.trim().isEmpty() || hasLineBreak(userAgent) || minIntervalMillis < 0 ||
                connectTimeoutMillis <= 0 || readTimeoutMillis <= 0 || maxBytes <= 0) {
            throw new IllegalArgumentException("请检查主机、会话和请求参数");
        }
        this.host = host;
        this.session = session;
        this.userAgent = userAgent;
        this.intervalNanos = TimeUnit.MILLISECONDS.toNanos(minIntervalMillis);
        this.connectTimeoutMillis = connectTimeoutMillis;
        this.readTimeoutMillis = readTimeoutMillis;
        this.maxBytes = maxBytes;
        this.connections = connections;
    }

    public Response get(URI uri) throws IOException {
        return request(uri, null, null);
    }

    // The site can return an HTTP 200 with only the shell of a page on rapid consecutive
    // searches. Space these per account, independently of browsing and the HTTP cooldown.
    Response getSearch(URI uri, int intervalMillis) throws IOException {
        synchronized (searchLock) {
            long interval = TimeUnit.MILLISECONDS.toNanos(intervalMillis);
            if (lastSearchEnd != 0) {
                long remaining = interval - (System.nanoTime() - lastSearchEnd);
                if (remaining > 0) {
                    try {
                        TimeUnit.NANOSECONDS.sleep(remaining);
                    } catch (InterruptedException cancelled) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException("已取消站点搜索");
                    }
                }
            }
            try {
                return get(uri);
            } finally {
                lastSearchEnd = System.nanoTime();
            }
        }
    }

    // Only MemberLogin can supply a body. Redirects never replay credentials.
    Response signIn(URI uri, URI page, byte[] form) throws IOException {
        requireAllowed(page);
        return request(uri, page, form);
    }

    boolean hasMemberCookie(URI uri) throws IOException {
        requireAllowed(uri);
        String cookie = session.cookieFor(uri);
        if (cookie == null) return false;
        for (String pair : cookie.split(";")) {
            if (pair.trim().matches("wordpress_logged_in_[^=]+=.+")) return true;
        }
        return false;
    }

    private Response request(URI uri, URI page, byte[] form) throws IOException {
        Set<URI> visited = new HashSet<>();
        for (int hop = 0; hop <= 5; hop++) {
            requireAllowed(uri);
            if (!visited.add(uri)) {
                throw new RedirectException();
            }
            acquireSlot();
            HttpURLConnection connection = connections.open(uri);
            try {
                connection.setRequestMethod(form == null ? "GET" : "POST");
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setConnectTimeout(connectTimeoutMillis);
                connection.setReadTimeout(readTimeoutMillis);
                connection.setRequestProperty("User-Agent", userAgent);
                connection.setRequestProperty("Accept", "text/html,application/xhtml+xml");
                connection.setRequestProperty("Accept-Encoding", "gzip");
                String cookie = session.cookieFor(uri);
                if (cookie != null && !cookie.isEmpty()) {
                    if (hasLineBreak(cookie)) {
                        throw new IOException("Cookie 请求头格式错误");
                    }
                    connection.setRequestProperty("Cookie", cookie);
                }
                if (form != null) {
                    connection.setDoOutput(true);
                    connection.setFixedLengthStreamingMode(form.length);
                    connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
                    connection.setRequestProperty("Referer", page.toString());
                    connection.setRequestProperty("Origin", "https://" + host);
                    if ("/wp-admin/admin-ajax.php".equals(uri.getPath())) {
                        connection.setRequestProperty("Accept", "application/json");
                        connection.setRequestProperty("X-Requested-With", "XMLHttpRequest");
                    }
                    try (OutputStream output = connection.getOutputStream()) {
                        output.write(form);
                    }
                }

                int status = connection.getResponseCode();
                acceptCookies(uri, connection);
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    if (form != null && (status == 307 || status == 308)) throw new RedirectException();
                    form = null;
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.isEmpty()) {
                        throw new RedirectException();
                    }
                    try {
                        uri = uri.resolve(location);
                    } catch (IllegalArgumentException e) {
                        throw new RedirectException();
                    }
                    continue;
                }
                if (status != HttpURLConnection.HTTP_OK) {
                    String retryAfter = connection.getHeaderField("Retry-After");
                    if (status == 429 || status == 503) {
                        recordCooldown(status, retryAfter);
                    }
                    throw new HttpStatusException(host, status, retryAfter);
                }
                return new Response(uri, readBody(connection), connection.getContentType());
            } finally {
                connection.disconnect();
            }
        }
        throw new RedirectException();
    }

    private void requireAllowed(URI uri) throws IOException {
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme()) ||
                !host.equalsIgnoreCase(uri.getHost()) || uri.getRawUserInfo() != null ||
                (uri.getPort() != -1 && uri.getPort() != 443)) {
            throw new RedirectException();
        }
    }

    private void acceptCookies(URI uri, HttpURLConnection connection) throws IOException {
        for (Map.Entry<String, List<String>> entry : connection.getHeaderFields().entrySet()) {
            if ("Set-Cookie".equalsIgnoreCase(entry.getKey())) {
                for (String value : entry.getValue()) {
                    session.acceptCookie(uri, value);
                }
            }
        }
    }

    private synchronized void acquireSlot() throws IOException {
        while (true) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("已取消请求");
            }
            long now = System.nanoTime();
            if (cooldownNanos > 0 && now - cooldownStartNanos < cooldownNanos) {
                throw new HttpStatusException(host, cooldownStatus, cooldownHeader);
            }
            long remaining = intervalNanos - (now - lastStartNanos);
            if (!started || remaining <= 0) {
                lastStartNanos = now;
                started = true;
                return;
            }
            try {
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("已取消等待请求");
            }
        }
    }

    private synchronized void recordCooldown(int status, String header) {
        if (header == null) return;
        long millis;
        try {
            millis = TimeUnit.SECONDS.toMillis(Long.parseLong(header.trim()));
        } catch (NumberFormatException e) {
            SimpleDateFormat format = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
            format.setTimeZone(TimeZone.getTimeZone("GMT"));
            try {
                Date retryDate = format.parse(header);
                millis = retryDate.getTime() - System.currentTimeMillis();
            } catch (ParseException ignored) {
                return;
            }
        }
        long nanos = TimeUnit.MILLISECONDS.toNanos(millis);
        long now = System.nanoTime();
        if (nanos > 0 && (cooldownNanos == 0 || nanos > cooldownNanos - (now - cooldownStartNanos))) {
            cooldownStartNanos = now;
            cooldownNanos = nanos;
            cooldownStatus = status;
            cooldownHeader = header;
            notifyAll();
        }
    }

    private byte[] readBody(HttpURLConnection connection) throws IOException {
        String encoding = connection.getContentEncoding();
        boolean gzip = "gzip".equalsIgnoreCase(encoding);
        if (!gzip && encoding != null && !"identity".equalsIgnoreCase(encoding)) {
            throw new IOException("页面使用了不支持的压缩格式");
        }
        if (!gzip && connection.getContentLength() > maxBytes) {
            throw new IOException("页面大小超过限制");
        }
        try (InputStream raw = connection.getInputStream();
             InputStream input = gzip ? new GZIPInputStream(raw) : raw) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("已取消读取页面");
                }
                if (count > maxBytes - out.size()) {
                    throw new IOException("页面大小超过限制");
                }
                out.write(buffer, 0, count);
            }
            return out.toByteArray();
        }
    }

    private static boolean hasLineBreak(String value) {
        return value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0;
    }
}

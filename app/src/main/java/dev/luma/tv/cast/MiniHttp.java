package dev.luma.tv.cast;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A small HTTP/1.1 server for UPnP description, SOAP control and GENA subscription requests. */
final class MiniHttp implements Closeable {
    private static final int MAX_LINE = 8 * 1024, MAX_HEADERS = 100, MAX_BODY = 1024 * 1024;

    static final class Request {
        String method, path;
        final Map<String, String> headers = new LinkedHashMap<>();
        byte[] body = new byte[0];
        InetAddress remote;

        String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }

        String text() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    static final class Response {
        final int code;
        final String reason;
        final Map<String, String> headers = new LinkedHashMap<>();
        byte[] body = new byte[0];
        /** Runs after the response has been written, e.g. the initial GENA event. */
        Runnable after;

        Response(int code, String reason) {
            this.code = code;
            this.reason = reason;
        }

        static Response xml(int code, String reason, String xml) {
            Response r = new Response(code, reason);
            r.headers.put("Content-Type", "text/xml; charset=\"utf-8\"");
            r.body = xml.getBytes(StandardCharsets.UTF_8);
            return r;
        }
    }

    interface Handler {
        Response handle(Request request) throws IOException;
    }

    private final ServerSocket server;
    private final Handler handler;
    private final ExecutorService workers = Executors.newFixedThreadPool(4);
    private final Thread acceptor;
    private volatile boolean closed;

    MiniHttp(int preferredPort, Handler handler) throws IOException {
        this.handler = handler;
        ServerSocket socket = new ServerSocket();
        socket.setReuseAddress(true);
        try {
            socket.bind(new InetSocketAddress(preferredPort));
        } catch (IOException busy) {
            socket.close();
            socket = new ServerSocket();
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(0));
        }
        server = socket;
        acceptor = new Thread(this::acceptLoop, "luma-dlna-http");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    int port() {
        return server.getLocalPort();
    }

    private void acceptLoop() {
        while (!closed) {
            try {
                Socket client = server.accept();
                workers.execute(() -> serve(client));
            } catch (IOException e) {
                if (closed) return;
            }
        }
    }

    /** UPnP is a home-network protocol: accept only private, link-local and loopback peers. */
    static boolean localPeer(InetAddress a) {
        if (a == null) return false;
        if (a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress()) return true;
        if (a instanceof Inet6Address) return (a.getAddress()[0] & 0xfe) == 0xfc;
        // 100.64.0.0/10 (carrier-grade NAT, also used by some mesh routers).
        byte[] b = a.getAddress();
        return b.length == 4 && (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64;
    }

    private void serve(Socket client) {
        Runnable after = null;
        try (Socket socket = client) {
            socket.setSoTimeout(10_000);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();
            Response response;
            Request request = null;
            try {
                request = read(in, socket.getInetAddress());
                response = request == null
                        ? new Response(400, "Bad Request")
                        : !localPeer(request.remote)
                                ? new Response(403, "Forbidden")
                                : handler.handle(request);
            } catch (IOException | RuntimeException e) {
                response = new Response(500, "Internal Server Error");
            }
            if (response == null) response = new Response(404, "Not Found");
            write(out, response, request != null && "HEAD".equals(request.method));
            after = response.after;
        } catch (IOException ignored) {
        }
        if (after != null) after.run();
    }

    private static Request read(InputStream in, InetAddress remote) throws IOException {
        String line = line(in);
        if (line == null) return null;
        String[] parts = line.split(" ");
        if (parts.length < 2) return null;
        Request r = new Request();
        r.remote = remote;
        r.method = parts[0].toUpperCase(Locale.ROOT);
        String target = parts[1];
        if (target.startsWith("http://") || target.startsWith("https://")) {
            int slash = target.indexOf('/', target.indexOf("//") + 2);
            target = slash < 0 ? "/" : target.substring(slash);
        }
        int query = target.indexOf('?');
        r.path = query < 0 ? target : target.substring(0, query);
        for (int i = 0; ; i++) {
            if (i > MAX_HEADERS) return null;
            String h = line(in);
            if (h == null) return null;
            if (h.isEmpty()) break;
            int colon = h.indexOf(':');
            if (colon <= 0) continue;
            r.headers.put(h.substring(0, colon).trim().toLowerCase(Locale.ROOT), h.substring(colon + 1).trim());
        }
        String chunked = r.header("transfer-encoding");
        if (chunked != null && chunked.toLowerCase(Locale.ROOT).contains("chunked")) {
            r.body = readChunked(in);
        } else {
            String length = r.header("content-length");
            int n = 0;
            if (length != null) {
                try {
                    n = Integer.parseInt(length.trim());
                } catch (NumberFormatException e) {
                    return null;
                }
            }
            if (n < 0 || n > MAX_BODY) return null;
            r.body = readFully(in, n);
        }
        return r;
    }

    private static byte[] readChunked(InputStream in) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        while (true) {
            String size = line(in);
            if (size == null) throw new IOException("truncated");
            int semi = size.indexOf(';');
            int n = Integer.parseInt((semi < 0 ? size : size.substring(0, semi)).trim(), 16);
            if (n == 0) {
                while (true) {
                    String trailer = line(in);
                    if (trailer == null || trailer.isEmpty()) return body.toByteArray();
                }
            }
            if (n < 0 || body.size() + n > MAX_BODY) throw new IOException("too large");
            body.write(readFully(in, n));
            line(in);
        }
    }

    private static byte[] readFully(InputStream in, int n) throws IOException {
        byte[] data = new byte[n];
        int off = 0;
        while (off < n) {
            int read = in.read(data, off, n - off);
            if (read < 0) throw new IOException("truncated");
            off += read;
        }
        return data;
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') buffer.write(c);
            if (buffer.size() > MAX_LINE) throw new IOException("line too long");
        }
        if (c == -1 && buffer.size() == 0) return null;
        return buffer.toString("UTF-8");
    }

    private static void write(OutputStream out, Response r, boolean head) throws IOException {
        StringBuilder s = new StringBuilder();
        s.append("HTTP/1.1 ").append(r.code).append(' ').append(r.reason).append("\r\n");
        for (Map.Entry<String, String> h : r.headers.entrySet())
            s.append(h.getKey()).append(": ").append(h.getValue()).append("\r\n");
        s.append("Content-Length: ").append(r.body.length).append("\r\n");
        s.append("Server: ").append(UpnpRenderer.SERVER).append("\r\n");
        s.append("Connection: close\r\n\r\n");
        out.write(s.toString().getBytes(StandardCharsets.UTF_8));
        if (!head) out.write(r.body);
        out.flush();
    }

    @Override
    public void close() {
        closed = true;
        try {
            server.close();
        } catch (IOException ignored) {
        }
        workers.shutdownNow();
    }
}

package dev.luma.tv;

import android.content.Context;
import dev.luma.tv.drive.QuarkDrive;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Shared high-concurrency HTTP clients for video playback. */
final class MediaHttp {
    static final String QUARK_NATIVE = "quark_native";
    private static final OkHttpClient BASE = createBase();

    private static OkHttpClient createBase() {
        Dispatcher d = new Dispatcher();
        d.setMaxRequests(64);
        d.setMaxRequestsPerHost(24);
        return new OkHttpClient.Builder()
                .dispatcher(d)
                .connectionPool(new ConnectionPool(24, 5, TimeUnit.MINUTES))
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build();
    }

    static OkHttpClient create(Context context, String driveId) {
        if (!QUARK_NATIVE.equals(driveId)) return BASE;
        return BASE.newBuilder()
                .addNetworkInterceptor(new QuarkAccess(context.getApplicationContext()))
                .build();
    }

    private static final class QuarkAccess implements Interceptor {
        private final Context context;

        QuarkAccess(Context context) {
            this.context = context;
        }

        @Override
        public Response intercept(Chain chain) throws IOException {
            Request input = chain.request();
            Request.Builder b = input.newBuilder()
                    .header("Referer", QuarkDrive.REFERER)
                    .header("User-Agent", QuarkDrive.USER_AGENT);
            String host = input.url().host();
            if (!input.url().isHttps() || !(host.equals("quark.cn") || host.endsWith(".quark.cn"))) {
                return chain.proceed(b.removeHeader("Cookie").build());
            }
            QuarkDrive.Session session = QuarkDrive.loadSession(context);
            if (session != null && !session.cookie.isEmpty()) {
                b.header("Cookie", session.cookie);
            }
            return chain.proceed(b.build());
        }
    }

    private MediaHttp() {}
}

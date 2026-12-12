package dev.luma.tv;

import dev.luma.tv.drive.XunleiCatalog;
import java.io.IOException;
import java.net.SocketTimeoutException;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** No live account, tokens or network. The interceptor supplies the whole response. */
public final class CloudLoginChecks {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static IOException rejected(int http) {
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain ->
                new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(http).message("fixture")
                        .body(ResponseBody.create(MediaType.get("application/json"), "{}")).build()).build();
        XunleiCatalog catalog = new XunleiCatalog(client, HttpUrl.get("https://fixture.invalid/files"));
        try {
            catalog.list("", "");
            throw new AssertionError("accepted HTTP " + http);
        } catch (IOException failure) {
            return failure;
        }
    }

    static void prompts() {
        String xl = CoreBridge.DRIVE_XUNLEI, qk = CoreBridge.DRIVE_QUARK;
        CloudLogin.State state = new CloudLogin.State();
        state.foreground();
        int first = state.generation(xl);
        state.reject(xl, first, false);
        state.reject(xl, first, false);
        state.reject(qk, state.generation(qk), false);
        check(xl.equals(state.take()) && qk.equals(state.take()), "one separate prompt per account");
        state.reject(xl, first, false);
        check(state.take() == null, "background retries do not interrupt again");
        state.reject(xl, first, true);
        check(xl.equals(state.take()), "explicit play offers login again");
        state.foreground();
        state.reject(xl, first, false);
        check(state.take() == null, "ignore late result from previous launch");
        int current = state.generation(xl);
        state.reject(xl, current, false);
        check(xl.equals(state.take()), "notify on next foreground");
        state.connected(xl);
        state.reject(xl, current, false);
        check(!state.needsLogin(xl) && state.take() == null, "late failure cannot undo QR login");
        state.reject(qk, state.generation(qk), false);
        state.clear(qk);
        check(state.take() == null, "successful listing cancels pending alert");
    }

    public static void run() {
        prompts();
        check(CloudLogin.expired(new IOException(rejected(401))), "nested catalog 401");
        check(!CloudLogin.expired(rejected(403)), "file permission denied");
        check(!CloudLogin.expired(rejected(400)), "space token required is not account expiry");
        check(!CloudLogin.expired(rejected(503)) && !CloudLogin.expired(new SocketTimeoutException()),
                "outage is not account expiry");
        System.out.println("PASS cloud login error classification and prompt lifecycle");
    }
}

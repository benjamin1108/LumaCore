package dev.luma.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import dev.luma.tv.drive.DeviceVault;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.membercrawler.MemberLogin;
import net.membercrawler.LoginDiagnostic;
import net.membercrawler.LoginDiagnostic.Stage;
import net.membercrawler.MemberSite;
import net.membercrawler.MemberSite.Source;
import net.membercrawler.SiteHttpClient;
import okhttp3.Cookie;
import okhttp3.HttpUrl;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Account metadata on the UI thread is limited to an opaque scope and state flags. */
final class SiteAccounts {
    private SiteAccounts() {}

    interface Read<T> { T run(SiteHttpClient client) throws IOException; }
    static final class AccountException extends IOException {
        AccountException(String message) { super(message); }
    }

    private static final class Slot {
        Session current;
    }
    private static final Map<Source, Slot> slots = new EnumMap<>(Source.class);
    static {
        for (Source source : Source.values()) slots.put(source, new Slot());
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("discovery.v1", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context context) {
        return prefs(context).getBoolean("enabled", false);
    }

    static void setEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("enabled", enabled).apply();
    }

    static boolean configured(Context context, Source source) {
        return !scope(context, source).isEmpty();
    }

    static String scope(Context context, Source source) {
        return prefs(context).getString(source.id, "");
    }

    static boolean needsVerification(Context context, Source source) {
        return prefs(context).getBoolean(source.id + ".verify", false);
    }

    static String lastFailure(Context context, Source source) {
        return prefs(context).getString(source.id + ".failure", "");
    }

    private static AccountException failure(Context context, Source source, boolean renewal,
                                            LoginDiagnostic diagnostic, Exception error) {
        String safe = diagnostic.describe(error);
        String reason = (renewal ? "续期" : "验证") + "失败 · " + safe;
        if (!Thread.currentThread().isInterrupted() && enabled(context)) {
            // Never attach the exception, request, account identifier or server response.
            Log.w("LumaDiscovery", source.name() + " " + (renewal ? "RENEW " : "LOGIN ") + safe);
            prefs(context).edit().putString(source.id + ".failure", reason).apply();
        }
        return new AccountException(reason);
    }

    private static boolean rejected(Exception failure) {
        return failure instanceof MemberLogin.Rejected
                || failure instanceof IOException && MemberLogin.expired((IOException) failure)
                || failure instanceof SiteHttpClient.HttpStatusException
                && ((SiteHttpClient.HttpStatusException) failure).status == 403;
    }

    private static String key(Source source) {
        return "discovery.member.v1." + source.id;
    }

    private static JSONObject account(Context context, Source source) throws IOException {
        try {
            String record = DeviceVault.read(context, key(source));
            if (record != null) {
                JSONObject data = new JSONObject(record);
                if (data.getString("scope").equals(scope(context, source))) return data;
            }
        } catch (JSONException | IOException ignored) {
            // Do not propagate any part of the decrypted record in an error.
        }
        throw new AccountException("无法读取已保存的账号，请重新配置");
    }

    static String maskedName(Context context, Source source) throws IOException {
        String name = account(context, source).optString("name");
        return name.isEmpty() ? "***" : name.substring(0, name.offsetByCodePoints(0, 1)) + "***";
    }

    static void remove(Context context, Source source) throws IOException {
        Slot slot = slots.get(source);
        synchronized (slot) {
            DeviceVault.write(context, key(source), null);
            slot.current = null;
            prefs(context).edit().remove(source.id).remove(source.id + ".verify")
                    .remove(source.id + ".failure").apply();
        }
    }

    /** Verify an isolated candidate before replacing an existing account or session. */
    static void save(Context context, Source source, String name, String password) throws IOException {
        save(context, source, name, password, false);
    }

    static void save(Context context, Source source, String name, String password, boolean provision) throws IOException {
        Slot slot = slots.get(source);
        synchronized (slot) {
            if (name != null && (name.isEmpty() || password.isEmpty())) throw new AccountException("请输入账号和密码");
            boolean recheck = name == null;
            LoginDiagnostic diagnostic = new LoginDiagnostic();
            try {
                JSONObject previous = recheck ? account(context, source) : null;
                if (previous != null) {
                    name = previous.getString("name");
                    password = previous.getString("password");
                }
                String scope = previous == null ? UUID.randomUUID().toString() : previous.getString("scope");
                Session next = new Session(context, source, scope);
                next.provisioning = provision;
                next.verify(name, password, diagnostic);
                next.provisioning = false;
                diagnostic.stage = Stage.SAVE;
                JSONObject record = new JSONObject().put("scope", scope).put("name", name).put("password", password);
                next.persist(record);
                slot.current = next;
                if (provision) setEnabled(context, true);
                prefs(context).edit().putString(source.id, scope).remove(source.id + ".verify")
                        .remove(source.id + ".failure").apply();
            } catch (IOException | RuntimeException | JSONException error) {
                if (recheck && rejected(error)) prefs(context).edit().putBoolean(source.id + ".verify", true).apply();
                throw failure(context, source, false, diagnostic, error);
            }
        }
    }

    /** Worker only. Serialize per source so concurrent page loads cannot race a renewal. */
    static <T> T read(Context context, Source source, Read<T> action) throws IOException {
        String expected = scope(context, source);
        Slot slot = slots.get(source);
        synchronized (slot) {
            if (expected.isEmpty()) throw new AccountException("请先配置站点账号");
            if (needsVerification(context, source)) throw new AccountException("账号需要重新验证");
            if (slot.current == null || !slot.current.scope.equals(expected)) {
                Session restored = new Session(context, source, expected);
                restored.checkActive();
                JSONArray saved = account(context, source).optJSONArray("cookies");
                if (saved != null) {
                    for (int i = 0; i < saved.length(); i++) {
                        restored.acceptCookie(URI.create(source.firstPage), saved.optString(i));
                    }
                }
                restored.changed = false;
                slot.current = restored;
            }
            Session session = slot.current;
            session.checkActive();
            LoginDiagnostic diagnostic = new LoginDiagnostic();
            try {
                T result = MemberLogin.read(() -> action.run(session.client), () -> {
                    session.checkActive();
                    JSONObject saved = account(context, source);
                    session.verify(saved.optString("name"), saved.optString("password"), diagnostic);
                    diagnostic.stage = Stage.RETRY;
                });
                session.checkActive();
                boolean renewed = diagnostic.stage == Stage.RETRY;
                if (renewed) diagnostic.stage = Stage.SAVE;
                if (session.changed) session.persist(account(context, source));
                if (renewed) prefs(context).edit().remove(source.id + ".failure").apply();
                return result;
            } catch (IOException | RuntimeException error) {
                if (diagnostic.stage != Stage.LOCAL || error instanceof AccountException) {
                    session.checkActive();
                    if (rejected(error) || error instanceof AccountException)
                        prefs(context).edit().putBoolean(source.id + ".verify", true).apply();
                    throw failure(context, source, true, diagnostic, error);
                }
                throw error;
            }
        }
    }

    /** Each account gets a private jar. No Android WebView or process-wide cookie store. */
    private static final class Session implements SiteHttpClient.CookieProvider {
        final Context app;
        final Source source;
        final String scope;
        final SiteHttpClient client;
        final Map<String, Cookie> cookies = new LinkedHashMap<>();
        boolean changed;
        boolean verifying;
        boolean provisioning;

        Session(Context context, Source source, String scope) {
            this.app = context.getApplicationContext();
            this.source = source;
            this.scope = scope;
            this.client = new SiteHttpClient(source.host, this);
        }

        void checkActive() throws IOException {
            if (Thread.currentThread().isInterrupted() || !enabled(app) && !(provisioning && verifying)
                    || !verifying && !scope.equals(scope(app, source))) throw new InterruptedIOException();
        }

        void verify(String name, String password, LoginDiagnostic diagnostic) throws IOException {
            cookies.clear();
            changed = true;
            verifying = true;
            try {
                checkActive();
                MemberLogin.verify(source, client, name, password, diagnostic);
                checkActive();
            } finally {
                verifying = false;
            }
        }

        @Override public String cookieFor(URI uri) throws IOException {
            checkActive();
            HttpUrl url = HttpUrl.get(uri);
            if (url == null || !source.allows(uri.toString())) throw new IOException("站点地址无效");
            StringBuilder header = new StringBuilder();
            for (Cookie cookie : cookies.values()) {
                if (cookie.expiresAt() <= System.currentTimeMillis() || !cookie.matches(url)) continue;
                if (header.length() > 0) header.append("; ");
                header.append(cookie.name()).append('=').append(cookie.value());
            }
            return header.toString();
        }

        @Override public void acceptCookie(URI uri, String raw) throws IOException {
            checkActive();
            HttpUrl url = HttpUrl.get(uri);
            if (url == null || !source.allows(uri.toString())) throw new IOException("站点地址无效");
            Cookie cookie = Cookie.parse(url, raw);
            if (cookie == null) return;
            String id = cookie.name() + "\n" + cookie.path();
            if (cookie.expiresAt() <= System.currentTimeMillis()) cookies.remove(id);
            else cookies.put(id, cookie);
            changed = true;
        }

        void persist(JSONObject record) throws IOException {
            JSONArray values = new JSONArray();
            for (Cookie cookie : cookies.values()) {
                if (cookie.expiresAt() > System.currentTimeMillis()) values.put(cookie.toString());
            }
            try {
                DeviceVault.write(app, key(source), record.put("cookies", values).toString());
                changed = false;
            } catch (JSONException invalid) {
                throw new IOException("无法保存账号");
            }
        }
    }
}

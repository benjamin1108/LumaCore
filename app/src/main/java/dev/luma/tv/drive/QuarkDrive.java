package dev.luma.tv.drive;

import android.content.Context;
import android.util.Log;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Native Quark Cloud Drive client: QR-code login, encrypted cookie persistence with automatic
 * __puus refresh, paginated directory listing, and original-file direct playback URL resolution.
 */
public final class QuarkDrive {
    private static final String TAG = "LumaTV.Quark";
    private static final String VAULT_KEY = "quark.native.session.v1";

    private static final String CAS_BASE = "https://uop.quark.cn/cas/ajax";
    private static final String PAN_BASE = "https://pan.quark.cn";
    static final String DRIVE_API = "https://drive.quark.cn/1/clouddrive";
    public static final String REFERER = "https://pan.quark.cn/";
    public static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 Electron/18.3.5.4-b478491100 "
                    + "Safari/537.36 Channel/pckk_other_ch";
    private static final String WEB_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/120.0.0.0 Safari/537.36";

    private static final MediaType JSON_TYPE = MediaType.parse("application/json; charset=utf-8");
    private static final int PAGE_SIZE = 50;

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build();

    private QuarkDrive() {}

    public static final class QrToken {
        public final String token;
        public final String qrContent;

        QrToken(String token, String qrContent) {
            this.token = token;
            this.qrContent = qrContent;
        }
    }

    public static final class Session {
        public final String cookie;
        public final String displayName;
        public final String libraryScope;

        public Session(String cookie, String displayName) {
            this(cookie, displayName, "");
        }

        private Session(String cookie, String displayName, String scope) {
            this.cookie = cookie == null ? "" : cookie;
            this.displayName = displayName == null ? "" : displayName;
            this.libraryScope = scope.isEmpty()
                    ? java.util.UUID.nameUUIDFromBytes(this.cookie.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString()
                    : scope;
        }

        String toJson() throws JSONException {
            return new JSONObject()
                    .put("cookie", cookie)
                    .put("display_name", displayName)
                    .put("library_scope", libraryScope)
                    .toString();
        }

        static Session fromJson(String raw) throws JSONException {
            JSONObject o = new JSONObject(raw);
            String c = o.optString("cookie", "");
            if (c.isEmpty()) return null;
            return new Session(c, o.optString("display_name", ""), o.optString("library_scope", ""));
        }
    }

    public enum PollState {
        PENDING,
        AUTHORIZED,
        EXPIRED
    }

    public static final class PollResult {
        public final PollState state;
        public final Session session;

        private PollResult(PollState state, Session session) {
            this.state = state;
            this.session = session;
        }

        static PollResult pending() { return new PollResult(PollState.PENDING, null); }
        static PollResult authorized(Session s) { return new PollResult(PollState.AUTHORIZED, s); }
        static PollResult expired() { return new PollResult(PollState.EXPIRED, null); }
    }

    public static final class Entry {
        public final String id;
        public final String name;
        public final boolean directory;
        public final long size, addedAt;
        public final int category;
        public final String thumbnail;

        Entry(String id, String name, boolean directory, long size, int category, String thumbnail, long addedAt) {
            this.id = id;
            this.name = name;
            this.directory = directory;
            this.size = size;
            this.category = category;
            this.thumbnail = thumbnail;
            this.addedAt = addedAt;
        }
    }

    public static final class Page {
        public final List<Entry> entries;
        public final boolean hasMore;
        public final boolean incomplete;

        Page(List<Entry> entries, boolean hasMore, boolean incomplete) {
            this.entries = Collections.unmodifiableList(entries);
            this.hasMore = hasMore;
            this.incomplete = incomplete;
        }
    }

    public static final class AuthExpiredException extends IOException {
        AuthExpiredException(String msg) { super(msg); }
    }

    public static boolean hasSession(Context context) {
        return loadSession(context) != null;
    }

    public static Session loadSession(Context context) {
        try {
            String raw = DeviceVault.read(context.getApplicationContext(), VAULT_KEY);
            if (raw == null || raw.isEmpty()) return null;
            return Session.fromJson(raw);
        } catch (Exception e) {
            return null;
        }
    }

    public static synchronized void saveSession(Context context, Session session) throws IOException {
        try {
            DeviceVault.write(context.getApplicationContext(), VAULT_KEY,
                    session == null ? null : session.toJson());
        } catch (JSONException e) {
            throw new IOException("无法保存夸克会话。", e);
        }
    }

    public static synchronized void clearSession(Context context) {
        try {
            DeviceVault.write(context.getApplicationContext(), VAULT_KEY, null);
        } catch (IOException ignored) {
        }
    }

    /** Step 1: request a QR login token from Quark CAS. */
    public static QrToken requestQrToken() throws IOException {
        String url = CAS_BASE + "/getTokenForQrcodeLogin?client_id=532&v=1.2&request_id="
                + System.currentTimeMillis();
        Request req = new Request.Builder().url(url).header("User-Agent", WEB_UA).get().build();
        try (Response res = HTTP.newCall(req).execute()) {
            String body = res.body() == null ? "" : res.body().string();
            JSONObject json = parseJson(body);
            if (!res.isSuccessful() || json == null || json.optInt("status", -1) != 2000000) {
                throw new IOException("未能获取夸克登录二维码。");
            }
            JSONObject data = json.optJSONObject("data");
            JSONObject members = data == null ? null : data.optJSONObject("members");
            String token = members == null ? "" : members.optString("token", "");
            if (token.isEmpty()) throw new IOException("夸克返回了空的登录令牌。");
            String qrContent = "https://su.quark.cn/4_eMHBJ?token=" + token
                    + "&client_id=532&ssb=weblogin&uc_param_str=&uc_biz_str="
                    + "S%3Acustom%7COPT%3ASAREA%400%7COPT%3AIMMERSIVE%401%7COPT%3ABACK_BTN_STYLE%400";
            return new QrToken(token, qrContent);
        }
    }

    /** Step 2: poll QR login status and exchange service_ticket for drive cookies. */
    public static PollResult pollQrToken(Context context, String token) throws IOException {
        String url = CAS_BASE + "/getServiceTicketByQrcodeToken?client_id=532&v=1.2&token="
                + token + "&request_id=" + System.currentTimeMillis();
        Request req = new Request.Builder().url(url).header("User-Agent", WEB_UA).get().build();
        try (Response res = HTTP.newCall(req).execute()) {
            String body = res.body() == null ? "" : res.body().string();
            JSONObject json = parseJson(body);
            if (json == null) return PollResult.pending();
            int status = json.optInt("status", -1);
            if (status == 50004001) return PollResult.pending();
            if (status == 50004002) return PollResult.expired();
            if (status == 2000000) {
                JSONObject data = json.optJSONObject("data");
                JSONObject members = data == null ? null : data.optJSONObject("members");
                String st = members == null ? "" : members.optString("service_ticket", "");
                if (st.isEmpty()) throw new IOException("夸克未返回登录凭证。");
                Session session = exchangeServiceTicket(context, st);
                return PollResult.authorized(session);
            }
            return PollResult.pending();
        }
    }

    private static Session exchangeServiceTicket(Context context, String serviceTicket) throws IOException {
        Map<String, String> cookies = new LinkedHashMap<>();
        String nickname = "";
        String uid = "";

        // 1) Exchange service_ticket at pan.quark.cn/account/info to get __pus & user cookies
        String infoUrl = PAN_BASE + "/account/info?st=" + serviceTicket + "&lw=scan";
        Request infoReq = new Request.Builder()
                .url(infoUrl)
                .header("User-Agent", USER_AGENT)
                .header("Referer", REFERER)
                .get()
                .build();
        try (Response res = HTTP.newCall(infoReq).execute()) {
            collectCookies(cookies, res.headers("Set-Cookie"));
            String body = res.body() == null ? "" : res.body().string();
            JSONObject json = parseJson(body);
            if (json != null) {
                JSONObject data = json.optJSONObject("data");
                if (data != null) {
                    nickname = data.optString("nickname", "");
                    uid = data.optString("user_id", "");
                }
            }
        }

        // 2) Hit /config on drive.quark.cn to obtain the __puus cookie required by file APIs
        String configUrl = DRIVE_API + "/config?pr=ucpro&fr=pc";
        Request cfgReq = new Request.Builder()
                .url(configUrl)
                .header("User-Agent", USER_AGENT)
                .header("Referer", REFERER)
                .header("Accept", "application/json, text/plain, */*")
                .header("Cookie", formatCookies(cookies))
                .get()
                .build();
        try (Response res = HTTP.newCall(cfgReq).execute()) {
            collectCookies(cookies, res.headers("Set-Cookie"));
        }

        String cookieHeader = formatCookies(cookies);
        if (cookieHeader.isEmpty()) {
            throw new IOException("未能获取夸克网盘会话 Cookie。");
        }
        Session session = new Session(cookieHeader, nickname, uid.isEmpty() || uid.equals("null") ? "" : "uid-" + uid);
        saveSession(context, session);
        Log.i(TAG, "Quark login succeeded, nickname=" + nickname);
        return session;
    }

    /** Re-read the same account's cookies on every share or offline transfer request. */
    static OkHttpClient transferClient(Context context, String scope) {
        return HTTP.newBuilder().followRedirects(false).followSslRedirects(false)
                .addInterceptor(chain -> {
                    Request request = chain.request();
                    HttpUrl url = request.url();
                    if (!url.isHttps() || !url.host().equals("drive.quark.cn") || url.port() != 443)
                        throw new IOException("夸克转存地址无效");
                    Session session = loadSession(context);
                    if (session == null || !session.libraryScope.equals(scope))
                        throw new AuthExpiredException("请重新连接夸克网盘");
                    Response response = chain.proceed(request.newBuilder()
                            .header("User-Agent", USER_AGENT).header("Referer", REFERER)
                            .header("Cookie", session.cookie).build());
                    updateSessionCookiesIfChanged(context, session, response.headers("Set-Cookie"));
                    return response;
                }).build();
    }

    /** Lists one page of files in a Quark folder (root is "0"). */
    public static Page list(Context context, String parentId, int page) throws IOException {
        Session session = loadSession(context);
        if (session == null) throw new AuthExpiredException("夸克网盘未登录。");
        String pid = (parentId == null || parentId.isEmpty()) ? "0" : parentId;
        HttpUrl url = HttpUrl.get(DRIVE_API + "/file/sort").newBuilder()
                .addQueryParameter("pr", "ucpro")
                .addQueryParameter("fr", "pc")
                .addQueryParameter("pdir_fid", pid)
                .addQueryParameter("_page", Integer.toString(page))
                .addQueryParameter("_size", Integer.toString(PAGE_SIZE))
                .addQueryParameter("_fetch_total", "1")
                .addQueryParameter("fetch_all_file", "1")
                .addQueryParameter("fetch_risk_file_name", "1")
                .addQueryParameter("_sort", "file_type:asc,updated_at:desc")
                .build();

        Request req = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Referer", REFERER)
                .header("Accept", "application/json, text/plain, */*")
                .header("Cookie", session.cookie)
                .get()
                .build();

        try (Response res = HTTP.newCall(req).execute()) {
            Page result = parsePage(readDriveReply(res, "夸克目录读取失败"), page);
            updateSessionCookiesIfChanged(context, session, res.headers("Set-Cookie"));
            return result;
        }
    }

    static Page parsePage(JSONObject json, int page) throws IOException {
        JSONObject data = json.optJSONObject("data");
        JSONArray list = data == null ? null : data.optJSONArray("list");
        if (list == null) throw new IOException("夸克返回的目录格式无效。");
        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject row = list.optJSONObject(i);
            if (row == null) continue;
            String fid = row.optString("fid", "");
            String name = row.optString("file_name", "");
            if (fid.isEmpty() || name.isEmpty()) continue;
            boolean dir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0;
            long size = row.optLong("size", 0L);
            int category = row.optInt("category", 0);
            String thumbnail = row.optString("big_thumbnail", "");
            if (!thumbnail.startsWith("https://")) thumbnail = row.optString("thumbnail", "");
            if (row.optBoolean("trashed") || row.optInt("trashed") == 1) continue;
            entries.add(new Entry(fid, name, dir, size, category, thumbnail, XunleiCatalog.timestamp(row.opt("created_at"))));
        }
        JSONObject meta = json.optJSONObject("metadata");
        long total = meta == null ? -1L : meta.optLong("_total", -1L);
        boolean more = total >= 0 ? (long) page * PAGE_SIZE < total : list.length() >= PAGE_SIZE;
        boolean incomplete = list.length() == 0 && total > (long) (page - 1) * PAGE_SIZE;
        return new Page(entries, more && list.length() > 0, incomplete);
    }

    static JSONObject readDriveReply(Response response, String error) throws IOException {
        return readDriveReply(response, error, false);
    }

    static JSONObject readDriveReply(Response response, String error, boolean singleFile) throws IOException {
        int http = response.code();
        if (http == 401 || (http == 403 && !singleFile))
            throw new AuthExpiredException("夸克登录状态已失效，请重新扫码。");
        if (!response.isSuccessful() && http != 403) throw new IOException(error + "（HTTP " + http + "）。");
        JSONObject json = parseJson(response.body() == null ? "" : response.body().string());
        if (json != null && (json.optInt("status") == 401 || json.optInt("code") == 31001)) {
            throw new AuthExpiredException("夸克登录状态已失效，请重新扫码。");
        }
        if (http == 403) throw new IOException("当前账号没有此影片的访问权限（HTTP 403）。");
        if (json == null) throw new IOException(error + "（HTTP " + http + "）。");
        if (json.optInt("code", -1) != 0) throw new IOException(json.optString("message", error));
        return json;
    }

    /** Resolves the direct original-file download/stream URL for a Quark file ID. */
    public static String resolveOriginalUrl(Context context, String fid) throws IOException {
        Session session = loadSession(context);
        if (session == null) throw new AuthExpiredException("夸克网盘未登录。");
        String url = DRIVE_API + "/file/download?pr=ucpro&fr=pc";
        JSONObject payload = new JSONObject();
        try {
            payload.put("fids", new JSONArray().put(fid));
        } catch (JSONException e) {
            throw new IOException(e);
        }
        Request req = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Referer", REFERER)
                .header("Accept", "application/json, text/plain, */*")
                .header("Cookie", session.cookie)
                .post(RequestBody.create(JSON_TYPE, payload.toString()))
                .build();

        try (Response res = HTTP.newCall(req).execute()) {
            JSONObject json = readDriveReply(res, "无法获取夸克影片直链", true);
            updateSessionCookiesIfChanged(context, session, res.headers("Set-Cookie"));
            JSONArray data = json.optJSONArray("data");
            JSONObject file = data == null ? null : data.optJSONObject(0);
            if (file == null || file.optBoolean("trashed") || file.optInt("trashed") == 1) {
                throw new IOException("此文件没有可用的直链地址。");
            }
            String downloadUrl = file.optString("download_url", "");
            if (downloadUrl.isEmpty()) {
                throw new IOException("此文件当前没有可播放的直链。");
            }
            return downloadUrl;
        }
    }

    private static synchronized void updateSessionCookiesIfChanged(Context context, Session current, List<String> setCookies) {
        if (setCookies == null || setCookies.isEmpty()) return;
        Map<String, String> merged = parseCookieHeader(current.cookie);
        int before = merged.hashCode();
        collectCookies(merged, setCookies);
        String next = formatCookies(merged);
        if (!next.equals(current.cookie) && merged.hashCode() != before) {
            Session latest = loadSession(context);
            if (latest == null || !current.cookie.equals(latest.cookie)) return;
            try {
                saveSession(context, new Session(next, current.displayName, current.libraryScope));
            } catch (IOException ignored) {
            }
        }
    }

    private static Map<String, String> parseCookieHeader(String header) {
        Map<String, String> map = new LinkedHashMap<>();
        if (header == null || header.isEmpty()) return map;
        for (String part : header.split(";")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String k = part.substring(0, eq).trim();
            String v = part.substring(eq + 1).trim();
            if (!k.isEmpty()) map.put(k, v);
        }
        return map;
    }

    private static void collectCookies(Map<String, String> target, List<String> setCookies) {
        if (setCookies == null) return;
        for (String raw : setCookies) {
            int semi = raw.indexOf(';');
            String pair = semi >= 0 ? raw.substring(0, semi) : raw;
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String k = pair.substring(0, eq).trim();
            String v = pair.substring(eq + 1).trim();
            if (!k.isEmpty() && !v.isEmpty()) {
                target.put(k, v);
            }
        }
    }

    private static String formatCookies(Map<String, String> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static JSONObject parseJson(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        try {
            return new JSONObject(raw);
        } catch (JSONException e) {
            return null;
        }
    }
}

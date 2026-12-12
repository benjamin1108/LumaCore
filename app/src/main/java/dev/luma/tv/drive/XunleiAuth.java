package dev.luma.tv.drive;

import android.content.Context;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Native Xunlei Drive OAuth2 device-code (QR) login, password login,
 * captcha_token signing, automatic token refresh, and encrypted session storage.
 */
public final class XunleiAuth {
    private static final String VAULT_KEY = "xunlei.native.session.v1";
    private static final String DEVICE_ID_KEY = "xunlei.native.device_id.v1";

    public static final String FILES_ENDPOINT = "https://api-pan.xunlei.com/drive/v1/files";
    private static final String XLUSER_BASE = "https://xluser-ssl.xunlei.com";
    private static final String XLUSER_V1 = XLUSER_BASE + "/v1";

    private static final String CLIENT_ID = "Xp6vsxz_7IYVw2BB";
    private static final String CLIENT_SECRET = "Xp6vsy4tN9toTVdMSpomVdXpRmES";
    private static final String CLIENT_VERSION = "8.31.0.9726";
    private static final String PACKAGE_NAME = "com.xunlei.downloadprovider";
    private static final String APP_ID = "40";
    private static final String APP_KEY = "34a062aaa22f906fca4fefe9fb3a3021";
    private static final String USER_AGENT =
            "ANDROID-com.xunlei.downloadprovider/8.31.0.9726 netWorkType/5G appid/40 "
                    + "deviceName/Xiaomi_M2004j7ac deviceModel/M2004J7AC OSVersion/12 "
                    + "protocolVersion/301 platformVersion/10 sdkVersion/512000 "
                    + "Oauth2Client/0.9 (Linux 4_14_186-perf-gddfs8vbb238b) (JAVA 0)";
    public static final String DOWNLOAD_USER_AGENT =
            "Dalvik/2.1.0 (Linux; U; Android 12; M2004J7AC Build/SP1A.210812.016)";

    private static final String[] ALGORITHMS = {
            "9uJNVj/wLmdwKrJaVj/omlQ",
            "Oz64Lp0GigmChHMf/6TNfxx7O9PyopcczMsnf",
            "Eb+L7Ce+Ej48u",
            "jKY0",
            "ASr0zCl6v8W4aidjPK5KHd1Lq3t+vBFf41dqv5+fnOd",
            "wQlozdg6r1qxh0eRmt3QgNXOvSZO6q/GXK",
            "gmirk+ciAvIgA/cxUUCema47jr/YToixTT+Q6O",
            "5IiCoM9B1/788ntB",
            "P07JH0h6qoM6TSUAK2aL9T5s2QBVeY9JWvalf",
            "+oK0AN"
    };

    private static final MediaType JSON_TYPE = MediaType.parse("application/json; charset=utf-8");

    private static final OkHttpClient RAW_HTTP = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build();

    private XunleiAuth() {}

    public static final class DeviceCode {
        public final String deviceCode;
        public final String userCode;
        public final String qrContent;
        public final int expiresInSec;
        public final int intervalSec;

        DeviceCode(String deviceCode, String userCode, String qrContent, int expiresInSec, int intervalSec) {
            this.deviceCode = deviceCode;
            this.userCode = userCode;
            this.qrContent = qrContent;
            this.expiresInSec = expiresInSec;
            this.intervalSec = intervalSec;
        }
    }

    public static final class Session {
        public final String deviceId;
        public final String tokenType;
        public final String accessToken;
        public final String refreshToken;
        public final String userId;
        public final String displayName;
        public final String captchaToken;
        public final String libraryScope;

        public Session(String deviceId, String tokenType, String accessToken, String refreshToken,
                       String userId, String displayName, String captchaToken) {
            this(deviceId, tokenType, accessToken, refreshToken, userId, displayName, captchaToken, "");
        }

        private Session(String deviceId, String tokenType, String accessToken, String refreshToken,
                        String userId, String displayName, String captchaToken, String scope) {
            this.deviceId = deviceId;
            this.tokenType = (tokenType == null || tokenType.isEmpty()) ? "Bearer" : tokenType;
            this.accessToken = accessToken == null ? "" : accessToken;
            this.refreshToken = refreshToken == null ? "" : refreshToken;
            this.userId = userId == null ? "" : userId;
            this.displayName = displayName == null ? "" : displayName;
            this.captchaToken = captchaToken == null ? "" : captchaToken;
            String seed = this.refreshToken.isEmpty() ? this.accessToken : this.refreshToken;
            this.libraryScope = !scope.isEmpty() ? scope : !this.userId.isEmpty() ? "uid-" + this.userId
                    : java.util.UUID.nameUUIDFromBytes(seed.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        }

        public String authorizationHeader() {
            return tokenType + " " + accessToken;
        }

        Session withCaptcha(String nextCaptcha) {
            return new Session(deviceId, tokenType, accessToken, refreshToken, userId, displayName, nextCaptcha, libraryScope);
        }

        Session withTokens(String nextType, String nextAccess, String nextRefresh, String nextUserId) {
            return new Session(
                    deviceId,
                    nextType == null || nextType.isEmpty() ? tokenType : nextType,
                    nextAccess,
                    (nextRefresh == null || nextRefresh.isEmpty()) ? refreshToken : nextRefresh,
                    (nextUserId == null || nextUserId.isEmpty()) ? userId : nextUserId,
                    displayName,
                    captchaToken, libraryScope);
        }

        String toJson() throws JSONException {
            return new JSONObject()
                    .put("device_id", deviceId)
                    .put("token_type", tokenType)
                    .put("access_token", accessToken)
                    .put("refresh_token", refreshToken)
                    .put("user_id", userId)
                    .put("display_name", displayName)
                    .put("captcha_token", captchaToken)
                    .put("library_scope", libraryScope)
                    .toString();
        }

        static Session fromJson(String raw) throws JSONException {
            JSONObject o = new JSONObject(raw);
            String access = o.optString("access_token", "");
            String device = o.optString("device_id", "");
            if (access.isEmpty() || device.isEmpty()) return null;
            return new Session(
                    device,
                    o.optString("token_type", "Bearer"),
                    access,
                    o.optString("refresh_token", ""),
                    o.optString("user_id", ""),
                    o.optString("display_name", ""),
                    o.optString("captcha_token", ""), o.optString("library_scope", ""));
        }
    }

    public enum PollState {
        PENDING,
        SCANNED,
        AUTHORIZED,
        EXPIRED,
        DENIED
    }

    public static final class PollResult {
        public final PollState state;
        public final Session session;
        public final String message;

        private PollResult(PollState state, Session session, String message) {
            this.state = state;
            this.session = session;
            this.message = message;
        }

        static PollResult pending() { return new PollResult(PollState.PENDING, null, ""); }
        static PollResult scanned() { return new PollResult(PollState.SCANNED, null, "扫码成功，请在手机上点击确认"); }
        static PollResult authorized(Session s) { return new PollResult(PollState.AUTHORIZED, s, ""); }
        static PollResult expired() { return new PollResult(PollState.EXPIRED, null, "二维码已过期"); }
        static PollResult denied() { return new PollResult(PollState.DENIED, null, "已取消授权"); }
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
            throw new IOException("无法序列化迅雷会话。", e);
        }
    }

    public static synchronized void clearSession(Context context) {
        try {
            DeviceVault.write(context.getApplicationContext(), VAULT_KEY, null);
        } catch (IOException ignored) {
        }
    }

    public static synchronized String getOrCreateDeviceId(Context context) {
        Context app = context.getApplicationContext();
        try {
            String existing = DeviceVault.read(app, DEVICE_ID_KEY);
            if (existing != null && existing.length() == 32) return existing;
        } catch (IOException ignored) {
        }
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        String created = hex(bytes);
        try {
            DeviceVault.write(app, DEVICE_ID_KEY, created);
        } catch (IOException ignored) {
        }
        return created;
    }

    /** Creates an auto-refreshing OkHttpClient backed by the persisted Xunlei session. */
    public static OkHttpClient createAuthorizedClient(Context context) {
        return createAuthorizedClient(context, null);
    }

    private static OkHttpClient createAuthorizedClient(Context context, String scope) {
        Session session = loadSession(context);
        if (session == null || (scope != null && !scope.equals(session.libraryScope))) return null;
        return RAW_HTTP.newBuilder()
                .addInterceptor(new AuthInterceptor(context.getApplicationContext(), session))
                .build();
    }

    /** Restores a ready-to-use native XunleiCatalog if a persisted session exists. */
    public static XunleiCatalog restoreCatalog(Context context) {
        return restoreCatalog(context, null);
    }

    public static XunleiCatalog restoreCatalog(Context context, String scope) {
        OkHttpClient client = createAuthorizedClient(context, scope);
        if (client == null) return null;
        return new XunleiCatalog(client, HttpUrl.get(FILES_ENDPOINT));
    }

    /** Step 1 of QR login: request a fresh device_code and QR URL from Xunlei. */
    public static DeviceCode requestDeviceCode(Context context) throws IOException {
        String deviceId = getOrCreateDeviceId(context);
        JSONObject payload = new JSONObject();
        try {
            payload.put("client_id", CLIENT_ID);
            payload.put("scope", "user");
        } catch (JSONException e) {
            throw new IOException(e);
        }
        JSONObject resp = postJson(XLUSER_V1 + "/auth/device/code", deviceId, payload, null);
        String deviceCode = resp.optString("device_code", "");
        String userCode = resp.optString("user_code", "");
        String rawUri = resp.optString("verification_uri_complete", "");
        String qr = buildConfirmUrl(rawUri, userCode);
        if (deviceCode.isEmpty() || qr.isEmpty()) {
            throw new IOException("迅雷未返回有效的登录二维码。");
        }
        int expiresIn = Math.max(30, resp.optInt("expires_in", 120));
        int interval = Math.max(2, resp.optInt("interval", 2));
        return new DeviceCode(deviceCode, userCode, qr, expiresIn, interval);
    }

    private static String buildConfirmUrl(String verificationUriComplete, String userCode) {
        HttpUrl parsed = verificationUriComplete == null || verificationUriComplete.isEmpty()
                ? null : HttpUrl.parse(verificationUriComplete);
        String query = parsed == null ? null : parsed.encodedQuery();
        if (query != null && !query.isEmpty()) {
            return "https://i.xunlei.com/center/account/personal/qrcode-login?" + query;
        }
        if (userCode != null && !userCode.isEmpty()) {
            return "https://i.xunlei.com/center/account/personal/qrcode-login?client_id="
                    + CLIENT_ID + "&scope=user&user_code=" + userCode;
        }
        return verificationUriComplete == null ? "" : verificationUriComplete;
    }

    /** Step 2 of QR login: poll whether the user confirmed on the phone Xunlei app. */
    public static PollResult pollDeviceToken(Context context, String deviceCode) throws IOException {
        String deviceId = getOrCreateDeviceId(context);
        JSONObject payload = new JSONObject();
        try {
            payload.put("grant_type", "urn:ietf:params:oauth:grant-type:device_code");
            payload.put("device_code", deviceCode);
            payload.put("client_id", CLIENT_ID);
            payload.put("client_secret", CLIENT_SECRET);
        } catch (JSONException e) {
            throw new IOException(e);
        }
        Request req = baseRequest(XLUSER_V1 + "/auth/token", deviceId)
                .post(RequestBody.create(JSON_TYPE, payload.toString()))
                .build();
        try (Response res = RAW_HTTP.newCall(req).execute()) {
            String body = res.body() == null ? "" : res.body().string();
            JSONObject json = parseJsonSafe(body);
            if (res.isSuccessful() && json != null && !json.optString("access_token", "").isEmpty()) {
                Session session = finalizeLogin(context, deviceId, json);
                return PollResult.authorized(session);
            }
            String err = json == null ? "" : json.optString("error", "");
            int code = json == null ? 0 : json.optInt("error_code", 0);
            if ("authorization_pending".equals(err) || "slow_down".equals(err) || code == 4050) {
                boolean scanned = body.contains("WAITING_CONSENT");
                return scanned ? PollResult.scanned() : PollResult.pending();
            }
            if ("expired_token".equals(err) || code == 4052 || code == 4051) {
                return PollResult.expired();
            }
            if ("access_denied".equals(err)) {
                return PollResult.denied();
            }
            if (res.code() >= 500) {
                return PollResult.pending();
            }
            throw new IOException("等待授权失败（" + (err.isEmpty() ? "HTTP " + res.code() : err) + "）。");
        }
    }

    /** Optional native username/phone + password login fallback. */
    public static Session loginWithPassword(Context context, String username, String password) throws IOException {
        if (username == null || username.trim().isEmpty() || password == null || password.isEmpty()) {
            throw new IOException("请输入迅雷账号和密码。");
        }
        String user = username.trim();
        String deviceId = getOrCreateDeviceId(context);

        JSONObject coreBody = new JSONObject();
        try {
            coreBody.put("protocolVersion", "301");
            coreBody.put("sequenceNo", "1000012");
            coreBody.put("platformVersion", "10");
            coreBody.put("isCompressed", "0");
            coreBody.put("appid", APP_ID);
            coreBody.put("clientVersion", CLIENT_VERSION);
            coreBody.put("peerID", "00000000000000000000000000000000");
            coreBody.put("appName", "ANDROID-" + PACKAGE_NAME);
            coreBody.put("sdkVersion", "512000");
            coreBody.put("devicesign", generateDeviceSign(deviceId));
            coreBody.put("netWorkType", "WIFI");
            coreBody.put("providerName", "NONE");
            coreBody.put("deviceModel", "M2004J7AC");
            coreBody.put("deviceName", "Xiaomi_M2004j7ac");
            coreBody.put("OSVersion", "12");
            coreBody.put("creditkey", "");
            coreBody.put("hl", "zh-CN");
            coreBody.put("userName", user);
            coreBody.put("passWord", password);
            coreBody.put("verifyKey", "");
            coreBody.put("verifyCode", "");
            coreBody.put("isMd5Pwd", "0");
        } catch (JSONException e) {
            throw new IOException(e);
        }

        Request coreReq = baseRequest(XLUSER_BASE + "/xluser.core.login/v3/login", deviceId)
                .header("User-Agent", "android-ok-http-client/xl-acc-sdk/version-5.0.12.512000")
                .post(RequestBody.create(JSON_TYPE, coreBody.toString()))
                .build();
        String sessionId;
        try (Response res = RAW_HTTP.newCall(coreReq).execute()) {
            String body = res.body() == null ? "" : res.body().string();
            JSONObject json = parseJsonSafe(body);
            if (json == null) throw new IOException("迅雷登录响应无效。");
            String err = json.optString("error", "");
            if ("review_panel".equals(err)) {
                throw new IOException("当前账号触发了迅雷新设备安全验证，请直接用手机迅雷扫码登录（免短信验证）。");
            }
            sessionId = json.optString("sessionID", "");
            if (sessionId.isEmpty()) {
                String desc = json.optString("errorDesc", json.optString("error_description", ""));
                throw new IOException(desc.isEmpty() ? "账号或密码错误，建议使用手机扫码登录。" : desc);
            }
        }

        // Obtain login captcha token
        JSONObject loginMeta = new JSONObject();
        try {
            if (user.contains("@")) loginMeta.put("email", user);
            else if (user.length() >= 11 && user.length() <= 18) loginMeta.put("phone_number", user);
            else loginMeta.put("username", user);
        } catch (JSONException ignored) {
        }
        String captcha = requestCaptchaToken(deviceId, "POST:/v1/auth/signin/token", "", loginMeta);

        JSONObject signin = new JSONObject();
        try {
            signin.put("client_id", CLIENT_ID);
            signin.put("client_secret", CLIENT_SECRET);
            signin.put("provider", "access_end_point_token");
            signin.put("signin_token", sessionId);
        } catch (JSONException e) {
            throw new IOException(e);
        }
        JSONObject tokenJson = postJson(XLUSER_V1 + "/auth/signin/token", deviceId, signin, captcha);
        if (tokenJson.optString("access_token", "").isEmpty()) {
            throw new IOException("未能换取迅雷网盘访问令牌。");
        }
        return finalizeLogin(context, deviceId, tokenJson);
    }

    private static Session finalizeLogin(Context context, String deviceId, JSONObject tokenJson) throws IOException {
        String tokenType = tokenJson.optString("token_type", "Bearer");
        String accessToken = tokenJson.optString("access_token", "");
        String refreshToken = tokenJson.optString("refresh_token", "");
        String userId = tokenJson.optString("user_id", "");
        if (userId.isEmpty()) userId = tokenJson.optString("sub", "");
        String displayName = "";

        // Fetch user profile to fill user_id / nickname if available
        try {
            Request meReq = baseRequest(XLUSER_V1 + "/user/me", deviceId)
                    .header("Authorization", tokenType + " " + accessToken)
                    .get()
                    .build();
            try (Response meRes = RAW_HTTP.newCall(meReq).execute()) {
                if (meRes.isSuccessful() && meRes.body() != null) {
                    JSONObject me = parseJsonSafe(meRes.body().string());
                    if (me != null) {
                        if (userId.isEmpty()) userId = me.optString("id", me.optString("sub", ""));
                        displayName = me.optString("name", me.optString("nickname", ""));
                    }
                }
            }
        } catch (Exception ignored) {
        }

        String captchaToken = "";
        try {
            captchaToken = refreshCaptchaAtLogin(deviceId, "GET:/drive/v1/files", userId, "");
        } catch (Exception ignored) {
        }

        Session session = new Session(deviceId, tokenType, accessToken, refreshToken, userId, displayName, captchaToken);
        saveSession(context, session);
        return session;
    }

    private static String refreshCaptchaAtLogin(String deviceId, String action, String userId, String prevCaptcha)
            throws IOException {
        String timestamp = Long.toString(System.currentTimeMillis());
        String sign = computeCaptchaSign(deviceId, timestamp);
        JSONObject meta = new JSONObject();
        try {
            meta.put("client_version", CLIENT_VERSION);
            meta.put("package_name", PACKAGE_NAME);
            meta.put("user_id", userId == null || userId.isEmpty() ? "0" : userId);
            meta.put("timestamp", timestamp);
            meta.put("captcha_sign", sign);
        } catch (JSONException e) {
            throw new IOException(e);
        }
        return requestCaptchaToken(deviceId, action, prevCaptcha, meta);
    }

    private static String requestCaptchaToken(String deviceId, String action, String prevCaptcha, JSONObject meta)
            throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("action", action);
            body.put("captcha_token", prevCaptcha == null ? "" : prevCaptcha);
            body.put("client_id", CLIENT_ID);
            body.put("device_id", deviceId);
            body.put("meta", meta);
            body.put("redirect_uri", "xlaccsdk01://xunlei.com/callback?state=harbor");
        } catch (JSONException e) {
            throw new IOException(e);
        }
        JSONObject resp = postJson(XLUSER_V1 + "/shield/captcha/init", deviceId, body, null);
        String token = resp.optString("captcha_token", "");
        if (token.isEmpty()) {
            throw new IOException("未能获取迅雷安全校验令牌。");
        }
        return token;
    }

    private static final Object REFRESH_LOCK = new Object();

    static final class LoginExpired extends IOException {
        LoginExpired() { super("迅雷登录已失效，请重新扫码登录。"); }
    }

    interface SessionReader { Session load(); }
    interface TokenExchange { Session refresh(Session current) throws IOException; }

    // Scans, artwork and playback use separate clients but share one rotating refresh token.
    static Session refreshOnce(Session rejected, SessionReader store, TokenExchange exchange) throws IOException {
        synchronized (REFRESH_LOCK) {
            Session latest = store.load();
            if (latest == null || !latest.libraryScope.equals(rejected.libraryScope))
                throw new IOException("迅雷账号已切换，请重新打开目录");
            if (!sameTokens(latest, rejected)) return latest;
            try {
                return exchange.refresh(latest);
            } catch (LoginExpired expired) {
                // A QR login may complete while the old token exchange is in flight.
                Session now = store.load();
                if (now == null || !now.libraryScope.equals(latest.libraryScope))
                    throw new IOException("迅雷账号已切换，请重新打开目录");
                if (!sameTokens(now, latest)) return now;
                throw expired;
            }
        }
    }

    private static boolean sameTokens(Session left, Session right) {
        return left.accessToken.equals(right.accessToken) && left.refreshToken.equals(right.refreshToken);
    }

    static boolean requiresRefresh(int status, int code, String error) {
        if (status >= 500 || status == 429 || status == 403 || "space_token_required".equals(error)) return false;
        return status == 401 || code == 4122 || code == 4121 || code == 10 || code == 16;
    }

    private static Session refreshAccessToken(Context context, Session current) throws IOException {
        if (current.refreshToken.isEmpty()) throw new LoginExpired();
        JSONObject body = new JSONObject();
        try {
            body.put("grant_type", "refresh_token");
            body.put("refresh_token", current.refreshToken);
            body.put("client_id", CLIENT_ID);
            body.put("client_secret", CLIENT_SECRET);
        } catch (JSONException e) {
            throw new IOException(e);
        }
        JSONObject resp = postJson(XLUSER_V1 + "/auth/token", current.deviceId, body, null);
        String access = resp.optString("access_token", "");
        if (access.isEmpty()) throw new IOException("刷新迅雷登录状态失败，请重新扫码。");
        String refresh = resp.optString("refresh_token", current.refreshToken);
        String type = resp.optString("token_type", current.tokenType);
        String uid = resp.optString("user_id", resp.optString("sub", current.userId));
        Session updated = current.withTokens(type, access, refresh, uid);
        return persistRefresh(context, current, updated);
    }

    private static synchronized Session persistRefresh(Context context, Session previous, Session updated)
            throws IOException {
        Session latest = loadSession(context);
        if (latest == null || !latest.libraryScope.equals(previous.libraryScope)) {
            throw new IOException("迅雷网盘账号已切换，请重新打开目录");
        }
        if (!sameTokens(latest, previous)) return latest;
        saveSession(context, updated);
        return updated;
    }

    static boolean refreshRejected(int http, JSONObject reply) {
        if (http == 401) return true;
        if (reply == null || http >= 500 || http == 429) return false;
        String error = reply.optString("error");
        String detail = reply.optString("error_description").toLowerCase(Locale.ROOT);
        return "invalid_grant".equals(error) || "invalid_refresh_token".equals(error)
                || "refresh_token_expired".equals(error) || detail.contains("invalid refresh token")
                || detail.contains("refresh token is invalid") || detail.contains("refresh token expired");
    }

    private static JSONObject postJson(String url, String deviceId, JSONObject payload, String captchaToken)
            throws IOException {
        Request.Builder b = baseRequest(url, deviceId)
                .post(RequestBody.create(JSON_TYPE, payload.toString()));
        if (captchaToken != null && !captchaToken.isEmpty()) {
            b.header("X-Captcha-Token", captchaToken);
        }
        try (Response res = RAW_HTTP.newCall(b.build()).execute()) {
            String raw = res.body() == null ? "" : res.body().string();
            JSONObject json = parseJsonSafe(raw);
            if ("refresh_token".equals(payload.optString("grant_type")) && refreshRejected(res.code(), json))
                throw new LoginExpired();
            if (!res.isSuccessful() || json == null) {
                String desc = json == null ? "" : json.optString("error_description", json.optString("error", ""));
                throw new IOException(desc.isEmpty() ? "迅雷服务请求失败（HTTP " + res.code() + "）。" : desc);
            }
            return json;
        }
    }

    private static Request.Builder baseRequest(String url, String deviceId) {
        return new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json;charset=UTF-8")
                .header("x-device-id", deviceId)
                .header("x-client-id", CLIENT_ID)
                .header("x-client-version", CLIENT_VERSION);
    }

    private static String computeCaptchaSign(String deviceId, String timestamp) {
        String s = CLIENT_ID + CLIENT_VERSION + PACKAGE_NAME + deviceId + timestamp;
        for (String alg : ALGORITHMS) {
            s = md5(s + alg);
        }
        return "1." + s;
    }

    private static String generateDeviceSign(String deviceId) {
        String sha1 = sha1(deviceId + PACKAGE_NAME + APP_ID + APP_KEY);
        return "div101." + deviceId + md5(sha1);
    }

    private static String md5(String input) {
        return digest("MD5", input);
    }

    private static String sha1(String input) {
        return digest("SHA-1", input);
    }

    private static String digest(String algorithm, String input) {
        try {
            MessageDigest md = MessageDigest.getInstance(algorithm);
            return hex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static JSONObject parseJsonSafe(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        try {
            return new JSONObject(raw);
        } catch (JSONException e) {
            return null;
        }
    }

    /**
     * OkHttp interceptor that attaches Xunlei headers and transparently refreshes
     * expired captcha_token (error_code=9) or expired access_token (401/4121/4122/10/16).
     */
    private static final class AuthInterceptor implements Interceptor {
        private final Context appContext;
        private Session session;

        AuthInterceptor(Context appContext, Session initial) {
            this.appContext = appContext;
            this.session = initial;
        }

        private synchronized Session ensureCaptcha(String action) {
            if (!session.captchaToken.isEmpty()) return session;
            return refreshCaptcha(action);
        }

        private synchronized Session refreshCaptcha(String action) {
            try {
                String next = refreshCaptchaAtLogin(session.deviceId, action, session.userId, session.captchaToken);
                session = persistRefresh(appContext, session, session.withCaptcha(next));
            } catch (Exception ignored) {
            }
            return session;
        }

        private synchronized Session refreshToken(Session rejected) throws IOException {
            session = refreshOnce(rejected, () -> loadSession(appContext),
                    latest -> refreshAccessToken(appContext, latest));
            return session;
        }

        @Override
        public Response intercept(Chain chain) throws IOException {
            Request original = chain.request();
            String action = original.method() + ":" + original.url().encodedPath();
            Session active = ensureCaptcha(action);

            Response response = chain.proceed(decorate(original, active));
            if (response.isSuccessful()) return response;

            boolean refreshed = false;
            for (int attempt = 0; attempt < 2; attempt++) {
                int httpCode = response.code();
                if (httpCode >= 500 || httpCode == 429) break;
                JSONObject errJson = null;
                try {
                    ResponseBody peek = response.peekBody(65536);
                    errJson = parseJsonSafe(peek.string());
                } catch (Exception ignored) {
                }
                int errCode = errJson == null ? 0 : errJson.optInt("error_code", 0);
                String errName = errJson == null ? "" : errJson.optString("error", "");

                if (errCode == 9 || "captcha_invalid".equals(errName)) {
                    active = refreshCaptcha(action);
                    response.close();
                    response = chain.proceed(decorate(original, active));
                    if (response.isSuccessful()) return response;
                    continue;
                }
                if (!refreshed && requiresRefresh(httpCode, errCode, errName)) {
                    refreshed = true;
                    response.close();
                    // An unreachable refresh service is not a rejected login.
                    active = refreshToken(active);
                    response = chain.proceed(decorate(original, active));
                    if (response.isSuccessful()) return response;
                    continue;
                }
                break;
            }
            return response;
        }

        private static Request decorate(Request original, Session s) {
            Request.Builder b = original.newBuilder()
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json;charset=UTF-8")
                    .header("x-device-id", s.deviceId)
                    .header("x-client-id", CLIENT_ID)
                    .header("x-client-version", CLIENT_VERSION)
                    .header("Authorization", s.authorizationHeader());
            if (!s.captchaToken.isEmpty()) {
                b.header("X-Captcha-Token", s.captchaToken);
            }
            return b.build();
        }
    }
}

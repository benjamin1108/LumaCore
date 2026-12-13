package dev.luma.tv;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Iterator;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONException;
import org.json.JSONObject;

/** This client sends only a device secret, model and opaque revision. No local accounts are uploaded. */
final class ConfigServer {
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(15, TimeUnit.SECONDS).build();
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final int MAX_BYTES = 32768;
    final String origin;
    final String token;

    ConfigServer(String address, String token) {
        this.origin = base(address);
        if (!token.matches("[A-Za-z0-9_-]{43}")) throw new IllegalArgumentException();
        this.token = token;
    }

    static ConfigServer fresh(String address) {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        return new ConfigServer(address, okio.ByteString.of(random).base64Url().replace("=", ""));
    }

    static String base(String input) {
        String address = input.trim();
        if (!address.contains("://")) address = "https://" + address;
        if (address.length() > 240 || !address.matches("(?i)https://[a-z0-9.\\-]+(:[0-9]+)?(/[a-z0-9_-]+)*/?"))
            throw new IllegalArgumentException();
        HttpUrl url = HttpUrl.parse(address);
        if (url == null || !url.isHttps() || url.host().contains("..") || url.host().startsWith("."))
            throw new IllegalArgumentException();
        return url.toString() + (url.toString().endsWith("/") ? "" : "/");
    }

    static final class Unauthorized extends IOException {}

    private JSONObject post(String action, JSONObject body) throws IOException, JSONException {
        Request request = new Request.Builder().url(origin + "v1/" + action)
                .header("Authorization", "Bearer " + token)
                .post(RequestBody.create(JSON, body.toString())).build();
        try (Response response = HTTP.newCall(request).execute()) {
            if (response.code() == 401) throw new Unauthorized();
            if (response.code() == 204 && !action.equals("pair")) return null;
            if (response.code() == 202 && action.equals("sync")) return null;
            if (response.code() != 200 || response.body() == null || response.body().source().request(MAX_BYTES + 1L))
                throw new IOException();
            return new JSONObject(new String(response.body().bytes(), StandardCharsets.UTF_8));
        }
    }

    String pair(String model) throws IOException, JSONException {
        String name = model.trim().isEmpty() ? "Android TV" : model.trim();
        JSONObject pair = post("pair", new JSONObject().put("name", name.substring(0, Math.min(name.length(), 50))));
        String code = value(pair, "code", 8);
        if (!code.matches("[0-9]{8}")) throw new IOException();
        return code;
    }

    JSONObject sync(String revision) throws IOException, JSONException {
        JSONObject profile = post("sync", new JSONObject().put("revision", revision));
        if (profile != null) validate(profile);
        return profile;
    }

    void leave() throws IOException, JSONException { post("leave", new JSONObject()); }

    private static String value(JSONObject data, String key, int limit) throws JSONException {
        Object raw = data.get(key);
        if (!(raw instanceof String)) throw new JSONException("Invalid type");
        String text = (String) raw;
        if (text.length() > limit || text.trim().isEmpty() || text.matches("(?s).*\\p{Cntrl}.*"))
            throw new JSONException("Invalid value");
        return text;
    }

    private static void fields(JSONObject data, String... allowed) throws JSONException {
        for (Iterator<String> it = data.keys(); it.hasNext(); )
            if (!Arrays.asList(allowed).contains(it.next())) throw new JSONException("Unknown field");
    }

    private static void revision(JSONObject record) throws JSONException {
        if (!value(record, "revision", 24).matches("[A-Za-z0-9_-]{24}")) throw new JSONException("Invalid revision");
    }

    static void validate(JSONObject profile) throws JSONException {
        fields(profile, "version", "revision", "metadata", "accounts", "qr");
        if (!Integer.valueOf(1).equals(profile.get("version"))) throw new JSONException("Unsupported profile");
        revision(profile);
        JSONObject keys = profile.getJSONObject("metadata");
        fields(keys, "tmdb", "omdb", "fanart", "fanartPersonal", "api", "image");
        for (Iterator<String> it = keys.keys(); it.hasNext(); ) {
            String key = it.next();
            String raw = value(keys, key, 4096);
            if (!raw.matches("[!-~]+")) throw new JSONException("Invalid key");
            if (key.equals("api") || key.equals("image")) {
                HttpUrl parsed = HttpUrl.parse(raw);
                if (!keys.has("tmdb") || !raw.startsWith("https://") || parsed == null
                        || !"/".equals(parsed.encodedPath()) || !raw.matches("https://[a-zA-Z0-9.\\-]+(:[0-9]+)?/?"))
                    throw new JSONException("Invalid mirror");
            }
        }
        JSONObject accounts = profile.getJSONObject("accounts");
        fields(accounts, "jyhui", "bugutv", "xunlei");
        for (Iterator<String> it = accounts.keys(); it.hasNext(); ) {
            JSONObject account = accounts.getJSONObject(it.next());
            fields(account, "username", "password", "revision");
            revision(account);
            value(account, "username", 256);
            value(account, "password", 512);
        }
        JSONObject qr = profile.getJSONObject("qr");
        fields(qr, "xunlei", "quark");
        for (Iterator<String> it = qr.keys(); it.hasNext(); )
            if (!(qr.get(it.next()) instanceof Boolean)) throw new JSONException("Invalid flag");
    }

    static PosterMetadata.Config merge(PosterMetadata.Config local, JSONObject keys) {
        // A server mirror must never receive an unrelated, locally entered TMDB token.
        boolean tmdb = keys.has("tmdb");
        return new PosterMetadata.Config(keys.optString("tmdb", local.tmdbToken),
                keys.optString("fanart", local.fanartKey), keys.optString("fanartPersonal", local.fanartPersonalKey),
                keys.optString("omdb", local.omdbKey), tmdb ? keys.optString("api") : local.apiOrigin,
                tmdb ? keys.optString("image") : local.imageOrigin);
    }
}

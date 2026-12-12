package dev.luma.tv.drive;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Blocking catalog operations using an application-authorized client supplied by the caller. */
public final class XunleiCatalog {
    private static final int PAGE_SIZE = 50;
    private static final int MAX_CURSOR = 4096;
    private static final int MAX_RESPONSE = 4 * 1024 * 1024;
    private static final String LIST_FILTERS = "{\"phase\":{\"eq\":\"PHASE_TYPE_COMPLETE\"},\"trashed\":{\"eq\":false}}";
    private static final Pattern DATE = Pattern.compile(
            "(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2})(?:\\.(\\d{1,9}))?(Z|[+-]\\d{2}:?\\d{2})");
    private final OkHttpClient client;
    private final HttpUrl endpoint;

    public XunleiCatalog(OkHttpClient client, HttpUrl filesEndpoint) {
        if (client == null || filesEndpoint == null || !filesEndpoint.username().isEmpty()
                || !filesEndpoint.password().isEmpty() || !(filesEndpoint.isHttps() || loopback(filesEndpoint))
                || filesEndpoint.query() != null || filesEndpoint.fragment() != null) {
            throw new IllegalArgumentException("网盘目录服务地址无效。");
        }
        this.client = client.newBuilder().followRedirects(false).followSslRedirects(false).build();
        this.endpoint = filesEndpoint;
    }

    public static final class Entry {
        public final String id, name, space, thumbnail;
        public final boolean directory;
        public final long size, addedAt;

        private Entry(String id, String name, boolean directory, String space, long size, String thumbnail, long addedAt) {
            this.id = id;
            this.name = name;
            this.directory = directory;
            this.space = space;
            this.size = size;
            this.thumbnail = thumbnail;
            this.addedAt = addedAt;
        }
    }

    public static final class Page {
        public final List<Entry> entries;
        public final String nextCursor;

        Page(List<Entry> entries, String nextCursor) {
            this.entries = Collections.unmodifiableList(entries);
            this.nextCursor = nextCursor;
        }
    }

    public static final class Variant {
        public final String label, url;
        public final String subtitleGcid;
        public final boolean original, isDefault;

        private Variant(String label, String url, boolean original, boolean isDefault, String subtitleGcid) {
            this.label = label;
            this.url = url;
            this.original = original;
            this.isDefault = isDefault;
            this.subtitleGcid = subtitleGcid;
        }
    }

    /** Only retain the status and known remediation. Never pass through provider text or URLs. */
    public static final class HttpFailure extends IOException {
        public final int status;
        public final boolean spaceTokenRequired;

        private HttpFailure(int status, boolean spaceTokenRequired) {
            super(spaceTokenRequired ? "此文件需要迅雷空间单独授权。请切换版本，或在迅雷中移至普通目录后同步。"
                    : status == 401 ? "网盘需要重新授权（HTTP 401）。"
                    : status == 403 ? "当前账号没有此目录或影片的访问权限（HTTP 403）。"
                    : "网盘请求失败（HTTP " + status + "）。");
            this.status = status;
            this.spaceTokenRequired = spaceTokenRequired;
        }

        static HttpFailure from(Response response) {
            if (response.code() == 400 && response.body() != null) {
                try (ResponseBody peek = response.peekBody(16 * 1024)) {
                    if ("space_token_required".equals(new JSONObject(peek.string()).optString("error")))
                        return new HttpFailure(400, true);
                } catch (IOException | JSONException ignored) {
                    // An unreadable error body still has a usable HTTP status.
                }
            }
            return new HttpFailure(response.code(), false);
        }
    }

    /** A null or empty parent opens the root. An empty nextCursor marks the final page. */
    public Page list(String parentId, String cursor) throws IOException {
        String parent = parentId == null ? "" : parentId;
        String pageToken = cursor == null ? "" : cursor;
        if ((!parent.isEmpty() && !validId(parent)) || !validCursor(pageToken)) {
            throw new IOException("目录或分页参数无效。");
        }
        HttpUrl.Builder url = endpoint.newBuilder().addQueryParameter("parent_id", parent)
                .addQueryParameter("limit", Integer.toString(PAGE_SIZE))
                .addQueryParameter("with_audit", "true")
                .addQueryParameter("filters", LIST_FILTERS)
                .addQueryParameter("thumbnail_size", "SIZE_SMALL")
                .addQueryParameter("usage", "DISPLAY");
        if (!pageToken.isEmpty()) url.addQueryParameter("page_token", pageToken);
        JSONObject reply = get(url.build());
        JSONArray files = reply.optJSONArray("files");
        if (files == null) throw new IOException("迅雷未返回完整的目录列表");
        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < files.length(); i++) {
            JSONObject row = files.optJSONObject(i);
            if (row == null || trashed(row)) continue;
            String id = string(row, "id", "id");
            String name = string(row, "name", "name");
            String kind = row.isNull("kind") ? "" : row.optString("kind");
            boolean directory = "drive#folder".equalsIgnoreCase(kind);
            if (validId(id) && !name.trim().isEmpty()
                    && (kind.isEmpty() || directory || "drive#file".equalsIgnoreCase(kind))) {
                long size = parseSize(row.opt("size"));
                entries.add(new Entry(id, name, directory, string(row, "space", "space"), size,
                        string(row, "thumbnail_link", "thumbnailLink"), creationTime(row)));
            }
        }
        String next = string(reply, "next_page_token", "nextPageToken");
        if (!validCursor(next) || (!next.isEmpty() && next.equals(pageToken))) {
            throw new IOException("网盘返回的分页游标无效。");
        }
        return new Page(entries, next);
    }

    /** Returns visible, usable media variants in the order supplied by the file service. */
    public List<Variant> variants(String fileId) throws IOException {
        return variants(fileId, "");
    }

    public List<Variant> variants(String fileId, String space) throws IOException {
        JSONObject file = fileDetails(fileId, space, "PLAY");
        if ("drive#folder".equalsIgnoreCase(string(file, "kind", "kind"))) return Collections.emptyList();
        String subtitleGcid = SubtitleSearch.validGcid(string(file, "hash", "hash"));
        JSONArray media = array(file, "medias");
        List<Variant> result = new ArrayList<>();
        long now = System.currentTimeMillis();
        String webContentLink = string(file, "web_content_link", "webContentLink");
        if (validMediaUrl(webContentLink)) {
            result.add(new Variant("原文件 · 原画直链", webContentLink, true, true, subtitleGcid));
        }
        for (int i = 0; i < media.length(); i++) {
            JSONObject item = media.optJSONObject(i);
            if (item == null || !flag(item, "is_visible", "isVisible")) continue;
            JSONObject link = item.optJSONObject("link");
            if (link == null || !current(link.opt("expire"), now)) continue;
            String rawUrl = string(link, "url", "url");
            if (!validMediaUrl(rawUrl) || rawUrl.equals(webContentLink)) continue;
            boolean original = flag(item, "is_origin", "isOrigin");
            String label = string(item, "resolution_name", "resolutionName").trim();
            if (label.isEmpty()) label = string(item, "media_name", "mediaName").trim();
            if (label.isEmpty()) label = original ? "原画" : "播放版本 " + (result.size() + 1);
            result.add(new Variant(label, rawUrl, original, flag(item, "is_default", "isDefault"), subtitleGcid));
        }
        return Collections.unmodifiableList(result);
    }

    /** Disc metadata and image extents require the stored file's exact bytes. */
    public String originalFileUrl(String fileId, String space) throws IOException {
        JSONObject file = fileDetails(fileId, space, "FETCH");
        String url = string(file, "web_content_link", "webContentLink");
        if (!validMediaUrl(url)) {
            file = fileDetails(fileId, space, "PLAY");
            url = string(file, "web_content_link", "webContentLink");
        }
        if (!validMediaUrl(url)) throw new IOException("迅雷未提供此光盘文件的原始下载地址");
        return url;
    }

    /** Reads the subtitle service's content identifier without requesting a playback link. */
    public String subtitleGcid(String fileId, String space) throws IOException {
        return mediaIdentity(fileId, space).gcid;
    }

    public static final class MediaIdentity {
        public final String gcid;
        public final long durationSeconds;
        private MediaIdentity(String gcid, long durationSeconds) { this.gcid = gcid; this.durationSeconds = durationSeconds; }
    }

    public MediaIdentity mediaIdentity(String fileId, String space) throws IOException {
        JSONObject file = fileDetails(fileId, space, "DISPLAY");
        if ("drive#folder".equalsIgnoreCase(string(file, "kind", "kind"))) return new MediaIdentity("",0);
        long duration = file.optLong("duration");
        for (String key : new String[]{"media_info", "video_info", "params", "metadata"}) {
            JSONObject info = file.optJSONObject(key);
            if (duration <= 0 && info != null) duration = info.optLong("duration");
        }
        return new MediaIdentity(SubtitleSearch.validGcid(file.optString("hash")), Math.max(0, duration));
    }

    private JSONObject fileDetails(String fileId, String space, String usage) throws IOException {
        if (!validId(fileId)) throw new IOException("影片标识无效。");
        String fileSpace = space == null ? "" : space;
        if (fileSpace.length() > 1024 || hasControl(fileSpace)) throw new IOException("影片空间标识无效。");
        JSONObject file = get(endpoint.newBuilder().addPathSegment(fileId)
                .addQueryParameter("space", fileSpace).addQueryParameter("usage", usage).build());
        if (trashed(file)) throw new IOException("此文件已从迅雷云盘移除");
        String returnedId = string(file, "id", "id");
        if (!returnedId.isEmpty() && !fileId.equals(returnedId)) throw new IOException("网盘返回的影片标识不匹配。");
        return file;
    }

    private JSONObject get(HttpUrl url) throws IOException {
        Request request = new Request.Builder().url(url)
                .header("Accept", "application/json").header("Cache-Control", "no-store").build();
        Response response;
        try {
            response = client.newCall(request).execute();
        } catch (XunleiAuth.LoginExpired expired) {
            throw new HttpFailure(401, false);
        } catch (IOException e) {
            throw new IOException("无法连接网盘目录服务。", e);
        }
        try (Response closed = response) {
            if (!closed.isSuccessful()) throw HttpFailure.from(closed);
            ResponseBody body = closed.body();
            if (body == null) throw new IOException("网盘返回了空响应。");
            String json;
            try {
                if (body.contentLength() > MAX_RESPONSE || body.source().request(MAX_RESPONSE + 1L)) {
                    throw new IOException();
                }
                json = body.string();
            } catch (IOException e) {
                throw new IOException("网盘响应过大或未能完整读取。");
            }
            try {
                JSONObject value = new JSONObject(json);
                if (value.has("error") && !value.isNull("error")) throw new IOException("网盘报告读取失败。");
                return value;
            } catch (JSONException e) {
                throw new IOException("网盘返回的数据格式无效。");
            }
        }
    }

    private static JSONArray array(JSONObject object, String key) throws IOException {
        if (!object.has(key) || object.isNull(key)) return new JSONArray();
        JSONArray value = object.optJSONArray(key);
        if (value == null) throw new IOException("网盘返回的数据格式无效。");
        return value;
    }

    private static String string(JSONObject object, String key, String alternate) {
        Object value = object.has(key) ? object.opt(key) : object.opt(alternate);
        return value instanceof String ? (String) value : "";
    }

    private static boolean flag(JSONObject object, String key, String alternate) {
        return object.optBoolean(object.has(key) ? key : alternate, false);
    }

    private static boolean trashed(JSONObject file) {
        return file.optBoolean("trashed") || file.optInt("trashed") == 1;
    }

    static long creationTime(JSONObject file) {
        long created = timestamp(file.opt("created_time"));
        return created > 0 ? created : timestamp(file.opt("createdTime"));
    }

    private static long parseSize(Object raw) {
        if (raw instanceof Number) return Math.max(0L, ((Number) raw).longValue());
        if (raw instanceof String) {
            try { return Math.max(0L, Long.parseLong(((String) raw).trim())); } catch (NumberFormatException ignored) {}
        }
        return 0L;
    }

    private static boolean validId(String id) {
        return id != null && !id.trim().isEmpty() && id.length() <= 1024
                && !".".equals(id) && !"..".equals(id) && !hasControl(id);
    }

    private static boolean validCursor(String cursor) {
        return cursor.length() <= MAX_CURSOR && !hasControl(cursor);
    }

    private static boolean hasControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) return true;
        }
        return false;
    }

    private static boolean loopback(HttpUrl url) {
        return "127.0.0.1".equals(url.host()) || "::1".equals(url.host());
    }

    private boolean validMediaUrl(String value) {
        if (value.isEmpty() || value.length() > 16384) return false;
        try {
            URI uri = new URI(value);
            if (uri.getRawAuthority() == null || uri.getRawAuthority().indexOf('@') >= 0
                    || uri.getRawFragment() != null) return false;
            HttpUrl url = HttpUrl.parse(value);
            if (url == null || !url.username().isEmpty() || !url.password().isEmpty()) return false;
            // A loopback test service may serve its own media. Production results require HTTPS.
            return url.isHttps() || (!endpoint.isHttps() && endpoint.host().equals(url.host())
                    && endpoint.port() == url.port());
        } catch (URISyntaxException e) {
            return false;
        }
    }

    // The protocol uses a timestamp string. Some adapters serialize a Unix time instead.
    private static boolean current(Object expiry, long now) {
        if (expiry == null || expiry == JSONObject.NULL || "".equals(expiry)) return true;
        return timestamp(expiry) > now;
    }

    static long timestamp(Object raw) {
        if (raw == null || raw == JSONObject.NULL) return 0;
        String value = raw.toString().trim();
        if (value.length() > 48) return 0;
        if (value.matches("[0-9]{1,13}")) {
            long timestamp = Long.parseLong(value);
            return value.length() <= 10 ? timestamp * 1000L : timestamp;
        }
        Matcher parts = DATE.matcher(value);
        if (!parts.matches()) return 0;
        String fraction = parts.group(2) == null ? "" : parts.group(2);
        String zone = "Z".equals(parts.group(3)) ? "+0000" : parts.group(3).replace(":", "");
        String normalized = parts.group(1) + "." + (fraction + "000").substring(0, 3) + zone;
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US);
        format.setLenient(false);
        try {
            return format.parse(normalized).getTime();
        } catch (ParseException e) {
            return 0;
        }
    }
}

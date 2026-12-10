package dev.luma.tv.drive;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** User-initiated subtitle matching by title and, when known, file identity and runtime. */
public final class SubtitleSearch {
    private static final String TAG = "LumaTV.Sub";
    private static final String SEARCH = "https://api-shoulei-ssl.xunlei.com/oracle/subtitle";
    private static final String CDN = "subtitle.v.geilijiasu.com";
    private static final OkHttpClient HTTP =
            new OkHttpClient.Builder()
                    .followRedirects(true)
                    .callTimeout(15, TimeUnit.SECONDS)
                    .build();

    public static final class Hit {
        public final String name, language, mime;
        private final String extension;
        private final HttpUrl url;

        private Hit(String name, String language, String extension, String mime, HttpUrl url) {
            this.name = name;
            this.language = language;
            this.extension = extension;
            this.mime = mime;
            this.url = url;
        }
    }

    static String validGcid(String value) {
        return value != null && value.matches("[0-9A-Fa-f]{40}") ? value : "";
    }

    static HttpUrl buildQuery(String title, String gcid, long durationMs) throws IOException {
        String name = title == null ? "" : title.trim();
        if (name.isEmpty() || name.length() > 512) throw new IOException("请输入 1 到 512 个字符的片名。");
        HttpUrl.Builder url = HttpUrl.get(SEARCH).newBuilder().addQueryParameter("name", name);
        String contentId = validGcid(gcid);
        if (!contentId.isEmpty()) url.addQueryParameter("gcid", contentId);
        if (durationMs >= 1000) url.addQueryParameter("duration", Long.toString(durationMs / 1000));
        return url.build();
    }

    public static List<Hit> search(String title) throws IOException {
        return search(title, null, 0);
    }

    public static List<Hit> search(String title, String gcid, long durationMs) throws IOException {
        HttpUrl query = buildQuery(title, gcid, durationMs);
        Log.i(TAG, "Searching subtitles for title=" + title + " hasGcid=" + !validGcid(gcid).isEmpty());
        byte[] json = fetch(query, 2 * 1024 * 1024);
        try {
            JSONObject reply = new JSONObject(new String(json, StandardCharsets.UTF_8));
            if (reply.optInt("code", -1) != 0) throw new IOException("迅雷暂时无法完成匹配，请稍后重试。");
            JSONArray rows = reply.optJSONArray("data");
            LinkedHashMap<String, Hit> unique = new LinkedHashMap<>();
            for (int i = 0; rows != null && i < rows.length() && unique.size() < 80; i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                HttpUrl link = HttpUrl.parse(row.optString("url"));
                if (link == null
                        || !link.isHttps()
                        || !CDN.equals(link.host())
                        || link.port() != 443
                        || !link.username().isEmpty()
                        || !link.password().isEmpty()) continue;
                String ext = row.optString("ext").toLowerCase(Locale.ROOT);
                String mime = mimeFor(ext);
                if (mime == null) continue;
                String label = row.optString("name", "");
                JSONArray languages = row.optJSONArray("languages");
                List<String> languageNames = new ArrayList<>();
                for (int j = 0; languages != null && j < languages.length(); j++) {
                    String lang = languages.optString(j, "").trim();
                    if (!lang.isEmpty()) languageNames.add(lang);
                }
                String language = android.text.TextUtils.join(" / ", languageNames);
                unique.put(
                        link.toString(),
                        new Hit(label.isEmpty() ? "字幕." + ext : label, language, ext, mime, link));
            }
            return new ArrayList<>(unique.values());
        } catch (JSONException e) {
            throw new IOException("迅雷返回的字幕数据无法读取。", e);
        }
    }

    private static String mimeFor(String ext) {
        switch (ext) {
            case "srt":
                return "application/x-subrip";
            case "ass":
            case "ssa":
                return "text/x-ssa";
            case "vtt":
                return "text/vtt";
            case "ttml":
            case "dfxp":
                return "application/ttml+xml";
            default:
                return null;
        }
    }

    public static String download(Context context, Hit hit) throws IOException {
        byte[] bytes = fetch(hit.url, 4 * 1024 * 1024);
        if (bytes.length == 0) throw new IOException("所选字幕文件为空。");
        String decoded = decode(bytes, hit.language);
        if (decoded.indexOf(0) >= 0
                || decoded.trim().startsWith("<!DOCTYPE html")
                || decoded.trim().startsWith("<html")) throw new IOException("服务器返回的文件不是可用的文本字幕。");
        File dir = new File(context.getCacheDir(), "matched-subtitles");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建字幕缓存。");
        File file = File.createTempFile("caption-", "." + hit.extension, dir);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(decoded.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            file.delete();
            throw e;
        }
        File[] files = dir.listFiles();
        if (files != null && files.length > 12) {
            Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i < files.length - 12; i++)
                if (!files[i].equals(file)) files[i].delete();
        }
        return Uri.fromFile(file).toString();
    }

    private static byte[] fetch(HttpUrl url, int max) throws IOException {
        try (Response r =
                HTTP.newCall(
                                new Request.Builder()
                                        .url(url)
                                        .header("User-Agent", "LumaTV/0.1")
                                        .build())
                        .execute()) {
            if (!r.isSuccessful()) throw new IOException("迅雷字幕服务返回 HTTP " + r.code() + "。");
            ResponseBody b = r.body();
            if (b == null || b.contentLength() > max || b.source().request((long) max + 1))
                throw new IOException("服务器返回的字幕数据超过大小限制。");
            return b.bytes();
        }
    }

    private static String decode(byte[] b, String language) throws IOException {
        if (b.length >= 2
                && (b[0] == (byte) 0xff && b[1] == (byte) 0xfe
                        || b[0] == (byte) 0xfe && b[1] == (byte) 0xff))
            return new String(b, StandardCharsets.UTF_16);
        int start =
                b.length >= 3 && b[0] == (byte) 0xef && b[1] == (byte) 0xbb && b[2] == (byte) 0xbf
                        ? 3
                        : 0;
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .decode(ByteBuffer.wrap(b, start, b.length - start))
                    .toString();
        } catch (CharacterCodingException e) {
            String fallback =
                    language.contains("繁")
                            ? "Big5"
                            : language.contains("英") ? "windows-1252" : "GB18030";
            return new String(b, Charset.forName(fallback));
        }
    }

    private SubtitleSearch() {}
}

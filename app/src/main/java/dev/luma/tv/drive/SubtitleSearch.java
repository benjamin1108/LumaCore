package dev.luma.tv.drive;

import android.content.Context;
import android.net.Uri;
import dev.luma.tv.SubtitleLanguages;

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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** User-initiated subtitle matching by title and, when known, file identity and runtime. */
public final class SubtitleSearch {
    private static final String SEARCH = "https://api-shoulei-ssl.xunlei.com/oracle/subtitle";
    private static final String CDN = "subtitle.v.geilijiasu.com";
    private static final OkHttpClient HTTP =
            new OkHttpClient.Builder()
                    .followRedirects(true)
                    .callTimeout(15, TimeUnit.SECONDS)
                    .build();

    public static final class Hit {
        public final String name, language, mime, languageLabel, format;
        public final int preferenceRank;
        private final List<String> filterLanguages;
        private final String extension;
        private final HttpUrl url;

        private Hit(String name, String language, String extension, String mime, HttpUrl url) {
            this.name = name;
            this.language = language;
            this.extension = extension;
            this.mime = mime;
            this.url = url;
            this.format = extension.toUpperCase(Locale.ROOT);
            SubtitleLanguages parsed = new SubtitleLanguages(name, language);
            this.languageLabel = parsed.displayLabel();
            this.filterLanguages = parsed.filterLanguages();
            this.preferenceRank = parsed.rank(name, mime);
        }

        /** Opaque CDN file identity. Signed query parameters are transient. */
        public String stableId() {
            String path = url.encodedPath();
            if (path.endsWith("/") || (url.query() != null
                    && !path.toLowerCase(Locale.ROOT).endsWith("." + extension))) return "";
            try {
                byte[] bytes = MessageDigest.getInstance("SHA-256")
                        .digest((url.host() + path).getBytes(StandardCharsets.UTF_8));
                StringBuilder hex = new StringBuilder(bytes.length * 2);
                for (byte b : bytes) {
                    hex.append(Character.forDigit((b >>> 4) & 15, 16));
                    hex.append(Character.forDigit(b & 15, 16));
                }
                return hex.toString();
            } catch (NoSuchAlgorithmException unavailable) {
                throw new IllegalStateException(unavailable);
            }
        }
    }


    /** Smaller ranks are preferred, and a negative rank means there is no explicit Chinese evidence. */
    public static int preferenceRank(String name, String languages, String mime) {
        return SubtitleLanguages.preferenceRank(name, languages, mime);
    }

    public static int preferredHitIndex(List<Hit> hits) {
        int preferred = -1;
        for (int i = 0; i < hits.size(); i++) {
            int rank = hits.get(i).preferenceRank;
            if (rank >= 0 && (preferred < 0 || rank < hits.get(preferred).preferenceRank)) preferred = i;
        }
        return preferred;
    }

    /** Restore an explicit choice first, then try up to three distinct files in total. */
    public static List<Hit> automaticCandidates(List<Hit> hits, String savedId, int localRank) {
        return automaticCandidates(hits, savedId, localRank, 3);
    }

    public static List<Hit> automaticCandidates(List<Hit> hits, String savedId, int localRank, int limit) {
        List<Hit> candidates = new ArrayList<>(3);
        HashSet<String> used = new HashSet<>();
        if (savedId != null && !savedId.isEmpty()) {
            for (Hit hit : hits) {
                if (savedId.equals(hit.stableId())) {
                    candidates.add(hit);
                    used.add(savedId);
                    break;
                }
            }
        }
        List<Hit> eligible = new ArrayList<>();
        for (Hit hit : hits) {
            if (hit.preferenceRank >= 0 && (localRank < 0 || hit.preferenceRank < localRank)) eligible.add(hit);
        }
        Collections.sort(eligible, (a, b) -> Integer.compare(a.preferenceRank, b.preferenceRank));
        for (Hit hit : eligible) {
            String id = hit.stableId();
            if (!used.add(id.isEmpty() ? hit.url.toString() : id)) continue;
            candidates.add(hit);
            if (candidates.size() >= limit) break;
        }
        return candidates;
    }

    /** Index hits under every identified language, in the same order as the visible results. */
    public static Map<String, List<Integer>> groupByLanguage(List<Hit> hits) {
        Map<String, List<Integer>> groups = new LinkedHashMap<>();
        for (int i = 0; i < hits.size(); i++) {
            for (String language : hits.get(i).filterLanguages) {
                List<Integer> indices = groups.get(language);
                if (indices == null) {
                    indices = new ArrayList<>();
                    groups.put(language, indices);
                }
                if (indices.isEmpty() || indices.get(indices.size() - 1) != i) indices.add(i);
            }
        }
        return groups;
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
        return search(buildQuery(title, gcid, durationMs));
    }

    public static List<String> namesByGcid(String gcid) throws IOException {
        if (validGcid(gcid).isEmpty()) return Collections.emptyList();
        // Supplying a title would also return text-search results unrelated to this particular file.
        List<Hit> matches = search(HttpUrl.get(SEARCH).newBuilder().addQueryParameter("gcid", gcid).build());
        List<String> names = new ArrayList<>(matches.size());
        for (Hit hit : matches) names.add(hit.name);
        return names;
    }

    private static List<Hit> search(HttpUrl query) throws IOException {
        byte[] json = fetch(query, 2 * 1024 * 1024);
        try {
            return parseHits(new JSONObject(new String(json, StandardCharsets.UTF_8)));
        } catch (JSONException e) {
            throw new IOException("迅雷返回的字幕数据无法读取。", e);
        }
    }

    static List<Hit> parseHits(JSONObject reply) throws IOException {
        if (reply.optInt("code", -1) != 0) throw new IOException("迅雷暂时无法完成匹配，请稍后重试。");
        JSONArray rows = reply.optJSONArray("data");
        if (rows == null) throw new IOException("迅雷返回的字幕列表无法读取。");
        LinkedHashMap<String, Hit> unique = new LinkedHashMap<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            HttpUrl link = HttpUrl.parse(row.optString("url"));
            if (link == null || !link.isHttps() || !CDN.equals(link.host()) || link.port() != 443
                    || !link.username().isEmpty() || !link.password().isEmpty()
                    || unique.containsKey(link.toString())) continue;
            String ext = row.optString("ext").trim().toLowerCase(Locale.ROOT);
            if (ext.startsWith(".")) ext = ext.substring(1);
            String mime = mimeFor(ext);
            if (mime == null) continue;
            String label = row.isNull("name") ? "" : row.optString("name").trim();
            if (label.isEmpty() && !row.isNull("simple_name")) label = row.optString("simple_name").trim();
            if (label.isEmpty()) label = "字幕 " + (unique.size() + 1) + "." + ext;
            JSONArray languages = row.optJSONArray("languages");
            List<String> known = new ArrayList<>();
            StringBuilder language = new StringBuilder();
            for (int j = 0; languages != null && j < languages.length(); j++) {
                if (languages.isNull(j)) continue;
                String lang = languages.optString(j, "").trim();
                if (lang.isEmpty() || known.contains(lang)) continue;
                if (language.length() > 0) language.append(" / ");
                language.append(lang);
                known.add(lang);
            }
            unique.put(link.toString(), new Hit(label, language.toString(), ext, mime, link));
        }
        if (rows.length() > 0 && unique.isEmpty()) {
            throw new IOException("搜索返回了条目，但没有可下载的 SRT、VTT 或 ASS/SSA 字幕。");
        }
        List<Hit> hits = new ArrayList<>(unique.values());
        Collections.sort(hits, (a, b) -> Integer.compare(
                a.preferenceRank < 0 ? Integer.MAX_VALUE : a.preferenceRank,
                b.preferenceRank < 0 ? Integer.MAX_VALUE : b.preferenceRank));
        return hits.size() > 80 ? new ArrayList<>(hits.subList(0, 80)) : hits;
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
            default:
                return null;
        }
    }

    /** Read just the start of a candidate, including when the server ignores Range. */
    public static String opening(Hit hit) throws IOException {
        int limit = 48 * 1024;
        okhttp3.Call call = HTTP.newCall(new Request.Builder().url(hit.url)
                .header("User-Agent", "LumaTV/0.1")
                .header("Range", "bytes=0-" + (limit - 1)).build());
        call.timeout().timeout(2500, TimeUnit.MILLISECONDS);
        try (Response response = call.execute()) {
            if (!response.isSuccessful() || response.body() == null) throw new IOException("无法读取字幕片段");
            byte[] bytes = response.peekBody(limit).bytes();
            // Don't cut a multibyte character at the boundary of a partial response.
            if (bytes.length == limit) {
                boolean utf16 = bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xfe
                        || bytes[0] == (byte) 0xfe && bytes[1] == (byte) 0xff;
                int last = bytes.length - 1;
                while (last > 0 && bytes[last] != '\n') last--;
                if (last > 0) bytes = Arrays.copyOf(bytes, utf16 ? (last + 2) & ~1 : last + 1);
            }
            return decodeSubtitle(bytes, hit.languageLabel);
        }
    }

    public static String download(Context context, Hit hit) throws IOException {
        byte[] bytes = fetch(hit.url, 4 * 1024 * 1024);
        String decoded = decodeSubtitle(bytes, hit.languageLabel);
        File dir = new File(context.getCacheDir(), "matched-subtitles");
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException("无法创建字幕缓存。");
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

    static String decodeSubtitle(byte[] bytes, String language) throws IOException {
        if (bytes.length == 0) throw new IOException("所选字幕文件为空。");
        String decoded = decode(bytes, language);
        if (decoded.indexOf(0) >= 0 || (!decoded.contains("-->")
                && !(decoded.contains("[Events]") && decoded.contains("Dialogue:")))) {
            throw new IOException("服务器返回的文件没有可识别的字幕时间轴。");
        }
        String prefix = decoded.trim();
        if (prefix.regionMatches(true, 0, "<!doctype html", 0, 14)
                || prefix.regionMatches(true, 0, "<html", 0, 5)) {
            throw new IOException("服务器返回了网页，请尝试其他字幕。");
        }
        return decoded;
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
            String fallback = "GB18030";
            if (language.contains("繁")) fallback = "Big5";
            else if (language.contains("英") && !language.contains("简") && !language.contains("中")
                    && !language.contains("双") && !language.contains("汉")) fallback = "windows-1252";
            try {
                return Charset.forName(fallback).newDecoder().decode(ByteBuffer.wrap(b)).toString();
            } catch (CharacterCodingException invalidText) {
                throw new IOException("字幕文件的编码无法识别，请尝试其他版本。", invalidText);
            }
        }
    }

    private SubtitleSearch() {}
}

package dev.luma.tv;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/** Per-film subtitle choices and bounded, content-addressed copies of downloaded subtitles. */
final class SubtitleMemory {
    static final String OFF = "off", ONLINE = "online", EXTERNAL = "external", EMBEDDED = "embedded";
    private static final int MAX_CHOICES = 100, MAX_FILES = 32;
    private static final long MAX_BYTES = 48L * 1024 * 1024, MAX_FILE_BYTES = 8L * 1024 * 1024;
    private final SharedPreferences prefs;
    final File library;

    SubtitleMemory(Context context) {
        prefs = context.getSharedPreferences("subtitle-memory-v1", Context.MODE_PRIVATE);
        library = new File(context.getFilesDir(), "subtitle-library");
    }

    static String movieKey(String drive, String id, String space, String uri) {
        if ("local".equals(drive) && uri != null && !uri.isEmpty()) return digest(uri);
        if ("quark".equals(drive)) drive = "quark_native";
        if (id != null && !id.isEmpty() && drive != null && !drive.isEmpty()) {
            return digest(drive + "\n" + (space == null ? "" : space) + "\n" + id);
        }
        return uri == null || uri.isEmpty() ? "" : digest(uri);
    }

    static String digest(String text) {
        return hex(sha256().digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    private static String hex(byte[] bytes) {
        char[] result = new char[bytes.length * 2];
        String digits = "0123456789abcdef";
        for (int i = 0; i < bytes.length; i++) {
            result[2 * i] = digits.charAt((bytes[i] & 255) >>> 4);
            result[2 * i + 1] = digits.charAt(bytes[i] & 15);
        }
        return new String(result);
    }

    static JSONObject choice(String type, String reference) {
        return put(put(new JSONObject(), "type", type), "ref", reference);
    }

    // 3.1.4 persisted a timing estimate even when later tracks disproved it.
    // Restore the same file, but only trust timing observed in this playback.
    static boolean clearLegacyAlignment(JSONObject choice) {
        if (!ONLINE.equals(choice.optString("type"))) return false;
        boolean legacy = choice.has("alignedMs") || choice.has("anchors") || choice.has("durationMs");
        choice.remove("alignedMs");
        choice.remove("anchors");
        choice.remove("durationMs");
        return legacy;
    }

    static JSONObject put(JSONObject object, String name, String value) {
        try { return object.put(name, value); }
        catch (JSONException e) { throw new IllegalArgumentException(e); }
    }

    JSONObject read(String key) {
        if (key.isEmpty()) return null;
        String data = prefs.getString(key, null);
        try { return data == null ? null : new JSONObject(data); }
        catch (JSONException e) { return null; }
    }

    void remember(String key, JSONObject choice) {
        if (key.isEmpty()) return;
        SharedPreferences.Editor edit = prefs.edit();
        Map<String, ?> all = prefs.getAll();
        if (!all.containsKey(key) && all.size() >= MAX_CHOICES) {
            String oldestKey = null;
            long oldest = Long.MAX_VALUE;
            for (Map.Entry<String, ?> entry : all.entrySet()) {
                long time = 0;
                try { time = new JSONObject(String.valueOf(entry.getValue())).optLong("updated"); }
                catch (JSONException ignored) {}
                if (time < oldest) { oldest = time; oldestKey = entry.getKey(); }
            }
            if (oldestKey != null) edit.remove(oldestKey);
        }
        put(choice, "updated", Long.toString(System.currentTimeMillis()));
        edit.putString(key, choice.toString()).apply();
    }

    File cached(String name) {
        if (name == null || !name.matches("[0-9a-f]{64}")) return null;
        File f = new File(library, name);
        if (!f.isFile() || f.length() == 0 || f.length() > MAX_FILE_BYTES) return null;
        f.setLastModified(System.currentTimeMillis());
        return f;
    }

    /** Called on a worker after parsing, before making a download the saved choice. */
    static synchronized File pin(File directory, File source) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("无法创建字幕目录");
        File[] abandoned = directory.listFiles((dir, name) -> name.endsWith(".part"));
        if (abandoned != null) for (File partial : abandoned) partial.delete();
        File temporary = File.createTempFile("caption-", ".part", directory);
        try {
            MessageDigest digest = sha256();
            long size = 0;
            try (FileInputStream in = new FileInputStream(source); FileOutputStream out = new FileOutputStream(temporary)) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    size += n;
                    if (size > MAX_FILE_BYTES) throw new IOException("字幕文件过大");
                    digest.update(buffer, 0, n);
                    out.write(buffer, 0, n);
                }
                if (size == 0) throw new IOException("字幕文件为空");
            }
            File file = new File(directory, hex(digest.digest()));
            if (file.length() != size && !temporary.renameTo(file)) throw new IOException("字幕保存失败");
            file.setLastModified(System.currentTimeMillis());
            File[] files = directory.listFiles();
            if (files != null) {
                Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
                int count = 0;
                long total = 0;
                for (File f : files) {
                    if (f.getName().endsWith(".part")) continue;
                    count++;
                    total += f.length();
                }
                for (File f : files) {
                    if (count <= MAX_FILES && total <= MAX_BYTES) break;
                    if (f.equals(file) || f.getName().endsWith(".part")) continue;
                    long length = f.length();
                    if (f.delete()) { count--; total -= length; }
                }
            }
            return file;
        } finally {
            temporary.delete();
        }
    }
}

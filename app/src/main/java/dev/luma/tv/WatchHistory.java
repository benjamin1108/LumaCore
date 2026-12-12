package dev.luma.tv;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import dev.luma.tv.drive.DeviceVault;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Cloud-aware encrypted playback history.
 * Persists stable cloud file identifiers (drive + fileId + space) alongside signed media URIs,
 * user-agent, parallel-range flags, subtitle GCID, and playback progress so cloud & local videos
 * ALWAYS record history and can seamlessly re-resolve expired CDN links on resume.
 */
final class WatchHistory {
    static final String DRIVE_XUNLEI = "xunlei";
    static final String DRIVE_LOCAL = "local";
    static final String DRIVE_STREAM = "stream";

    static String sourceForUri(Uri uri) {
        String scheme = uri == null ? null : uri.getScheme();
        return "https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme) ? DRIVE_STREAM : DRIVE_LOCAL;
    }

    private final Context context;
    private static final String KEY = "watch-history";

    WatchHistory(Context c) {
        context = c.getApplicationContext();
    }

    List<JSONObject> all() {
        List<JSONObject> result = new ArrayList<>();
        try {
            String data = DeviceVault.read(context, KEY);
            if (data == null) return result;
            JSONArray a = new JSONArray(data);
            for (int i = 0; i < a.length(); i++) {
                JSONObject row = a.getJSONObject(i);
                if (row.optString("drive").isEmpty() && !row.optString("uri").isEmpty()) {
                    Uri uri = Uri.parse(row.optString("uri"));
                    row.put("drive", sourceForUri(uri));
                    if (row.optString("title").isEmpty()) row.put("title", uri.getLastPathSegment());
                }
                if ("quark".equals(row.optString("drive"))) {
                    row.put("drive", MediaHttp.QUARK_NATIVE);
                    String id = row.optString("fileId");
                    if (!id.isEmpty() && ("quark:" + id).equals(row.optString("key"))) {
                        row.put("key", stableKey(MediaHttp.QUARK_NATIVE, id, row.optString("uri")));
                    }
                }
                result.add(row);
            }
        } catch (Exception e) {
            android.util.Log.w("LumaHistory", "History could not be opened");
        }
        return result;
    }

    private void save(List<JSONObject> rows) throws IOException {
        DeviceVault.write(context, KEY, new JSONArray(rows).toString());
    }

    static String stableKey(String drive, String fileId, String uri) {
        if (!TextUtils.isEmpty(drive) && !TextUtils.isEmpty(fileId)) {
            return drive + ":" + fileId;
        }
        return uri == null ? "" : uri;
    }

    static String stableKey(JSONObject row) {
        String existing = row.optString("key");
        if (!existing.isEmpty()) return existing;
        return stableKey(row.optString("drive"), row.optString("fileId"), row.optString("uri"));
    }

    /** Looks up a recorded entry by cloud (drive + fileId) or URI, falling back to exact filename match. */
    JSONObject findMatch(String drive, String fileId, String uri, String filename) {
        return findMatch(all(), drive, fileId, uri, filename);
    }

    static JSONObject findMatch(List<JSONObject> rows, String drive, String fileId, String uri, String filename) {
        String key = stableKey(drive, fileId, uri);
        JSONObject legacyMatch = null;
        boolean ambiguous = false;
        for (JSONObject row : rows) {
            if (!key.isEmpty() && key.equals(stableKey(row))) return row;
            if (!TextUtils.isEmpty(uri) && uri.equals(row.optString("uri"))) return row;
            if (!TextUtils.isEmpty(filename)
                    && !TextUtils.isEmpty(drive)
                    && drive.equals(row.optString("drive"))
                    && row.optString("fileId").isEmpty()
                    && (TextUtils.isEmpty(uri) || row.optString("uri").isEmpty()
                            || DRIVE_XUNLEI.equals(drive) || MediaHttp.QUARK_NATIVE.equals(drive) || "quark".equals(drive))
                    && filename.equals(row.optString("title"))) {
                ambiguous |= legacyMatch != null;
                legacyMatch = row;
            }
        }
        return ambiguous ? null : legacyMatch;
    }

    void record(Intent media, long position, long duration) throws Exception {
        if (media == null || media.getData() == null) return;
        if (media.getBooleanExtra("cast", false)) {
            // Do not pollute personal library history with transient ephemeral phone cast URLs unless titled
            if (TextUtils.isEmpty(media.getStringExtra("title"))) return;
        }
        String uri = media.getDataString();
        String drive = media.getStringExtra("driveId");
        String fileId = media.getStringExtra("fileId");
        String key = stableKey(drive, fileId, uri);

        JSONObject row = new JSONObject();
        row.put("key", key);
        row.put("uri", uri);
        row.put("title", media.getStringExtra("title"));
        if (!TextUtils.isEmpty(drive)) row.put("drive", drive);
        if (!TextUtils.isEmpty(fileId)) row.put("fileId", fileId);
        if (!TextUtils.isEmpty(media.getStringExtra("fileSpace"))) {
            row.put("fileSpace", media.getStringExtra("fileSpace"));
        }
        if (!TextUtils.isEmpty(media.getStringExtra("subtitleGcid"))) {
            row.put("subtitleGcid", media.getStringExtra("subtitleGcid"));
        }
        if (!TextUtils.isEmpty(media.getStringExtra("userAgent"))) {
            row.put("userAgent", media.getStringExtra("userAgent"));
        }
        if (media.getBooleanExtra("parallel", false)) {
            row.put("parallel", true);
        }
        row.put("position", Math.max(0, position));
        row.put("duration", Math.max(0, duration));
        row.put("updatedAt", System.currentTimeMillis());

        for (String name : FolderMediaHelper.SUBTITLE_EXTRAS) {
            ArrayList<String> values = media.getStringArrayListExtra(name);
            if (values != null) row.put(name, new JSONArray(values));
        }

        List<JSONObject> rows = all();
        for (int i = rows.size() - 1; i >= 0; i--) {
            JSONObject old = rows.get(i);
            if (key.equals(stableKey(old))
                    || (uri.equals(old.optString("uri"))
                            && String.valueOf(drive).equals(String.valueOf(old.optString("drive", null))))) {
                rows.remove(i);
            }
        }
        rows.add(0, row);
        while (rows.size() > 40) rows.remove(rows.size() - 1);
        save(rows);
    }

    void removeKey(String key) throws IOException {
        if (TextUtils.isEmpty(key)) return;
        List<JSONObject> rows = all();
        for (int i = rows.size() - 1; i >= 0; i--) {
            if (key.equals(stableKey(rows.get(i)))) rows.remove(i);
        }
        save(rows);
        WatchArtwork.remove(context, key);
    }

    void clear() throws IOException {
        DeviceVault.write(context, KEY, null);
        WatchArtwork.clear(context);
    }

    void removeDrive(String id) throws Exception {
        List<JSONObject> rows = all();
        List<String> removed = new ArrayList<>();
        for (int i = rows.size() - 1; i >= 0; i--) {
            if (id.equals(rows.get(i).optString("drive"))) removed.add(stableKey(rows.remove(i)));
        }
        save(rows);
        for (String key : removed) WatchArtwork.remove(context, key);
    }

    public Intent restore(Context context, Class<?> playerActivityClass, JSONObject row, boolean fromBeginning) {
        Intent i = new Intent(context, playerActivityClass)
                .setData(Uri.parse(row.optString("uri")));
        i.putExtra("title", row.optString("title"));
        String drive = row.optString("drive");
        if (!drive.isEmpty()) i.putExtra("driveId", drive);
        String fileId = row.optString("fileId");
        if (!fileId.isEmpty()) i.putExtra("fileId", fileId);
        String space = row.optString("fileSpace");
        if (!space.isEmpty()) i.putExtra("fileSpace", space);
        String gcid = row.optString("subtitleGcid");
        if (!gcid.isEmpty()) i.putExtra("subtitleGcid", gcid);
        String ua = row.optString("userAgent");
        if (!ua.isEmpty()) i.putExtra("userAgent", ua);
        if (row.optBoolean("parallel", false)) i.putExtra("parallel", true);

        long pos = row.optLong("position"), duration = row.optLong("duration");
        long resumeMs = fromBeginning ? 0L : (duration > 0 && duration - pos < 4000 ? 0L : pos);
        i.putExtra("positionMs", resumeMs);
        if (i.getData() != null && "content".equalsIgnoreCase(i.getData().getScheme())) {
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        for (String name : FolderMediaHelper.SUBTITLE_EXTRAS) {
            JSONArray array = row.optJSONArray(name);
            if (array != null) {
                ArrayList<String> values = new ArrayList<>();
                for (int n = 0; n < array.length(); n++) values.add(array.optString(n));
                i.putStringArrayListExtra(name, values);
            }
        }
        return i;
    }

    public static String sourceLabel(JSONObject row) {
        String id = row.optString("drive");
        if (DRIVE_XUNLEI.equals(id)) return "迅雷云盘";
        if ("quark".equals(id) || MediaHttp.QUARK_NATIVE.equals(id)) return "夸克网盘";
        if (DRIVE_LOCAL.equals(id)) return "本地影视库";
        String uri = row.optString("uri");
        if (uri.startsWith("content:") || uri.startsWith("file:")) return "本地影视库";
        return "网络串流";
    }

    static float progressRatio(JSONObject row) {
        long pos = row.optLong("position");
        long len = row.optLong("duration");
        if (len <= 0 || pos <= 0) return 0f;
        if (len - pos < 4000) return 1f;
        return Math.min(1f, Math.max(0.03f, (float) pos / (float) len));
    }

    static boolean isCompleted(JSONObject row) {
        long pos = row.optLong("position");
        long len = row.optLong("duration");
        return len > 0 && len - pos < 4000;
    }

    static String time(long ms) {
        long seconds = Math.max(0, ms) / 1000;
        return seconds >= 3600
                ? String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }
}

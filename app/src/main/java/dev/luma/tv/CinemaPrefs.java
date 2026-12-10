package dev.luma.tv;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Headless playback, theme & library preference persistence. */
public final class CinemaPrefs {
    private static final String PREF = "luma.core.prefs.v1";

    public static final String THEME_OBSIDIAN = "obsidian";
    public static final String THEME_MONOLITH = "monolith";
    public static final String THEME_AURORA = "aurora";

    public static final class SavedEntry {
        public final String title;
        public final String uri;

        public SavedEntry(String title, String uri) {
            this.title = title == null ? "" : title;
            this.uri = uri == null ? "" : uri;
        }
    }

    private CinemaPrefs() {}

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static String themeId(Context c) {
        String id = prefs(c).getString("theme_id", THEME_OBSIDIAN);
        if (THEME_MONOLITH.equals(id) || THEME_AURORA.equals(id)) return id;
        return THEME_OBSIDIAN;
    }

    public static void setThemeId(Context c, String id) {
        String clean = THEME_OBSIDIAN;
        if (THEME_MONOLITH.equals(id)) clean = THEME_MONOLITH;
        else if (THEME_AURORA.equals(id)) clean = THEME_AURORA;
        prefs(c).edit().putString("theme_id", clean).apply();
    }

    public static String cycleTheme(Context c) {
        String cur = themeId(c);
        String next = THEME_OBSIDIAN.equals(cur)
                ? THEME_MONOLITH
                : (THEME_MONOLITH.equals(cur) ? THEME_AURORA : THEME_OBSIDIAN);
        setThemeId(c, next);
        return next;
    }

    public static int seekStepSec(Context c) {
        return prefs(c).getInt("seek_step_sec", 10);
    }

    public static void setSeekStepSec(Context c, int sec) {
        prefs(c).edit().putInt("seek_step_sec", Math.max(5, sec)).apply();
    }

    public static boolean autoPlayNext(Context c) {
        return prefs(c).getBoolean("auto_play_next", true);
    }

    public static void setAutoPlayNext(Context c, boolean enabled) {
        prefs(c).edit().putBoolean("auto_play_next", enabled).apply();
    }

    public static float defaultSpeed(Context c) {
        return prefs(c).getFloat("default_speed", 1.0f);
    }

    public static void setDefaultSpeed(Context c, float speed) {
        prefs(c).edit().putFloat("default_speed", speed).apply();
    }

    public static boolean browserVideoOnly(Context c) {
        return prefs(c).getBoolean("browser_video_only", false);
    }

    public static void setBrowserVideoOnly(Context c, boolean videoOnly) {
        prefs(c).edit().putBoolean("browser_video_only", videoOnly).apply();
    }

    public static boolean parallelEnabled(Context c) {
        return prefs(c).getBoolean("parallel_enabled", true);
    }

    public static void setParallelEnabled(Context c, boolean enabled) {
        prefs(c).edit().putBoolean("parallel_enabled", enabled).apply();
    }

    /** 0=自适应, 1=裁剪满屏, 2=拉伸填充, 3=16:9, 4=4:3 */
    public static int aspectMode(Context c) {
        return Math.max(0, Math.min(4, prefs(c).getInt("aspect_mode", 0)));
    }

    public static void setAspectMode(Context c, int mode) {
        prefs(c).edit().putInt("aspect_mode", Math.max(0, Math.min(4, mode))).apply();
    }

    /** 0=小, 1=标准, 2=大, 3=特大 */
    public static int subtitleScaleIndex(Context c) {
        return Math.max(0, Math.min(3, prefs(c).getInt("sub_scale_idx", 1)));
    }

    public static void setSubtitleScaleIndex(Context c, int idx) {
        prefs(c).edit().putInt("sub_scale_idx", Math.max(0, Math.min(3, idx))).apply();
    }

    /** 0=底部, 1=偏上, 2=顶部 */
    public static int subtitlePositionIndex(Context c) {
        return Math.max(0, Math.min(2, prefs(c).getInt("sub_pos_idx", 0)));
    }

    public static void setSubtitlePositionIndex(Context c, int idx) {
        prefs(c).edit().putInt("sub_pos_idx", Math.max(0, Math.min(2, idx))).apply();
    }

    /** 0=智能剧集排序, 1=名称排序, 2=文件体积 */
    public static int browserSortMode(Context c) {
        return Math.max(0, Math.min(2, prefs(c).getInt("browser_sort_mode", 0)));
    }

    public static void setBrowserSortMode(Context c, int mode) {
        prefs(c).edit().putInt("browser_sort_mode", Math.max(0, Math.min(2, mode))).apply();
    }

    public static List<SavedEntry> savedSafFolders(Context c) {
        return readEntries(c, "saved_saf_folders");
    }

    public static void addSafFolder(Context c, String title, String uri) {
        upsertEntry(c, "saved_saf_folders", title, uri, 20);
    }

    public static void removeSafFolder(Context c, String uri) {
        removeEntry(c, "saved_saf_folders", uri);
    }

    public static List<SavedEntry> savedStreams(Context c) {
        return readEntries(c, "saved_streams");
    }

    public static void addStream(Context c, String title, String uri) {
        upsertEntry(c, "saved_streams", title, uri, 30);
    }

    public static void removeStream(Context c, String uri) {
        removeEntry(c, "saved_streams", uri);
    }

    private static List<SavedEntry> readEntries(Context c, String key) {
        List<SavedEntry> out = new ArrayList<>();
        String raw = prefs(c).getString(key, null);
        if (raw == null || raw.isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String u = o.optString("uri", "");
                if (!u.isEmpty()) out.add(new SavedEntry(o.optString("title", u), u));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static void upsertEntry(Context c, String key, String title, String uri, int max) {
        if (uri == null || uri.trim().isEmpty()) return;
        String cleanUri = uri.trim();
        List<SavedEntry> list = readEntries(c, key);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (cleanUri.equals(list.get(i).uri)) list.remove(i);
        }
        list.add(0, new SavedEntry(title == null || title.trim().isEmpty() ? cleanUri : title.trim(), cleanUri));
        while (list.size() > max) list.remove(list.size() - 1);
        writeEntries(c, key, list);
    }

    private static void removeEntry(Context c, String key, String uri) {
        if (uri == null) return;
        List<SavedEntry> list = readEntries(c, key);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (uri.equals(list.get(i).uri)) list.remove(i);
        }
        writeEntries(c, key, list);
    }

    private static void writeEntries(Context c, String key, List<SavedEntry> list) {
        JSONArray arr = new JSONArray();
        try {
            for (SavedEntry e : list) {
                arr.put(new JSONObject().put("title", e.title).put("uri", e.uri));
            }
        } catch (Exception ignored) {
        }
        prefs(c).edit().putString(key, arr.toString()).apply();
    }
}

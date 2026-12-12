package dev.luma.tv;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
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
        public final long addedAt;

        public SavedEntry(String title, String uri) {
            this(title, uri, 0);
        }

        SavedEntry(String title, String uri, long addedAt) {
            this.addedAt = addedAt;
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

    private static final List<String> ENGLISH_SIZES = Collections.unmodifiableList(
            Arrays.asList("60%", "65%", "70%", "75%", "80%", "85%", "90%"));
    private static final List<String> COLOR_NAMES = Collections.unmodifiableList(
            Arrays.asList("跟随主题", "暖米白", "浅金", "浅蓝", "薄荷绿", "淡紫", "自定义调色盘"));
    private static final int[] PRESET_COLORS = {0xFFF2E7D1, 0xFFF1D391, 0xFFB9DFFD, 0xFFB4F2D3, 0xFFDDCEF7};

    public enum SubtitleStyle {
        ENGLISH_SCALE("英文相对字号", "相对于中文字幕字号", "sub_english_scale", 2, ENGLISH_SIZES),
        CHINESE_COLOR("中文字幕颜色", "设置中文字幕的文字颜色", "sub_chinese_color", 0, COLOR_NAMES),
        ENGLISH_COLOR("英文字幕颜色", "设置英文字幕的文字颜色", "sub_english_color", 0, COLOR_NAMES),
        TRANSPARENCY("字幕背景透明度", "左右调整文字下方的黑色底衬，100% 为全透明", "sub_background_transparency", 10,
                Arrays.asList("0% · 不透明", "10%", "20%", "30%", "40%", "50%", "60%", "70%", "80%", "90%", "100% · 全透明")),
        POSITION("字幕位置", "底部适合宽银幕电影，也可将字幕移至上方", "sub_pos_idx", 0, Arrays.asList("底部", "偏上", "顶部"));

        final String title, description;
        private final String key;
        private final int defaultIndex;
        private final List<String> labels;

        SubtitleStyle(String title, String description, String key, int defaultIndex, List<String> labels) {
            this.title = title;
            this.description = description;
            this.key = key;
            this.defaultIndex = defaultIndex;
            this.labels = labels;
        }

        int selected(Context c) {
            int index = prefs(c).getInt(key, defaultIndex);
            return index >= 0 && index < labels.size() ? index : defaultIndex;
        }

        void select(Context c, int index) {
            if (index >= 0 && index < labels.size()) prefs(c).edit().putInt(key, index).apply();
        }

        boolean isCustom(int index) {
            return labels == COLOR_NAMES && index == labels.size() - 1;
        }

        void selectCustomColor(Context c, int rgb) {
            if (labels != COLOR_NAMES) return;
            prefs(c).edit().putInt(key + "_rgb", rgb | 0xFF000000).putInt(key, labels.size() - 1).apply();
        }

        List<String> options(Context c) {
            if (labels != COLOR_NAMES || !prefs(c).contains(key + "_rgb")) return labels;
            List<String> choices = new ArrayList<>(labels);
            choices.set(labels.size() - 1, "自定义调色盘 · " + customHex(c));
            return choices;
        }

        String currentLabel(Context c) {
            int index = selected(c);
            return isCustom(index) ? customHex(c) : labels.get(index);
        }

        private String customHex(Context c) {
            return String.format(Locale.ROOT, "#%06X", prefs(c).getInt(key + "_rgb", PRESET_COLORS[0]) & 0x00FFFFFF);
        }

        private int color(Context c, int themeDefault) {
            int index = selected(c);
            if (index == 0) return themeDefault;
            return isCustom(index) ? prefs(c).getInt(key + "_rgb", themeDefault) : PRESET_COLORS[index - 1];
        }
    }

    public static float subtitleEnglishScaleRatio(Context c) {
        return (60 + 5 * SubtitleStyle.ENGLISH_SCALE.selected(c)) / 100f;
    }

    public static int subtitleChineseColor(Context c, int themeDefault) {
        return SubtitleStyle.CHINESE_COLOR.color(c, themeDefault);
    }

    public static int subtitleEnglishColor(Context c, int themeDefault) {
        return SubtitleStyle.ENGLISH_COLOR.color(c, themeDefault);
    }

    /** 0=底部, 1=偏上, 2=顶部 */
    public static int subtitlePositionIndex(Context c) {
        return SubtitleStyle.POSITION.selected(c);
    }

    public static void setSubtitlePositionIndex(Context c, int idx) {
        SubtitleStyle.POSITION.select(c, Math.max(0, Math.min(2, idx)));
    }

    // Tenths of a percent of screen height. A step is about one pixel at 1080p.
    static final int DEFAULT_GAP = 8;
    static int bottomGap(Context c) {
        return Math.max(0, Math.min(200, prefs(c).getInt("sub_bottom_gap", DEFAULT_GAP)));
    }

    static void setBottomGap(Context c, int value) {
        prefs(c).edit().putInt("sub_pos_idx", 0).putInt("sub_bottom_gap", Math.max(0, Math.min(200, value))).apply();
    }

    static float subtitleInset(int position, int gap) {
        return position == 2 ? 0.76f : position == 1 ? 0.14f : Math.max(0, Math.min(200, gap)) / 1000f;
    }

    static int subtitleBackground(int transparency) {
        return Math.round((10 - Math.max(0, Math.min(10, transparency))) * 25.5f) << 24;
    }

    static final int SORT_NAME = 1, SORT_ADDED = 2;
    public static int browserSortMode(Context c) {
        return prefs(c).getInt("browser_sort_mode", SORT_ADDED) == SORT_NAME ? SORT_NAME : SORT_ADDED;
    }

    public static void setBrowserSortMode(Context c, int mode) {
        prefs(c).edit().putInt("browser_sort_mode", mode == SORT_NAME ? SORT_NAME : SORT_ADDED).apply();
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
                if (!u.isEmpty()) out.add(new SavedEntry(o.optString("title", u), u, o.optLong("addedAt")));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static void upsertEntry(Context c, String key, String title, String uri, int max) {
        if (uri == null || uri.trim().isEmpty()) return;
        String cleanUri = uri.trim();
        List<SavedEntry> list = readEntries(c, key);
        long addedAt = System.currentTimeMillis();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (cleanUri.equals(list.get(i).uri)) addedAt = list.remove(i).addedAt;
        }
        list.add(0, new SavedEntry(title == null || title.trim().isEmpty() ? cleanUri : title.trim(), cleanUri, addedAt));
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
                arr.put(new JSONObject().put("title", e.title).put("uri", e.uri).put("addedAt", e.addedAt));
            }
        } catch (Exception ignored) {
        }
        prefs(c).edit().putString(key, arr.toString()).apply();
    }
}

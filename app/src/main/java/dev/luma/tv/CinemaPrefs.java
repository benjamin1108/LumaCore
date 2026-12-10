package dev.luma.tv;

import android.content.Context;
import android.content.SharedPreferences;

/** Headless playback & library preference persistence (zero UI coupling). */
public final class CinemaPrefs {
    private static final String PREF = "luma.core.prefs.v1";

    private CinemaPrefs() {}

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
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
}

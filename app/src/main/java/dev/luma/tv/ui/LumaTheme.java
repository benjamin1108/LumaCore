package dev.luma.tv.ui;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import dev.luma.tv.CinemaPrefs;

/**
 * Tri-Theme Design System for Luma TV (1920x1080 10-foot proportional coordinate space):
 * - OBSIDIAN (曜石): Pure OLED black, frosted dark glass, zero artificial color accents, white specular focus.
 * - MONOLITH (墨白): Braun / Swiss editorial grid, warm ivory #ECEAE4, Signal Orange #FF4F1A, mechanical focus.
 * - AURORA   (流光): Dynamic poster-extracted ambient light orbs, visionOS translucent glass capsules, tri-color gradient.
 */
public final class LumaTheme {

    public enum Kind {
        OBSIDIAN(CinemaPrefs.THEME_OBSIDIAN, "曜石", "OBSIDIAN", "暗室银幕 · 纯黑沉浸"),
        MONOLITH(CinemaPrefs.THEME_MONOLITH, "墨白", "MONOLITH", "瑞士网格 · 精密仪器"),
        AURORA(CinemaPrefs.THEME_AURORA, "流光", "AURORA", "动态极光 · 悬浮玻璃");

        public final String id;
        public final String cnName;
        public final String enName;
        public final String subtitle;

        Kind(String id, String cnName, String enName, String subtitle) {
            this.id = id;
            this.cnName = cnName;
            this.enName = enName;
            this.subtitle = subtitle;
        }

        public static Kind fromId(String id) {
            if (MONOLITH.id.equals(id)) return MONOLITH;
            if (AURORA.id.equals(id)) return AURORA;
            return OBSIDIAN;
        }
    }

    public final Kind kind;
    public final int bgPrimary;
    public final int bgSecondary;
    public final int surface;
    public final int surfaceElevated;
    public final int surfaceBorder;
    public final int surfaceTopHighlight;
    public final int hairline;
    public final int textPrimary;
    public final int textSecondary;
    public final int textTertiary;
    public final int textOnFocusInvert;
    public final int focusFillInvert;
    public final int accent;
    public final int accentSecondary;
    public final int accentTertiary;
    public final int success;
    public final int danger;

    /** 1920x1080 design-px corner radii */
    public final int cardRadiusPx;
    public final int buttonRadiusPx;
    public final int panelRadiusPx;
    public final int badgeRadiusPx;

    public static final Typeface TYPE_LIGHT = Typeface.create("sans-serif-light", Typeface.NORMAL);
    public static final Typeface TYPE_REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);
    public static final Typeface TYPE_MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    public static final Typeface TYPE_BOLD = Typeface.create("sans-serif", Typeface.BOLD);
    public static final Typeface TYPE_MONO = Typeface.create("monospace", Typeface.NORMAL);

    private LumaTheme(Kind kind) {
        this.kind = kind;
        switch (kind) {
            case MONOLITH:
                bgPrimary = 0xFF0D0D0D;
                bgSecondary = 0xFF131312;
                surface = 0xFF161615;
                surfaceElevated = 0xFF1E1D1B;
                surfaceBorder = 0xFF2E2D2A;
                surfaceTopHighlight = 0xFF3A3935;
                hairline = 0xFF252422;
                textPrimary = 0xFFECEAE4;
                textSecondary = 0xFF9C9992;
                textTertiary = 0xFF66645E;
                textOnFocusInvert = 0xFF0D0D0D;
                focusFillInvert = 0xFFECEAE4;
                accent = 0xFFFF4F1A;          // Signal Orange
                accentSecondary = 0xFFFF4F1A;
                accentTertiary = 0xFFECEAE4;
                success = 0xFFFF4F1A;
                danger = 0xFFFF3B30;
                cardRadiusPx = 2;
                buttonRadiusPx = 2;
                panelRadiusPx = 2;
                badgeRadiusPx = 2;
                break;

            case AURORA:
                bgPrimary = 0xFF07080F;
                bgSecondary = 0xFF0E1020;
                surface = 0x16FFFFFF;
                surfaceElevated = 0x24161930;
                surfaceBorder = 0x24FFFFFF;
                surfaceTopHighlight = 0x42FFFFFF;
                hairline = 0x20FFFFFF;
                textPrimary = 0xFFF5F6FC;
                textSecondary = 0xC4E8ECFF;
                textTertiary = 0x8ADCE2FF;
                textOnFocusInvert = 0xFF090B16;
                focusFillInvert = 0xFFF5F6FC;
                accent = 0xFF5EEAD4;          // Aurora Cyan
                accentSecondary = 0xFF818CF8; // Aurora Indigo
                accentTertiary = 0xFFE879F9;  // Aurora Magenta
                success = 0xFF5EEAD4;
                danger = 0xFFFB7185;
                cardRadiusPx = 26;
                buttonRadiusPx = 999;
                panelRadiusPx = 32;
                badgeRadiusPx = 999;
                break;

            case OBSIDIAN:
            default:
                bgPrimary = 0xFF000000;
                bgSecondary = 0xFF0A0A0D;
                surface = 0x16FFFFFF;
                surfaceElevated = 0xEA121216;
                surfaceBorder = 0x22FFFFFF;
                surfaceTopHighlight = 0x36FFFFFF;
                hairline = 0x1AFFFFFF;
                textPrimary = 0xFFFFFFFF;
                textSecondary = 0xA6FFFFFF;
                textTertiary = 0x66FFFFFF;
                textOnFocusInvert = 0xFF08080A;
                focusFillInvert = 0xFFFFFFFF;
                accent = 0xFFFFFFFF;
                accentSecondary = 0xFFD4D4D8;
                accentTertiary = 0xFF71717A;
                success = 0xFFE4E4E7;
                danger = 0xFFF87171;
                cardRadiusPx = 20;
                buttonRadiusPx = 18;
                panelRadiusPx = 26;
                badgeRadiusPx = 8;
                break;
        }
    }

    public static LumaTheme resolve(Context context) {
        return new LumaTheme(Kind.fromId(CinemaPrefs.themeId(context)));
    }

    public static LumaTheme of(Kind kind) {
        return new LumaTheme(kind);
    }

    public boolean isObsidian() {
        return kind == Kind.OBSIDIAN;
    }

    public boolean isMonolith() {
        return kind == Kind.MONOLITH;
    }

    public boolean isAurora() {
        return kind == Kind.AURORA;
    }

    /** Scales a 1920x1080 design pixel value cleanly to the actual TV framebuffer resolution. */
    public static float pxf(Context c, float design1080Px) {
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        int w = Math.max(dm.widthPixels, dm.heightPixels);
        int h = Math.min(dm.widthPixels, dm.heightPixels);
        float scale = Math.min(w / 1920f, h / 1080f);
        if (scale <= 0f) scale = 1f;
        return design1080Px * scale;
    }

    public static int px(Context c, float design1080Px) {
        if (design1080Px == 0f) return 0;
        int out = Math.round(pxf(c, design1080Px));
        return out == 0 ? (design1080Px > 0 ? 1 : -1) : out;
    }

    public static void applyTextPx(TextView tv, Context c, float design1080Px) {
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, pxf(c, design1080Px));
        tv.setIncludeFontPadding(false);
    }

    public static void applyTabularNums(TextView tv) {
        tv.setFontFeatureSettings("tnum");
    }

    public Drawable makeGlassCard(Context c, int fillArgb, int strokeArgb, float radius1080) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillArgb);
        gd.setCornerRadius(pxf(c, radius1080));
        if (strokeArgb != 0) {
            gd.setStroke(Math.max(1, px(c, 1.2f)), strokeArgb);
        }
        return gd;
    }

    public Drawable makeBadgeDrawable(Context c, boolean highlighted) {
        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(pxf(c, badgeRadiusPx));
        if (isMonolith()) {
            if (highlighted) {
                gd.setColor(textPrimary);
            } else {
                gd.setColor(0x00000000);
                gd.setStroke(Math.max(1, px(c, 1.2f)), surfaceBorder);
            }
        } else if (isAurora()) {
            if (highlighted) {
                gd.setColors(new int[] {0x445EEAD4, 0x44818CF8, 0x44E879F9});
                gd.setOrientation(GradientDrawable.Orientation.LEFT_RIGHT);
                gd.setStroke(Math.max(1, px(c, 1.5f)), 0xAA818CF8);
            } else {
                gd.setColor(0x1AFFFFFF);
                gd.setStroke(Math.max(1, px(c, 1.2f)), 0x2EFFFFFF);
            }
        } else {
            gd.setColor(highlighted ? 0x26FFFFFF : 0x12FFFFFF);
            gd.setStroke(Math.max(1, px(c, 1.2f)), highlighted ? 0x77FFFFFF : 0x38FFFFFF);
        }
        return gd;
    }

    public TextView createSpecBadge(Context c, String label, boolean highlighted) {
        TextView tv = new TextView(c);
        tv.setText(isAurora() ? label : label.toUpperCase());
        applyTextPx(tv, c, 20);
        tv.setTypeface(TYPE_MEDIUM);
        tv.setLetterSpacing(isAurora() ? 0.03f : 0.08f);
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(px(c, 14), px(c, 6), px(c, 14), px(c, 6));
        tv.setBackground(makeBadgeDrawable(c, highlighted));
        if (isMonolith() && highlighted) {
            tv.setTextColor(textOnFocusInvert);
        } else if (isAurora() && highlighted) {
            tv.setTextColor(0xFF99F6E4);
        } else {
            tv.setTextColor(textPrimary);
        }
        return tv;
    }

    public void applyAuroraGradientText(TextView tv) {
        if (!isAurora()) {
            tv.getPaint().setShader(null);
            return;
        }
        tv.post(() -> {
            float w = Math.max(1f, tv.getWidth());
            Shader shader = new LinearGradient(
                    0, 0, w, 0,
                    new int[] {0xFF5EEAD4, 0xFF818CF8, 0xFFE879F9},
                    new float[] {0f, 0.52f, 1f},
                    Shader.TileMode.CLAMP);
            tv.getPaint().setShader(shader);
            tv.invalidate();
        });
    }

    /** Deterministically picks a rich 4-orb ambient palette from any title or source key. */
    public static int[] auroraPaletteFor(String seedText) {
        int[][] palettes = {
            // 0: Teal & Amber Fog (Harbor of Mist)
            {0xFF0F766E, 0xFF312E81, 0xFF701A75, 0xFF92400E},
            // 1: Indigo & Dune Gold (Far Shore)
            {0xFF1E3A8A, 0xFF78350F, 0xFF3B0764, 0xFF115E59},
            // 2: Deep Space Violet & Cyan
            {0xFF4C1D95, 0xFF0E7490, 0xFF831843, 0xFF1E1B4B},
            // 3: Alpine Midnight & Warm Cabin
            {0xFF0C4A6E, 0xFF1E293B, 0xFF7C2D12, 0xFF312E81},
            // 4: Jade Sea & Pearl
            {0xFF065F46, 0xFF155E75, 0xFF3730A3, 0xFF134E4A},
            // 5: Hong Kong Neon Magenta & Cyan
            {0xFF86198F, 0xFF0369A1, 0xFF4C1D95, 0xFF9F1239},
            // 6: Deep Ocean Abyss
            {0xFF164E63, 0xFF1D4ED8, 0xFF0F766E, 0xFF312E81},
            // 7: Crimson & Storm Gold
            {0xFF7F1D1D, 0xFF78350F, 0xFF312E81, 0xFF4C0519}
        };
        if (seedText == null || seedText.isEmpty()) return palettes[0];
        int h = Math.abs(seedText.hashCode());
        return palettes[h % palettes.length];
    }

    /** Displays a clean theme-styled HUD notification toast suitable for 10-foot TV viewing. */
    @SuppressWarnings("deprecation")
    public static void toast(Context context, String message) {
        if (context == null || message == null || message.isEmpty()) return;
        LumaTheme t = resolve(context);
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        int padH = px(context, 30);
        int padV = px(context, 16);
        box.setPadding(padH, padV, padH, padV);

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(pxf(context, t.isAurora() ? 999 : (t.isMonolith() ? 2 : 16)));
        bg.setColor(t.isMonolith() ? 0xF2181816 : (t.isAurora() ? 0xEB13162B : 0xEB141418));
        bg.setStroke(Math.max(1, px(context, 1.5f)), t.isMonolith() ? t.accent : (t.isAurora() ? 0x66818CF8 : 0x38FFFFFF));
        box.setBackground(bg);

        TextView dot = new TextView(context);
        dot.setText("●");
        applyTextPx(dot, context, 18);
        dot.setTextColor(t.accent);
        dot.setPadding(0, 0, px(context, 14), 0);
        box.addView(dot);

        TextView tv = new TextView(context);
        tv.setText(message);
        applyTextPx(tv, context, 25);
        tv.setTypeface(TYPE_MEDIUM);
        tv.setTextColor(t.textPrimary);
        box.addView(tv);

        Toast toast = new Toast(context.getApplicationContext());
        toast.setDuration(Toast.LENGTH_SHORT);
        toast.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, px(context, 72));
        toast.setView(box);
        toast.show();
    }

    /** Configures edge-to-edge immersive fullscreen TV flags on an Activity window. */
    @SuppressWarnings("deprecation")
    public static void configureWindow(Activity activity) {
        if (activity.getWindow() == null) return;
        activity.getWindow().getDecorView().setSystemUiVisibility(
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                        | android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    public static FrameLayout.LayoutParams frameParams(int w, int h, int gravity) {
        return new FrameLayout.LayoutParams(w, h, gravity);
    }
}

package dev.luma.tv.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * High-framerate D-pad focusable container implementing distinct 10-foot focus physics
 * for all three Luma themes:
 * - OBSIDIAN: 1.05x parallax lift + diagonal specular sheen + 2px pure-white rim (or pure-white button inversion).
 * - MONOLITH: Crisp 140ms mechanical snap + Warm Ivory #ECEAE4 inversion + 6px Signal Orange #FF4F1A bar.
 * - AURORA:   1.05x levitation + ambient radial outer halo + 2.2px cyan-indigo-magenta gradient border.
 */
public final class TvFocusFrame extends FrameLayout {

    public enum Style {
        /** Media or source card (artwork/glass surface, rim/glow/inversion on focus) */
        CARD,
        /** Action button or pill (inverts on Obsidian & Monolith, glowing gradient fill on Aurora) */
        BUTTON,
        /** List row (e.g. episode row, directory item, settings track row) */
        ROW
    }

    public interface FocusObserver {
        void onFocused(TvFocusFrame frame, boolean hasFocus);
    }

    private static final class BoundText {
        final TextView view;
        final int normalColor;
        final int invertedColor;

        BoundText(TextView view, int normalColor, int invertedColor) {
            this.view = view;
            this.normalColor = normalColor;
            this.invertedColor = invertedColor;
        }
    }

    private static final class BoundIcon {
        final LumaIcons.IconDrawable drawable;
        final ImageView holder;
        final int normalColor;
        final int invertedColor;

        BoundIcon(ImageView holder, LumaIcons.IconDrawable drawable, int normalColor, int invertedColor) {
            this.holder = holder;
            this.drawable = drawable;
            this.normalColor = normalColor;
            this.invertedColor = invertedColor;
        }
    }

    private LumaTheme theme;
    private final Style style;
    private float radiusPx;
    private int restingFill;
    private int restingStroke;
    private boolean primaryAction = false;
    private boolean selectedState = false;
    private String paletteSeed = "";
    private FocusObserver observer;

    private final List<BoundText> boundTexts = new ArrayList<>(4);
    private final List<BoundIcon> boundIcons = new ArrayList<>(2);

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint accentBarPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path clipPath = new Path();
    private Shader cachedHaloShader;
    private Shader cachedSheenShader;
    private Shader cachedAuroraBorderShader;
    private Shader cachedAuroraFillFocused;
    private Shader cachedAuroraFillRest;
    private String cachedHaloSeed = null;

    public TvFocusFrame(Context context, LumaTheme theme, Style style, float radius1080) {
        super(context);
        this.theme = theme;
        this.style = style;
        this.radiusPx = LumaTheme.pxf(context, radius1080);
        this.restingFill = theme.surface;
        this.restingStroke = theme.surfaceBorder;

        setWillNotDraw(false);
        setFocusable(true);
        setFocusableInTouchMode(false);
        setClickable(true);
        setClipChildren(true);
        setClipToPadding(false);

        strokePaint.setStyle(Paint.Style.STROKE);
        accentBarPaint.setStyle(Paint.Style.FILL);
    }

    public void setSurfaceColors(int restingFill, int restingStroke) {
        this.restingFill = restingFill;
        this.restingStroke = restingStroke;
        invalidate();
    }

    public void setPrimaryAction(boolean primary) {
        this.primaryAction = primary;
        invalidate();
    }

    public void setSelectedState(boolean selected) {
        this.selectedState = selected;
        invalidate();
    }

    public void setPaletteSeed(String seed) {
        this.paletteSeed = seed == null ? "" : seed;
        this.cachedHaloShader = null;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        cachedSheenShader = new LinearGradient(
                0, 0, w * 0.65f, h * 0.55f,
                new int[] {0x2EFFFFFF, 0x0AFFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.45f, 1f},
                Shader.TileMode.CLAMP);
        cachedAuroraBorderShader = new LinearGradient(
                0, 0, w, h,
                new int[] {0xFF5EEAD4, 0xFF818CF8, 0xFFE879F9},
                new float[] {0f, 0.5f, 1f},
                Shader.TileMode.CLAMP);
        cachedAuroraFillFocused = new LinearGradient(
                0, 0, w, 0,
                new int[] {0x6E5EEAD4, 0x6E818CF8, 0x6EE879F9},
                new float[] {0f, 0.5f, 1f},
                Shader.TileMode.CLAMP);
        cachedAuroraFillRest = new LinearGradient(
                0, 0, w, 0,
                new int[] {0x425EEAD4, 0x42818CF8, 0x42E879F9},
                new float[] {0f, 0.5f, 1f},
                Shader.TileMode.CLAMP);
        cachedHaloShader = null;
    }

    public void setFocusObserver(FocusObserver observer) {
        this.observer = observer;
    }

    public void bindText(TextView tv, int normalColor) {
        int inv = theme.isMonolith()
                ? (normalColor == theme.textPrimary ? 0xFF0D0D0D : 0xFF4A4843)
                : (normalColor == theme.textPrimary ? 0xFF08080A : 0xFF3F3F46);
        boundTexts.add(new BoundText(tv, normalColor, inv));
        tv.setTextColor(normalColor);
    }

    public void bindIcon(ImageView iv, LumaIcons.IconDrawable icon, int normalColor) {
        int inv = theme.isMonolith() ? 0xFF0D0D0D : 0xFF08080A;
        boundIcons.add(new BoundIcon(iv, icon, normalColor, inv));
        icon.setColor(normalColor);
    }

    private boolean invertsChildrenOnFocus() {
        if (theme.isMonolith()) {
            // In Monolith, buttons and rows invert to warm ivory #ECEAE4; artwork cards keep dark body + orange bar
            return style == Style.BUTTON || style == Style.ROW;
        }
        if (theme.isObsidian()) {
            return style == Style.BUTTON;
        }
        return false;
    }

    @Override
    protected void onFocusChanged(boolean gainFocus, int direction, android.graphics.Rect previouslyFocusedRect) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
        applyFocusVisuals(gainFocus, true);
        if (observer != null) observer.onFocused(this, gainFocus);
    }

    public void applyFocusVisuals(boolean focused, boolean animate) {
        boolean invert = focused && invertsChildrenOnFocus();
        for (BoundText bt : boundTexts) {
            bt.view.setTextColor(invert ? bt.invertedColor : bt.normalColor);
        }
        for (BoundIcon bi : boundIcons) {
            bi.drawable.setColor(invert ? bi.invertedColor : bi.normalColor);
            bi.holder.invalidate();
        }

        float targetScale = 1f;
        float targetTx = 0f;
        float targetTy = 0f;
        float targetZ = focused ? LumaTheme.pxf(getContext(), 16f) : 0f;
        long dur = 200L;

        if (theme.isMonolith()) {
            dur = 140L;
            if (focused) {
                if (style == Style.ROW) targetTx = LumaTheme.pxf(getContext(), 6f);
                else if (style == Style.CARD) targetTy = -LumaTheme.pxf(getContext(), 4f);
            }
        } else if (theme.isAurora()) {
            dur = 230L;
            if (focused) {
                targetScale = style == Style.CARD ? 1.048f : (style == Style.ROW ? 1.018f : 1.04f);
            }
        } else {
            // OBSIDIAN
            dur = 210L;
            if (focused) {
                targetScale = style == Style.CARD ? 1.052f : (style == Style.ROW ? 1.018f : 1.038f);
            }
        }

        animate().cancel();
        if (animate) {
            animate()
                    .scaleX(targetScale)
                    .scaleY(targetScale)
                    .translationX(targetTx)
                    .translationY(targetTy)
                    .translationZ(targetZ)
                    .setDuration(dur)
                    .setInterpolator(new DecelerateInterpolator(1.7f))
                    .start();
        } else {
            setScaleX(targetScale);
            setScaleY(targetScale);
            setTranslationX(targetTx);
            setTranslationY(targetTy);
            setTranslationZ(targetZ);
        }
        invalidate();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            super.dispatchDraw(canvas);
            return;
        }
        boolean focused = isFocused();
        rect.set(0, 0, w, h);

        // 1. Aurora ambient glow halo behind surface when focused
        if (focused && theme.isAurora()) {
            if (cachedHaloShader == null || !paletteSeed.equals(cachedHaloSeed)) {
                int[] pal = LumaTheme.auroraPaletteFor(paletteSeed);
                int glowRgb = pal[0];
                cachedHaloShader = new RadialGradient(
                        w * 0.5f, h * 0.5f, Math.max(w, h) * 0.68f,
                        (glowRgb & 0x00FFFFFF) | 0x55000000,
                        glowRgb & 0x00FFFFFF,
                        Shader.TileMode.CLAMP);
                cachedHaloSeed = paletteSeed;
            }
            haloPaint.setShader(cachedHaloShader);
            canvas.drawRoundRect(rect, radiusPx, radiusPx, haloPaint);
        }

        // 2. Surface background fill
        fillPaint.setShader(null);
        if (focused && invertsChildrenOnFocus()) {
            fillPaint.setColor(theme.focusFillInvert);
            canvas.drawRoundRect(rect, radiusPx, radiusPx, fillPaint);
        } else if (theme.isAurora() && (primaryAction || (focused && style == Style.BUTTON))) {
            fillPaint.setShader(focused ? cachedAuroraFillFocused : cachedAuroraFillRest);
            canvas.drawRoundRect(rect, radiusPx, radiusPx, fillPaint);
        } else if (focused && style == Style.ROW && !theme.isMonolith()) {
            fillPaint.setColor(theme.isAurora() ? 0x28FFFFFF : 0x26FFFFFF);
            canvas.drawRoundRect(rect, radiusPx, radiusPx, fillPaint);
        } else if (selectedState) {
            fillPaint.setColor(theme.isMonolith() ? 0xFF22211E : 0x24FFFFFF);
            canvas.drawRoundRect(rect, radiusPx, radiusPx, fillPaint);
        } else if (restingFill != 0) {
            fillPaint.setColor(restingFill);
            canvas.drawRoundRect(rect, radiusPx, radiusPx, fillPaint);
        }

        // 3. Clip & draw children (artwork, labels, progress bars)
        int save = canvas.save();
        if (radiusPx > 0.5f) {
            clipPath.reset();
            clipPath.addRoundRect(rect, radiusPx, radiusPx, Path.Direction.CW);
            canvas.clipPath(clipPath);
        }
        super.dispatchDraw(canvas);

        // 4. Specular sheen / theme accent bars inside clipped bounds
        if (focused && theme.isObsidian() && style == Style.CARD) {
            sheenPaint.setShader(cachedSheenShader);
            canvas.drawRect(0, 0, w, h, sheenPaint);
        } else if (theme.isMonolith() && (focused || selectedState)) {
            accentBarPaint.setColor(theme.accent);
            float barW = LumaTheme.pxf(getContext(), focused ? 6f : 3f);
            if (style == Style.CARD) {
                canvas.drawRect(0, h - barW, w, h, accentBarPaint);
            } else {
                canvas.drawRect(0, 0, barW, h, accentBarPaint);
            }
        }
        canvas.restoreToCount(save);

        // 5. Crisp outer rim / focus border
        strokePaint.setShader(null);
        if (focused) {
            float sw = LumaTheme.pxf(getContext(), theme.isMonolith() ? 2.0f : 2.4f);
            strokePaint.setStrokeWidth(sw);
            float half = sw * 0.5f;
            rect.set(half, half, w - half, h - half);
            if (theme.isAurora()) {
                strokePaint.setShader(cachedAuroraBorderShader);
                canvas.drawRoundRect(rect, radiusPx, radiusPx, strokePaint);
            } else if (theme.isMonolith()) {
                if (style == Style.CARD) {
                    strokePaint.setColor(theme.accent);
                    canvas.drawRoundRect(rect, radiusPx, radiusPx, strokePaint);
                }
            } else {
                // OBSIDIAN pure white rim
                if (style != Style.BUTTON) {
                    strokePaint.setColor(0xF0FFFFFF);
                    canvas.drawRoundRect(rect, radiusPx, radiusPx, strokePaint);
                }
            }
        } else if (restingStroke != 0 || selectedState) {
            float sw = Math.max(1f, LumaTheme.pxf(getContext(), 1.2f));
            strokePaint.setStrokeWidth(sw);
            strokePaint.setColor(selectedState
                    ? (theme.isMonolith() ? theme.accent : (theme.isAurora() ? 0x88818CF8 : 0x66FFFFFF))
                    : restingStroke);
            float half = sw * 0.5f;
            rect.set(half, half, w - half, h - half);
            canvas.drawRoundRect(rect, radiusPx, radiusPx, strokePaint);
        }
    }
}

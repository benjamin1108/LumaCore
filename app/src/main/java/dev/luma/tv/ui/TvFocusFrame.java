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

/** Bright focus fill for controls and a theme-colored rim for media cards. */
public final class TvFocusFrame extends FrameLayout {

    public enum Style {
        /** Media or source card (artwork/glass surface, rim/glow/inversion on focus) */
        CARD,
        /** Action button or pill. */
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
        setSelected(selected);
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
        tv.setTextColor(isFocused() && invertsChildrenOnFocus() ? inv : normalColor);
    }

    public void bindIcon(ImageView iv, LumaIcons.IconDrawable icon, int normalColor) {
        int inv = theme.isMonolith() ? 0xFF0D0D0D : 0xFF08080A;
        // Transport controls replace the drawable in the same ImageView on each play/pause.
        for (int i = 0; i < boundIcons.size(); i++) {
            if (boundIcons.get(i).holder == iv) {
                boundIcons.remove(i);
                break;
            }
        }
        boundIcons.add(new BoundIcon(iv, icon, normalColor, inv));
        icon.setColor(isFocused() && invertsChildrenOnFocus() ? inv : normalColor);
    }

    private boolean invertsChildrenOnFocus() {
        return style == Style.BUTTON || style == Style.ROW;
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
        float targetTy = 0f;
        float targetZ = focused ? LumaTheme.pxf(getContext(), 16f) : 0f;
        long dur = 200L;

        if (theme.isMonolith()) {
            dur = 140L;
            if (focused && style == Style.CARD) targetTy = -LumaTheme.pxf(getContext(), 4f);
        } else if (theme.isAurora()) {
            dur = 230L;
            if (focused) {
                targetScale = style == Style.CARD ? 1.048f : (style == Style.ROW ? 1f : 1.04f);
            }
        } else {
            // OBSIDIAN
            dur = 210L;
            if (focused) {
                targetScale = style == Style.CARD ? 1.052f : (style == Style.ROW ? 1f : 1.038f);
            }
        }

        animate().cancel();
        if (animate) {
            animate()
                    .scaleX(targetScale)
                    .scaleY(targetScale)
                    .translationY(targetTy)
                    .translationZ(targetZ)
                    .setDuration(dur)
                    .setInterpolator(new DecelerateInterpolator(1.7f))
                    .start();
        } else {
            setScaleX(targetScale);
            setScaleY(targetScale);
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
        } else if (theme.isAurora() && primaryAction) {
            fillPaint.setShader(cachedAuroraFillRest);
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
        } else if (!focused && selectedState && style == Style.BUTTON) {
            accentBarPaint.setColor(theme.accent);
            float mark = Math.min(w * 0.45f, LumaTheme.pxf(getContext(), 42f));
            float inset = LumaTheme.pxf(getContext(), 4f);
            canvas.drawRoundRect((w - mark) / 2, h - inset * 2, (w + mark) / 2, h - inset, inset, inset, accentBarPaint);
        } else if (theme.isMonolith() && focused) {
            accentBarPaint.setColor(theme.accent);
            float barW = LumaTheme.pxf(getContext(), 6f);
            if (style == Style.CARD) {
                canvas.drawRect(0, h - barW, w, h, accentBarPaint);
            } else if (style == Style.ROW || radiusPx < h * 0.5f) {
                canvas.drawRect(0, 0, barW, h, accentBarPaint);
            }
        }
        canvas.restoreToCount(save);

        // 5. Crisp outer rim / focus border
        strokePaint.setShader(null);
        if (focused) {
            float sw = LumaTheme.pxf(getContext(), style == Style.CARD ? 4f : 2.4f);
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
        } else if (restingStroke != 0) {
            float sw = Math.max(1f, LumaTheme.pxf(getContext(), 1.2f));
            strokePaint.setStrokeWidth(sw);
            strokePaint.setColor(restingStroke);
            float half = sw * 0.5f;
            rect.set(half, half, w - half, h - half);
            canvas.drawRoundRect(rect, radiusPx, radiusPx, strokePaint);
        }
    }
}

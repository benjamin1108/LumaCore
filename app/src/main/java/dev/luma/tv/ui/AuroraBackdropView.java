package dev.luma.tv.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * Full-screen hardware-accelerated background canvas adapting to all 3 themes:
 * - OBSIDIAN: Pure OLED #000000 -> #08080B darkroom canvas.
 * - MONOLITH: Matte #0D0D0D architectural carbon with subtle Swiss 12-column hairline ticks.
 * - AURORA:   4 large ambient radial color orbs that smoothly cross-fade as D-pad focus moves.
 */
public final class AuroraBackdropView extends View {
    private LumaTheme theme;
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int[] currentColors = LumaTheme.auroraPaletteFor("雾港");
    private int[] startColors = currentColors.clone();
    private int[] targetColors = currentColors.clone();
    private ValueAnimator animator;
    private String lastSeed = "";

    public AuroraBackdropView(Context context, LumaTheme theme) {
        super(context);
        this.theme = theme;
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(1f);
    }

    public void setTheme(LumaTheme next) {
        this.theme = next;
        invalidate();
    }

    public void transitionToSeed(String seedText) {
        String key = seedText == null ? "" : seedText;
        if (key.equals(lastSeed)) return;
        lastSeed = key;
        int[] next = LumaTheme.auroraPaletteFor(key);
        if (!theme.isAurora()) {
            currentColors = next.clone();
            return;
        }
        if (animator != null) animator.cancel();
        startColors = currentColors.clone();
        targetColors = next.clone();
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(750L);
        animator.setInterpolator(new DecelerateInterpolator(1.6f));
        animator.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            for (int i = 0; i < 4; i++) {
                currentColors[i] = blendArgb(startColors[i], targetColors[i], f);
            }
            invalidate();
        });
        animator.start();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (theme.isObsidian()) {
            c.drawColor(0xFF000000);
            return;
        }

        if (theme.isMonolith()) {
            c.drawColor(theme.bgPrimary);
            gridPaint.setColor(0x08ECEAE4);
            float marginX = w * (96f / 1920f);
            float usableW = w - marginX * 2f;
            // Subtle 4-column Swiss architectural guide lines
            for (int col = 0; col <= 4; col++) {
                float x = marginX + (usableW * col / 4f);
                c.drawLine(x, 0, x, h, gridPaint);
            }
            return;
        }

        // AURORA theme: deep indigo base + 4 blended ambient orbs
        bgPaint.setShader(new LinearGradient(
                0, 0, 0, h,
                theme.bgPrimary, theme.bgSecondary,
                Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, bgPaint);

        drawOrb(c, w * 0.14f, h * 0.12f, w * 0.56f, currentColors[0], 0.48f);
        drawOrb(c, w * 0.86f, h * 0.18f, w * 0.52f, currentColors[1], 0.46f);
        drawOrb(c, w * 0.44f, h * 0.94f, w * 0.58f, currentColors[2], 0.36f);
        drawOrb(c, w * 0.84f, h * 0.86f, w * 0.42f, currentColors[3], 0.34f);
    }

    private void drawOrb(Canvas c, float cx, float cy, float radius, int rgb, float alphaFactor) {
        if (radius <= 1f) return;
        int a = Math.min(255, Math.max(0, Math.round(255f * alphaFactor)));
        int center = (rgb & 0x00FFFFFF) | (a << 24);
        int mid = (rgb & 0x00FFFFFF) | ((a / 3) << 24);
        int edge = (rgb & 0x00FFFFFF);
        orbPaint.setShader(new RadialGradient(
                cx, cy, radius,
                new int[] {center, mid, edge},
                new float[] {0f, 0.52f, 1f},
                Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, radius, orbPaint);
    }

    private static int blendArgb(int c1, int c2, float f) {
        int a = Math.round(Color.alpha(c1) + (Color.alpha(c2) - Color.alpha(c1)) * f);
        int r = Math.round(Color.red(c1) + (Color.red(c2) - Color.red(c1)) * f);
        int g = Math.round(Color.green(c1) + (Color.green(c2) - Color.green(c1)) * f);
        int b = Math.round(Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * f);
        return Color.argb(a, r, g, b);
    }
}

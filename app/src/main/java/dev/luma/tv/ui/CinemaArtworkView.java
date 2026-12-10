package dev.luma.tv.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * Procedural film-grade cinema key-art & poster canvas.
 * Deterministically renders 8 distinct atmospheric cinema scenes from any media title,
 * supporting Obsidian left-vignette hero scrims, Monolith desaturated Leica B&W viewfinder reticles,
 * and Aurora luminous grading.
 */
public final class CinemaArtworkView extends View {
    private String seedTitle = "流光";
    private LumaTheme theme;
    private boolean monochromeViewfinder = false;
    private boolean heroScrim = false;
    private float cornerRadiusPx = 0f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final Path shapePath = new Path();
    private final RectF bounds = new RectF();
    private final ColorMatrixColorFilter monoFilter;

    public CinemaArtworkView(Context context, LumaTheme theme) {
        super(context);
        this.theme = theme;
        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(0.08f);
        monoFilter = new ColorMatrixColorFilter(cm);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeCap(Paint.Cap.SQUARE);
    }

    public void configure(
            String seedTitle,
            LumaTheme theme,
            boolean monochromeViewfinder,
            boolean heroScrim,
            float cornerRadius1080) {
        this.seedTitle = seedTitle == null ? "" : seedTitle;
        this.theme = theme;
        this.monochromeViewfinder = monochromeViewfinder;
        this.heroScrim = heroScrim;
        this.cornerRadiusPx = LumaTheme.pxf(getContext(), cornerRadius1080);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        c.save();
        if (cornerRadiusPx > 0.5f) {
            bounds.set(0, 0, w, h);
            clipPath.reset();
            clipPath.addRoundRect(bounds, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW);
            c.clipPath(clipPath);
        }

        boolean desat = monochromeViewfinder || (theme != null && theme.isMonolith() && !heroScrim);
        paint.setColorFilter(desat ? monoFilter : null);
        glowPaint.setColorFilter(desat ? monoFilter : null);

        int scene = Math.abs(seedTitle.hashCode()) % 8;
        drawScene(c, w, h, scene);

        paint.setColorFilter(null);
        glowPaint.setColorFilter(null);

        if (heroScrim) {
            int base = theme != null ? theme.bgPrimary : 0xFF000000;
            int solid = (base & 0x00FFFFFF) | 0xF5000000;
            int mid = (base & 0x00FFFFFF) | 0xAA000000;
            int clear = (base & 0x00FFFFFF);
            // Left cinema scrim for title readability
            paint.setShader(new LinearGradient(
                    0, 0, w * 0.78f, 0,
                    new int[] {solid, mid, clear},
                    new float[] {0f, 0.52f, 1f},
                    Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, paint);
            // Bottom blend into rows
            paint.setShader(new LinearGradient(
                    0, h * 0.35f, 0, h,
                    new int[] {clear, mid, solid},
                    new float[] {0f, 0.65f, 1f},
                    Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, paint);
            // Top nav vignette
            paint.setShader(new LinearGradient(
                    0, 0, 0, h * 0.24f,
                    (base & 0x00FFFFFF) | 0xCC000000, clear,
                    Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h * 0.24f, paint);
        } else {
            // Card bottom gradient for crisp white title text
            paint.setShader(new LinearGradient(
                    0, h * 0.35f, 0, h,
                    new int[] {0x00000000, 0x8804050A, 0xE604050A},
                    new float[] {0f, 0.58f, 1f},
                    Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, paint);
        }

        if (monochromeViewfinder) {
            drawViewfinderReticles(c, w, h);
        }
        c.restore();
    }

    private void drawScene(Canvas c, float w, float h, int scene) {
        switch (scene) {
            case 0: // Foggy Neon Harbor at Night (雾港)
                fillLinear(c, w, h, 0xFF08131D, 0xFF132A38, 0xFF0B1117);
                drawGlow(c, w * 0.72f, h * 0.42f, h * 0.48f, 0xFF2DD4BF, 0.35f);
                drawGlow(c, w * 0.38f, h * 0.48f, h * 0.36f, 0xFFF59E0B, 0.40f);
                // Distant harbor crane & warehouses silhouette
                paint.setShader(null);
                paint.setColor(0xFF070C12);
                c.drawRect(0, h * 0.64f, w, h, paint);
                shapePath.reset();
                shapePath.moveTo(w * 0.62f, h * 0.64f);
                shapePath.lineTo(w * 0.66f, h * 0.24f);
                shapePath.lineTo(w * 0.84f, h * 0.16f);
                shapePath.lineTo(w * 0.68f, h * 0.32f);
                shapePath.lineTo(w * 0.72f, h * 0.64f);
                shapePath.close();
                c.drawPath(shapePath, paint);
                // Wet cobblestone neon reflections
                drawGlow(c, w * 0.38f, h * 0.80f, h * 0.26f, 0xFFF59E0B, 0.32f);
                drawGlow(c, w * 0.70f, h * 0.82f, h * 0.28f, 0xFF14B8A6, 0.28f);
                // Umbrella silhouette
                paint.setColor(0xFF05070B);
                RectF umb = new RectF(w * 0.56f, h * 0.44f, w * 0.72f, h * 0.56f);
                c.drawArc(umb, 180f, 180f, true, paint);
                c.drawRoundRect(new RectF(w * 0.618f, h * 0.50f, w * 0.662f, h * 0.78f), 8f, 8f, paint);
                break;

            case 1: // Desert Monolith at Dusk (远岸)
                fillLinear(c, w, h, 0xFF131D33, 0xFF3E3B52, 0xFF8C6249);
                drawGlow(c, w * 0.62f, h * 0.50f, h * 0.44f, 0xFFFDBA74, 0.38f);
                // Colossal monolith
                paint.setShader(null);
                paint.setColor(0xFF181A22);
                shapePath.reset();
                shapePath.moveTo(w * 0.58f, h * 0.58f);
                shapePath.lineTo(w * 0.61f, h * 0.22f);
                shapePath.lineTo(w * 0.71f, h * 0.21f);
                shapePath.lineTo(w * 0.74f, h * 0.58f);
                shapePath.close();
                c.drawPath(shapePath, paint);
                // Sweeping sand dunes
                paint.setShader(new LinearGradient(0, h * 0.54f, 0, h, 0xFF6B5344, 0xFF1C1613, Shader.TileMode.CLAMP));
                shapePath.reset();
                shapePath.moveTo(0, h * 0.56f);
                shapePath.cubicTo(w * 0.32f, h * 0.48f, w * 0.62f, h * 0.66f, w, h * 0.54f);
                shapePath.lineTo(w, h);
                shapePath.lineTo(0, h);
                shapePath.close();
                c.drawPath(shapePath, paint);
                break;

            case 2: // Deep Space Nebula Visor (深空回响)
                fillLinear(c, w, h, 0xFF05050D, 0xFF120D2B, 0xFF060712);
                drawGlow(c, w * 0.64f, h * 0.46f, h * 0.46f, 0xFF8B5CF6, 0.48f);
                drawGlow(c, w * 0.56f, h * 0.52f, h * 0.30f, 0xFF22D3EE, 0.36f);
                paint.setShader(null);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(2f, h * 0.012f));
                paint.setColor(0x55A78BFA);
                c.drawCircle(w * 0.64f, h * 0.48f, h * 0.30f, paint);
                paint.setStyle(Paint.Style.FILL);
                break;

            case 3: // Snowy Alpine Village & Single Warm Cabin Window (长夜将尽)
                fillLinear(c, w, h, 0xFF07111F, 0xFF132942, 0xFF1E3A5F);
                paint.setShader(null);
                paint.setColor(0xFF0C1A2E);
                shapePath.reset();
                shapePath.moveTo(0, h * 0.68f);
                shapePath.lineTo(w * 0.28f, h * 0.30f);
                shapePath.lineTo(w * 0.54f, h * 0.56f);
                shapePath.lineTo(w * 0.80f, h * 0.22f);
                shapePath.lineTo(w, h * 0.52f);
                shapePath.lineTo(w, h);
                shapePath.lineTo(0, h);
                shapePath.close();
                c.drawPath(shapePath, paint);
                // Warm lit cabin window
                drawGlow(c, w * 0.66f, h * 0.68f, h * 0.16f, 0xFFF59E0B, 0.65f);
                paint.setColor(0xFFFDE68A);
                c.drawRect(w * 0.654f, h * 0.672f, w * 0.668f, h * 0.688f, paint);
                break;

            case 4: // Misty Jade Karst Mountains & Dawn Sea (山海)
                fillLinear(c, w, h, 0xFF0A2224, 0xFF18484A, 0xFF0B1D21);
                drawGlow(c, w * 0.58f, h * 0.36f, h * 0.42f, 0xFF99F6E4, 0.30f);
                paint.setShader(null);
                paint.setColor(0x88113236);
                shapePath.reset();
                shapePath.moveTo(w * 0.15f, h * 0.66f);
                shapePath.quadTo(w * 0.30f, h * 0.22f, w * 0.45f, h * 0.66f);
                shapePath.quadTo(w * 0.64f, h * 0.16f, w * 0.82f, h * 0.66f);
                shapePath.lineTo(w, h * 0.66f);
                shapePath.lineTo(w, h);
                shapePath.lineTo(0, h);
                shapePath.close();
                c.drawPath(shapePath, paint);
                break;

            case 5: // 90s Neon Rooftop Magenta & Cyan (霓虹往事)
                fillLinear(c, w, h, 0xFF140720, 0xFF2E1042, 0xFF091526);
                drawGlow(c, w * 0.72f, h * 0.38f, h * 0.42f, 0xFFE879F9, 0.46f);
                drawGlow(c, w * 0.34f, h * 0.62f, h * 0.38f, 0xFF38BDF8, 0.38f);
                paint.setShader(null);
                paint.setColor(0xFF08070F);
                c.drawRect(w * 0.54f, h * 0.36f, w * 0.66f, h, paint);
                c.drawRect(w * 0.70f, h * 0.26f, w * 0.85f, h, paint);
                break;

            case 6: // Deep Ocean Volumetric Sunbeams & Horizon Ridge
                fillLinear(c, w, h, 0xFF061626, 0xFF0D2E47, 0xFF030912);
                drawGlow(c, w * 0.68f, h * 0.22f, h * 0.62f, 0xFF38BDF8, 0.36f);
                drawGlow(c, w * 0.52f, h * 0.54f, h * 0.44f, 0xFF14B8A6, 0.24f);
                // Diagonal volumetric light shafts
                paint.setShader(new LinearGradient(
                        w * 0.62f, 0, w * 0.42f, h * 0.85f,
                        0x30BAE6FD, 0x00030912, Shader.TileMode.CLAMP));
                shapePath.reset();
                shapePath.moveTo(w * 0.56f, 0);
                shapePath.lineTo(w * 0.76f, 0);
                shapePath.lineTo(w * 0.54f, h);
                shapePath.lineTo(w * 0.32f, h);
                shapePath.close();
                c.drawPath(shapePath, paint);
                // Distant dark sea cliff ridge
                paint.setShader(null);
                paint.setColor(0xFF050D18);
                shapePath.reset();
                shapePath.moveTo(0, h * 0.72f);
                shapePath.cubicTo(w * 0.28f, h * 0.64f, w * 0.58f, h * 0.78f, w, h * 0.60f);
                shapePath.lineTo(w, h);
                shapePath.lineTo(0, h);
                shapePath.close();
                c.drawPath(shapePath, paint);
                break;

            default: // Crimson Wheat & Storm Sky (第七日)
                fillLinear(c, w, h, 0xFF1C1917, 0xFF451A1A, 0xFF78350F);
                drawGlow(c, w * 0.64f, h * 0.42f, h * 0.42f, 0xFFEF4444, 0.38f);
                paint.setShader(new LinearGradient(0, h * 0.62f, 0, h, 0xFF92400E, 0xFF1C130B, Shader.TileMode.CLAMP));
                c.drawRect(0, h * 0.62f, w, h, paint);
                break;
        }
    }

    private void fillLinear(Canvas c, float w, float h, int top, int mid, int bot) {
        paint.setShader(new LinearGradient(
                0, 0, 0, h,
                new int[] {top, mid, bot},
                new float[] {0f, 0.56f, 1f},
                Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, paint);
    }

    private void drawGlow(Canvas c, float cx, float cy, float r, int rgb, float alpha) {
        if (r <= 1f) return;
        int a = Math.min(255, Math.round(255f * alpha));
        int center = (rgb & 0x00FFFFFF) | (a << 24);
        int clear = rgb & 0x00FFFFFF;
        glowPaint.setShader(new RadialGradient(cx, cy, r, center, clear, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r, glowPaint);
    }

    private void drawViewfinderReticles(Canvas c, float w, float h) {
        float pad = Math.min(w, h) * 0.055f;
        float arm = Math.min(w, h) * 0.055f;
        linePaint.setStrokeWidth(Math.max(1.5f, LumaTheme.pxf(getContext(), 2f)));
        linePaint.setColor(0xCCECEAE4);
        // Top-left
        c.drawLine(pad, pad, pad + arm, pad, linePaint);
        c.drawLine(pad, pad, pad, pad + arm, linePaint);
        // Top-right
        c.drawLine(w - pad - arm, pad, w - pad, pad, linePaint);
        c.drawLine(w - pad, pad, w - pad, pad + arm, linePaint);
        // Bottom-left
        c.drawLine(pad, h - pad, pad + arm, h - pad, linePaint);
        c.drawLine(pad, h - pad - arm, pad, h - pad, linePaint);
        // Bottom-right
        c.drawLine(w - pad - arm, h - pad, w - pad, h - pad, linePaint);
        c.drawLine(w - pad, h - pad - arm, w - pad, h - pad, linePaint);

        // Subtle outer 1px frame
        linePaint.setColor(0x33ECEAE4);
        c.drawRect(1f, 1f, w - 1f, h - 1f, linePaint);
    }
}

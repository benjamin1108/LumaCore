package dev.luma.tv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ComposeShader;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;
import dev.luma.tv.ui.LumaTheme;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** A locally captured movie frame, or abstract light on the underlying theme when a frame is unavailable. */
final class HomeArtworkView extends View {
    private static final ExecutorService DISK = Executors.newSingleThreadExecutor();
    private static final int[][] LIGHTS = {
            {0xFF335C73, 0xFFF4B46E}, {0xFF704952, 0xFFD99E88},
            {0xFF445078, 0xFF9CBAF2}, {0xFF34615F, 0xFF8DD5BC},
            {0xFF625274, 0xFFC1A9EC}, {0xFF674840, 0xFFFFAB74}
    };

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final JSONObject row;
    private final boolean wide;
    private final float lightX;
    private final float lightY;
    private final float angle;
    private final Shader haze;
    private final Shader beam;
    private final Shader highlight;
    private Bitmap frame;
    private Shader image;
    private Shader cardShade;
    private volatile int loadGeneration;

    HomeArtworkView(Context context, LumaTheme theme, String title, JSONObject row, boolean wide) {
        super(context);
        this.row = row;
        this.wide = wide;
        int seed = title.hashCode();
        int[] colors = LIGHTS[(seed & Integer.MAX_VALUE) % LIGHTS.length];
        int shadow = colors[0];
        int light = colors[1];
        if (theme.isMonolith()) {
            shadow = blend(shadow, 0xFF4A4541, 0.28f);
            light = blend(light, 0xFFF2C390, 0.23f);
        } else if (theme.isObsidian()) {
            shadow = blend(shadow, 0xFF31394A, 0.48f);
            light = blend(light, 0xFFBDCAD6, 0.36f);
        } else {
            int[] palette = LumaTheme.auroraPaletteFor(title);
            shadow = blend(shadow, palette[0], 0.48f);
            light = blend(light, theme.accentTertiary, 0.20f);
        }
        lightX = 0.69f + ((seed >>> 8) & 31) / 190f;
        lightY = 0.28f + ((seed >>> 13) & 31) / 95f;
        angle = -12f - ((seed >>> 18) & 15);
        haze = glow(shadow, wide ? 236 : 192);
        beam = glow(light, wide ? 170 : 110);
        highlight = glow(blend(light, 0xFFFFE6C2, 0.35f), wide ? 162 : 80);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    private static int blend(int from, int to, float amount) {
        return Color.rgb(Math.round(Color.red(from) * (1 - amount) + Color.red(to) * amount),
                Math.round(Color.green(from) * (1 - amount) + Color.green(to) * amount),
                Math.round(Color.blue(from) * (1 - amount) + Color.blue(to) * amount));
    }

    private static Shader glow(int color, int alpha) {
        int rgb = color & 0x00FFFFFF;
        return new RadialGradient(0, 0, 1, new int[]{(alpha << 24) | rgb, ((alpha / 2) << 24) | rgb, rgb},
                new float[]{0f, 0.38f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (row == null) return;
        int generation = ++loadGeneration;
        Context app = getContext().getApplicationContext();
        DISK.execute(() -> {
            if (generation != loadGeneration) return;
            Bitmap still = WatchArtwork.load(app, row);
            if (still == null) return;
            // The history grid can keep forty cards attached. Retain the larger decode only for the hero.
            int thumbWidth = Math.min(480, still.getWidth());
            Bitmap display = !wide && thumbWidth < still.getWidth()
                    ? Bitmap.createScaledBitmap(still, thumbWidth,
                            Math.max(1, Math.round((float) thumbWidth * still.getHeight() / still.getWidth())), true)
                    : still;
            LumaApp.runMain(() -> {
                if (generation != loadGeneration || !isAttachedToWindow()) return;
                frame = display;
                updateShaders();
                invalidate();
            });
        });
    }

    @Override protected void onDetachedFromWindow() {
        loadGeneration++;
        frame = null;
        image = null;
        paint.setShader(null);
        super.onDetachedFromWindow();
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        updateShaders();
    }

    private void updateShaders() {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (!wide) {
            cardShade = new LinearGradient(0, 0, 0, h, new int[]{0x4405090C, 0x1805090C, 0xAD05090C},
                    new float[]{0, 0.50f, 1}, Shader.TileMode.CLAMP);
        }
        if (frame == null) return;
        float left = w * (wide ? 0.32f : 0.18f);
        float scale = Math.max((w - left) / frame.getWidth(), h / frame.getHeight());
        Matrix crop = new Matrix();
        crop.setScale(scale, scale);
        crop.postTranslate(left + (w - left - frame.getWidth() * scale) / 2f,
                (h - frame.getHeight() * scale) / 2f);
        BitmapShader photo = new BitmapShader(frame, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        photo.setLocalMatrix(crop);
        Shader fade = new LinearGradient(0, 0, w, 0,
                wide ? new int[]{0, 0, 0x3D000000, Color.BLACK, Color.BLACK}
                        : new int[]{0, 0, 0x30000000, 0xAC000000, 0xDF000000},
                wide ? new float[]{0, 0.32f, 0.46f, 0.69f, 1}
                        : new float[]{0, 0.18f, 0.37f, 0.72f, 1}, Shader.TileMode.CLAMP);
        image = new ComposeShader(photo, fade, PorterDuff.Mode.DST_IN);
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        if (image == null) {
            wash(canvas, haze, w * 0.73f, h * 0.46f, w * 0.41f, h * 0.72f, 0);
            wash(canvas, beam, w * lightX, h * lightY, w * 0.26f, h * 0.31f, angle);
            wash(canvas, haze, w * 0.87f, h * 0.72f, w * 0.20f, h * 0.30f, angle);
            wash(canvas, highlight, w * (lightX + 0.035f), h * lightY,
                    w * (wide ? 0.19f : 0.23f), h * 0.075f, angle);
        } else {
            paint.setShader(image);
            canvas.drawRect(0, 0, w, h, paint);
        }
        if (!wide && cardShade != null) {
            paint.setShader(cardShade);
            canvas.drawRect(0, 0, w, h, paint);
        }
    }

    private void wash(Canvas canvas, Shader shader, float x, float y, float rx, float ry, float degrees) {
        int save = canvas.save();
        canvas.translate(x, y);
        canvas.rotate(degrees);
        canvas.scale(rx, ry);
        paint.setShader(shader);
        canvas.drawCircle(0, 0, 1, paint);
        canvas.restoreToCount(save);
    }
}

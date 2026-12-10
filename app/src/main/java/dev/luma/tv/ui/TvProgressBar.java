package dev.luma.tv.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/** Theme-native inline progress bar (white on Obsidian, Signal Orange on Monolith, tri-gradient on Aurora). */
public final class TvProgressBar extends View {
    private LumaTheme theme;
    private float ratio = 0f;
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rf = new RectF();

    public TvProgressBar(Context context, LumaTheme theme) {
        super(context);
        this.theme = theme;
    }

    public void setTheme(LumaTheme theme) {
        this.theme = theme;
        invalidate();
    }

    public void setRatio(float ratio) {
        this.ratio = Math.max(0f, Math.min(1f, ratio));
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float r = theme.isMonolith() ? 0f : h * 0.5f;
        trackPaint.setColor(theme.isMonolith() ? 0x38ECEAE4 : 0x33FFFFFF);
        rf.set(0, 0, w, h);
        c.drawRoundRect(rf, r, r, trackPaint);

        if (ratio <= 0.002f) return;
        float fw = Math.max(h, w * ratio);
        fillPaint.setShader(null);
        if (theme.isAurora()) {
            fillPaint.setShader(new LinearGradient(
                    0, 0, fw, 0,
                    new int[] {0xFF5EEAD4, 0xFF818CF8, 0xFFE879F9},
                    new float[] {0f, 0.52f, 1f},
                    Shader.TileMode.CLAMP));
        } else if (theme.isMonolith()) {
            fillPaint.setColor(theme.accent);
        } else {
            fillPaint.setColor(0xFFFFFFFF);
        }
        rf.set(0, 0, Math.min(w, fw), h);
        c.drawRoundRect(rf, r, r, fillPaint);
    }
}

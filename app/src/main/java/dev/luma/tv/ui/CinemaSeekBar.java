package dev.luma.tv.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.KeyEvent;
import android.view.View;
import dev.luma.tv.CoreBridge;

/**
 * Custom 10-foot D-pad focusable 4K timeline scrubber with buffered segment visualization,
 * floating scrub timecode + delta bubble, chapter ticks, and theme-native aesthetics.
 */
public final class CinemaSeekBar extends View {

    public interface SeekListener {
        void onScrubChanged(long targetPositionMs, boolean fromUser);
        void onScrubCommitted(long targetPositionMs);
    }

    private LumaTheme theme;
    private long durationMs = 0L;
    private long positionMs = 0L;
    private long bufferedMs = 0L;
    private long scrubPosMs = -1L;
    private int stepSec = 10;
    private SeekListener listener;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bufferPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint progressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bubblePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bubbleStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rf = new RectF();

    public CinemaSeekBar(Context context, LumaTheme theme) {
        super(context);
        this.theme = theme;
        setFocusable(true);
        setFocusableInTouchMode(false);
        setClickable(true);
        bubbleStroke.setStyle(Paint.Style.STROKE);
        textPaint.setTypeface(LumaTheme.TYPE_MEDIUM);
        textPaint.setFontFeatureSettings("tnum");
        textPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setTheme(LumaTheme theme) {
        this.theme = theme;
        invalidate();
    }

    public void setStepSec(int sec) {
        this.stepSec = Math.max(5, sec);
    }

    public void setSeekListener(SeekListener listener) {
        this.listener = listener;
    }

    public void updateTimeline(long positionMs, long bufferedMs, long durationMs) {
        this.durationMs = Math.max(0L, durationMs);
        this.positionMs = Math.max(0L, Math.min(this.durationMs > 0 ? this.durationMs : Long.MAX_VALUE, positionMs));
        this.bufferedMs = Math.max(this.positionMs, bufferedMs);
        invalidate();
    }

    public boolean isScrubbing() {
        return scrubPosMs >= 0L;
    }

    public void cancelScrub() {
        if (scrubPosMs >= 0L) {
            scrubPosMs = -1L;
            invalidate();
        }
    }

    @Override
    protected void onFocusChanged(boolean gainFocus, int direction, android.graphics.Rect previouslyFocusedRect) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
        if (!gainFocus && scrubPosMs >= 0L) {
            scrubPosMs = -1L;
        }
        invalidate();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (durationMs > 0) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                long base = scrubPosMs >= 0 ? scrubPosMs : positionMs;
                int repeat = event.getRepeatCount();
                long mul = repeat > 14 ? 6L : (repeat > 6 ? 3L : 1L);
                long delta = stepSec * 1000L * mul * (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1L : -1L);
                scrubPosMs = Math.max(0L, Math.min(durationMs, base + delta));
                if (listener != null) listener.onScrubChanged(scrubPosMs, true);
                invalidate();
                return true;
            }
            if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)
                    && scrubPosMs >= 0L) {
                long target = scrubPosMs;
                scrubPosMs = -1L;
                positionMs = target;
                if (listener != null) listener.onScrubCommitted(target);
                invalidate();
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if ((keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
                && scrubPosMs >= 0L) {
            // Auto-commit scrub smoothly when user releases D-pad Left/Right!
            long target = scrubPosMs;
            scrubPosMs = -1L;
            positionMs = target;
            if (listener != null) listener.onScrubCommitted(target);
            invalidate();
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        boolean focused = isFocused();
        float padX = LumaTheme.pxf(getContext(), 18f);
        float barLeft = padX;
        float barRight = w - padX;
        float barW = Math.max(1f, barRight - barLeft);
        float barY = h - LumaTheme.pxf(getContext(), 22f);
        float trackH = LumaTheme.pxf(getContext(), focused ? (theme.isMonolith() ? 8f : 10f) : 6f);
        float r = theme.isMonolith() ? 0f : trackH * 0.5f;

        // 1. Base track
        trackPaint.setColor(theme.isMonolith() ? 0x38ECEAE4 : 0x34FFFFFF);
        rf.set(barLeft, barY - trackH * 0.5f, barRight, barY + trackH * 0.5f);
        c.drawRoundRect(rf, r, r, trackPaint);

        long activePos = scrubPosMs >= 0L ? scrubPosMs : positionMs;
        float posRatio = durationMs > 0 ? Math.min(1f, (float) activePos / (float) durationMs) : 0f;
        float bufRatio = durationMs > 0 ? Math.min(1f, (float) bufferedMs / (float) durationMs) : 0f;

        // 2. Buffered segment
        if (bufRatio > 0.002f) {
            bufferPaint.setColor(theme.isMonolith() ? 0x66ECEAE4 : 0x58FFFFFF);
            rf.set(barLeft, barY - trackH * 0.5f, barLeft + barW * bufRatio, barY + trackH * 0.5f);
            c.drawRoundRect(rf, r, r, bufferPaint);
        }

        // 3. Active progress fill
        float headX = barLeft + barW * posRatio;
        progressPaint.setShader(null);
        if (theme.isAurora()) {
            progressPaint.setShader(new LinearGradient(
                    barLeft, 0, Math.max(barLeft + 20f, headX), 0,
                    new int[] {0xFF5EEAD4, 0xFF818CF8, 0xFFE879F9},
                    new float[] {0f, 0.52f, 1f},
                    Shader.TileMode.CLAMP));
        } else if (theme.isMonolith()) {
            progressPaint.setColor(theme.accent);
        } else {
            progressPaint.setColor(0xFFFFFFFF);
        }
        if (posRatio > 0.001f) {
            rf.set(barLeft, barY - trackH * 0.5f, headX, barY + trackH * 0.5f);
            c.drawRoundRect(rf, r, r, progressPaint);
        }

        // Subtle 25% / 50% / 75% chapter ticks
        trackPaint.setColor(0x55000000);
        float tickW = Math.max(1.5f, LumaTheme.pxf(getContext(), 2f));
        for (int q = 1; q <= 3; q++) {
            float tx = barLeft + barW * (q * 0.25f);
            c.drawRect(tx - tickW * 0.5f, barY - trackH * 0.5f, tx + tickW * 0.5f, barY + trackH * 0.5f, trackPaint);
        }

        // 4. Playhead knob / Monolith vertical crosshair
        if (theme.isMonolith()) {
            knobPaint.setShader(null);
            knobPaint.setColor(focused ? theme.accent : theme.textPrimary);
            float cw = LumaTheme.pxf(getContext(), focused ? 5f : 3f);
            float ch = LumaTheme.pxf(getContext(), focused ? 28f : 18f);
            c.drawRect(headX - cw * 0.5f, barY - ch * 0.5f, headX + cw * 0.5f, barY + ch * 0.5f, knobPaint);
        } else {
            if (focused && theme.isAurora()) {
                float haloR = LumaTheme.pxf(getContext(), 28f);
                knobPaint.setShader(new RadialGradient(
                        headX, barY, haloR,
                        0x88E879F9, 0x00E879F9,
                        Shader.TileMode.CLAMP));
                c.drawCircle(headX, barY, haloR, knobPaint);
            }
            knobPaint.setShader(null);
            knobPaint.setColor(0xFFFFFFFF);
            float kr = LumaTheme.pxf(getContext(), focused ? 12.5f : 7f);
            c.drawCircle(headX, barY, kr, knobPaint);
        }

        // 5. Floating timecode preview bubble when focused or scrubbing
        if ((focused || scrubPosMs >= 0L) && durationMs > 0) {
            String timeLabel = CoreBridge.formatTime(activePos);
            if (scrubPosMs >= 0L) {
                long diffSec = (scrubPosMs - positionMs) / 1000L;
                if (diffSec != 0) {
                    timeLabel += (diffSec > 0 ? "  +" : "  -") + CoreBridge.formatTime(Math.abs(diffSec) * 1000L);
                }
            }
            textPaint.setTextSize(LumaTheme.pxf(getContext(), 22f));
            float tw = textPaint.measureText(timeLabel);
            float bw = tw + LumaTheme.pxf(getContext(), 34f);
            float bh = LumaTheme.pxf(getContext(), 42f);
            float bx = Math.max(barLeft, Math.min(barRight - bw, headX - bw * 0.5f));
            float by = barY - LumaTheme.pxf(getContext(), 64f);
            float br = theme.isMonolith() ? LumaTheme.pxf(getContext(), 2f) : LumaTheme.pxf(getContext(), 12f);

            rf.set(bx, by, bx + bw, by + bh);
            bubblePaint.setColor(theme.isMonolith() ? theme.focusFillInvert : (theme.isAurora() ? 0xEE141830 : 0xEE18181C));
            c.drawRoundRect(rf, br, br, bubblePaint);
            bubbleStroke.setStrokeWidth(Math.max(1f, LumaTheme.pxf(getContext(), 1.4f)));
            bubbleStroke.setColor(theme.isMonolith() ? theme.accent : (theme.isAurora() ? 0x99818CF8 : 0x55FFFFFF));
            c.drawRoundRect(rf, br, br, bubbleStroke);

            textPaint.setColor(theme.isMonolith() ? 0xFF0D0D0D : 0xFFFFFFFF);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float ty = by + (bh - (fm.bottom - fm.top)) * 0.5f - fm.top;
            c.drawText(timeLabel, bx + bw * 0.5f, ty, textPaint);
        }
    }
}

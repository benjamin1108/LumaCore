package dev.luma.tv.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import dev.luma.tv.CoreBridge;

/** One non-focusable seek preview, reused throughout a key repeat sequence. */
public final class SeekFeedback extends LinearLayout {
    private final TextView change, target, total;
    private final LumaIcons.IconDrawable forward, rewind;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int accent;
    private float progress;
    private final Runnable fade = () -> animate().alpha(0f).setDuration(150)
            .withEndAction(() -> setVisibility(GONE)).start();

    public SeekFeedback(Context context) {
        super(context);
        LumaTheme theme = LumaTheme.resolve(context);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER);
        setBackground(TvNotice.surface(context, theme));
        setPadding(px(28), px(17), px(28), px(29));
        setWillNotDraw(false);
        setVisibility(GONE);
        accent = theme.isAurora() ? 0xFF99F6E4 : 0xFFF5F4F1;
        forward = LumaIcons.get(LumaIcons.FAST_FORWARD, accent);
        rewind = LumaIcons.get(LumaIcons.REWIND, accent);
        forward.setBounds(0, 0, px(30), px(30));
        rewind.setBounds(0, 0, px(30), px(30));
        change = label(24, accent);
        change.setCompoundDrawablePadding(px(9));
        change.setMinWidth(px(134));
        target = label(31, 0xFFFFFFFF);
        target.setTypeface(LumaTheme.TYPE_BOLD);
        total = label(22, 0xBAFFFFFF);
    }

    private int px(int design) { return LumaTheme.px(getContext(), design); }
    private TextView label(int size, int color) {
        TextView text = new TextView(getContext());
        text.setSingleLine(true);
        text.setTextColor(color);
        text.setTypeface(LumaTheme.TYPE_MEDIUM);
        LumaTheme.applyTextPx(text, getContext(), size);
        LumaTheme.applyTabularNums(text);
        addView(text);
        return text;
    }

    static String delta(long seconds) {
        long s = Math.abs(seconds);
        return (seconds < 0 ? "−" : "+") + (s < 60 ? s + " 秒" : CoreBridge.formatTime(s * 1000L));
    }

    public void preview(long originMs, long targetMs, long durationMs) {
        removeCallbacks(fade);
        animate().cancel();
        change.setCompoundDrawables(targetMs < originMs ? rewind : forward, null, null, null);
        change.setText(delta(Math.round((targetMs - originMs) / 1000.0)));
        target.setText(CoreBridge.formatTime(targetMs));
        total.setText("  /  " + CoreBridge.formatTime(durationMs));
        progress = targetMs / (float) durationMs;
        invalidate();
        if (getVisibility() != VISIBLE) {
            setAlpha(0f);
            setVisibility(VISIBLE);
            animate().alpha(1f).setDuration(90).start();
        } else setAlpha(1f);
    }

    public void committed() { postDelayed(fade, 420); }

    public void dismiss() {
        removeCallbacks(fade);
        animate().cancel();
        setVisibility(GONE);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float l = getPaddingLeft(), r = getWidth() - getPaddingRight(), y = getHeight() - px(16);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeWidth(px(4));
        line.setColor(0x45FFFFFF);
        canvas.drawLine(l, y, r, y, line);
        line.setColor(accent);
        canvas.drawLine(l, y, l + (r - l) * progress, y, line);
    }
}

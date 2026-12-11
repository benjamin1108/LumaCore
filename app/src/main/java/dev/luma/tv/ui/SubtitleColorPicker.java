package dev.luma.tv.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.Locale;

/** A remote-friendly HSV editor. The caller's preference changes only when the user saves. */
public final class SubtitleColorPicker {
    public interface OnApply { void accept(int color); }

    private final Activity activity;
    private final LumaTheme theme;
    private final float[] hsv = new float[3];
    private final SeekBar[] sliders = new SeekBar[3];
    private final TextView[] values = new TextView[3];
    private final TextView sample;
    private final TextView hex;
    private final Spectrum spectrum;

    public static void show(Activity activity, String title, int currentColor, OnApply onApply) {
        show(activity, title, currentColor, onApply, null);
    }

    public static void show(Activity activity, String title, int currentColor, OnApply onApply, Runnable onDismiss) {
        if (!activity.isFinishing() && !activity.isDestroyed()) {
            new SubtitleColorPicker(activity, title, currentColor, onApply, onDismiss);
        }
    }

    private SubtitleColorPicker(Activity activity, String title, int currentColor, OnApply onApply, Runnable onDismiss) {
        this.activity = activity;
        theme = LumaTheme.resolve(activity);
        Color.colorToHSV(currentColor, hsv);
        Dialog dialog = TvDialogs.createBaseDialog(activity);
        if (onDismiss != null) dialog.setOnDismissListener(ignored -> onDismiss.run());
        LinearLayout card = TvDialogs.createModalCard(activity, theme, 900);
        card.addView(label(title.replace("颜色", "") + "调色盘", 34, theme.textPrimary));
        TextView hint = label("左右调节数值，上下切换项目", 21, theme.textSecondary);
        hint.setPadding(0, px(5), 0, px(20));
        card.addView(hint);

        LinearLayout preview = new LinearLayout(activity);
        spectrum = new Spectrum();
        preview.addView(spectrum, new LinearLayout.LayoutParams(0, -1, 1f));
        LinearLayout swatch = new LinearLayout(activity);
        swatch.setOrientation(LinearLayout.VERTICAL);
        swatch.setGravity(Gravity.CENTER);
        swatch.setBackgroundColor(0xff192633);
        boolean english = title.contains("英");
        sample = label(english ? "Morning light" : "清晨的微光", english ? 34 : 40, currentColor);
        hex = label("", 23, 0xffcad4da);
        sample.setGravity(Gravity.CENTER);
        hex.setGravity(Gravity.CENTER);
        hex.setTypeface(LumaTheme.TYPE_MONO);
        hex.setPadding(0, px(7), 0, 0);
        swatch.addView(sample);
        swatch.addView(hex);
        LinearLayout.LayoutParams swatchParams = new LinearLayout.LayoutParams(px(285), -1);
        swatchParams.setMarginStart(px(12));
        preview.addView(swatch, swatchParams);
        card.addView(preview, new LinearLayout.LayoutParams(-1, px(145)));

        addSlider(card, "色相", 0, 359, Math.round(hsv[0]) % 360);
        addSlider(card, "饱和度", 1, 100, Math.round(hsv[1] * 100));
        addSlider(card, "明度", 2, 100, Math.round(hsv[2] * 100));
        refresh();

        LinearLayout actions = new LinearLayout(activity);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        TvFocusFrame cancel = TvDialogs.createModalButton(activity, theme, "取消", false);
        TvFocusFrame save = TvDialogs.createModalButton(activity, theme, "保存颜色", true);
        actions.addView(cancel, new LinearLayout.LayoutParams(-2, px(62)));
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(-2, px(62));
        saveParams.setMarginStart(px(14));
        actions.addView(save, saveParams);
        actions.setPadding(0, px(12), 0, 0);
        card.addView(actions);
        cancel.setOnClickListener(v -> dialog.dismiss());
        save.setOnClickListener(v -> {
            dialog.dismiss();
            onApply.accept(Color.HSVToColor(hsv));
        });
        save.setId(View.generateViewId());
        sliders[2].setNextFocusDownId(save.getId());
        dialog.setContentView(TvDialogs.wrapCentered(activity, card, false));
        dialog.show();
        sliders[0].requestFocus();
    }

    private int px(int value) { return LumaTheme.px(activity, value); }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextColor(color);
        view.setTypeface(LumaTheme.TYPE_MEDIUM);
        LumaTheme.applyTextPx(view, activity, size);
        return view;
    }

    private void addSlider(LinearLayout card, String name, int index, int max, int initial) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(px(12), 0, px(12), 0);
        row.addView(label(name, 23, theme.textPrimary), new LinearLayout.LayoutParams(px(104), -2));
        SeekBar bar = new SeekBar(activity);
        sliders[index] = bar;
        bar.setContentDescription(name);
        bar.setMax(max);
        bar.setProgress(initial);
        bar.setKeyProgressIncrement(index == 0 ? 3 : 1);
        bar.setThumbTintList(ColorStateList.valueOf(theme.textPrimary));
        bar.setProgressTintList(ColorStateList.valueOf(theme.accent));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(theme.textTertiary));
        bar.setOnFocusChangeListener((v, focused) -> {
            GradientDrawable border = new GradientDrawable();
            border.setColor(focused ? theme.surfaceElevated : Color.TRANSPARENT);
            border.setCornerRadius(px(theme.buttonRadiusPx));
            if (focused) border.setStroke(px(2), theme.accent);
            row.setBackground(border);
        });
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar view, int progress, boolean fromUser) {
                if (fromUser) {
                    hsv[index] = index == 0 ? progress : progress / 100f;
                    refresh();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar view) {}
            @Override public void onStopTrackingTouch(SeekBar view) {}
        });
        row.addView(bar, new LinearLayout.LayoutParams(0, -1, 1f));
        values[index] = label("", 22, theme.textSecondary);
        values[index].setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        row.addView(values[index], new LinearLayout.LayoutParams(px(74), -1));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, px(64));
        params.topMargin = px(7);
        card.addView(row, params);
    }

    private void refresh() {
        int color = Color.HSVToColor(hsv);
        sample.setTextColor(color);
        hex.setText(String.format(Locale.ROOT, "#%06X", color & 0xffffff));
        for (int i = 0; i < sliders.length; i++) {
            int value = i == 0 ? Math.round(hsv[i]) % 360 : Math.round(hsv[i] * 100);
            sliders[i].setProgress(value);
            values[i].setText(value + (i == 0 ? "°" : "%"));
        }
        spectrum.invalidate();
    }

    private final class Spectrum extends View {
        private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
        Spectrum() { super(activity); setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO); }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            brush.setStyle(Paint.Style.FILL);
            brush.setShader(new LinearGradient(0, 0, w, 0, Color.WHITE,
                    Color.HSVToColor(new float[]{hsv[0], 1, 1}), Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, brush);
            brush.setShader(new LinearGradient(0, 0, 0, h, Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, brush);
            brush.setShader(null);
            brush.setStyle(Paint.Style.STROKE);
            float x = hsv[1] * (w - 1), y = (1 - hsv[2]) * (h - 1);
            brush.setStrokeWidth(px(5)); brush.setColor(Color.BLACK);
            canvas.drawCircle(x, y, px(9), brush);
            brush.setStrokeWidth(px(2)); brush.setColor(Color.WHITE);
            canvas.drawCircle(x, y, px(9), brush);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_UP) { performClick(); return true; }
            if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE) return false;
            hsv[1] = Math.max(0, Math.min(1, event.getX() / getWidth()));
            hsv[2] = 1 - Math.max(0, Math.min(1, event.getY() / getHeight()));
            refresh();
            return true;
        }

        @Override public boolean performClick() { super.performClick(); return true; }
    }
}

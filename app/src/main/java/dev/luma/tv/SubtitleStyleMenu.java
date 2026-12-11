package dev.luma.tv;

import android.app.Activity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.TextView;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.SubtitleColorPicker;
import dev.luma.tv.ui.TvDialogs;

/** The home settings and playback drawer share the same subtitle choices. */
final class SubtitleStyleMenu {
    static final Object VALUE_LABEL = new Object();

    private SubtitleStyleMenu() {}

    static void bind(Activity activity, LumaTheme theme, CinemaPrefs.SubtitleStyle style, View host, View row,
            String valueSuffix, Runnable afterApply) {
        Object rowTag = row.getTag();
        row.setOnClickListener(v -> show(activity, theme, style, () -> {
            if (afterApply != null) afterApply.run();
            View current = host.findViewWithTag(rowTag);
            if (current != null) {
                TextView label = current.findViewWithTag(VALUE_LABEL);
                label.setText(style.currentLabel(activity) + valueSuffix);
            }
        }, () -> restoreFocus(host, rowTag)));
    }

    private static void show(Activity activity, LumaTheme theme, CinemaPrefs.SubtitleStyle style, Runnable onApplied,
            Runnable onClosed) {
        boolean[] openingPicker = {false};
        TvDialogs.showOptions(activity, "", style.title, style.options(activity), style.selected(activity), index -> {
            if (style.isCustom(index)) {
                openingPicker[0] = true;
                BilingualSubtitles defaults = BilingualSubtitles.themeDefaults(theme.kind);
                int current = style == CinemaPrefs.SubtitleStyle.CHINESE_COLOR
                        ? CinemaPrefs.subtitleChineseColor(activity, defaults.primaryColor)
                        : CinemaPrefs.subtitleEnglishColor(activity, defaults.englishColor);
                SubtitleColorPicker.show(activity, style.title, current, color -> {
                    style.selectCustomColor(activity, color);
                    onApplied.run();
                }, onClosed);
            } else {
                style.select(activity, index);
                onApplied.run();
            }
        }, () -> {
            if (!openingPicker[0]) onClosed.run();
        });
    }

    private static void restoreFocus(View host, Object rowTag) {
        if (!host.isAttachedToWindow()) return;
        View decor = host.getRootView();
        ViewTreeObserver.OnWindowFocusChangeListener restore = new ViewTreeObserver.OnWindowFocusChangeListener() {
            @Override public void onWindowFocusChanged(boolean focused) {
                if (!focused) return;
                decor.postOnAnimation(() -> {
                    if (!decor.hasWindowFocus()) return;
                    decor.getViewTreeObserver().removeOnWindowFocusChangeListener(this);
                    View current = host.findViewWithTag(rowTag);
                    if (current != null && current.isShown()) {
                        if (current.isInTouchMode()) current.requestFocusFromTouch();
                        else current.requestFocus();
                    }
                });
            }
        };
        decor.getViewTreeObserver().addOnWindowFocusChangeListener(restore);
        restore.onWindowFocusChanged(decor.hasWindowFocus());
    }
}

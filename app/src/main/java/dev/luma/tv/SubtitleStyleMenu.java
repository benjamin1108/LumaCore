package dev.luma.tv;

import android.app.Activity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.TextView;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.SubtitleColorPicker;
import dev.luma.tv.ui.TvDialogs;

/** The home settings and playback drawer share the same subtitle choices. */
final class SubtitleStyleMenu {
    static final Object VALUE_LABEL = new Object();
    static final String FINE_POSITION = "底部微调";

    private SubtitleStyleMenu() {}

    static void bind(Activity activity, LumaTheme theme, CinemaPrefs.SubtitleStyle style, View host, View row,
            String valueSuffix, Runnable afterApply) {
        Object rowTag = row.getTag();
        Runnable applied = () -> {
            if (afterApply != null) afterApply.run();
            View current = host.findViewWithTag(rowTag);
            if (current != null) {
                TextView label = current.findViewWithTag(VALUE_LABEL);
                label.setText(style.currentLabel(activity) + valueSuffix);
            }
        };
        row.setOnClickListener(v -> show(activity, theme, style, applied, () -> restoreFocus(host, rowTag)));
        if (style == CinemaPrefs.SubtitleStyle.TRANSPARENCY) {
            row.setOnKeyListener((v, code, event) -> {
                if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    style.select(activity, style.selected(activity) + (code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1));
                    applied.run();
                }
                return true;
            });
        }
    }

    static String gapLabel(Activity activity) {
        return String.format(java.util.Locale.ROOT, "← 下移    %.1f%%    上移 →", CinemaPrefs.bottomGap(activity) / 10f);
    }

    static void bindGap(Activity activity, View row, View position, String suffix, Runnable preview) {
        Runnable refresh = () -> {
            ((TextView) row.findViewWithTag(VALUE_LABEL)).setText(gapLabel(activity));
            ((TextView) position.findViewWithTag(VALUE_LABEL)).setText(
                    CinemaPrefs.SubtitleStyle.POSITION.currentLabel(activity) + suffix);
            if (preview != null) preview.run();
        };
        row.setOnClickListener(v -> {
            CinemaPrefs.setBottomGap(activity, CinemaPrefs.DEFAULT_GAP);
            refresh.run();
        });
        row.setOnKeyListener((v, code, event) -> {
            if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                int step = event.getRepeatCount() < 6 ? 1 : 5;
                CinemaPrefs.setBottomGap(activity, CinemaPrefs.bottomGap(activity)
                        + (code == KeyEvent.KEYCODE_DPAD_LEFT ? -step : step));
                refresh.run();
            }
            return true;
        });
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

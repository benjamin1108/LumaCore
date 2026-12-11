package dev.luma.tv.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/** One D-pad target for a preference and its value. */
public final class TvPreferenceRow {
    private TvPreferenceRow() {}

    public static TvFocusFrame value(Context context, LumaTheme theme, String title, String description,
            String value, Object valueTag, Runnable onClick) {
        TextView label = new TextView(context);
        label.setText(value);
        label.setTag(valueTag);
        label.setTypeface(LumaTheme.TYPE_BOLD);
        LumaTheme.applyTextPx(label, context, 24);
        TvFocusFrame row = layout(context, theme, title, description, label);
        row.bindText(label, theme.accent);
        if (onClick != null) row.setOnClickListener(v -> onClick.run());
        return row;
    }

    public static TvFocusFrame toggle(Context context, LumaTheme theme, String title, String description,
            boolean checked, CompoundButton.OnCheckedChangeListener listener) {
        Switch control = new Switch(context);
        control.setShowText(false);
        control.setSwitchMinWidth(LumaTheme.px(context, 76));
        control.setFocusable(false);
        control.setClickable(false);
        control.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int[][] states = {{android.R.attr.state_checked}, {}};
        control.setTrackTintList(new ColorStateList(states, new int[]{theme.accent, 0xFF68686B}));
        control.setThumbTintList(new ColorStateList(states, new int[]{0xFF27272A, 0xFFD4D4D8}));
        control.setChecked(checked);
        control.setOnCheckedChangeListener(listener);
        TvFocusFrame row = layout(context, theme, title, description, control);
        row.setContentDescription(title + "。" + description);
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Switch.class.getName());
                info.setCheckable(true);
                info.setChecked(control.isChecked());
            }
        });
        row.setOnClickListener(v -> control.toggle());
        return row;
    }

    private static TvFocusFrame layout(Context context, LumaTheme theme, String title, String description, View end) {
        TvFocusFrame row = new TvFocusFrame(context, theme, TvFocusFrame.Style.ROW, theme.cardRadiusPx);
        row.setTag("pref:" + title);
        LinearLayout inner = new LinearLayout(context);
        inner.setGravity(Gravity.CENTER_VERTICAL);
        int side = LumaTheme.px(context, 26);
        int top = LumaTheme.px(context, 18);
        inner.setPadding(side, top, side, top);
        LinearLayout labels = new LinearLayout(context);
        labels.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(context);
        name.setText(title);
        name.setTypeface(LumaTheme.TYPE_BOLD);
        LumaTheme.applyTextPx(name, context, 26);
        row.bindText(name, theme.textPrimary);
        labels.addView(name);
        if (!description.isEmpty()) {
            TextView detail = new TextView(context);
            detail.setText(description);
            detail.setPadding(0, LumaTheme.px(context, 4), 0, 0);
            LumaTheme.applyTextPx(detail, context, 20);
            row.bindText(detail, theme.textSecondary);
            labels.addView(detail);
        }
        LinearLayout.LayoutParams textSpace = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        textSpace.rightMargin = LumaTheme.px(context, 20);
        inner.addView(labels, textSpace);
        inner.addView(end);
        row.addView(inner);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = LumaTheme.px(context, 10);
        row.setLayoutParams(lp);
        return row;
    }
}

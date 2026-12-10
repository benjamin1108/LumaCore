package dev.luma.tv.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.List;

/**
 * 10-foot D-pad modal dialog builders styled natively to LumaTheme
 * (context action menus, Xunlei password login, custom stream URL input, and picker sheets).
 */
public final class TvDialogs {

    public interface OptionCallback {
        void onSelect(int index);
    }

    public interface DualInputCallback {
        void onSubmit(String first, String second);
    }

    private TvDialogs() {}

    public static void showOptions(
            Activity activity,
            String kicker,
            String title,
            List<String> labels,
            int selectedIndex,
            OptionCallback callback) {
        if (activity == null || activity.isFinishing() || labels == null || labels.isEmpty()) return;
        LumaTheme t = LumaTheme.resolve(activity);
        Dialog dialog = createBaseDialog(activity);

        LinearLayout card = createModalCard(activity, t, 760);
        if (!TextUtils.isEmpty(kicker)) {
            TextView kv = new TextView(activity);
            kv.setText(kicker);
            LumaTheme.applyTextPx(kv, activity, 20);
            kv.setTypeface(LumaTheme.TYPE_MEDIUM);
            kv.setLetterSpacing(0.14f);
            kv.setTextColor(t.isMonolith() ? t.accent : t.textTertiary);
            kv.setPadding(0, 0, 0, LumaTheme.px(activity, 8));
            card.addView(kv);
        }

        TextView tvTitle = new TextView(activity);
        tvTitle.setText(title);
        LumaTheme.applyTextPx(tvTitle, activity, 36);
        tvTitle.setTypeface(LumaTheme.TYPE_BOLD);
        tvTitle.setTextColor(t.textPrimary);
        tvTitle.setMaxLines(2);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        tvTitle.setPadding(0, 0, 0, LumaTheme.px(activity, 24));
        card.addView(tvTitle);

        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        int pad = LumaTheme.px(activity, 8);
        list.setPadding(pad, pad, pad, pad);

        TvFocusFrame initialFocus = null;
        for (int i = 0; i < labels.size(); i++) {
            final int idx = i;
            boolean sel = i == selectedIndex;
            TvFocusFrame row = new TvFocusFrame(activity, t, TvFocusFrame.Style.ROW, t.isAurora() ? 18 : t.cardRadiusPx);
            row.setSelectedState(sel);
            row.setSurfaceColors(0x12FFFFFF, t.surfaceBorder);

            LinearLayout inner = new LinearLayout(activity);
            inner.setOrientation(LinearLayout.HORIZONTAL);
            inner.setGravity(Gravity.CENTER_VERTICAL);
            inner.setPadding(
                    LumaTheme.px(activity, 24),
                    LumaTheme.px(activity, 18),
                    LumaTheme.px(activity, 24),
                    LumaTheme.px(activity, 18));

            TextView label = new TextView(activity);
            label.setText(labels.get(i));
            LumaTheme.applyTextPx(label, activity, 26);
            label.setTypeface(sel ? LumaTheme.TYPE_BOLD : LumaTheme.TYPE_MEDIUM);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.bindText(label, t.textPrimary);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            inner.addView(label, lp);

            if (sel) {
                ImageView iv = new ImageView(activity);
                LumaIcons.IconDrawable check = LumaIcons.get(LumaIcons.CHECK, t.accent);
                iv.setImageDrawable(check);
                row.bindIcon(iv, check, t.accent);
                int isz = LumaTheme.px(activity, 26);
                inner.addView(iv, new LinearLayout.LayoutParams(isz, isz));
            }

            row.addView(inner);
            row.setOnClickListener(v -> {
                dialog.dismiss();
                if (callback != null) callback.onSelect(idx);
            });

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = LumaTheme.px(activity, 10);
            list.addView(row, rlp);
            if (sel || initialFocus == null) initialFocus = row;
        }

        scroll.addView(list);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        card.addView(scroll, slp);

        FrameLayout root = wrapCentered(activity, card);
        dialog.setContentView(root);
        dialog.show();
        if (initialFocus != null) {
            final TvFocusFrame target = initialFocus;
            target.post(target::requestFocus);
        }
    }

    public static void showDualInput(
            Activity activity,
            String kicker,
            String title,
            String hintFirst,
            String initialFirst,
            String hintSecond,
            String initialSecond,
            boolean passwordSecond,
            String confirmLabel,
            DualInputCallback callback) {
        if (activity == null || activity.isFinishing()) return;
        LumaTheme t = LumaTheme.resolve(activity);
        Dialog dialog = createBaseDialog(activity);
        if (dialog.getWindow() != null) {
            dialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        }

        LinearLayout card = createModalCard(activity, t, 860);
        if (!TextUtils.isEmpty(kicker)) {
            TextView kv = new TextView(activity);
            kv.setText(kicker);
            LumaTheme.applyTextPx(kv, activity, 20);
            kv.setTypeface(LumaTheme.TYPE_MEDIUM);
            kv.setLetterSpacing(0.14f);
            kv.setTextColor(t.isMonolith() ? t.accent : t.textTertiary);
            kv.setPadding(0, 0, 0, LumaTheme.px(activity, 8));
            card.addView(kv);
        }

        TextView tvTitle = new TextView(activity);
        tvTitle.setText(title);
        LumaTheme.applyTextPx(tvTitle, activity, 36);
        tvTitle.setTypeface(LumaTheme.TYPE_BOLD);
        tvTitle.setTextColor(t.textPrimary);
        tvTitle.setPadding(0, 0, 0, LumaTheme.px(activity, 24));
        card.addView(tvTitle);

        EditText input1 = createStyledInput(activity, t, hintFirst, initialFirst, false);
        LinearLayout.LayoutParams ilp1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp1.bottomMargin = LumaTheme.px(activity, 16);
        card.addView(input1, ilp1);

        final EditText input2;
        if (hintSecond != null) {
            input2 = createStyledInput(activity, t, hintSecond, initialSecond, passwordSecond);
            LinearLayout.LayoutParams ilp2 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp2.bottomMargin = LumaTheme.px(activity, 24);
            card.addView(input2, ilp2);
        } else {
            input2 = null;
        }

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        actions.setClipChildren(false);
        actions.setClipToPadding(false);

        TvFocusFrame btnCancel = createModalButton(activity, t, "取消", false);
        btnCancel.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams blp1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(activity, 68));
        blp1.rightMargin = LumaTheme.px(activity, 16);
        actions.addView(btnCancel, blp1);

        TvFocusFrame btnOk = createModalButton(activity, t, confirmLabel, true);
        btnOk.setOnClickListener(v -> {
            String v1 = input1.getText() == null ? "" : input1.getText().toString().trim();
            String v2 = input2 == null || input2.getText() == null ? "" : input2.getText().toString();
            dialog.dismiss();
            if (callback != null) callback.onSubmit(v1, v2);
        });
        actions.addView(btnOk, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(activity, 68)));

        card.addView(actions);
        dialog.setContentView(wrapCentered(activity, card));
        dialog.show();
        input1.post(input1::requestFocus);
    }

    private static EditText createStyledInput(
            Context c, LumaTheme t, String hint, String initial, boolean isPassword) {
        EditText et = new EditText(c);
        et.setHint(hint);
        if (!TextUtils.isEmpty(initial)) {
            et.setText(initial);
            et.setSelection(initial.length());
        }
        LumaTheme.applyTextPx(et, c, 26);
        et.setTypeface(LumaTheme.TYPE_REGULAR);
        et.setTextColor(t.textPrimary);
        et.setHintTextColor(t.textTertiary);
        et.setSingleLine(true);
        et.setInputType(isPassword
                ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD)
                : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI));
        int pH = LumaTheme.px(c, 22);
        int pV = LumaTheme.px(c, 18);
        et.setPadding(pH, pV, pH, pV);

        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(LumaTheme.pxf(c, t.isAurora() ? 18 : t.cardRadiusPx));
        gd.setColor(0x18FFFFFF);
        gd.setStroke(Math.max(1, LumaTheme.px(c, 1.6f)), t.surfaceBorder);
        et.setBackground(gd);
        et.setOnFocusChangeListener((v, hasFocus) -> {
            gd.setStroke(
                    Math.max(1, LumaTheme.px(c, hasFocus ? 2.4f : 1.6f)),
                    hasFocus ? (t.isAurora() ? 0xFF818CF8 : t.accent) : t.surfaceBorder);
        });
        return et;
    }

    private static TvFocusFrame createModalButton(Context c, LumaTheme t, String text, boolean primary) {
        TvFocusFrame btn = new TvFocusFrame(c, t, TvFocusFrame.Style.BUTTON, t.buttonRadiusPx);
        btn.setPrimaryAction(primary);
        btn.setSurfaceColors(primary ? 0x26FFFFFF : 0x14FFFFFF, t.surfaceBorder);
        TextView tv = new TextView(c);
        tv.setText(text);
        LumaTheme.applyTextPx(tv, c, 25);
        tv.setTypeface(LumaTheme.TYPE_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(LumaTheme.px(c, 34), 0, LumaTheme.px(c, 34), 0);
        btn.bindText(tv, t.textPrimary);
        btn.addView(tv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        return btn;
    }

    private static Dialog createBaseDialog(Activity activity) {
        Dialog d = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0xBF04050A));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        return d;
    }

    private static LinearLayout createModalCard(Context c, LumaTheme t, int width1080) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        int pad = LumaTheme.px(c, 40);
        card.setPadding(pad, pad, pad, pad);

        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(LumaTheme.pxf(c, t.panelRadiusPx));
        gd.setColor(t.isMonolith() ? 0xFA141413 : (t.isAurora() ? 0xF2101326 : 0xF5111115));
        gd.setStroke(Math.max(1, LumaTheme.px(c, 1.5f)),
                t.isMonolith() ? t.surfaceBorder : (t.isAurora() ? 0x44818CF8 : 0x2EFFFFFF));
        card.setBackground(gd);
        card.setLayoutParams(new FrameLayout.LayoutParams(
                LumaTheme.px(c, width1080), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        return card;
    }

    private static FrameLayout wrapCentered(Context c, LinearLayout card) {
        FrameLayout root = new FrameLayout(c);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        int maxH = LumaTheme.px(c, 940);
        card.setMinimumWidth(LumaTheme.px(c, 640));
        root.setPadding(0, LumaTheme.px(c, 54), 0, LumaTheme.px(c, 54));
        root.addView(card);
        return root;
    }
}

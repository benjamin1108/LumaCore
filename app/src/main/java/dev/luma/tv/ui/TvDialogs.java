package dev.luma.tv.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.List;
import okhttp3.HttpUrl;

/**
 * 10-foot D-pad modal dialog builders styled natively to LumaTheme
 * (context action menus, Xunlei password login, custom stream URL input, and picker sheets).
 */
public final class TvDialogs {
    public static final int NO_SELECTION = -1;
    private enum InputKind { DEFAULT, STREAM, SERVER, SUBTITLE_QUERY, TITLE_QUERY, YEAR, SECRET }

    public interface OptionCallback {
        void onSelect(int index);
    }

    public interface DualInputCallback {
        void onSubmit(String first, String second);
    }

    private TvDialogs() {}

    /** Exactly one choice can submit a transfer. Back closes the dialog without a callback. */
    public static void chooseDrive(Activity activity, String film, String specs, String file,
            String thunderAction, String quarkAction, Runnable thunder, Runnable quark) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        LumaTheme t = LumaTheme.resolve(activity);
        Dialog dialog = createBaseDialog(activity);
        LinearLayout card = createModalCard(activity, t, 1040);
        TextView title = new TextView(activity);
        LumaTheme.applyTextPx(title, activity, 38);
        title.setTypeface(LumaTheme.TYPE_BOLD);
        title.setTextColor(t.textPrimary);
        title.setText(thunder == null ? "保存夸克分享" : "保存到哪个网盘？");
        card.addView(title);
        for (String line : new String[]{film, specs, file}) {
            if (line.isEmpty()) continue;
            TextView text = new TextView(activity);
            boolean first = card.getChildCount() == 1;
            LumaTheme.applyTextPx(text, activity, first ? 28 : 23);
            text.setTypeface(first ? LumaTheme.TYPE_MEDIUM : LumaTheme.TYPE_REGULAR);
            text.setTextColor(first ? t.textPrimary : t.textSecondary);
            text.setText(line);
            text.setMaxLines(first ? 2 : 6);
            text.setEllipsize(TextUtils.TruncateAt.END);
            text.setPadding(0, LumaTheme.px(activity, first ? 24 : 10), 0, 0);
            card.addView(text);
        }
        LinearLayout options = new LinearLayout(activity);
        options.setOrientation(LinearLayout.HORIZONTAL);
        options.setPadding(0, LumaTheme.px(activity, 36), 0, 0);
        card.addView(options);
        if (thunder != null) driveOption(options, dialog, t, LumaIcons.XUNLEI, "迅雷云盘", thunderAction, thunder);
        driveOption(options, dialog, t, LumaIcons.QUARK, "夸克网盘", quarkAction, quark);
        dialog.setContentView(wrapCentered(activity, card, false));
        dialog.show();
        options.getChildAt(0).requestFocus();
    }

    private static void driveOption(LinearLayout parent, Dialog dialog, LumaTheme t, int icon,
            String name, String action, Runnable choose) {
        Context c = parent.getContext();
        TvFocusFrame button = new TvFocusFrame(c, t, TvFocusFrame.Style.ROW, t.cardRadiusPx);
        LinearLayout inner = new LinearLayout(c);
        inner.setGravity(Gravity.CENTER_VERTICAL);
        inner.setPadding(LumaTheme.px(c, 28), 0, LumaTheme.px(c, 20), 0);
        ImageView mark = new ImageView(c);
        LumaIcons.IconDrawable symbol = LumaIcons.get(icon, t.accent);
        mark.setImageDrawable(symbol);
        button.bindIcon(mark, symbol, t.accent);
        inner.addView(mark, LumaTheme.px(c, 54), LumaTheme.px(c, 54));
        LinearLayout lines = new LinearLayout(c);
        lines.setOrientation(LinearLayout.VERTICAL);
        lines.setPadding(LumaTheme.px(c, 20), 0, 0, 0);
        TextView label = new TextView(c);
        LumaTheme.applyTextPx(label, c, 30);
        label.setTypeface(LumaTheme.TYPE_BOLD);
        label.setText(name);
        button.bindText(label, t.textPrimary);
        lines.addView(label);
        TextView hint = new TextView(c);
        LumaTheme.applyTextPx(hint, c, 22);
        hint.setText(action);
        hint.setPadding(0, LumaTheme.px(c, 8), 0, 0);
        button.bindText(hint, t.textSecondary);
        lines.addView(hint);
        inner.addView(lines);
        button.addView(inner);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, LumaTheme.px(c, 132), 1);
        if (parent.getChildCount() > 0) params.leftMargin = LumaTheme.px(c, 22);
        parent.addView(button, params);
        button.setOnClickListener(view -> {
            if (!dialog.isShowing()) return;
            dialog.dismiss();
            choose.run();
        });
    }

    public static void showOptions(
            Activity activity,
            String kicker,
            String title,
            List<String> labels,
            int selectedIndex,
            OptionCallback callback) {
        showOptions(activity, kicker, title, labels, selectedIndex, callback, null);
    }

    public static void showOptions(
            Activity activity,
            String kicker,
            String title,
            List<String> labels,
            int selectedIndex,
            OptionCallback callback,
            Runnable onDismiss) {
        if (activity == null || activity.isFinishing() || labels == null || labels.isEmpty()) return;
        LumaTheme t = LumaTheme.resolve(activity);
        Dialog dialog = createBaseDialog(activity);
        if (onDismiss != null) dialog.setOnDismissListener(ignored -> onDismiss.run());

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
        tvTitle.setMaxLines(2);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        tvTitle.setPadding(0, 0, 0, LumaTheme.px(activity, 24));
        card.addView(tvTitle);

        ScrollView scroll = new ScrollView(activity);
        scroll.setFocusable(false);
        scroll.setScrollbarFadingEnabled(false);
        scroll.setScrollBarStyle(View.SCROLLBARS_INSIDE_INSET);
        int scrollInset = LumaTheme.px(activity, 4);
        scroll.setPadding(0, scrollInset, 0, scrollInset);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        int pad = LumaTheme.px(activity, 12);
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
            label.setMaxLines(3);
            label.setEllipsize(TextUtils.TruncateAt.END);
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

        FrameLayout root = wrapCentered(activity, card, false);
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
        showDualInput(activity, kicker, title, hintFirst, initialFirst, hintSecond, initialSecond,
                passwordSecond, confirmLabel, callback, InputKind.DEFAULT);
    }

    public static void showServerInput(Activity activity, String address, DualInputCallback callback) {
        showDualInput(activity, null, "连接配置服务器", "输入域名或 HTTPS 地址", address,
                null, null, false, "获取配对码", callback, InputKind.SERVER);
    }

    public static void showStreamInput(Activity activity, DualInputCallback callback) {
        showDualInput(activity, "DIRECT STREAM · 网络串流直链", "播放并收藏网络视频直链",
                "视频 URL（http / https）", "", "影片自定义标题（选填）", "", false,
                "立即播放", callback, InputKind.STREAM);
    }

    public static void editTitle(Activity activity, String query, DualInputCallback callback) {
        showDualInput(activity, null, "中文输入", "输入片名或剧集名", query, null, null, false,
                "完成", callback, InputKind.TITLE_QUERY);
    }

    public static void showYear(Activity activity, DualInputCallback callback) {
        showDualInput(activity, null, "选择上映年份", "输入四位年份", "", null, null, false,
                "确定", callback, InputKind.YEAR);
    }

    public static void showSubtitleQuery(Activity activity, String initialQuery, DualInputCallback callback) {
        showDualInput(activity, null, "搜索在线字幕", "输入片名或剧集名", initialQuery,
                null, null, false, "搜索", callback, InputKind.SUBTITLE_QUERY);
    }

    public static void showSecretInput(Activity activity, String title, String hint, String current, DualInputCallback callback) {
        showDualInput(activity, null, title, hint, current, null, null, false, "保存", callback, InputKind.SECRET);
    }

    private static void showDualInput(
            Activity activity, String kicker, String title, String hintFirst, String initialFirst,
            String hintSecond, String initialSecond, boolean passwordSecond, String confirmLabel,
            DualInputCallback callback, InputKind kind) {
        if (activity == null || activity.isFinishing()) return;
        LumaTheme t = LumaTheme.resolve(activity);
        Dialog dialog = createBaseDialog(activity);
        if (dialog.getWindow() != null) {
            dialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                    | WindowManager.LayoutParams.FLAG_FULLSCREEN);
            dialog.getWindow().setSoftInputMode((kind == InputKind.TITLE_QUERY
                    ? WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE : WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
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

        EditText input1 = createStyledInput(activity, t, hintFirst, initialFirst, kind == InputKind.SECRET);
        int privateImeFlags = EditorInfo.IME_FLAG_NO_EXTRACT_UI;
        if (Build.VERSION.SDK_INT >= 26) privateImeFlags |= EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
        if (kind == InputKind.SECRET || passwordSecond) {
            input1.setSaveEnabled(false);
            input1.setSelectAllOnFocus(true);
            input1.setImeOptions((passwordSecond ? EditorInfo.IME_ACTION_NEXT : EditorInfo.IME_ACTION_DONE)
                    | privateImeFlags);
            if (dialog.getWindow() != null) dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
        boolean search = kind == InputKind.SUBTITLE_QUERY || kind == InputKind.TITLE_QUERY;
        if (kind == InputKind.SERVER) {
            input1.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            input1.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_FORCE_ASCII | privateImeFlags);
            input1.setSaveEnabled(false);
            input1.setSelectAllOnFocus(true);
        } else if (kind == InputKind.STREAM) {
            input1.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            input1.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_FORCE_ASCII);
        } else if (kind == InputKind.YEAR) {
            input1.setInputType(InputType.TYPE_CLASS_NUMBER);
            input1.setImeOptions(EditorInfo.IME_ACTION_DONE | privateImeFlags);
            input1.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(4)});
        } else if (search) {
            input1.setInputType(InputType.TYPE_CLASS_TEXT);
            input1.setImeOptions((kind == InputKind.TITLE_QUERY ? EditorInfo.IME_ACTION_DONE : EditorInfo.IME_ACTION_SEARCH)
                    | privateImeFlags);
            input1.setSelectAllOnFocus(kind != InputKind.TITLE_QUERY);
        }
        LinearLayout.LayoutParams ilp1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp1.bottomMargin = LumaTheme.px(activity, 16);
        card.addView(input1, ilp1);

        final EditText input2;
        if (hintSecond != null) {
            input2 = createStyledInput(activity, t, hintSecond, initialSecond, passwordSecond);
            if (passwordSecond) {
                input2.setSaveEnabled(false);
                input2.setImeOptions(EditorInfo.IME_ACTION_DONE | privateImeFlags);
            }
            if (kind == InputKind.STREAM) input2.setInputType(InputType.TYPE_CLASS_TEXT);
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

        if (kind == InputKind.TITLE_QUERY && !initialFirst.isEmpty()) {
            TvFocusFrame clear = createModalButton(activity, t, "清空", false);
            clear.setOnClickListener(v -> {
                dialog.dismiss();
                callback.onSubmit("", "");
            });
            LinearLayout.LayoutParams clearParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(activity, 68));
            clearParams.rightMargin = LumaTheme.px(activity, 16);
            actions.addView(clear, clearParams);
        }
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
            if (kind == InputKind.YEAR && !v1.matches("[12][0-9]{3}")) {
                input1.requestFocus();
                input1.setError("请输入四位年份");
                return;
            }
            if (kind == InputKind.SUBTITLE_QUERY && v1.isEmpty()) {
                input1.requestFocus();
                input1.setError("请输入片名或剧集名");
                return;
            }
            if (kind == InputKind.STREAM) {
                Uri uri = Uri.parse(v1).normalizeScheme();
                if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                        || TextUtils.isEmpty(uri.getHost()) || HttpUrl.parse(v1) == null) {
                    input1.requestFocus();
                    input1.setError("请输入包含主机名或 IP 的 HTTP 或 HTTPS 视频地址");
                    return;
                }
                v1 = uri.toString();
            }
            dialog.dismiss();
            if (callback != null) callback.onSubmit(v1, v2);
        });
        actions.addView(btnOk, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(activity, 68)));
        if (passwordSecond && input2 != null) {
            btnOk.setId(View.generateViewId());
            input2.setNextFocusDownId(btnOk.getId());
        }
        if (search || kind == InputKind.YEAR || kind == InputKind.SECRET || kind == InputKind.SERVER) {
            btnOk.setId(View.generateViewId());
            input1.setNextFocusDownId(btnOk.getId());
            input1.setOnEditorActionListener((v, action, event) -> {
                if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_DONE) {
                    return btnOk.performClick();
                }
                if (event != null && (event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        || event.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                    if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) btnOk.performClick();
                    return true;
                }
                return false;
            });
        }

        card.addView(actions);
        if (search || kind == InputKind.YEAR || kind == InputKind.SECRET || kind == InputKind.SERVER || passwordSecond) {
            // Floating TV keyboards cover the lower half without resizing the dialog window.
            FrameLayout.LayoutParams box = (FrameLayout.LayoutParams) card.getLayoutParams();
            box.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            box.topMargin = LumaTheme.px(activity, 68);
        }
        dialog.setContentView(wrapCentered(activity, card, true));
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

    static TvFocusFrame createModalButton(Context c, LumaTheme t, String text, boolean primary) {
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

    public static Dialog createBaseDialog(Activity activity) {
        Dialog d = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0xBF04050A));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        return d;
    }

    public static LinearLayout createModalCard(Context c, LumaTheme t, int width1080) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(true);
        card.setClipToPadding(true);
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

    public static FrameLayout wrapCentered(Context c, LinearLayout card, boolean inputForm) {
        FrameLayout root = new FrameLayout(c);
        int inset = LumaTheme.px(c, inputForm ? 28 : 54);
        root.setPadding(0, inset, 0, inset);
        if (inputForm) {
            // A landscape TV keyboard can take up most of the available height.
            FrameLayout.LayoutParams box = (FrameLayout.LayoutParams) card.getLayoutParams();
            ScrollView scroll = new ScrollView(c);
            scroll.setFocusable(false);
            scroll.addView(card, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(scroll, box);
        } else {
            root.addView(card);
        }
        return root;
    }
}

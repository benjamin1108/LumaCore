package dev.luma.tv;

import android.app.Activity;
import android.app.Dialog;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import dev.luma.tv.SearchPreview.Choice;
import dev.luma.tv.ui.LumaIcons;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvDialogs;
import dev.luma.tv.ui.TvFocusFrame;
import java.util.List;

/** Native TV title input. The system IME is optional and only edits the current draft. */
final class TitleKeyboard {
    interface Submit { void apply(String query, Choice choice); }

    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private final Activity host;
    private final LumaTheme theme;
    private final Dialog dialog;
    private final PosterWallArtwork art;
    private final boolean online;
    private final Submit submit;
    private final List<Choice> choices;
    private final TvFocusFrame[] keys = new TvFocusFrame[SearchPreview.LETTERS + 3];
    private final Result[] results = new Result[SearchPreview.LIMIT];
    private final TextView editor, status, empty, applyText;
    private final TvFocusFrame apply;
    private String draft;
    private int lastKey, column, count;
    private volatile int revision;
    private boolean loading, enterWhenReady;

    TitleKeyboard(Activity host, String sites, String query, List<Choice> choices, Submit submit) {
        this.host = host;
        online = !sites.isEmpty();
        this.choices = choices;
        this.submit = submit;
        theme = LumaTheme.resolve(host);
        art = PosterWallArtwork.get(host);
        dialog = TvDialogs.createBaseDialog(host);
        LinearLayout panel = TvDialogs.createModalCard(host, theme, 1320);
        panel.setPadding(px(48), px(42), px(48), px(36));

        LinearLayout header = row();
        TextView title = label(online ? "搜索 " + sites : "搜索影视库", 36, theme.textPrimary);
        title.setTypeface(LumaTheme.TYPE_BOLD);
        header.addView(title);
        LinearLayout field = row();
        field.setBackground(theme.makeGlassCard(host, 0x19FFFFFF, theme.surfaceBorder, 16));
        field.setPadding(px(25), 0, px(25), 0);
        ImageView icon = new ImageView(host);
        icon.setImageDrawable(LumaIcons.get(LumaIcons.SEARCH, theme.textSecondary));
        field.addView(icon, px(30), px(30));
        editor = label("", 32, theme.textPrimary);
        editor.setEllipsize(TextUtils.TruncateAt.START);
        editor.setPadding(px(16), 0, 0, 0);
        editor.setHint("输入拼音首字母、片名或数字");
        editor.setHintTextColor(theme.textSecondary);
        field.addView(editor, new LinearLayout.LayoutParams(0, WRAP, 1));
        LinearLayout.LayoutParams fieldSize = new LinearLayout.LayoutParams(0, MATCH, 1);
        fieldSize.leftMargin = px(36);
        header.addView(field, fieldSize);
        panel.addView(header, MATCH, px(76));

        LinearLayout body = row();
        LinearLayout.LayoutParams bodySize = new LinearLayout.LayoutParams(MATCH, px(590));
        bodySize.topMargin = px(32);
        panel.addView(body, bodySize);
        LinearLayout keyboard = column();
        body.addView(keyboard, px(564), MATCH);
        buildKeys(keyboard);
        LinearLayout preview = column();
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, MATCH, 1);
        right.leftMargin = px(36);
        body.addView(preview, right);
        status = label("", 25, theme.textSecondary);
        preview.addView(status, MATCH, px(44));
        FrameLayout content = new FrameLayout(host);
        preview.addView(content, new LinearLayout.LayoutParams(MATCH, 0, 1));
        empty = label("", 25, theme.textSecondary);
        empty.setGravity(Gravity.CENTER);
        empty.setSingleLine(false);
        empty.setMaxLines(3);
        content.addView(empty);
        LinearLayout rows = column();
        content.addView(rows);
        for (int i = 0; i < results.length; i++) {
            results[i] = new Result(i);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, 0, 1);
            lp.topMargin = px(8);
            rows.addView(results[i].button, lp);
        }
        apply = button();
        apply.setSurfaceColors(0x28FFFFFF, theme.surfaceBorder);
        applyText = bind(apply, "", 28);
        applyText.setTypeface(LumaTheme.TYPE_BOLD);
        apply.setOnClickListener(v -> finish(null));
        apply.setOnKeyListener((v, key, event) -> resultKey(count, key, event));
        LinearLayout.LayoutParams primary = new LinearLayout.LayoutParams(MATCH, px(74));
        primary.topMargin = px(12);
        preview.addView(apply, primary);
        TextView hint = label(online ? "首字母匹配已加载片名，选中后搜索站点" : "输入 LLDQ 可找到《流浪地球》",
                22, theme.textSecondary);
        TextView editing = label("长按确定退格", 22, theme.textSecondary);
        LinearLayout footer = row();
        footer.setPadding(0, px(18), 0, 0);
        footer.addView(hint, new LinearLayout.LayoutParams(0, WRAP, 1));
        footer.addView(editing);
        panel.addView(footer, MATCH, px(60));

        dialog.setContentView(TvDialogs.wrapCentered(host, panel, false));
        dialog.setOnKeyListener((d, key, event) -> physicalInput(key, event));
        dialog.setOnDismissListener(d -> {
            revision++;
            for (Result result : results) art.clear(result.poster);
        });
        // Keep initial focus when the dialog was opened with a pointer or mobile remote.
        keys[0].setFocusableInTouchMode(true);
        dialog.show();
        keys[0].requestFocus();
        edit(query);
    }

    private void buildKeys(LinearLayout keyboard) {
        String[] actions = {"退格", "清空", "中文输入"};
        for (int r = 0; r < 7; r++) {
            LinearLayout row = row();
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(MATCH, 0, 1);
            if (r > 0) size.topMargin = px(12);
            keyboard.addView(row, size);
            for (int c = 0; c < (r == 6 ? 3 : 6); c++) {
                int index = r * 6 + c;
                TvFocusFrame key = keys[index] = button();
                String value = r == 6 ? actions[c] : String.valueOf(SearchPreview.KEYS.charAt(index));
                TextView text = bind(key, value, r == 6 ? 25 : 32);
                text.setTypeface(LumaTheme.TYPE_MEDIUM);
                if (r == 6) key.setSurfaceColors(0x20FFFFFF, theme.surfaceBorder);
                key.setFocusObserver((v, focused) -> {
                    if (focused) {
                        lastKey = index;
                        if (index < SearchPreview.LETTERS) column = index % SearchPreview.COLUMNS;
                    }
                });
                if (r < 6) {
                    key.setOnClickListener(v -> edit(draft + value));
                    key.setOnLongClickListener(v -> { erase(); return true; });
                } else if (c == 0) key.setOnClickListener(v -> erase());
                else if (c == 1) key.setOnClickListener(v -> edit(""));
                else key.setOnClickListener(v -> TvDialogs.editTitle(host, draft, (s, unused) -> edit(s)));
                key.setOnKeyListener((v, code, event) -> keyMove(index, code, event));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, MATCH, 1);
                if (c > 0) lp.leftMargin = px(12);
                row.addView(key, lp);
            }
        }
    }

    private void erase() { edit(SearchPreview.erase(draft)); }

    private boolean physicalInput(int key, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN || event.isAltPressed() || event.isCtrlPressed()) return false;
        if (key == KeyEvent.KEYCODE_DEL) erase();
        else if (key == KeyEvent.KEYCODE_SEARCH) finish(null);
        else if (key >= KeyEvent.KEYCODE_A && key <= KeyEvent.KEYCODE_Z)
            edit(draft + (char) ('A' + key - KeyEvent.KEYCODE_A));
        else if (key >= KeyEvent.KEYCODE_0 && key <= KeyEvent.KEYCODE_9)
            edit(draft + (char) ('0' + key - KeyEvent.KEYCODE_0));
        else if (key == KeyEvent.KEYCODE_SPACE) edit(draft + " ");
        else return false;
        return true;
    }

    private boolean keyMove(int index, int code, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        int target;
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            target = SearchPreview.horizontal(index, code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
        } else if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
            target = SearchPreview.vertical(index, code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1, column);
        } else return false;
        enterWhenReady = false;
        if (target != SearchPreview.RIGHT_PANE) keys[target].requestFocus();
        else if (index >= SearchPreview.LETTERS) apply.requestFocus();
        else if (loading) enterWhenReady = true;
        else focusFirstResult();
        return true;
    }

    private void focusFirstResult() {
        if (count == 0) apply.requestFocus();
        else results[0].button.requestFocus();
    }

    private boolean resultKey(int index, int code, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) keys[lastKey].requestFocus();
        else if (code == KeyEvent.KEYCODE_DPAD_UP) {
            if (index > 0) results[index - 1].button.requestFocus();
        } else if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (index + 1 < count) results[index + 1].button.requestFocus();
            else apply.requestFocus();
        } else if (code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
        return true;
    }

    private void finish(Choice item) {
        if (!dialog.isShowing()) return;
        dialog.dismiss();
        submit.apply(draft.trim(), item);
    }

    private void edit(String value) {
        if (value.equals(draft)) return;
        draft = value;
        editor.setText(value);
        enterWhenReady = false;
        loading = true;
        int id = ++revision;
        if (apply.hasFocus()) keys[lastKey].requestFocus();
        for (Result result : results) if (result.button.hasFocus()) keys[lastKey].requestFocus();
        count = 0;
        String term = value.trim();
        applyText.setText(!online ? "查看全部" : term.isEmpty() ? "返回分类"
                : host.getString(R.string.discovery_search_heading, term));
        for (Result result : results) result.button.setEnabled(false);
        // Check the revision between titles. Interrupting the shared initial table's first
        // read while the user types can leave the whole process with an incomplete table.
        LumaApp.runIo(() -> {
            SearchPreview preview = new SearchPreview(choices, term, () -> id != revision);
            if (id != revision) return;
            LumaApp.runMain(() -> {
                if (id != revision || !dialog.isShowing()) return;
                loading = false;
                count = preview.top.size();
                String label = online ? "已加载片名" : term.isEmpty() ? "影视库" : "匹配结果";
                status.setText(String.format(java.util.Locale.ROOT, "%s   ·   %d 项", label, preview.total));
                empty.setVisibility(count == 0 ? View.VISIBLE : View.GONE);
                empty.setText(online ? "已加载片名中暂无匹配\n试试中文输入或直接搜索" : "未找到匹配的影片\n试试更短的片名或首字母");
                for (int i = 0; i < results.length; i++) results[i].bindChoice(i < count ? preview.top.get(i) : null);
                if (enterWhenReady && keys[lastKey].hasFocus()) focusFirstResult();
            });
        });
    }

    private final class Result {
        final TvFocusFrame button = button();
        final ImageView poster = new ImageView(host);
        final TextView name = label("", 27, theme.textPrimary);
        final TextView caption = label("", 22, theme.textSecondary);
        Choice item;

        Result(int index) {
            LinearLayout inner = row();
            inner.setPadding(px(14), 0, px(20), 0);
            poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
            inner.addView(poster, px(46), px(69));
            name.setPadding(px(16), 0, px(10), 0);
            inner.addView(name, new LinearLayout.LayoutParams(0, MATCH, 1));
            caption.setMaxWidth(px(152));
            inner.addView(caption);
            button.bindText(name, theme.textPrimary);
            button.bindText(caption, theme.textSecondary);
            button.setOnClickListener(v -> { if (item != null) finish(item); });
            button.setOnKeyListener((v, code, e) -> resultKey(index, code, e));
            button.addView(inner);
            button.setVisibility(View.INVISIBLE);
        }

        void bindChoice(Choice choice) {
            item = choice;
            button.setEnabled(item != null);
            button.setVisibility(item == null ? View.INVISIBLE : View.VISIBLE);
            if (item == null) {
                art.clear(poster);
                return;
            }
            name.setText(item.title);
            caption.setText(item.caption);
            String cover = item.cover;
            poster.setVisibility(cover.isEmpty() ? View.GONE : View.VISIBLE);
            if (cover.isEmpty()) art.clear(poster);
            else art.loadLocal(poster, "title-preview/" + cover, () -> art.cachedPicture(cover, 144), null);
        }
    }

    private LinearLayout row() {
        LinearLayout line = new LinearLayout(host);
        line.setGravity(Gravity.CENTER_VERTICAL);
        return line;
    }

    private LinearLayout column() {
        LinearLayout column = row();
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private TvFocusFrame button() {
        TvFocusFrame button = new TvFocusFrame(host, theme, TvFocusFrame.Style.ROW, 14);
        button.setSurfaceColors(0x12FFFFFF, theme.surfaceBorder);
        return button;
    }

    private TextView bind(TvFocusFrame button, String title, int size) {
        TextView text = label(title, size, theme.textPrimary);
        text.setGravity(Gravity.CENTER);
        button.bindText(text, theme.textPrimary);
        button.addView(text);
        return text;
    }

    private TextView label(String value, int size, int color) {
        TextView text = new TextView(host);
        text.setText(value);
        text.setSingleLine();
        text.setEllipsize(TextUtils.TruncateAt.END);
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setTextColor(color);
        LumaTheme.applyTextPx(text, host, size);
        return text;
    }

    private int px(int value) { return LumaTheme.px(host, value); }
}

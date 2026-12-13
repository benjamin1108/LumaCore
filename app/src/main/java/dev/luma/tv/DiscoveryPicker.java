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
import android.widget.ScrollView;
import android.widget.TextView;
import dev.luma.tv.DiscoveryCatalog.Group;
import dev.luma.tv.DiscoveryCatalog.Option;
import dev.luma.tv.ui.LumaIcons;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvDialogs;
import dev.luma.tv.ui.TvFocusFrame;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** D-pad category chooser. Browsing groups never commits a selection or starts a request. */
final class DiscoveryPicker {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private final Activity host;
    private final LumaTheme theme;
    private final Dialog dialog;
    private final DiscoveryCatalog catalog;
    private final Consumer<String> choose;
    private final List<TvFocusFrame> rail = new ArrayList<>();
    private final List<TvFocusFrame> cells = new ArrayList<>();
    private final LinearLayout grid;
    private final ScrollView scroll;
    private int group = -1;

    DiscoveryPicker(Activity host, String site, DiscoveryCatalog catalog, Consumer<String> choose) {
        this.host = host;
        this.catalog = catalog;
        this.choose = choose;
        theme = LumaTheme.resolve(host);
        dialog = TvDialogs.createBaseDialog(host);
        LinearLayout panel = TvDialogs.createModalCard(host, theme, 1320);
        panel.setPadding(px(48), px(42), px(48), px(44));
        LinearLayout header = new LinearLayout(host);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = label(site + "   /   分类", 36, theme.textPrimary);
        title.setTypeface(LumaTheme.TYPE_BOLD);
        header.addView(title);
        TextView summary = label("当前    " + catalog.summary, 25, theme.textSecondary);
        summary.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        header.addView(summary, new LinearLayout.LayoutParams(0, MATCH, 1));
        panel.addView(header, MATCH, px(58));
        View line = new View(host);
        line.setBackgroundColor(theme.surfaceBorder);
        LinearLayout.LayoutParams rule = new LinearLayout.LayoutParams(MATCH, Math.max(1, px(1)));
        rule.setMargins(0, px(24), 0, px(30));
        panel.addView(line, rule);

        LinearLayout body = new LinearLayout(host);
        panel.addView(body, MATCH, px(630));
        LinearLayout sidebar = new LinearLayout(host);
        sidebar.setOrientation(LinearLayout.VERTICAL);
        body.addView(sidebar, px(288), MATCH);
        scroll = new ScrollView(host);
        scroll.setFocusable(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setScrollbarFadingEnabled(false);
        grid = new LinearLayout(host);
        grid.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(grid);
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, MATCH, 1);
        right.leftMargin = px(36);
        body.addView(scroll, right);

        for (int i = 0; i < catalog.groups.size(); i++) {
            int index = i;
            TvFocusFrame row = choice(catalog.groups.get(i).title, false, true);
            row.setFocusObserver((v, focused) -> { if (focused) preview(index); });
            row.setOnClickListener(v -> { preview(index); enterGroup(); });
            row.setOnKeyListener((v, key, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (key == KeyEvent.KEYCODE_DPAD_RIGHT) enterGroup();
                else if (key == KeyEvent.KEYCODE_DPAD_UP) rail.get(Math.max(0, index - 1)).requestFocus();
                else if (key == KeyEvent.KEYCODE_DPAD_DOWN) rail.get(Math.min(rail.size() - 1, index + 1)).requestFocus();
                else if (key != KeyEvent.KEYCODE_DPAD_LEFT) return false;
                return true;
            });
            rail.add(row);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, 0, 1);
            if (i > 0) lp.topMargin = px(8);
            sidebar.addView(row, lp);
        }
        preview(catalog.activeGroup);
        dialog.setContentView(TvDialogs.wrapCentered(host, panel, false));
        dialog.show();
        rail.get(catalog.activeGroup).requestFocus();
        panel.setAlpha(0f);
        panel.animate().alpha(1f).setDuration(140).start();
    }

    private void enterGroup() {
        int selected = catalog.groups.get(group).selected();
        cells.get(Math.max(0, selected)).requestFocus();
    }

    private void preview(int next) {
        if (group == next) return;
        group = next;
        for (int i = 0; i < rail.size(); i++) rail.get(i).setSelectedState(i == next);
        Group options = catalog.groups.get(next);
        grid.removeAllViews();
        cells.clear();
        scroll.scrollTo(0, 0);
        int columns = options.columns;
        for (int start = 0; start < options.options.size(); start += columns) {
            LinearLayout row = new LinearLayout(host);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, px(72));
            if (start > 0) lp.topMargin = px(12);
            grid.addView(row, lp);
            for (int c = 0; c < columns; c++) {
                int index = start + c;
                LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, MATCH, 1);
                if (c > 0) cell.leftMargin = px(24);
                if (index >= options.options.size()) {
                    row.addView(new View(host), cell);
                    continue;
                }
                Option option = options.options.get(index);
                TvFocusFrame button = choice(option.label, option.selected, false);
                button.setOnClickListener(v -> {
                    if (!dialog.isShowing()) return;
                    if (option.customYear) {
                        TvDialogs.showYear(host, (year, unused) -> {
                            dialog.dismiss();
                            choose.accept(catalog.customYear(year));
                        });
                        return;
                    }
                    dialog.dismiss();
                    choose.accept(option.url);
                });
                button.setOnKeyListener((v, key, event) -> event.getAction() == KeyEvent.ACTION_DOWN
                        && move(key, index, columns));
                cells.add(button);
                row.addView(button, cell);
            }
        }
    }

    private boolean move(int key, int index, int columns) {
        int target = index;
        if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (index % columns == 0) {
                rail.get(group).requestFocus();
                return true;
            }
            target--;
        } else if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (index % columns < columns - 1 && index + 1 < cells.size()) target++;
        } else if (key == KeyEvent.KEYCODE_DPAD_UP) {
            if (index >= columns) target -= columns;
        } else if (key == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (index / columns < (cells.size() - 1) / columns) target = Math.min(index + columns, cells.size() - 1);
        } else return false;
        cells.get(target).requestFocus();
        return true;
    }

    private TvFocusFrame choice(String title, boolean selected, boolean sidebar) {
        TvFocusFrame button = new TvFocusFrame(host, theme, TvFocusFrame.Style.ROW, 16);
        button.setSurfaceColors(sidebar ? 0 : 0x12FFFFFF, sidebar ? 0 : theme.surfaceBorder);
        button.setSelectedState(selected);
        TextView text = label(title, 26, theme.textPrimary);
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setPadding(px(24), 0, px(selected || sidebar ? 54 : 20), 0);
        button.bindText(text, theme.textPrimary);
        button.addView(text);
        if (selected || sidebar) {
            ImageView mark = new ImageView(host);
            int color = selected ? theme.accent : theme.textSecondary;
            LumaIcons.IconDrawable icon = LumaIcons.get(selected ? LumaIcons.CHECK : LumaIcons.CHEVRON_RIGHT, color);
            mark.setImageDrawable(icon);
            button.bindIcon(mark, icon, color);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px(28), px(28), Gravity.END | Gravity.CENTER_VERTICAL);
            lp.rightMargin = px(18);
            button.addView(mark, lp);
        }
        return button;
    }

    private TextView label(String value, int size, int color) {
        TextView view = new TextView(host);
        view.setText(value);
        view.setTextColor(color);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        LumaTheme.applyTextPx(view, host, size);
        return view;
    }

    private int px(int size) { return LumaTheme.px(host, size); }
}

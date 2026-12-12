package dev.luma.tv;

import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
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
import dev.luma.tv.ui.CinemaArtworkView;
import dev.luma.tv.ui.LumaIcons;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvFocusFrame;
import java.util.Locale;
import net.membercrawler.Crawler;

/** A stationary film preview and a bounded version picker. Only the rows can scroll. */
final class DiscoveryDetail {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int VISIBLE_ROWS = 6;
    final LinearLayout panel;
    final FrameLayout background;
    private final MainActivity host;
    private final LumaTheme theme;
    private final String cover;
    private final FrameLayout art;
    private final LinearLayout rows, footer;
    private final TextView title, summary, position, destination, filename;
    private final ImageView drive;
    private final View back, history;
    private final ScrollView scroll;
    private View selected;

    DiscoveryDetail(MainActivity host, String site, String name, String cover, Runnable exit, Runnable records) {
        this.host = host;
        this.cover = cover;
        theme = LumaTheme.resolve(host);
        background = new FrameLayout(host);
        art = new FrameLayout(host);
        background.addView(art, new FrameLayout.LayoutParams(px(952), MATCH));
        CinemaArtworkView fallback = new CinemaArtworkView(host, theme);
        fallback.configure(name, theme, false, false, 0);
        art.addView(fallback);
        picture(cover);
        int rgb = theme.bgPrimary & 0xFFFFFF;
        art.setForeground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{rgb, rgb, rgb, 0x15000000 | rgb, 0xA8000000 | rgb, theme.bgPrimary}));
        background.addView(new PosterBackdrop.Shade(host, false,
                new float[]{0, .09f, .24f, .38f, .58f, .75f, 1},
                new int[]{0xDF000000 | rgb, 0xA9000000 | rgb, rgb, 0x18000000 | rgb,
                        0xC4000000 | rgb, 0xF4000000 | rgb, theme.bgPrimary}));

        panel = line(true);
        panel.setClipChildren(false);
        LinearLayout preview = line(false);
        preview.setGravity(Gravity.BOTTOM);
        preview.setClipChildren(false);
        preview.setClipToPadding(false);
        preview.setPadding(px(12), 0, px(74), px(46));
        panel.addView(preview, px(768), MATCH);
        LinearLayout source = line(true);
        View marker = new View(host);
        marker.setBackgroundColor(theme.accent);
        source.addView(marker, px(42), px(4));
        TextView caption = text(site, 24, theme.textPrimary, 1);
        caption.setPadding(px(16), 0, 0, 0);
        source.addView(caption);
        preview.addView(source);
        title = text(DiscoveryVersion.filmName(name), 64, theme.textPrimary, 2);
        title.setTypeface(LumaTheme.TYPE_BOLD);
        title.setPadding(0, px(16), 0, px(22));
        preview.addView(title);
        summary = text("", 25, 0xD9FFFFFF, 3);
        summary.setLineSpacing(px(6), 1f);
        preview.addView(summary);
        LinearLayout actions = line(true);
        actions.setClipChildren(false);
        actions.setClipToPadding(false);
        actions.setPadding(0, px(38), 0, 0);
        back = button(actions, "返回发现", LumaIcons.BACK, exit);
        history = button(actions, "转存记录", LumaIcons.HISTORY, records);
        history.setOnKeyListener((v, key, event) -> key == KeyEvent.KEYCODE_DPAD_RIGHT
                && event.getAction() == KeyEvent.ACTION_DOWN && selected != null && selected.requestFocus());
        preview.addView(actions);

        LinearLayout right = line(false);
        panel.addView(right, new LinearLayout.LayoutParams(0, MATCH, 1));
        LinearLayout header = line(true);
        TextView heading = text("选择版本", 36, theme.textPrimary, 1);
        heading.setTypeface(LumaTheme.TYPE_BOLD);
        header.addView(heading, new LinearLayout.LayoutParams(0, WRAP, 1));
        position = text("", 25, theme.textSecondary, 1);
        LumaTheme.applyTabularNums(position);
        header.addView(position);
        right.addView(header, MATCH, px(100));

        scroll = new ScrollView(host);
        scroll.setFocusable(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setSmoothScrollingEnabled(false);
        scroll.setClipChildren(true);
        scroll.setClipToPadding(true);
        rows = line(false);
        scroll.addView(rows, MATCH, WRAP);
        right.addView(scroll, MATCH, listHeight(VISIBLE_ROWS));
        footer = line(false);
        footer.setPadding(0, px(30), 0, 0);
        LinearLayout prompt = line(true);
        drive = new ImageView(host);
        prompt.addView(drive, px(28), px(28));
        destination = text("", 24, theme.textPrimary, 1);
        destination.setPadding(px(12), 0, 0, 0);
        prompt.addView(destination);
        footer.addView(prompt);
        filename = text("", 21, theme.textSecondary, 2);
        filename.setPadding(0, px(9), 0, 0);
        footer.addView(filename);
        right.addView(footer, new LinearLayout.LayoutParams(MATCH, 0, 1));
    }

    // A portrait poster keeps its top edge. Landscape stills fill the area above the synopsis.
    private void picture(String url) {
        if (url.isEmpty()) return;
        ImageView image = new ImageView(host);
        image.setScaleType(ImageView.ScaleType.MATRIX);
        art.addView(image);
        PosterWallArtwork.get(host).load(image, url, Math.max(1080, px(1360)), () -> {
            Drawable drawable = image.getDrawable();
            int w = drawable.getIntrinsicWidth(), h = drawable.getIntrinsicHeight();
            if (w <= 0 || h <= 0) return;
            float scale = Math.max((float) px(952) / w, (float) px(780) / h);
            Matrix matrix = new Matrix();
            matrix.setScale(scale, scale);
            matrix.postTranslate((px(952) - w * scale) / 2f, 0);
            image.setImageMatrix(matrix);
            if (image.isShown()) {
                image.setAlpha(0f);
                image.animate().alpha(1f).setDuration(180).start();
            }
        });
    }

    void movie(Crawler.Movie movie) {
        String name = DiscoveryVersion.filmName(movie.title);
        title.setText(name);
        if (name.length() > 12) LumaTheme.applyTextPx(title, host, 48);
        summary.setText(movie.summary.replaceAll("^[\\s\\p{Z}]+", ""));
        summary.setVisibility(movie.summary.isEmpty() ? View.GONE : View.VISIBLE);
        if (!movie.images.isEmpty() && !cover.equals(movie.images.get(0))) picture(movie.images.get(0));
        rows.removeAllViews();
    }

    void loading() {
        back.requestFocus();
        empty("正在获取影片版本…");
    }

    void empty(String message) {
        rows.removeAllViews();
        selected = null;
        position.setText("");
        footer.setVisibility(View.GONE);
        TextView notice = text(message, 26, theme.textSecondary, 3);
        notice.setPadding(0, px(36), 0, px(28));
        rows.addView(notice);
    }

    void failure(String reason, String action, Runnable callback) {
        empty(reason);
        LinearLayout controls = line(true);
        rows.addView(controls);
        selected = button(controls, action, LumaIcons.REFRESH, callback);
        if (back.hasFocus()) selected.requestFocus();
    }

    void version(DiscoveryVersion version, boolean magnet, Runnable submit) {
        int index = rows.getChildCount();
        TvFocusFrame row = new TvFocusFrame(host, theme, TvFocusFrame.Style.ROW, theme.buttonRadiusPx);
        row.setSurfaceColors(0x11FFFFFF, 0);
        LinearLayout content = line(true);
        content.setPadding(px(28), 0, px(28), 0);
        row.addView(content, MATCH, MATCH);
        TextView quality = bound(row, version.quality, 27, true);
        content.addView(quality, px(134), WRAP);
        LinearLayout specs = line(false);
        specs.addView(bound(row, version.edition, 26, true));
        if (!version.sound.isEmpty()) {
            TextView audio = bound(row, version.sound, 21, false);
            audio.setPadding(0, px(5), 0, 0);
            specs.addView(audio);
        }
        content.addView(specs, new LinearLayout.LayoutParams(0, WRAP, 1));
        TextView size = bound(row, version.size, 25, true);
        LumaTheme.applyTabularNums(size);
        size.setPadding(px(18), 0, 0, 0);
        content.addView(size);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, px(98));
        if (index > 0) lp.topMargin = px(12);
        rows.addView(row, lp);
        String target = magnet ? "按确定选择保存方式" : "按确定查看夸克分享转存选项";
        row.setContentDescription(PosterWallTitle.join("，", version.quality, version.edition,
                version.sound, version.size, version.original, target));
        row.setOnClickListener(v -> submit.run());
        row.setFocusObserver((v, focused) -> {
            if (focused) {
                selected = row;
                position.setText(String.format(Locale.ROOT, "%02d  /  %02d", index + 1, rows.getChildCount()));
                drive.setImageDrawable(LumaIcons.get(magnet ? LumaIcons.DOWNLOAD : LumaIcons.QUARK, theme.accent));
                destination.setText(target);
                filename.setText(version.original);
                filename.setVisibility(version.original.isEmpty() ? View.GONE : View.VISIBLE);
                footer.setVisibility(View.VISIBLE);
            }
        });
        row.setOnKeyListener((v, key, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_LEFT) return back.requestFocus();
            if (key != KeyEvent.KEYCODE_DPAD_UP && key != KeyEvent.KEYCODE_DPAD_DOWN) return false;
            int next = index + (key == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
            if (next < 0) host.focusDiscoveryTab();
            else if (next < rows.getChildCount()) rows.getChildAt(next).requestFocus();
            return true;
        });
    }

    void ready() {
        int count = rows.getChildCount();
        position.setText(count + " 个版本");
        scroll.getLayoutParams().height = listHeight(Math.min(count, VISIBLE_ROWS));
        scroll.requestLayout();
        selected = rows.getChildAt(0);
        if (back.hasFocus()) selected.requestFocus();
    }

    private int listHeight(int count) {
        // Round each row and gap separately, just as LinearLayout does on a 720p TV.
        return count * px(98) + (count - 1) * px(12);
    }

    void focus() {
        if (!panel.hasFocus()) (selected == null ? back : selected).requestFocus();
    }

    private View button(LinearLayout parent, String text, int icon, Runnable action) {
        TvFocusFrame button = host.createHeroButton(text, icon, false);
        button.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(WRAP, px(60));
        size.rightMargin = px(18);
        parent.addView(button, size);
        return button;
    }

    private TextView bound(TvFocusFrame row, String value, int size, boolean strong) {
        int color = strong ? theme.textPrimary : theme.textSecondary;
        TextView line = text(value, size, color, 1);
        if (strong) line.setTypeface(LumaTheme.TYPE_MEDIUM);
        row.bindText(line, color);
        return line;
    }

    private LinearLayout line(boolean horizontal) {
        LinearLayout line = new LinearLayout(host);
        line.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (horizontal) line.setGravity(Gravity.CENTER_VERTICAL);
        return line;
    }

    private TextView text(String value, int size, int color, int lines) {
        TextView label = new TextView(host);
        LumaTheme.applyTextPx(label, host, size);
        label.setTextColor(color);
        label.setText(value);
        label.setMaxLines(lines);
        label.setEllipsize(TextUtils.TruncateAt.END);
        return label;
    }

    private int px(int v) { return LumaTheme.px(host, v); }
}

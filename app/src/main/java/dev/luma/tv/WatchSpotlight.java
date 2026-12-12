package dev.luma.tv;

import android.graphics.Bitmap;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import dev.luma.tv.ui.LumaIcons;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvFocusFrame;
import dev.luma.tv.ui.TvProgressBar;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** A focused history item and the single launch recommendation share one presentation. */
final class WatchSpotlight {
    private static final int FULL = -1, WRAP = -2;
    final LinearLayout view;
    final PosterBackdrop backdrop;
    final TvFocusFrame resume;
    private final MainActivity home;
    private final LumaTheme theme;
    private final boolean launch;
    private final TextView caption, name, facts, summary, elapsed, remaining;
    private final ImageView logo;
    private final TvProgressBar progress;
    RecentPlay current;

    WatchSpotlight(MainActivity home, LumaTheme theme, boolean launch) {
        this.home = home;
        this.theme = theme;
        this.launch = launch;
        backdrop = new PosterBackdrop(home);
        view = new LinearLayout(home);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setClipChildren(false);
        view.setClipToPadding(false);
        view.setPadding(px(launch ? 54 : 26), 0, px(24), launch ? px(24) : 0);

        LinearLayout eyebrow = new LinearLayout(home);
        eyebrow.setGravity(Gravity.CENTER_VERTICAL);
        View marker = new View(home);
        marker.setBackgroundColor(theme.accent);
        eyebrow.addView(marker, new LinearLayout.LayoutParams(px(launch ? 48 : 32), px(4)));
        caption = text(launch ? 25 : 21, 0xFFE5E6EC);
        caption.setPadding(px(15), 0, 0, 0);
        eyebrow.addView(caption);
        view.addView(eyebrow);
        FrameLayout heading = new FrameLayout(home);
        name = text(launch ? 77 : 48, theme.textPrimary);
        name.setTypeface(LumaTheme.TYPE_BOLD);
        name.setGravity(Gravity.CENTER_VERTICAL);
        heading.addView(name, new FrameLayout.LayoutParams(FULL, FULL));
        logo = new ImageView(home);
        logo.setScaleType(ImageView.ScaleType.FIT_START);
        logo.setPadding(0, px(16), 0, px(16));
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        heading.addView(logo, new FrameLayout.LayoutParams(px(650), FULL));
        view.addView(heading, new LinearLayout.LayoutParams(px(launch ? 1050 : 1170), px(launch ? 164 : 70)));
        facts = text(launch ? 28 : 23, 0xFFEBEAF0);
        view.addView(facts, new LinearLayout.LayoutParams(px(1050), WRAP));
        summary = text(26, 0xFFCDD0DB);
        summary.setMaxLines(2);
        summary.setLineSpacing(px(5), 1f);
        summary.setPadding(0, px(21), 0, 0);
        view.addView(summary, new LinearLayout.LayoutParams(px(840), WRAP));

        LinearLayout times = new LinearLayout(home);
        times.setGravity(Gravity.CENTER_VERTICAL);
        times.setPadding(0, px(launch ? 42 : 12), 0, px(launch ? 12 : 7));
        elapsed = text(launch ? 26 : 20, theme.textPrimary);
        remaining = text(launch ? 24 : 20, 0xFFD2D6DF);
        LumaTheme.applyTabularNums(elapsed);
        times.addView(elapsed, new LinearLayout.LayoutParams(0, WRAP, 1));
        times.addView(remaining);
        int width = px(launch ? 770 : 620);
        view.addView(times, new LinearLayout.LayoutParams(width, WRAP));
        progress = new TvProgressBar(home, theme);
        view.addView(progress, new LinearLayout.LayoutParams(width, px(launch ? 8 : 5)));

        if (launch) {
            LinearLayout actions = new LinearLayout(home);
            actions.setClipChildren(false);
            actions.setClipToPadding(false);
            actions.setPadding(0, px(44), 0, px(12));
            resume = action(actions, "继续播放", LumaIcons.PLAY, "continue", () -> home.continueWatching(this));
            action(actions, "海报墙", LumaIcons.VIDEO, "browse", home::browsePosters);
            action(actions, "观看历史", LumaIcons.HISTORY, "recents", home::openHistory);
            view.addView(actions);
        } else resume = null;
    }

    void bind(RecentPlay play) { bind(play, null); }

    void bind(RecentPlay play, Bitmap capture) {
        current = play;
        long time = play.row.optLong("updatedAt");
        String when = time > 0 ? new SimpleDateFormat("M 月 d 日  HH:mm", Locale.CHINA).format(new Date(time)) : "";
        caption.setText(PosterWallTitle.join("    ·    ", launch ? "上次观看" : "观看历史", when));
        name.setText(play.name);
        name.setVisibility(View.VISIBLE);
        String logoUrl = launch ? play.value("logo") : "";
        if (!logoUrl.isEmpty()) {
            PosterWallArtwork.get(home).load(logo, logoUrl, 780, () -> name.setVisibility(View.INVISIBLE));
        } else PosterWallArtwork.get(home).clear(logo);
        facts.setText(PosterWallTitle.join("   ·   ", logoUrl.isEmpty() ? "" : play.name, play.facts()));
        String synopsis = launch ? play.value("overview") : "";
        summary.setVisibility(synopsis.isEmpty() ? View.GONE : View.VISIBLE);
        summary.setText(synopsis);
        elapsed.setText(PosterWallTitle.join("   /   ", WatchHistory.time(play.position),
                play.duration > 0 ? WatchHistory.time(play.duration) : ""));
        remaining.setText(play.remaining());
        progress.setRatio(play.fraction());
        backdrop.showHistory(play, launch, capture);
    }

    boolean ready() {
        return backdrop.ready() && !PosterWallArtwork.get(home).loading(logo);
    }

    void finishHeading() {
        if (!launch || logo.getDrawable() != null || current.value("logo").isEmpty()) return;
        // A very late wordmark should not replace a title already being read.
        PosterWallArtwork.get(home).clear(logo);
        facts.setText(current.facts());
    }

    private TvFocusFrame action(LinearLayout actions, String title, int icon, String tag, Runnable click) {
        TvFocusFrame button = home.createHeroButton(title, icon, "continue".equals(tag));
        button.setTag(tag);
        button.setContentDescription(title);
        button.setOnClickListener(v -> click.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, px(74));
        lp.rightMargin = px(20);
        actions.addView(button, lp);
        return button;
    }

    private TextView text(int size, int color) {
        TextView line = new TextView(home);
        LumaTheme.applyTextPx(line, home, size);
        line.setTypeface(LumaTheme.TYPE_MEDIUM);
        line.setTextColor(color);
        line.setMaxLines(1);
        line.setEllipsize(TextUtils.TruncateAt.END);
        return line;
    }

    private int px(int value) { return LumaTheme.px(home, value); }
}

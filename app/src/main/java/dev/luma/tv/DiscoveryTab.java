package dev.luma.tv;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import dev.luma.tv.drive.DriveTransfer.Resource;
import dev.luma.tv.ui.CinemaArtworkView;
import dev.luma.tv.ui.LumaIcons;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvFocusFrame;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Future;
import net.membercrawler.Crawler;
import net.membercrawler.MemberSite;
import net.membercrawler.MemberSite.Source;
import net.membercrawler.SiteHttpClient;

/** Native home tab. List reads are automatic, detail reads and writes require distinct user actions. */
final class DiscoveryTab {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final String[] CATEGORIES = {"4K 电影", "4K UHD 原盘", "蓝光电影", "3D 蓝光"};
    private final MainActivity host;
    private final LumaTheme theme;
    private final PosterWallArtwork artwork;
    private final DiscoveryTransfers transfers;
    private final FrameLayout root;
    private final FrameLayout backdrop;
    private final ImageView welcome;
    private final EnumMap<Source, Shelf> shelves = new EnumMap<>(Source.class);
    private final SharedPreferences preferences;
    private LinearLayout home;
    private TextView heading;
    private View defaultButton, waitingFocus;
    private Shelf lastShelf;
    private boolean active, enabled;
    private Detail detail;

    DiscoveryTab(MainActivity host, FrameLayout backdrop) {
        this.host = host;
        this.backdrop = backdrop;
        welcome = new ImageView(host);
        backdrop.addView(welcome);
        welcome.setScaleType(ImageView.ScaleType.CENTER_CROP);
        welcome.setForeground(new LayerDrawable(new Drawable[] {
                new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[]{0x9606080D, 0x7306080D, 0x2006080D, 0x0006080D, 0x0006080D}),
                new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{0xA004060A, 0x1804060A, 0x0004060A, 0x0004060A, 0x1804060A})
        }));
        theme = LumaTheme.resolve(host);
        artwork = PosterWallArtwork.get(host);
        transfers = new DiscoveryTransfers(host);
        preferences = host.getSharedPreferences("discovery", Context.MODE_PRIVATE);
        root = new FrameLayout(host);
    }

    View view() { return root; }

    void resume() {
        active = true;
        transfers.resume();
        boolean on = SiteAccounts.enabled(host);
        boolean changed = home == null || enabled != on;
        enabled = on;
        for (Source source : Source.values()) {
            String scope = on && SiteAccounts.configured(host, source) ? SiteAccounts.scope(host, source) : "";
            Shelf old = shelves.get(source);
            if (old != null && !old.scope.equals(scope)) {
                old.cancel();
                shelves.remove(source);
                if (lastShelf == old) lastShelf = null;
                changed = true;
            }
            if (!scope.isEmpty() && !shelves.containsKey(source)) {
                shelves.put(source, new Shelf(source, scope));
                changed = true;
            }
        }
        // The artwork spans the window. Only the interactive controls use the TV safe area.
        welcome.setVisibility(shelves.isEmpty() ? View.VISIBLE : View.GONE);
        if (shelves.isEmpty()) {
            artwork.loadLocal(welcome, "discovery/lighthouse",
                    () -> BitmapFactory.decodeResource(host.getResources(), R.drawable.discovery_coast), null);
        } else {
            artwork.clear(welcome);
        }
        if (changed) {
            boolean refocus = home != null && root.hasFocus();
            if (detail != null) detail.close();
            detail = null;
            waitingFocus = null;
            buildHome();
            if (refocus) focusContent();
        }
        backdrop.setVisibility(shelves.isEmpty() || detail != null ? View.VISIBLE : View.GONE);
        if (detail != null) {
            if (!detail.complete || detail.verification && !SiteAccounts.needsVerification(host, detail.shelf.source))
                detail.load();
        } else {
            for (Shelf shelf : shelves.values()) shelf.refreshIfStale();
        }
    }

    void pause() {
        active = false;
        transfers.pause();
        waitingFocus = null;
        if (detail != null) detail.cancel();
        for (Shelf shelf : shelves.values()) shelf.cancel();
    }

    void close() {
        pause();
        artwork.clear(welcome);
        backdrop.removeAllViews();
        backdrop.setVisibility(View.GONE);
        root.removeAllViews();
        shelves.clear();
        detail = null;
        lastShelf = null;
    }

    void focusContent() {
        if (detail != null) {
            detail.screen.focus();
            return;
        }
        if (lastShelf != null && lastShelf.focusCard()) return;
        for (Shelf shelf : shelves.values()) if (shelf.focusCard()) return;
        defaultButton.requestFocus();
        if (!shelves.isEmpty()) waitingFocus = defaultButton;
    }

    boolean onBack() {
        if (detail == null) return false;
        detail.close();
        transfers.dismissPendingDialogs();
        backdrop.setVisibility(View.GONE);
        detail = null;
        home.setVisibility(View.VISIBLE);
        focusContent();
        for (Shelf shelf : shelves.values()) shelf.refreshIfStale();
        return true;
    }

    private void settings() {
        host.startActivity(new Intent(host, DiscoverySettingsActivity.class));
    }

    private void buildHome() {
        root.removeAllViews();
        home = column();
        root.addView(home);
        if (shelves.isEmpty()) {
            LinearLayout copy = column();
            copy.setGravity(Gravity.CENTER_VERTICAL);
            copy.setPadding(px(60), 0, px(40), 0);
            TextView title = label(enabled ? "连接你的站点" : "发现新片", 72, theme.textPrimary, 1);
            title.setTypeface(LumaTheme.TYPE_BOLD);
            copy.addView(title);
            TextView body = label(enabled ? "连接极影会或布谷 TV，即可浏览最新影片。"
                    : "开启发现，浏览极影会和布谷 TV 的最新影片。", 30, 0xEBFFFFFF, 2);
            body.setPadding(0, px(16), 0, px(44));
            copy.addView(body);
            LinearLayout controls = horizontal();
            defaultButton = action(controls, "设置发现", LumaIcons.SETTINGS, true, this::settings);
            action(controls, "转存记录", LumaIcons.HISTORY, false, transfers::history);
            copy.addView(controls);
            home.addView(copy, px(864), MATCH);
            return;
        }
        LinearLayout tools = horizontal();
        heading = label("最近更新", 36, theme.textPrimary, 1);
        heading.setTypeface(LumaTheme.TYPE_BOLD);
        tools.addView(heading, new LinearLayout.LayoutParams(0, WRAP, 1));
        defaultButton = action(tools, "刷新", LumaIcons.REFRESH, false, () -> {
            for (Shelf shelf : shelves.values()) shelf.load(shelf.feed.first);
        });
        action(tools, "转存记录", LumaIcons.HISTORY, false, transfers::history);
        action(tools, "管理账号", LumaIcons.SETTINGS, false, this::settings);
        home.addView(tools, MATCH, px(80));
        for (Shelf shelf : shelves.values()) {
            ViewGroup old = (ViewGroup) shelf.view.getParent();
            if (old != null) old.removeView(shelf.view);
            shelf.sizeFor(shelves.size());
            home.addView(shelf.view, new LinearLayout.LayoutParams(MATCH, 0, 1));
        }
    }

    private TvFocusFrame action(LinearLayout row, String text, int icon, boolean primary, Runnable click) {
        TvFocusFrame button = host.createHeroButton(text, icon, primary);
        button.setOnClickListener(v -> click.run());
        button.setOnKeyListener((v, key, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            waitingFocus = null;
            if (key != KeyEvent.KEYCODE_DPAD_UP) return false;
            host.focusDiscoveryTab();
            return true;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, px(primary ? 74 : 58));
        if (row.getChildCount() > 0) lp.leftMargin = px(18);
        row.addView(button, lp);
        return button;
    }

    private final class Shelf extends RecyclerView.Adapter<Tile> {
        final Source source;
        final String scope;
        final String name;
        final LinearLayout view = column();
        final TextView status = label("", 21, theme.textSecondary, 1);
        final TextView empty = label("", 28, theme.textSecondary, 2);
        final FrameLayout stage = new FrameLayout(host);
        final RecyclerView list = new RecyclerView(host) {
            @Override public boolean dispatchKeyEvent(KeyEvent event) {
                int key = event.getKeyCode();
                if (event.getAction() == KeyEvent.ACTION_DOWN && getFocusedChild() != null
                        && (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                    int index = getChildAdapterPosition(getFocusedChild());
                    if (index == NO_POSITION || isComputingLayout()) return true;
                    int neighbor = index + (key == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                    if (neighbor < 0) return true;
                    if (neighbor >= feed.items.size()) {
                        if (failed == null) load(feed.next);
                        return true;
                    }
                    // Only advance within this row. Detached neighbors are laid out by the manager.
                    ViewHolder holder = findViewHolderForAdapterPosition(neighbor);
                    if (holder != null && holder.itemView.requestFocus()) return true;
                }
                return super.dispatchKeyEvent(event);
            }
        };
        final LinearLayoutManager layout = new LinearLayoutManager(host, RecyclerView.HORIZONTAL, false);
        final Map<String, DiscoveryFeed> feeds = new HashMap<>();
        final TvFocusFrame[] categories = new TvFocusFrame[CATEGORIES.length];
        final TvFocusFrame retry;
        DiscoveryFeed feed;
        String failed;
        boolean verification;
        int posterWidth;
        int generation;
        Future<?> work;

        Shelf(Source source, String scope) {
            this.source = source;
            this.scope = scope;
            name = source == Source.JYHUI ? "极影会" : "布谷 TV";
            LinearLayout header = horizontal();
            TextView title = label(name, 28, theme.textPrimary, 1);
            title.setTypeface(LumaTheme.TYPE_BOLD);
            header.addView(title);
            if (source == Source.BUGUTV) {
                for (int i = 0; i < categories.length; i++) {
                    int index = i;
                    categories[i] = chip(header, CATEGORIES[i], () -> select(index));
                }
            }
            status.setGravity(Gravity.END);
            header.addView(status, new LinearLayout.LayoutParams(0, WRAP, 1));
            retry = chip(header, "重试", this::retryFailed);
            retry.setVisibility(View.GONE);
            view.addView(header, MATCH, px(60));
            view.setGravity(Gravity.CENTER_VERTICAL);
            int saved = scope.equals(preferences.getString("scope", "")) ? preferences.getInt("category", 0) : 0;
            use(source == Source.BUGUTV && saved >= 0 && saved < categories.length ? saved : 0);
            list.setLayoutManager(layout);
            list.setAdapter(this);
            list.setFocusable(false);
            list.setItemAnimator(null);
            list.setPadding(px(12), px(14), px(12), px(14));
            // The selected poster expands into the gutter. Keep all four focus edges visible.
            list.setClipToPadding(false);
            list.setOverScrollMode(View.OVER_SCROLL_NEVER);
            list.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            empty.setBackground(theme.makeGlassCard(host, theme.surface, 0, theme.cardRadiusPx));
            empty.setGravity(Gravity.CENTER);
            stage.addView(empty);
            stage.addView(list);
            view.addView(stage, MATCH, px(334));
        }

        void sizeFor(int count) {
            // A single connected site can use a taller row while maintaining a 2:3 cover ratio.
            int height = count == 1 ? 498 : 306;
            posterWidth = px(height * 2 / 3);
            stage.getLayoutParams().height = px(height + 28);
            notifyDataSetChanged();
        }

        private void retryFailed() {
            if (verification) {
                settings();
                return;
            }
            waitingFocus = retry;
            load(failed != null ? failed : feed.first);
        }

        private void showStatus(String text) {
            boolean missing = feed.items.isEmpty();
            empty.setVisibility(missing ? View.VISIBLE : View.GONE);
            empty.setText(missing ? text : "");
            status.setText(missing ? "" : text);
        }

        private void use(int index) {
            String url = source.firstPage;
            if (source == Source.BUGUTV) {
                for (int i = 0; i < categories.length; i++) categories[i].setSelectedState(index == i);
                url = MemberSite.BuguFeed.values()[index].url;
            }
            feed = feeds.computeIfAbsent(url, DiscoveryFeed::new);
        }

        private void select(int index) {
            cancel();
            use(index);
            preferences.edit().putString("scope", scope).putInt("category", index).apply();
            failed = null;
            verification = false;
            retry.setVisibility(View.GONE);
            notifyDataSetChanged();
            layout.scrollToPositionWithOffset(feed.position, 0);
            if (!focusCard()) waitingFocus = categories[index];
            refreshIfStale();
        }

        void refreshIfStale() {
            if (work != null) return;
            if (verification && !SiteAccounts.needsVerification(host, source)) {
                if (retry.hasFocus()) waitingFocus = retry;
                load(failed);
            }
            else if (feed.stale(System.currentTimeMillis())) load(feed.first);
            else if (failed == null) showStatus(stamp());
        }

        private String stamp() {
            if (feed.refreshed == 0) return "";
            return "更新于 " + new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(feed.refreshed));
        }

        private boolean current() {
            return active && SiteAccounts.enabled(host) && scope.equals(SiteAccounts.scope(host, source));
        }

        void cancel() {
            generation++;
            if (work != null) work.cancel(true);
            work = null;
        }

        void load(String url) {
            if (work != null || url == null || !current()) return;
            final int request = ++generation;
            final String first = feed.first;
            showStatus(url.equals(first) ? "正在更新" + name + "…" : "正在加载更多…");
            work = LumaApp.IO.submit(() -> {
                try {
                    Crawler.Page page = SiteAccounts.read(host, source, client -> new MemberSite(source, first, client).list(url));
                    LumaApp.runMain(() -> {
                        if (request != generation || !current()) return;
                        work = null;
                        failed = null;
                        verification = false;
                        boolean restore = list.hasFocus() && url.equals(first);
                        int oldSize = feed.items.size();
                        feed.accept(url, page, System.currentTimeMillis());
                        if (url.equals(first)) {
                            notifyDataSetChanged();
                            layout.scrollToPositionWithOffset(feed.position, 0);
                        } else {
                            int count = feed.items.size() - oldSize;
                            if (count > 0) notifyItemRangeInserted(oldSize, count);
                        }
                        showStatus(stamp());
                        if (restore || waitingFocus != null && waitingFocus.hasFocus()
                                && (waitingFocus == defaultButton || view.hasFocus())) focusCard();
                        retry.setVisibility(View.GONE);
                    });
                } catch (IOException | RuntimeException error) {
                    LumaApp.runMain(() -> {
                        if (request != generation || !current()) return;
                        work = null;
                        failed = url;
                        verification = error instanceof SiteAccounts.AccountException;
                        ((TextView) retry.getChildAt(0)).setText(verification ? "管理账号" : "重试");
                        showStatus((stamp().isEmpty() ? "" : stamp() + " · ") + message(error));
                        retry.setVisibility(View.VISIBLE);
                    });
                }
            });
        }

        boolean focusCard() {
            if (feed.items.isEmpty()) return false;
            waitingFocus = null;
            int target = feed.position;
            heading.setText(nameOf(feed.items.get(target)));
            RecyclerView.ViewHolder visible = list.findViewHolderForAdapterPosition(target);
            if (!list.hasPendingAdapterUpdates() && visible != null && visible.itemView.requestFocus()) return true;
            layout.scrollToPositionWithOffset(target, 0);
            list.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    list.getViewTreeObserver().removeOnPreDrawListener(this);
                    if (active && list.isShown()) {
                        RecyclerView.ViewHolder holder = list.findViewHolderForAdapterPosition(target);
                        if (holder != null) holder.itemView.requestFocus();
                    }
                    return true;
                }
            });
            return true;
        }

        @Override public int getItemCount() { return feed.items.size(); }

        @Override public Tile onCreateViewHolder(ViewGroup parent, int type) {
            return new Tile(new TvFocusFrame(host, theme, TvFocusFrame.Style.CARD, theme.cardRadiusPx));
        }

        @Override public void onViewRecycled(Tile tile) {
            artwork.clear(tile.poster);
        }

        @Override public void onBindViewHolder(Tile tile, int position) {
            Crawler.Item item = feed.items.get(position);
            String title = nameOf(item);
            tile.frame.getLayoutParams().width = posterWidth;
            tile.title.setText(title);
            tile.frame.setContentDescription(name + " · " + title);
            tile.frame.setPaletteSeed(title);
            tile.fallback.configure(title, theme, false, false, 0);
            artwork.load(tile.poster, item.cover, posterWidth * 3 / 2, null);
            tile.frame.setFocusObserver((v, focused) -> {
                int index = tile.getBindingAdapterPosition();
                if (!focused || index < 0 || index >= feed.items.size() || feed.items.get(index) != item) return;
                lastShelf = this;
                feed.position = index;
                heading.setText(title);
                if (feed.nearEnd() && failed == null) load(feed.next);
            });
            tile.frame.setOnClickListener(v -> {
                int index = tile.getBindingAdapterPosition();
                if (index < 0 || index >= feed.items.size() || feed.items.get(index) != item || detail != null || !current()) return;
                lastShelf = this;
                feed.position = index;
                transfers.dismissPendingDialogs();
                detail = new Detail(this, item);
                home.setVisibility(View.INVISIBLE);
                root.addView(detail.screen.panel);
                backdrop.addView(detail.screen.background);
                backdrop.setVisibility(View.VISIBLE);
                detail.load();
            });
        }
    }

    private final class Tile extends RecyclerView.ViewHolder {
        final TvFocusFrame frame;
        final CinemaArtworkView fallback = new CinemaArtworkView(host, theme);
        final ImageView poster = new ImageView(host);
        final TextView title = label("", 22, 0xFFFFFFFF, 2);
        Tile(TvFocusFrame frame) {
            super(frame);
            this.frame = frame;
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(WRAP, MATCH);
            lp.rightMargin = px(24);
            frame.setLayoutParams(lp);
            frame.addView(fallback);
            poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
            frame.addView(poster);
            title.setPadding(px(13), px(41), px(13), px(14));
            title.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x0004080F, 0xD004080F, 0xED04080F}));
            title.setTypeface(LumaTheme.TYPE_BOLD);
            frame.addView(title, new FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM));
        }
    }

    private final class Detail {
        final Shelf shelf;
        final Crawler.Item item;
        final DiscoveryDetail screen;
        private int generation;
        private Future<?> work;
        boolean complete, verification;

        Detail(Shelf shelf, Crawler.Item item) {
            this.shelf = shelf;
            this.item = item;
            screen = new DiscoveryDetail(host, shelf.name, nameOf(item), item.cover,
                    DiscoveryTab.this::onBack, transfers::history);
        }

        void close() {
            cancel();
            root.removeView(screen.panel);
            backdrop.removeView(screen.background);
        }

        void cancel() {
            generation++;
            if (work != null) work.cancel(true);
            work = null;
        }

        void load() {
            if (work != null) return;
            complete = false;
            verification = false;
            screen.loading();
            int request = ++generation;
            String first = shelf.feed.first;
            work = LumaApp.IO.submit(() -> {
                try {
                    Crawler.Movie movie = SiteAccounts.read(host, shelf.source,
                            client -> new MemberSite(shelf.source, first, client).detail(item));
                    LumaApp.runMain(() -> {
                        if (generation != request || !shelf.current()) return;
                        work = null;
                        complete = true;
                        show(movie);
                    });
                } catch (IOException | RuntimeException error) {
                    LumaApp.runMain(() -> {
                        if (generation != request || !shelf.current()) return;
                        work = null;
                        complete = true;
                        verification = error instanceof SiteAccounts.AccountException;
                        screen.failure(message(error), verification ? "管理账号" : "重试",
                                verification ? DiscoveryTab.this::settings : this::load);
                    });
                }
            });
        }

        private void show(Crawler.Movie movie) {
            screen.movie(movie);
            String film = DiscoveryVersion.filmName(movie.title);
            int count = 0;
            for (Crawler.Magnet release : DiscoveryVersion.distinct(movie.releases)) {
                Resource resource = Resource.parse(release.uri);
                count++;
                DiscoveryVersion version = DiscoveryVersion.from(release, film);
                screen.version(version, true, () -> transfers.choose(resource, film, version));
            }
            int shareIndex = 0;
            for (String url : movie.resourcePages) {
                Resource resource = Resource.parse(url);
                if (resource == null || resource.magnet) continue;
                count++;
                DiscoveryVersion version = DiscoveryVersion.share(++shareIndex);
                screen.version(version, false, () -> transfers.choose(resource, film, version));
            }
            if (count > 0) screen.ready();
            else if (movie.status == Crawler.ResourceStatus.ACCESS_REQUIRED)
                screen.empty("当前账号无此版本权限");
            else if (movie.status == Crawler.ResourceStatus.NO_LINKS)
                screen.empty("这部影片暂时没有可转存的资源");
            else screen.empty("暂不支持这些资源的转存方式");
        }
    }

    private static String nameOf(Crawler.Item item) {
        return item.title.isEmpty() ? "影片 " + item.id : item.title;
    }

    private static String message(Exception error) {
        if (error instanceof SiteAccounts.AccountException) return error.getMessage();
        if (error instanceof SiteHttpClient.HttpStatusException) {
            int code = ((SiteHttpClient.HttpStatusException) error).status;
            if (code == 429 || code == 503) return "站点繁忙，请稍后再试";
        }
        if (error instanceof java.net.SocketTimeoutException || error instanceof java.net.UnknownHostException)
            return "暂时连不上站点，请检查网络";
        return "暂时无法获取站点内容";
    }

    private TvFocusFrame chip(LinearLayout row, String title, Runnable click) {
        TvFocusFrame button = new TvFocusFrame(host, theme, TvFocusFrame.Style.BUTTON, theme.buttonRadiusPx);
        TextView text = label(title, 22, theme.textPrimary, 1);
        text.setPadding(px(20), 0, px(20), 0);
        text.setGravity(Gravity.CENTER);
        button.addView(text);
        button.bindText(text, theme.textPrimary);
        button.setOnClickListener(v -> click.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, px(50));
        lp.leftMargin = px(16);
        row.addView(button, lp);
        return button;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(host);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setClipChildren(false);
        layout.setClipToPadding(false);
        return layout;
    }

    private LinearLayout horizontal() {
        LinearLayout layout = column();
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private TextView label(String value, int size, int color, int lines) {
        TextView view = new TextView(host);
        view.setText(value);
        view.setTextColor(color);
        view.setMaxLines(lines);
        view.setEllipsize(TextUtils.TruncateAt.END);
        LumaTheme.applyTextPx(view, host, size);
        return view;
    }

    private int px(int value) { return LumaTheme.px(host, value); }
}

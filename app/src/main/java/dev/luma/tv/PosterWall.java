package dev.luma.tv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import dev.luma.tv.ui.CinemaArtworkView;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvDialogs;
import dev.luma.tv.ui.TvFocusFrame;
import dev.luma.tv.ui.TvNotice;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** TV home library. Grid, collection and detail navigation share a stable media selection. */
final class PosterWall {
    static final int FULL = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final String[] FILTERS = {"最近添加", "电影", "剧集", "合集"};
    private static final List<String> FORMATS = Arrays.asList("所有格式", "4K", "Dolby Vision", "HDR", "Atmos", "REMUX");
    final Activity activity;
    final LumaTheme theme;
    final PosterWallArtwork art;
    final FrameLayout root;
    final Runnable openSources, openSettings, connectDrive;
    private final ExecutorService catalog = Executors.newSingleThreadExecutor();
    private final ExecutorService scraping = Executors.newSingleThreadExecutor();
    private final ExecutorService playback = Executors.newSingleThreadExecutor();
    private PosterMetadata metadata;
    private boolean hasCredential, closed, resolvingPlay, scrapingPaused, inFlight;
    private int generation, filter, format, collectionId, playTicket;
    private final ArrayDeque<PosterWallTitle> scanQueue = new ArrayDeque<>();
    private final java.text.DateFormat addedDate = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
    private final Set<String> attempted = new HashSet<>();
    private final Set<String> failedQueries = new HashSet<>();
    private int consecutiveFailures;
    private final Runnable resumeScraping = () -> {
        scrapingPaused = false;
        scrapeNext();
    };
    private Map<String, PosterWallTitle> byQuery = Collections.emptyMap();
    private List<PosterWallTitle> titles = Collections.emptyList();
    private List<Entry> visible = Collections.emptyList();
    private String query = "", activeKey = "", collectionName = "";
    private String source = "";
    private PosterWallTitle detail;
    private String chosenFile = "";
    private boolean factsOpen, statusOpen, focusWhenReady, loading = true, publishScheduled;
    private RecyclerView grid;
    private GridLayoutManager gridLayout;
    private GridAdapter adapter;
    private FrameLayout hero;
    private TextView count, noResults, emptyStatus, statusText;
    private TvFocusFrame syncButton;
    private TvFocusFrame browse;
    private final Map<String, Long> ids = new HashMap<>();
    private long nextId;
    private long loadedRevision = -1;
    private boolean reading, fullReadPending, observing;
    private final Runnable syncListener = this::syncChanged;
    private final Set<String> changedQueries = new HashSet<>();
    private final Runnable publishMatches = () -> publishLibrary(false);
    private final Runnable updateFocusedHero = () -> {
        if (!closed && !statusOpen && detail == null && hero != null) renderHero(active());
    };

    PosterWall(Activity activity, Runnable openSources, Runnable openMetadataSettings, Runnable connectDrive) {
        this.activity = activity;
        this.openSources = openSources;
        this.openSettings = openMetadataSettings;
        this.connectDrive = connectDrive;
        theme = LumaTheme.resolve(activity);
        art = PosterWallArtwork.get(activity);
        root = new FrameLayout(activity);
        root.addView(text("正在打开影库…", 30, theme.textSecondary), center(WRAP, WRAP));
        refresh();
    }

    View view() { return root; }

    void pause() {
        observing = false;
        PosterAutoSync.removeListener(syncListener);
        root.removeCallbacks(publishMatches);
        publishScheduled = false;
        root.removeCallbacks(updateFocusedHero);
        root.removeCallbacks(resumeScraping);
    }

    void close() {
        closed = true;
        pause();
        generation++;
        catalog.shutdownNow();
        scraping.shutdownNow();
        playback.shutdownNow();
    }

    void refresh() {
        if (closed) return;
        if (!observing) {
            observing = true;
            PosterAutoSync.addListener(syncListener);
        }
        PosterAutoSync.sync(activity, false);
        fullReadPending = true;
        readLibrary();
    }

    private void syncChanged() {
        if (closed || !observing) return;
        updateSyncStatus();
        if (PosterAutoSync.revision() != loadedRevision) readLibrary();
    }

    private void readLibrary() {
        if (closed || !observing || reading) return;
        reading = true;
        final boolean full = fullReadPending || loadedRevision == -1;
        fullReadPending = false;
        final long readRevision = PosterAutoSync.revision();
        final Map<String, PosterWallTitle> previous = byQuery;
        final PosterMetadata existing = metadata;
        final boolean previousCredentials = hasCredential;
        if (full) generation++;
        catalog.execute(() -> {
            try {
                List<PosterWallTitle> list = PosterWallTitle.group(PosterLibrary.videos(activity), new WatchHistory(activity).all());
                PosterMetadata available = existing;
                boolean configured = previousCredentials;
                try {
                    if (full) {
                        PosterMetadata.Config config = PosterMetadata.Config.load(activity);
                        available = new PosterMetadata(activity, config);
                        configured = !config.tmdbToken.isEmpty();
                    }
                    for (PosterWallTitle title : list) {
                        if (Thread.currentThread().isInterrupted()) return;
                        PosterWallTitle old = previous.get(title.key);
                        if (available != null && (full || old == null || !sameFiles(old, title))) {
                            title.meta = available.cached(title);
                        }
                    }
                } catch (Exception e) {
                    // A damaged provider setting or cache must not hide playable files.
                    available = null;
                    configured = false;
                }
                PosterMetadata service = available;
                boolean credentials = configured;
                Map<String, PosterWallTitle> fresh = new LinkedHashMap<>();
                Set<String> modified = new HashSet<>();
                for (PosterWallTitle title : list) {
                    PosterWallTitle old = previous.get(title.key);
                    if (!full && old != null && sameFiles(old, title)) {
                        fresh.put(old.key, old);
                    } else {
                        fresh.put(title.key, title);
                        modified.add(title.key);
                    }
                }
                activity.runOnUiThread(() -> {
                    if (closed) return;
                    metadata = service;
                    hasCredential = credentials;
                    changedQueries.addAll(modified);
                    byQuery = fresh;
                    scanQueue.clear();
                    if (full) {
                        attempted.clear();
                        failedQueries.clear();
                        consecutiveFailures = 0;
                        root.removeCallbacks(resumeScraping);
                        scrapingPaused = false;
                        inFlight = false;
                    }
                    attempted.retainAll(fresh.keySet());
                    failedQueries.retainAll(fresh.keySet());
                    attempted.removeAll(modified);
                    for (PosterWallTitle title : fresh.values()) if (!attempted.contains(title.key)) scanQueue.add(title);
                    if (observing) publishLibrary(full);
                    if (observing && full && service == null) TvNotice.show(activity, "元数据暂不可用，仍可播放馆藏文件");
                    scrapeNext();
                    finishRead(readRevision);
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (closed) return;
                    if (loading) publishLibrary(true);
                    TvNotice.show(activity, "影库读取失败，请重新打开海报墙");
                    finishRead(readRevision);
                });
            }
        });
    }

    private void finishRead(long revision) {
        loadedRevision = revision;
        reading = false;
        if (fullReadPending || PosterAutoSync.revision() != revision) readLibrary();
    }

    private static boolean sameFiles(PosterWallTitle old, PosterWallTitle current) {
        if (old.files.size() != current.files.size() || old.progress.size() != current.progress.size()) return false;
        for (int i = 0; i < old.files.size(); i++) {
            PosterLibrary.Item a = old.files.get(i), b = current.files.get(i);
            if (!a.key.equals(b.key) || a.size != b.size || a.addedAt != b.addedAt || !a.name.equals(b.name) || !a.folderName.equals(b.folderName)
                    || !a.folderId.equals(b.folderId) || !a.directUri.equals(b.directUri)) return false;
            JSONObject x = old.progress.get(a.key), y = current.progress.get(b.key);
            if ((x == null) != (y == null) || x != null && x.optLong("updatedAt") != y.optLong("updatedAt")) return false;
        }
        return true;
    }

    private void publishLibrary(boolean full) {
        if (closed) return;
        root.removeCallbacks(publishMatches);
        Entry anchor = active();
        publishScheduled = false;
        String anchorFile = anchor == null || anchor.collection ? "" : anchor.title.preferred.key;
        boolean gridFocused = grid != null && grid.hasFocus();
        boolean focus = root.hasFocus() || focusWhenReady;
        String tag = focusedTag();
        boolean wasEmpty = titles.isEmpty();
        PosterWallTitle oldDetail = detail;
        titles = PosterWallTitle.canonical(new ArrayList<>(byQuery.values()));
        PosterWallTitle selected = groupForFile(anchorFile);
        boolean moved = selected != null && !selected.key.equals(activeKey);
        if (moved) activeKey = selected.key;
        if (oldDetail != null) {
            detail = groupForFile(chosenFile);
            if (detail == null) {
                for (PosterWallTitle title : titles) if (title.key.equals(oldDetail.key)) { detail = title; break; }
            }
            if (detail != null) {
                chosenFile = selectedFile().key;
                activeKey = detail.key;
            }
        }
        if (statusOpen) {
            updateSyncStatus();
        } else if (detail != null) {
            if (full || membershipChanged(oldDetail, detail) || dirty(detail))
                renderDetail(focus, tag);
        } else if (loading || oldDetail != null || wasEmpty != titles.isEmpty() || grid == null && !titles.isEmpty()) {
            renderGallery(focus, wasEmpty && !titles.isEmpty() ? "" : tag);
        } else if (grid != null) {
            refreshEntries();
            if (moved && gridFocused) {
                String destination = activeKey;
                root.post(() -> {
                    if (closed || detail != null || statusOpen) return;
                    activeKey = destination;
                    focusCard();
                });
            }
            Entry active = active();
            if (full || moved || anchor == null || active == null || dirty(active.title) || !anchor.key.equals(active.key))
                renderHero(active);
        } else updateSyncStatus();
        changedQueries.clear();
        loading = false;
        focusWhenReady = false;
    }

    private PosterWallTitle groupForFile(String key) {
        if (key.isEmpty()) return null;
        for (PosterWallTitle title : titles) if (title.aliasFor(key) != null) return title;
        return null;
    }

    private boolean dirty(PosterWallTitle title) {
        return title.ownsAny(changedQueries);
    }

    private static boolean membershipChanged(PosterWallTitle before, PosterWallTitle after) {
        return !before.key.equals(after.key) || before.files.size() != after.files.size();
    }

    void focusContent() {
        if (loading) { focusWhenReady = true; return; }
        if (detail != null) focusAction("play");
        else if (!visible.isEmpty()) focusCard();
        else if (browse != null) browse.requestFocus();
    }

    boolean onBack() {
        if (statusOpen) {
            statusOpen = false;
            renderGallery(true, "sync");
        } else if (factsOpen && detail != null) {
            factsOpen = false;
            renderDetail(true, "facts");
        } else if (detail != null) {
            playTicket++;
            resolvingPlay = false;
            detail = null;
            renderGallery(true, "");
        } else if (collectionId > 0) {
            activeKey = "collection/" + collectionId;
            collectionId = 0;
            renderGallery(true, "");
        } else if (!query.isEmpty() || filter != 0 || format != 0 || !source.isEmpty()) {
            filter = 0;
            format = 0;
            source = "";
            query = "";
            renderGallery(true, "");
        } else return false;
        return true;
    }

    private static final class Entry {
        final PosterWallTitle title;
        final boolean collection;
        final String key;
        int members = 1;
        long addedAt;
        Entry(PosterWallTitle title, boolean collection) {
            this.title = title;
            this.collection = collection;
            key = collection ? "collection/" + title.collectionId() : title.key;
        }
        String name() { return collection ? title.value("collection") : title.name(); }
        String label() { return collection ? members + " 部馆藏" : PosterWallTitle.join(" · ", title.release(), title.editions(), title.sources()); }
    }

    private void buildVisible() {
        List<Entry> result = new ArrayList<>();
        Map<Integer, Entry> collections = new LinkedHashMap<>();
        String term = query.trim().toLowerCase(Locale.ROOT);
        for (PosterWallTitle title : titles) {
            if (filter == 1 && title.series || filter == 2 && !title.series) continue;
            if ((format != 0 || !source.isEmpty()) && preferredFormat(title) == null) continue;
            if (collectionId > 0 && title.collectionId() != collectionId) continue;
            if (!term.isEmpty() && !(title.name() + " " + TextUtils.join(" ", title.queryNames()) + " " + title.value("originalTitle")
                    + " " + title.value("collection")).toLowerCase(Locale.ROOT).contains(term)) continue;
            if (filter == 3 && collectionId == 0) {
                int id = title.collectionId();
                if (id <= 0 || title.value("collection").isEmpty()) continue;
                Entry series = collections.get(id);
                if (series == null) {
                    series = new Entry(title, true);
                    collections.put(id, series);
                    result.add(series);
                } else series.members++;
            } else {
                Entry entry = new Entry(title, false);
                for (PosterLibrary.Item file : title.files) if (matchesFormat(file))
                    entry.addedAt = Math.max(entry.addedAt, file.addedAt);
                result.add(entry);
            }
        }
        if (collectionId > 0) Collections.sort(result, (a, b) -> a.title.release().compareTo(b.title.release()));
        else if (filter != 3) Collections.sort(result, (a, b) -> {
            int newest = Long.compare(b.addedAt, a.addedAt);
            return newest != 0 ? newest : a.key.compareTo(b.key);
        });
        visible = result;
    }

    private PosterLibrary.Item preferredFormat(PosterWallTitle title) {
        if (matchesFormat(title.preferred)) return title.preferred;
        for (PosterLibrary.Item file : title.files) if (matchesFormat(file)) return file;
        return null;
    }

    private boolean matchesFormat(PosterLibrary.Item file) {
        if (!source.isEmpty() && !source.equals(file.mode)) return false;
        if (format == 0) return true;
        String selected = FORMATS.get(format);
        return file.parsed.specs.contains(selected) || "HDR".equals(selected) && file.parsed.specs.contains("Dolby Vision");
    }

    private void renderGallery(boolean restoreFocus, String focus) {
        String remembered = activeKey;
        detail = null;
        factsOpen = false;
        emptyStatus = null;
        syncButton = null;
        statusText = null;
        root.removeAllViews();
        grid = null;
        buildVisible();
        LinearLayout page = column();
        root.addView(page, new FrameLayout.LayoutParams(FULL, FULL));
        hero = new FrameLayout(activity);
        page.addView(hero, new LinearLayout.LayoutParams(FULL, titles.isEmpty() ? 0 : px(292), titles.isEmpty() ? 1 : 0));
        LinearLayout tools = new LinearLayout(activity);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.setClipChildren(false);
        tools.setClipToPadding(false);
        tools.setPadding(px(10), px(8), px(10), px(8));
        if (titles.isEmpty()) {
            renderHero(null);
        } else {
            page.addView(tools, new LinearLayout.LayoutParams(FULL, px(92)));
            if (collectionId > 0) {
                tools.addView(button("‹  合集", "collections", this::onBack), buttonParams());
            } else for (int i = 0; i < FILTERS.length; i++) {
                final int index = i;
                TvFocusFrame action = button(FILTERS[i], "filter/" + i, () -> {
                    filter = index;
                    activeKey = "";
                    renderGallery(true, "filter/" + index);
                });
                action.setSelectedState(i == filter);
                tools.addView(action, buttonParams());
            }
            count = text("", 21, theme.textSecondary);
            tools.addView(count, new LinearLayout.LayoutParams(0, WRAP, 1));
            tools.addView(button(format == 0 ? "格式" : FORMATS.get(format), "format", () -> TvDialogs.showOptions(
                    activity, null, "按文件格式筛选", FORMATS, format, index -> {
                        format = index;
                        activeKey = "";
                        renderGallery(true, "format");
                    })), buttonParams());
            tools.addView(button(query.isEmpty() ? "搜索" : "清除搜索", "search", this::search), buttonParams());
            browse = button(source.isEmpty() ? "来源" : sourceLabel(source), "sources", this::showSources);
            tools.addView(browse, buttonParams());
            syncButton = button("同步状态", "sync", this::showSync);
            tools.addView(syncButton, buttonParams());
            tools.addView(button("元数据", "settings", openSettings), buttonParams());
            FrameLayout body = new FrameLayout(activity);
            page.addView(body, new LinearLayout.LayoutParams(FULL, 0, 1));
            grid = new RecyclerView(activity);
            grid.setClipToPadding(false);
            grid.setPadding(px(4), px(3), px(4), px(12));
            grid.setItemAnimator(null);
            grid.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            gridLayout = new GridLayoutManager(activity, 6);
            grid.setLayoutManager(gridLayout);
            adapter = new GridAdapter();
            grid.setAdapter(adapter);
            body.addView(grid, new FrameLayout.LayoutParams(FULL, FULL));
            noResults = text("", 26, theme.textSecondary);
            body.addView(noResults, center(WRAP, WRAP));
            updateGalleryLabels();
            updateSyncStatus();
            renderHero(active());
        }
        if (restoreFocus) root.post(() -> {
            if (closed || detail != null || statusOpen) return;
            View target = focus.isEmpty() ? null : root.findViewWithTag(focus);
            if (target != null) target.requestFocus();
            else {
                activeKey = remembered;
                focusContent();
            }
        });
    }

    private static String sourceLabel(String mode) {
        if (CoreBridge.DRIVE_QUARK.equals(mode)) return "夸克网盘";
        if (CoreBridge.DRIVE_XUNLEI.equals(mode)) return "迅雷云盘";
        if (CoreBridge.DRIVE_STREAM.equals(mode)) return "网络串流";
        return "本地 / USB";
    }

    private void showSources() {
        List<String> modes = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        modes.add("");
        labels.add("全部来源");
        Set<String> present = new HashSet<>();
        for (PosterWallTitle title : titles) for (PosterLibrary.Item item : title.files) present.add(item.mode);
        for (String mode : Arrays.asList(CoreBridge.DRIVE_QUARK, CoreBridge.DRIVE_XUNLEI,
                CoreBridge.DRIVE_LOCAL, CoreBridge.DRIVE_STREAM)) {
            if (present.contains(mode)) { modes.add(mode); labels.add(sourceLabel(mode)); }
        }
        labels.add("连接网盘");
        labels.add("管理媒体来源");
        TvDialogs.showOptions(activity, null, "媒体来源", labels, modes.indexOf(source), index -> {
            if (index == modes.size()) { connectDrive.run(); return; }
            if (index > modes.size()) { openSources.run(); return; }
            source = modes.get(index);
            renderGallery(true, "sources");
        });
    }

    private void updateSyncStatus() {
        List<String> lines = PosterAutoSync.sourceStatus();
        String message = TextUtils.join("\n", lines);
        if (message.isEmpty()) message = PosterAutoSync.status();
        if (emptyStatus != null) {
            String intro = PosterAutoSync.sourceCount() == 0 ? "连接网盘后，影片会自动汇入海报墙。本地或 USB 目录也可加入。"
                    : "已连接的网盘、授权目录和收藏串流会自动汇入海报墙。";
            emptyStatus.setText(message.isEmpty() ? intro : intro + "\n" + message);
        }
        if (statusText != null) statusText.setText(message.isEmpty() ? "尚未发现已连接的来源" : message);
        if (syncButton != null) {
            String label = PosterAutoSync.running() ? "同步中" : "同步状态";
            ((TextView) syncButton.getChildAt(0)).setText(label);
            syncButton.setContentDescription(label);
        }
    }

    private void showSync() {
        statusOpen = true;
        root.removeCallbacks(updateFocusedHero);
        root.removeAllViews();
        releaseGalleryViews();
        LinearLayout panel = column();
        panel.setBackgroundColor(theme.bgSecondary);
        panel.setPadding(px(64), px(58), px(50), px(44));
        root.addView(panel, new FrameLayout.LayoutParams(FULL, FULL));
        panel.addView(text("来源同步", 54, theme.textPrimary));
        statusText = text("", 29, theme.textSecondary);
        statusText.setMaxLines(Integer.MAX_VALUE);
        statusText.setPadding(0, px(24), 0, px(28));
        ScrollView scroll = new ScrollView(activity);
        scroll.setFocusable(true);
        scroll.addView(statusText);
        panel.addView(scroll, new LinearLayout.LayoutParams(FULL, 0, 1));
        LinearLayout actions = new LinearLayout(activity);
        actions.setClipChildren(false);
        actions.setClipToPadding(false);
        TvFocusFrame back = button("返回海报墙", "return", this::onBack);
        actions.addView(back, buttonParams());
        actions.addView(button("立即同步", "retry", this::requestSync), buttonParams());
        actions.addView(button("连接网盘", "connect", connectDrive), buttonParams());
        actions.addView(button("管理来源", "manage", openSources), buttonParams());
        panel.addView(actions);
        updateSyncStatus();
        back.requestFocus();
    }

    void syncNow() {
        showSync();
        requestSync();
    }

    private void requestSync() {
        PosterAutoSync.manualSync(activity);
        TvNotice.show(activity, "已请求重新同步片库");
    }

    private void updateGalleryLabels() {
        count.setText(collectionId > 0 ? collectionName : "  " + visible.size() + (filter == 3 ? " 个合集" : " 部"));
        noResults.setVisibility(visible.isEmpty() ? View.VISIBLE : View.GONE);
        noResults.setText(filter == 3 && query.isEmpty() ? "匹配到同系列电影后，合集会出现在这里" : "没有符合条件的影片");
    }

    private Entry active() {
        for (Entry entry : visible) if (entry.key.equals(activeKey)) return entry;
        return visible.isEmpty() ? null : visible.get(0);
    }

    private void focusCard() {
        if (grid == null || visible.isEmpty()) return;
        int index = 0;
        for (int i = 0; i < visible.size(); i++) if (visible.get(i).key.equals(activeKey)) { index = i; break; }
        RecyclerView currentGrid = grid;
        int position = index;
        RecyclerView.ViewHolder visibleCard = currentGrid.findViewHolderForAdapterPosition(position);
        if (visibleCard != null && ((Card) visibleCard).frame.requestFocus()) return;
        currentGrid.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                currentGrid.getViewTreeObserver().removeOnPreDrawListener(this);
                if (grid == currentGrid && detail == null && !closed) {
                    RecyclerView.ViewHolder holder = currentGrid.findViewHolderForAdapterPosition(position);
                    if (holder != null) ((Card) holder).frame.requestFocus();
                    else currentGrid.requestFocus();
                }
                return true;
            }
        });
        gridLayout.scrollToPositionWithOffset(index, 0);
    }

    private void search() {
        if (!query.isEmpty()) {
            query = "";
            renderGallery(true, "search");
            return;
        }
        TvDialogs.showDualInput(activity, null, "搜索馆藏", "中文片名、原名或合集", "", null, null, false, "搜索",
                (value, ignored) -> { query = value.trim(); renderGallery(true, query.isEmpty() ? "search" : ""); });
    }

    private void renderHero(Entry entry) {
        hero.removeAllViews();
        if (entry == null) {
            boolean empty = titles.isEmpty();
            if (empty) {
                ImageView theatre = image(ImageView.ScaleType.CENTER_CROP);
                theatre.setImageResource(R.drawable.poster_screening_room);
                hero.addView(theatre, new FrameLayout.LayoutParams(FULL, FULL));
                View shade = new View(activity);
                shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[]{0xE307080B, 0xB307080B, 0x2807080B, 0x0007080B}));
                hero.addView(shade, new FrameLayout.LayoutParams(FULL, FULL));
            } else background(hero, "Luma", "", "", null, null);
            LinearLayout copy = column();
            copy.setGravity(empty ? Gravity.BOTTOM : Gravity.CENTER_VERTICAL);
            copy.setPadding(px(58), px(38), px(48), empty ? px(76) : px(38));
            copy.addView(text(empty ? "我的海报墙" : filter == 3 ? "电影合集" : "我的馆藏", 70, theme.textPrimary));
            if (empty) {
                emptyStatus = text("", 29, theme.textSecondary);
                emptyStatus.setMaxLines(5);
                emptyStatus.setPadding(0, px(14), 0, px(28));
                copy.addView(emptyStatus);
                LinearLayout actions = new LinearLayout(activity);
                actions.setClipChildren(false);
                actions.setClipToPadding(false);
                browse = button("连接网盘", "connect", connectDrive);
                browse.setPrimaryAction(true);
                actions.addView(browse, buttonParams());
                actions.addView(button("管理来源", "add", openSources), buttonParams());
                syncButton = button("同步状态", "sync", this::showSync);
                actions.addView(syncButton, buttonParams());
                actions.addView(button("元数据设置", "settings", openSettings), buttonParams());
                copy.addView(actions);
                updateSyncStatus();
            }
            hero.addView(copy, new FrameLayout.LayoutParams(FULL, FULL));
            return;
        }
        PosterWallTitle title = entry.title;
        PosterLibrary.Item version = preferredFormat(title);
        if (version == null) version = title.preferred;
        background(hero, entry.name(), title.value("backdrop"), "", version, title.progress.get(version.key));
        LinearLayout copy = column();
        copy.setPadding(px(46), px(20), px(24), px(22));
        copy.setGravity(Gravity.BOTTOM);
        copy.addView(text(entry.collection ? "电影合集" : title.series ? "剧集" : "电影", 21, theme.textSecondary));
        titleArt(copy, entry.name(), entry.collection ? "" : title.value("logo"), 62, 92);
        String added = filter == 0 && entry.addedAt > 0 ? addedDate.format(new java.util.Date(entry.addedAt)) + " 添加" : "";
        String facts = entry.collection ? entry.label() : PosterWallTitle.join("   ·   ", added, title.facts(),
                TextUtils.join(" / ", version.parsed.specs), title.files.size() > 1 ? title.editions() : "", title.sources());
        if (!facts.isEmpty()) copy.addView(text(facts, 25, theme.textPrimary));
        String overview = title.value("overview");
        if (!entry.collection && !overview.isEmpty()) {
            TextView blurb = text(overview, 23, theme.textSecondary);
            blurb.setPadding(0, px(7), 0, 0);
            blurb.setMaxLines(2);
            copy.addView(blurb);
        }
        hero.addView(copy, new FrameLayout.LayoutParams(px(1150), FULL));
    }

    void background(FrameLayout frame, String seed, String url, String original,
                    PosterLibrary.Item file, JSONObject watched) {
        CinemaArtworkView fallback = new CinemaArtworkView(activity, theme);
        fallback.configure(seed, theme, false, true, theme.cardRadiusPx);
        frame.addView(fallback, new FrameLayout.LayoutParams(FULL, FULL));
        if (file != null && url.isEmpty()) {
            ImageView preview = image(ImageView.ScaleType.CENTER_CROP);
            frame.addView(preview, new FrameLayout.LayoutParams(FULL, FULL));
            PosterPreview.load(activity, file, watched, preview, 1280);
        }
        ImageView backdrop = image(ImageView.ScaleType.CENTER_CROP);
        frame.addView(backdrop, new FrameLayout.LayoutParams(FULL, FULL));
        int width = activity.getResources().getDisplayMetrics().widthPixels;
        if (width >= 1920 && !original.isEmpty() && !original.equals(url)) {
            ImageView fullSize = image(ImageView.ScaleType.CENTER_CROP);
            frame.addView(fullSize, new FrameLayout.LayoutParams(FULL, FULL));
            art.load(backdrop, url, 1680, null);
            art.load(fullSize, original, Math.min(3840, width), null);
        } else art.load(backdrop, url, 1680, null);
        View shade = new View(activity);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xF20A0C10, 0xDA0A0C10, 0x620A0C10, 0x160A0C10}));
        frame.addView(shade, new FrameLayout.LayoutParams(FULL, FULL));
    }

    void titleArt(LinearLayout copy, String title, String url, int size, int height) {
        FrameLayout box = new FrameLayout(activity);
        TextView name = text(title, size, theme.textPrimary);
        name.setTypeface(LumaTheme.TYPE_BOLD);
        name.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(name, new FrameLayout.LayoutParams(FULL, FULL));
        if (!url.isEmpty()) {
            ImageView logo = image(ImageView.ScaleType.FIT_START);
            logo.setContentDescription(title);
            int pad = px(8);
            logo.setPadding(0, pad, 0, pad);
            box.addView(logo, new FrameLayout.LayoutParams(px(550), FULL, Gravity.START));
            art.load(logo, url, 600, () -> name.setVisibility(View.INVISIBLE));
        }
        copy.addView(box, new LinearLayout.LayoutParams(FULL, px(height)));
    }

    private final class GridAdapter extends RecyclerView.Adapter<Card> {
        GridAdapter() { setHasStableIds(true); }
        @Override public long getItemId(int position) {
            String key = visible.get(position).key;
            Long id = ids.get(key);
            if (id == null) { id = ++nextId; ids.put(key, id); }
            return id;
        }
        @Override public int getItemCount() { return visible.size(); }
        @Override public Card onCreateViewHolder(ViewGroup parent, int type) { return new Card(column()); }
        @Override public void onBindViewHolder(Card holder, int position) { holder.bind(visible.get(position)); }
        @Override public void onViewAttachedToWindow(Card holder) {
            if (holder.bound != null && holder.image.getDrawable() == null) holder.bind(holder.bound);
        }
        @Override public void onViewRecycled(Card holder) {
            holder.bound = null;
            holder.image.setTag(null);
            holder.image.setImageDrawable(null);
            holder.preview.setTag(null);
            holder.preview.setImageDrawable(null);
        }
    }

    private final class Card extends RecyclerView.ViewHolder {
        final TvFocusFrame frame;
        final CinemaArtworkView fallback;
        final ImageView image, preview;
        final TextView lettering, name, sub;
        final LinearLayout progress;
        final View elapsed, remaining;
        Entry bound;

        Card(LinearLayout item) {
            super(item);
            item.setPadding(px(10), px(9), px(10), px(11));
            item.setClipChildren(false);
            item.setClipToPadding(false);
            frame = new TvFocusFrame(activity, theme, TvFocusFrame.Style.CARD, theme.cardRadiusPx);
            FrameLayout ratio = new FrameLayout(activity) {
                @Override protected void onMeasure(int widthSpec, int heightSpec) {
                    int w = MeasureSpec.getSize(widthSpec);
                    super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(w * 3 / 2, MeasureSpec.EXACTLY));
                }
            };
            ratio.setClipChildren(false);
            ratio.addView(frame, new FrameLayout.LayoutParams(FULL, FULL));
            item.addView(ratio, new LinearLayout.LayoutParams(FULL, WRAP));
            fallback = new CinemaArtworkView(activity, theme);
            frame.addView(fallback, new FrameLayout.LayoutParams(FULL, FULL));
            preview = image(ImageView.ScaleType.CENTER_CROP);
            frame.addView(preview, new FrameLayout.LayoutParams(FULL, FULL));
            View captionShade = new View(activity);
            captionShade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0, 0x11000000, 0xCA06070B}));
            frame.addView(captionShade, new FrameLayout.LayoutParams(FULL, FULL));
            lettering = text("", 32, 0xFFF2EFE9);
            lettering.setMaxLines(3);
            lettering.setGravity(Gravity.BOTTOM);
            lettering.setTypeface(Typeface.SERIF, Typeface.BOLD);
            lettering.setPadding(px(18), 0, px(18), px(25));
            frame.addView(lettering, new FrameLayout.LayoutParams(FULL, FULL));
            image = image(ImageView.ScaleType.CENTER_CROP);
            frame.addView(image, new FrameLayout.LayoutParams(FULL, FULL));
            progress = new LinearLayout(activity);
            progress.setBackgroundColor(0xAA000000);
            elapsed = new View(activity);
            elapsed.setBackgroundColor(theme.accent);
            remaining = new View(activity);
            progress.addView(elapsed);
            progress.addView(remaining);
            frame.addView(progress, new FrameLayout.LayoutParams(FULL, px(7), Gravity.BOTTOM));
            name = text("", 26, theme.textPrimary);
            name.setPadding(0, px(8), 0, 0);
            sub = text("", 21, theme.textSecondary);
            item.addView(name);
            item.addView(sub);
            frame.setOnClickListener(v -> { if (bound != null) open(bound); });
            frame.setFocusObserver((view, focused) -> {
                if (focused && bound != null && detail == null) {
                    activeKey = bound.key;
                    root.removeCallbacks(updateFocusedHero);
                    root.postDelayed(updateFocusedHero, 120);
                }
            });
        }

        void bind(Entry entry) {
            bound = entry;
            name.setText(entry.name());
            sub.setText(entry.label());
            lettering.setText(entry.name());
            fallback.configure(entry.name(), theme, false, false, theme.cardRadiusPx);
            frame.setPaletteSeed(entry.key);
            frame.setContentDescription(entry.name() + "，" + entry.label());
            String url = entry.title.value("poster");
            if (url.isEmpty()) url = entry.title.value("textlessPoster");
            art.load(image, url, 540, null);
            PosterLibrary.Item edition = preferredFormat(entry.title);
            if (edition == null) edition = entry.title.preferred;
            JSONObject watched = entry.title.progress.get(edition.key);
            if (url.isEmpty()) PosterPreview.load(activity, edition, watched, preview, 480);
            else {
                preview.setTag(null);
                preview.setImageDrawable(null);
            }
            float ratio = watched == null || entry.collection ? 0 : WatchHistory.progressRatio(watched);
            progress.setVisibility(ratio > 0 ? View.VISIBLE : View.GONE);
            if (ratio > 0) {
                elapsed.setLayoutParams(new LinearLayout.LayoutParams(0, FULL, ratio));
                remaining.setLayoutParams(new LinearLayout.LayoutParams(0, FULL, 1 - ratio));
            }
        }
    }

    private void open(Entry entry) {
        root.removeCallbacks(updateFocusedHero);
        activeKey = entry.key;
        if (entry.collection) {
            collectionId = entry.title.collectionId();
            collectionName = entry.name();
            renderGallery(true, "");
        } else {
            detail = entry.title;
            PosterLibrary.Item version = preferredFormat(detail);
            chosenFile = version == null ? detail.preferred.key : version.key;
            renderDetail(true, "play");
        }
    }

    private PosterLibrary.Item selectedFile() {
        for (PosterLibrary.Item file : detail.files) if (file.key.equals(chosenFile)) return file;
        return detail.preferred;
    }

    private String focusedTag() {
        View v = root.findFocus();
        return v != null && v.getTag() instanceof String ? (String) v.getTag() : "";
    }

    private void renderDetail(boolean focus, String tag) {
        ScrollView oldFacts = root.findViewWithTag("facts-scroll");
        int scrollY = oldFacts == null ? 0 : oldFacts.getScrollY();
        releaseGalleryViews();
        root.removeAllViews();
        PosterWallDetail panel = new PosterWallDetail(this, detail, selectedFile());
        if (factsOpen) panel.facts(); else panel.show();
        if (focus) focusAction(tag.isEmpty() ? (factsOpen ? "return" : "play") : tag);
        ScrollView newFacts = root.findViewWithTag("facts-scroll");
        if (newFacts != null && scrollY > 0) newFacts.post(() -> newFacts.scrollTo(0, scrollY));
    }

    private void releaseGalleryViews() {
        grid = null;
        gridLayout = null;
        adapter = null;
        hero = null;
        count = null;
        noResults = null;
        browse = null;
        emptyStatus = null;
        syncButton = null;
    }

    private void focusAction(String key) {
        root.post(() -> {
            if (closed || detail == null) return;
            View target = root.findViewWithTag(key);
            if (target == null) target = root.findViewWithTag(factsOpen ? "return" : "play");
            if (target != null) target.requestFocus();
        });
    }

    void openFacts() { factsOpen = true; renderDetail(true, "return"); }

    void selectFile(PosterLibrary.Item file) {
        playTicket++;
        resolvingPlay = false;
        chosenFile = file.key;
        renderDetail(true, "play");
    }

    void play(boolean fromStart) {
        if (resolvingPlay) return;
        resolvingPlay = true;
        int request = ++playTicket;
        PosterLibrary.Item item = selectedFile();
        int loginCheck = CloudLogin.generation(item.mode);
        JSONObject work = detail.meta;
        boolean series = detail.matchedSeries();
        TvNotice.show(activity, "正在打开影片…");
        playback.execute(() -> {
            try {
                Intent intent = PosterLibrary.playIntent(activity, item, fromStart);
                if (work != null) {
                    intent.putExtra("tmdbId", work.optInt("tmdbId")).putExtra("tmdbSeries", series)
                            .putExtra("originalLanguage", work.optString("originalLanguage"));
                }
                activity.runOnUiThread(() -> {
                    if (request != playTicket) return;
                    resolvingPlay = false;
                    if (!closed && activity.hasWindowFocus() && detail != null && chosenFile.equals(item.key)) {
                        activity.startActivity(intent);
                    }
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (request != playTicket) return;
                    resolvingPlay = false;
                    if (closed || !observing) return;
                    if (!CloudLogin.requestFailed(item.mode, loginCheck, e))
                        TvNotice.show(activity, CloudLogin.failureMessage(e, "无法打开文件，请检查来源连接或文件权限"));
                });
            }
        });
    }

    private void scrapeNext() {
        if (closed || !observing || inFlight || scrapingPaused || !hasCredential) return;
        PosterWallTitle next = detail == null ? null : detail.aliasFor(chosenFile);
        Entry selected = active();
        if (next == null && selected != null) next = selected.title.aliasFor(selected.title.preferred.key);
        if (next == null || attempted.contains(next.key)) {
            next = null;
            if (grid != null) {
                for (int i = 0; i < grid.getChildCount(); i++) {
                    Card card = (Card) grid.getChildViewHolder(grid.getChildAt(i));
                    if (card.bound == null) continue;
                    PosterWallTitle alias = card.bound.title.aliasFor(card.bound.title.preferred.key);
                    if (alias != null && !attempted.contains(alias.key)) {
                        next = alias;
                        break;
                    }
                }
            }
        }
        while ((next == null || attempted.contains(next.key)) && !scanQueue.isEmpty()) next = scanQueue.remove();
        if (next == null || !attempted.add(next.key)) {
            if (!failedQueries.isEmpty()) {
                for (String key : failedQueries) {
                    PosterWallTitle failed = byQuery.get(key);
                    if (failed != null) { attempted.remove(key); scanQueue.add(failed); }
                }
                failedQueries.clear();
                delayScraping(60_000);
            }
            return;
        }
        inFlight = true;
        PosterWallTitle title = next;
        PosterMetadata service = metadata;
        int current = generation;
        scraping.execute(() -> {
            try {
                JSONObject data = service.lookup(title);
                activity.runOnUiThread(() -> {
                    if (closed || current != generation) return;
                    inFlight = false;
                    failedQueries.remove(title.key);
                    consecutiveFailures = 0;
                    updateMetadata(title, data);
                    scrapeNext();
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (closed || current != generation) return;
                    inFlight = false;
                    failedQueries.add(title.key);
                    consecutiveFailures = Math.min(6, consecutiveFailures + 1);
                    if (consecutiveFailures == 1 && observing) TvNotice.show(activity, "此条资料暂时无法获取，稍后自动重试");
                    delayScraping(Math.min(60_000, 1000L << (consecutiveFailures - 1)));
                });
            }
        });
    }

    private void delayScraping(long delayMs) {
        scrapingPaused = true;
        root.removeCallbacks(resumeScraping);
        if (observing && !closed) root.postDelayed(resumeScraping, delayMs);
    }

    private void updateMetadata(PosterWallTitle title, JSONObject data) {
        if (byQuery.get(title.key) != title) return;
        if (title.meta == data || title.meta != null && data != null && title.meta.toString().equals(data.toString())) return;
        title.meta = data;
        changedQueries.add(title.key);
        if (!observing) return;
        if (detail != null && detail.ownsQuery(title.key)) publishLibrary(false);
        else if (!publishScheduled) {
            publishScheduled = true;
            root.postDelayed(publishMatches, 300);
        }
    }

    private void refreshEntries() {
        List<Entry> previous = visible;
        buildVisible();
        List<Entry> current = visible;
        DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override public int getOldListSize() { return previous.size(); }
            @Override public int getNewListSize() { return current.size(); }
            @Override public boolean areItemsTheSame(int before, int after) {
                return previous.get(before).key.equals(current.get(after).key);
            }
            @Override public boolean areContentsTheSame(int before, int after) {
                Entry old = previous.get(before), updated = current.get(after);
                return old.members == updated.members && !membershipChanged(old.title, updated.title)
                        && !dirty(updated.title);
            }
        }, false).dispatchUpdatesTo(adapter);
        updateGalleryLabels();
    }

    void matchOptions() {
        if (!hasCredential) { openSettings.run(); return; }
        PosterWallTitle title = detail.aliasFor(chosenFile);
        if (title == null) return;
        String id = title.meta == null ? "" : String.valueOf(title.meta.optInt("tmdbId"));
        TvDialogs.showOptions(activity, selectedFile().name, "影片匹配", Arrays.asList("输入 TMDB 编号", "刷新影片资料", "恢复自动匹配"), -1,
                index -> {
                    if (index != 0) { match(title, index, 0); return; }
                    TvDialogs.showDualInput(activity, null, title.matchedSeries() ? "匹配剧集 TMDB 编号" : "匹配电影 TMDB 编号",
                            "TMDB 作品页的数字编号", id, null, null, false, "匹配", (value, ignored) -> {
                                try {
                                    int number = Integer.parseInt(value.trim());
                                    if (number <= 0) throw new NumberFormatException();
                                    match(title, 0, number);
                                } catch (NumberFormatException e) { TvNotice.show(activity, "请输入有效的 TMDB 数字编号"); }
                            });
                });
    }

    private void match(PosterWallTitle title, int action, int id) {
        int current = generation;
        boolean series = title.matchedSeries();
        PosterMetadata service = metadata;
        TvNotice.show(activity, "正在查询 TMDB…");
        scraping.execute(() -> {
            try {
                if (action == 2) service.clearMatch(title);
                JSONObject data = action == 0 ? service.matchById(title, id, series) : service.refresh(title);
                activity.runOnUiThread(() -> {
                    if (closed || current != generation) return;
                    updateMetadata(title, data);
                    TvNotice.show(activity, data == null ? "未找到匹配的作品" : "已更新影片资料");
                    scrapingPaused = false;
                    scrapeNext();
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> { if (!closed && current == generation) TvNotice.show(activity, "匹配失败，请检查编号或元数据设置"); });
            }
        });
    }

    int px(int design) { return LumaTheme.px(activity, design); }
    FrameLayout.LayoutParams center(int w, int h) { return new FrameLayout.LayoutParams(w, h, Gravity.CENTER); }
    LinearLayout column() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }
    TextView text(String label, int size, int color) {
        TextView view = new TextView(activity);
        view.setText(label);
        LumaTheme.applyTextPx(view, activity, size);
        view.setTypeface(LumaTheme.TYPE_MEDIUM);
        view.setTextColor(color);
        view.setMaxLines(1);
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }
    ImageView image(ImageView.ScaleType scale) {
        ImageView image = new ImageView(activity);
        image.setScaleType(scale);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }
    TvFocusFrame button(String title, String key, Runnable click) {
        TvFocusFrame button = new TvFocusFrame(activity, theme, TvFocusFrame.Style.BUTTON, theme.buttonRadiusPx);
        TextView label = text(title, 25, theme.textPrimary);
        label.setGravity(Gravity.CENTER);
        label.setPadding(px(21), 0, px(21), 0);
        button.setTag(key);
        button.bindText(label, theme.textPrimary);
        button.setContentDescription(title);
        button.addView(label, center(WRAP, FULL));
        button.setOnClickListener(v -> click.run());
        return button;
    }
    LinearLayout.LayoutParams buttonParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, px(58));
        lp.rightMargin = px(12);
        return lp;
    }
}

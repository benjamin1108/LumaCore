package dev.luma.tv;

import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.recyclerview.widget.DiffUtil;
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
    private static final String[] FILTERS = {"全部", "电影", "剧集", "合集"};
    private static final int COVER_EDGE = 360;
    private static final List<String> FORMATS = Arrays.asList("所有格式", "4K", "Dolby Vision", "HDR", "Atmos", "REMUX");
    final MainActivity activity;
    final LumaTheme theme;
    final PosterWallArtwork art;
    final PosterBackdrop backdrop;
    final FrameLayout root;
    final FrameLayout overlay;
    private LinearLayout gallery;
    private int pageGeneration;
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
    private PosterGrid grid;
    private int activeSlot;
    private int prefetchedRow = -1;
    private GridAdapter adapter;
    private FrameLayout hero;
    private GalleryHeader header;
    private TextView count, noResults, emptyStatus, statusText;
    private TvFocusFrame syncButton;
    private TvFocusFrame browse;
    private final Map<String, Long> ids = new HashMap<>();
    private long nextId;
    private long loadedRevision = -1;
    private boolean reading, fullReadPending, observing;
    private boolean pendingPublication, pendingFull;
    private final Runnable syncListener = this::syncChanged;
    private final Set<String> changedQueries = new HashSet<>();
    private final Runnable publishMatches = () -> publishLibrary(false);
    private final Runnable updateFocusedHero = () -> {
        if (!closed && observing && !statusOpen && detail == null && hero != null) {
            renderHero(active());
            prepareNextRow();
        }
    };

    PosterWall(MainActivity activity, Runnable openSources, Runnable openMetadataSettings, Runnable connectDrive) {
        this.activity = activity;
        this.openSources = openSources;
        this.openSettings = openMetadataSettings;
        this.connectDrive = connectDrive;
        theme = LumaTheme.resolve(activity);
        art = PosterWallArtwork.get(activity);
        backdrop = new PosterBackdrop(activity);
        art.warmHome(COVER_EDGE);
        root = new FrameLayout(activity);
        overlay = new FrameLayout(activity);
        root.addView(text("正在打开影视库…", 30, theme.textSecondary), center(WRAP, WRAP));
        refresh();
    }

    View view() { return root; }

    /** Prefer the most recently added work with art in the connected drive's current library. */
    void showDriveArtwork(String mode, String scope, ImageView target) {
        PosterWallTitle newest = null;
        long added = Long.MIN_VALUE;
        for (PosterWallTitle title : titles) {
            if (title.value("backdrop").isEmpty() && title.value("poster").isEmpty()) continue;
            for (PosterLibrary.Item item : title.files) {
                if (item.addedAt > added && mode.equals(item.mode) && scope.equals(item.scope)) {
                    newest = title;
                    added = item.addedAt;
                }
            }
        }
        if (newest == null) return;
        String wide = newest.value("backdrop"), poster = newest.value("poster");
        int revision = CloudLogin.accountRevision();
        art.loadLocal(target, PosterLibrary.keyOf("drive-cover", mode, scope, wide, poster), () -> {
            android.graphics.Bitmap cached = art.cachedPicture(wide, 800);
            return cached != null ? cached : art.cachedPicture(poster, 360);
        }, () -> {
            if (!closed && revision == CloudLogin.accountRevision()) target.setVisibility(View.VISIBLE);
        });
    }

    boolean catalogReady() { return !loading; }

    boolean waitingForPictures() {
        if (!backdrop.ready()) return true;
        if (grid == null || visible.isEmpty()) return false;
        if (grid.getChildCount() == 0) return true;
        for (int i = 0; i < grid.getChildCount(); i++) {
            Card card = (Card) grid.getChildViewHolder(grid.getChildAt(i));
            if (art.loading(card.image) || art.loading(card.preview)) return true;
        }
        return false;
    }

    void setCovered(boolean covered) {
        // Android can grant an explicit requestFocus() to a visible child of
        // an invisible parent. Block late layout and publication callbacks too.
        root.setDescendantFocusability(covered ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : ViewGroup.FOCUS_AFTER_DESCENDANTS);
        root.setVisibility(covered ? View.INVISIBLE : View.VISIBLE);
        if (covered) {
            pageGeneration++;
            focusWhenReady = false;
            root.removeCallbacks(updateFocusedHero);
        }
    }

    void pause() {
        observing = false;
        pageGeneration++;
        playTicket++;
        resolvingPlay = false;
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
        PosterAutoSync.sync(activity, false);
        fullReadPending = true;
        resumeTab();
    }

    void resumeTab() {
        if (closed) return;
        if (!observing) {
            observing = true;
            PosterAutoSync.addListener(syncListener);
            scrapingPaused = false;
        }
        if (pendingPublication || !changedQueries.isEmpty()) publishLibrary(false);
        updateSyncStatus();
        if (fullReadPending || loadedRevision != PosterAutoSync.revision()) readLibrary();
        else scrapeNext();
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
                Map<String, PosterWallTitle> fresh = new LinkedHashMap<>();
                List<PosterWallTitle> updates = new ArrayList<>();
                Set<String> modified = new HashSet<>();
                for (PosterWallTitle title : list) {
                    PosterWallTitle old = previous.get(title.key);
                    if (!full && old != null && sameFiles(old, title)) {
                        fresh.put(old.key, old);
                    } else {
                        fresh.put(title.key, title);
                        modified.add(title.key);
                        updates.add(title);
                    }
                }
                if (!full && modified.isEmpty() && fresh.size() == previous.size()) {
                    activity.runOnUiThread(() -> { if (!closed) finishRead(readRevision); });
                    return;
                }
                PosterMetadata available = existing;
                boolean configured = previousCredentials;
                Set<String> cached = new HashSet<>();
                try {
                    if (full) {
                        PosterMetadata.Config config = PosterMetadata.Config.load(activity);
                        available = new PosterMetadata(activity, config);
                        configured = !config.tmdbToken.isEmpty();
                    }
                    if (available != null) cached.addAll(available.cachedForWall(updates));
                } catch (Exception e) {
                    // A damaged provider setting or cache must not hide playable files.
                    available = null;
                    configured = false;
                }
                // A return from playback re-reads history and provider settings. Keep
                // unchanged editions bound, including when the gallery is covered.
                if (full && !previous.isEmpty()) {
                    for (PosterWallTitle title : updates) {
                        PosterWallTitle old = previous.get(title.key);
                        if (old != null && sameFiles(old, title) && (old.meta == title.meta
                                || old.meta != null && title.meta != null && old.meta.toString().equals(title.meta.toString()))) {
                            fresh.put(title.key, old);
                            modified.remove(title.key);
                        }
                    }
                }
                PosterMetadata service = available;
                boolean credentials = configured;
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
                    attempted.addAll(cached);
                    failedQueries.removeAll(cached);
                    for (PosterWallTitle title : fresh.values()) if (!attempted.contains(title.key)) scanQueue.add(title);
                    publishLibrary(full);
                    if (observing && full && service == null) TvNotice.show(activity, "元数据暂不可用，仍可播放馆藏文件");
                    scrapeNext();
                    finishRead(readRevision);
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    if (closed) return;
                    if (loading) publishLibrary(true);
                    if (observing) TvNotice.show(activity, "暂时无法读取影视库，请重新打开");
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
                    || !a.folderId.equals(b.folderId) || !a.folderPath.equals(b.folderPath) || !a.directUri.equals(b.directUri)
                    || !a.disc.equals(b.disc) || !a.parsed.episodeBadge.equals(b.parsed.episodeBadge)) return false;
            JSONObject x = old.progress.get(a.key), y = current.progress.get(b.key);
            if ((x == null) != (y == null) || x != null && x.optLong("updatedAt") != y.optLong("updatedAt")) return false;
        }
        return true;
    }

    private void publishLibrary(boolean full) {
        if (closed) return;
        root.removeCallbacks(publishMatches);
        pendingFull |= full;
        if (!observing || grid != null && grid.navigating()) {
            pendingPublication = true;
            if (observing) root.postDelayed(publishMatches, 160);
            return;
        }
        full = pendingFull;
        pendingPublication = pendingFull = false;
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
        // A covered gallery still owns its adapter. Apply edits while hidden so the
        // same cards and the correct progress are ready on the very first frame back.
        if (grid != null && (statusOpen || detail != null)) refreshEntries();
        if (statusOpen) {
            updateSyncStatus();
        } else if (detail != null) {
            if (oldDetail == null || full || membershipChanged(oldDetail, detail) || dirty(detail))
                renderDetail(focus, tag);
        } else if (loading || oldDetail != null || wasEmpty != titles.isEmpty() || grid == null && !titles.isEmpty()) {
            renderGallery(focus, wasEmpty && !titles.isEmpty() ? "" : tag);
        } else if (grid != null) {
            refreshEntries();
            if (gridFocused && anchor != null && (moved || indexOf(activeKey) != grid.focusedIndex())) {
                String destination = activeKey;
                PosterGrid targetGrid = grid;
                int before = grid.navigation();
                int page = pageGeneration;
                root.post(() -> {
                    if (closed || page != pageGeneration || !observing || !root.isShown()
                            || detail != null || statusOpen || grid != targetGrid
                            || before != targetGrid.navigation() || !targetGrid.hasFocus()) return;
                    activeKey = destination;
                    focusCard();
                });
            }
            Entry active = active();
            if (full || moved || anchor == null || active == null || dirty(active.title) || !anchor.key.equals(active.key))
                renderHero(active);
        } else updateSyncStatus();
        changedQueries.clear();
        if (grid != null && filter == 0 && source.isEmpty() && format == 0 && query.isEmpty() && collectionId == 0)
            art.rememberHome(covers(0, PosterGrid.COLUMNS * 2));
        loading = false;
        focusWhenReady = false;
        activity.onWallPublished(this);
    }

    RecentPlay recent(JSONObject row) {
        String key = WatchHistory.stableKey(row);
        for (PosterWallTitle title : titles) {
            if (title.progress.isEmpty()) continue;
            for (PosterLibrary.Item file : title.files) {
                JSONObject record = title.progress.get(file.key);
                if (record != null && key.equals(WatchHistory.stableKey(record))
                        && row.optString("fileSpace").equals(record.optString("fileSpace")))
                    return new RecentPlay(row, title, file);
            }
        }
        return new RecentPlay(row, null, null);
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
        if (root.getVisibility() != View.VISIBLE) return;
        if (loading) { focusWhenReady = true; return; }
        if (statusOpen) {
            View back = root.findViewWithTag("return");
            if (back != null) back.requestFocus();
        } else if (detail != null) focusAction(factsOpen ? "return" : "play");
        else if (!visible.isEmpty()) focusCard();
        else if (browse != null) browse.requestFocus();
    }

    void leaveOverlay() {
        if (detail == null && !statusOpen) return;
        playTicket++;
        resolvingPlay = statusOpen = factsOpen = false;
        detail = null;
        returnToGallery("");
    }

    boolean onBack() {
        if (statusOpen) {
            statusOpen = false;
            returnToGallery("sync");
        } else if (factsOpen && detail != null) {
            factsOpen = false;
            renderDetail(true, "facts");
        } else if (detail != null) {
            playTicket++;
            resolvingPlay = false;
            detail = null;
            returnToGallery("");
        } else if (collectionId > 0) {
            activeKey = "collection/" + collectionId;
            collectionId = 0;
            renderGallery(true, "");
        } else if (!query.isEmpty()) {
            query = "";
            renderGallery(true, "");
        } else if (filter != 0 || format != 0 || !source.isEmpty()) {
            filter = 0;
            format = 0;
            source = "";
            renderGallery(true, "");
        } else return false;
        return true;
    }

    private static final class Entry {
        final PosterWallTitle title;
        final boolean collection;
        final String key;
        int rank;
        int members = 1;
        long addedAt;
        Entry(PosterWallTitle title, boolean collection) {
            this.title = title;
            this.collection = collection;
            key = collection ? "collection/" + title.collectionId() : title.key;
        }
        String name() { return collection ? title.value("collection") : title.name(); }
        String cover() {
            String url = title.value("poster");
            return url.isEmpty() ? title.value("textlessPoster") : url;
        }
        String label() { return collection ? members + " 部馆藏" : PosterWallTitle.join(" · ", title.release(), title.editions(), title.sources()); }
    }

    private List<String> covers(int start, int count) {
        List<String> urls = new ArrayList<>();
        for (int i = start; i >= 0 && i < Math.min(visible.size(), start + count); i++)
            urls.add(visible.get(i).cover());
        return urls;
    }

    private void prepareNextRow() {
        if (grid == null || !grid.hasFocus()) return;
        int position = grid.focusedIndex();
        if (position < 0) return;
        int row = position / PosterGrid.COLUMNS;
        int next = row == 0 ? 2 : row + (grid.focusedSlot() == 0 ? -1 : 1);
        if (next == prefetchedRow || next * PosterGrid.COLUMNS >= visible.size()) return;
        prefetchedRow = next;
        art.nextRow(covers(next * PosterGrid.COLUMNS, PosterGrid.COLUMNS), COVER_EDGE);
    }

    private void buildVisible() {
        prefetchedRow = -1;
        visible = matchingEntries(query);
    }

    private List<Entry> matchingEntries(String query) {
        List<Entry> result = new ArrayList<>();
        Map<Integer, Entry> collections = new LinkedHashMap<>();
        TitleSearch search = query.isEmpty() ? null : new TitleSearch(query);
        for (PosterWallTitle title : titles) {
            if (filter == 1 && title.series || filter == 2 && !title.series) continue;
            if ((format != 0 || !source.isEmpty()) && preferredFormat(title) == null) continue;
            if (collectionId > 0 && title.collectionId() != collectionId) continue;
            int rank = search == null ? 0 : search.rank(title);
            if (rank == TitleSearch.NONE) continue;
            if (filter == 3 && collectionId == 0) {
                int id = title.collectionId();
                if (id <= 0 || title.value("collection").isEmpty()) continue;
                Entry series = collections.get(id);
                if (series == null) {
                    series = new Entry(title, true);
                    series.rank = rank;
                    collections.put(id, series);
                    result.add(series);
                } else {
                    series.members++;
                    series.rank = Math.min(series.rank, rank);
                }
            } else {
                Entry entry = new Entry(title, false);
                entry.rank = rank;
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
        if (search != null) Collections.sort(result, (a, b) -> Integer.compare(a.rank, b.rank));
        return result;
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
        int pageId = ++pageGeneration;
        root.removeCallbacks(updateFocusedHero);
        String remembered = activeKey;
        detail = null;
        factsOpen = false;
        emptyStatus = null;
        syncButton = null;
        statusText = null;
        overlay.removeAllViews();
        root.removeAllViews();
        releaseGalleryViews();
        buildVisible();
        LinearLayout page = column();
        gallery = page;
        root.addView(page, new FrameLayout.LayoutParams(FULL, FULL));
        hero = new FrameLayout(activity);
        page.addView(hero, new LinearLayout.LayoutParams(FULL, titles.isEmpty() ? 0 : px(224), titles.isEmpty() ? 1 : 0));
        LinearLayout tools = new LinearLayout(activity);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.setClipChildren(false);
        tools.setClipToPadding(false);
        tools.setPadding(px(10), px(8), px(10), px(8));
        if (titles.isEmpty()) {
            renderHero(null);
        } else {
            page.addView(tools, new LinearLayout.LayoutParams(FULL, px(80)));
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
            tools.addView(button(query.isEmpty() ? "搜索" : "修改搜索", "search", this::search), buttonParams());
            browse = button(source.isEmpty() ? "来源" : sourceLabel(source), "sources", this::showSources);
            tools.addView(browse, buttonParams());
            syncButton = button("同步状态", "sync", this::showSync);
            tools.addView(syncButton, buttonParams());
            tools.addView(button("元数据", "settings", openSettings), buttonParams());
            FrameLayout body = new FrameLayout(activity);
            page.addView(body, new LinearLayout.LayoutParams(FULL, 0, 1));
            grid = new PosterGrid(activity);
            adapter = new GridAdapter();
            grid.setAdapter(adapter);
            if (visible.size() > PosterGrid.COLUMNS * 2) adapter.warmRow(grid);
            int initial = indexOf(remembered);
            if (initial >= PosterGrid.COLUMNS) grid.positionRow(initial, activeSlot);
            body.addView(grid, new FrameLayout.LayoutParams(FULL, FULL));
            noResults = text("", 26, theme.textSecondary);
            body.addView(noResults, center(WRAP, WRAP));
            updateGalleryLabels();
            updateSyncStatus();
            renderHero(active());
        }
        PosterGrid rendered = grid;
        int ticket = rendered == null ? 0 : rendered.navigation();
        if (restoreFocus) root.post(() -> {
            if (closed || !observing || !root.isShown() || pageId != pageGeneration || detail != null || statusOpen || grid != rendered
                    || rendered != null && rendered.navigation() != ticket) return;
            View target = focus.isEmpty() ? null : root.findViewWithTag(focus);
            if (target != null) target.requestFocus();
            else {
                activeKey = remembered;
                focusContent();
            }
        });
    }

    private void coverGallery() {
        pageGeneration++;
        root.removeCallbacks(updateFocusedHero);
        if (gallery != null) {
            gallery.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            gallery.setVisibility(View.INVISIBLE);
        } else if (overlay.getParent() == null) root.removeAllViews();
        if (overlay.getParent() == null) root.addView(overlay, new FrameLayout.LayoutParams(FULL, FULL));
        overlay.removeAllViews();
    }

    private void returnToGallery(String tag) {
        if (gallery == null || (grid == null) != titles.isEmpty()) {
            renderGallery(true, tag);
            return;
        }
        pageGeneration++;
        statusText = null;
        String destination = activeKey;
        int slot = activeSlot;
        root.removeView(overlay);
        overlay.removeAllViews();
        gallery.setVisibility(View.VISIBLE);
        gallery.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        activeKey = destination;
        activeSlot = slot;
        updateSyncStatus();
        View target = tag.isEmpty() ? null : gallery.findViewWithTag(tag);
        if (target == null || !target.requestFocus()) focusContent();
        root.removeCallbacks(updateFocusedHero);
        renderHero(active());
        prepareNextRow();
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
            String intro = PosterAutoSync.sourceCount() == 0 ? "连接网盘后，影片会自动汇入影视库。本地或 USB 目录也可加入。"
                    : "已连接的网盘、授权目录和收藏串流会自动汇入影视库。";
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
        backdrop.setVisibility(View.GONE);
        coverGallery();
        LinearLayout panel = column();
        panel.setBackgroundColor(theme.bgSecondary);
        panel.setPadding(px(64), px(58), px(50), px(44));
        overlay.addView(panel, new FrameLayout.LayoutParams(FULL, FULL));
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
        TvFocusFrame back = button("返回影视库", "return", this::onBack);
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
        TvNotice.show(activity, "已请求重新同步影视库");
    }

    private void updateGalleryLabels() {
        count.setSingleLine(true);
        count.setEllipsize(TextUtils.TruncateAt.END);
        count.setText(!query.isEmpty() ? "  " + visible.size() + " 项 · " + query : collectionId > 0 ? collectionName : "  " + visible.size()
                + (filter == 3 ? " 个合集" : " 部 · 最近添加优先"));
        noResults.setVisibility(visible.isEmpty() ? View.VISIBLE : View.GONE);
        noResults.setText(filter == 3 && query.isEmpty() ? "匹配到同系列电影后，合集会出现在这里" : "没有符合条件的影片");
    }

    private Entry active() {
        for (Entry entry : visible) if (entry.key.equals(activeKey)) return entry;
        return visible.isEmpty() ? null : visible.get(0);
    }

    private int indexOf(String key) {
        for (int i = 0; i < visible.size(); i++) if (visible.get(i).key.equals(key)) return i;
        return -1;
    }

    private void focusCard() {
        if (grid == null || visible.isEmpty() || !grid.isShown()) return;
        int index = Math.max(0, indexOf(activeKey));
        RecyclerView.ViewHolder card = grid.findViewHolderForAdapterPosition(index);
        if (card != null && card.itemView.getTop() >= 0 && card.itemView.getBottom() <= grid.getHeight()
                && ((Card) card).frame.requestFocus()) return;
        grid.reveal(index, activeSlot);
    }

    private void search() {
        List<SearchPreview.Choice> choices = new ArrayList<>();
        Map<Integer, SearchPreview.Choice> collections = new HashMap<>();
        for (Entry entry : matchingEntries("")) {
            SearchPreview.Choice choice = new SearchPreview.Choice(entry.key, entry.name(),
                    entry.collection ? entry.members + " 部" : entry.title.release(), entry.cover());
            if (entry.collection) collections.put(entry.title.collectionId(), choice);
            else choice.addNames(entry.title);
            choices.add(choice);
        }
        if (!collections.isEmpty()) for (PosterWallTitle title : titles) {
            SearchPreview.Choice collection = collections.get(title.collectionId());
            if (collection != null && preferredFormat(title) != null) collection.addNames(title);
        }
        new TitleKeyboard(activity, "", query, choices, (value, choice) -> {
            if (closed || !observing) return;
            query = value;
            activeKey = choice == null ? "" : choice.key;
            activeSlot = 0;
            renderGallery(choice == null, "");
            if (choice != null) {
                int selected = indexOf(choice.key);
                if (selected >= 0) open(visible.get(selected));
                else focusContent();
            }
        });
    }

    private void renderHero(Entry entry) {
        if (entry == null) {
            header = null;
            hero.removeAllViews();
            boolean empty = titles.isEmpty();
            backdrop.showEmpty(empty);
            LinearLayout copy = column();
            copy.setGravity(empty ? Gravity.BOTTOM : Gravity.CENTER_VERTICAL);
            copy.setPadding(px(58), px(38), px(48), empty ? px(76) : px(38));
            copy.addView(text(empty ? "我的影视库" : filter == 3 ? "电影合集" : "我的影视库", 70, theme.textPrimary));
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
        backdrop.show(title, version, false);
        if (header == null) {
            hero.removeAllViews();
            header = new GalleryHeader();
        }
        header.bind(entry, version);
    }

    private final class GalleryHeader {
        final ImageView logo = image(ImageView.ScaleType.FIT_END);
        final TextView name = text("", 44, theme.textPrimary);
        final TextView facts = text("", 23, theme.textPrimary);
        final TextView source = text("", 21, theme.textSecondary);
        final TextView blurb = text("", 22, 0xFFCCD0D8);

        GalleryHeader() {
            FrameLayout.LayoutParams logoBox = new FrameLayout.LayoutParams(px(242), px(78), Gravity.END | Gravity.BOTTOM);
            logoBox.rightMargin = px(30);
            logoBox.bottomMargin = px(20);
            hero.addView(logo, logoBox);
            LinearLayout copy = column();
            copy.setPadding(px(32), px(10), px(24), px(10));
            copy.setGravity(Gravity.CENTER_VERTICAL);
            name.setTypeface(LumaTheme.TYPE_BOLD);
            blurb.setPadding(0, px(9), 0, 0);
            blurb.setMaxLines(2);
            copy.addView(name);
            copy.addView(facts);
            copy.addView(source);
            copy.addView(blurb);
            hero.addView(copy, new FrameLayout.LayoutParams(px(1080), FULL));
        }

        void bind(Entry entry, PosterLibrary.Item version) {
            PosterWallTitle title = entry.title;
            art.load(logo, entry.collection ? "" : title.value("logo"), 540, null);
            set(name, entry.name());
            String score = title.value("tmdbRating");
            set(facts, entry.collection ? entry.label() : PosterWallTitle.join("   ·   ", title.facts(),
                    score.isEmpty() ? "" : "TMDB  " + score, title.series || title.files.size() > 1 ? title.editions() : ""));
            String added = filter == 0 && entry.addedAt > 0 ? addedDate.format(new java.util.Date(entry.addedAt)) + " 添加" : "";
            set(source, entry.collection ? "" : PosterWallTitle.join("   ·   ",
                    TextUtils.join(" / ", version.parsed.specs), title.sources(), added));
            set(blurb, entry.collection ? "" : title.value("overview"));
        }

        private void set(TextView view, String value) {
            view.setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE);
            if (!TextUtils.equals(view.getText(), value)) view.setText(value);
        }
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
            // Reuse the gallery wordmark when opening the focused film.
            art.load(logo, url, 540, () -> {
                if (!name.isLaidOut()) name.setVisibility(View.INVISIBLE);
                else {
                    logo.setAlpha(0f);
                    logo.animate().alpha(1f).setDuration(180).start();
                    name.animate().alpha(0f).setDuration(150).withEndAction(() -> name.setVisibility(View.INVISIBLE)).start();
                }
            });
        }
        copy.addView(box, new LinearLayout.LayoutParams(FULL, px(height)));
    }

    private final class GridAdapter extends RecyclerView.Adapter<Card> {
        GridAdapter() { setHasStableIds(true); }

        // Build spare holders across idle frames so the first vertical scroll
        // doesn't have to inflate an entire row during one key event.
        void warmRow(PosterGrid owner) {
            owner.postDelayed(new Runnable() {
                int remaining = PosterGrid.COLUMNS;
                @Override public void run() {
                    if (closed || grid != owner || !owner.isAttachedToWindow()) return;
                    if (owner.navigating()) return;
                    RecyclerView.RecycledViewPool pool = owner.getRecycledViewPool();
                    if (pool.getRecycledViewCount(0) >= PosterGrid.COLUMNS) return;
                    pool.putRecycledView(createViewHolder(owner, 0));
                    if (--remaining > 0) owner.postOnAnimation(this);
                }
            }, 340);
        }
        @Override public long getItemId(int position) {
            String key = visible.get(position).key;
            Long id = ids.get(key);
            if (id == null) { id = ++nextId; ids.put(key, id); }
            return id;
        }
        @Override public int getItemCount() { return visible.size(); }
        @Override public Card onCreateViewHolder(ViewGroup parent, int type) { return new Card(((PosterGrid) parent).new Tile()); }
        @Override public void onBindViewHolder(Card holder, int position) { holder.bind(visible.get(position)); }
        @Override public void onViewAttachedToWindow(Card holder) {
            if (holder.bound == null) return;
            ImageView target = holder.bound.cover().isEmpty() ? holder.preview : holder.image;
            if (target.getDrawable() == null && !art.loading(target)) holder.bind(holder.bound);
        }
        @Override public void onViewRecycled(Card holder) {
            holder.bound = null;
            holder.frame.applyFocusVisuals(false, false);
            art.clear(holder.image);
            art.clear(holder.preview);
        }
    }

    private final class Card extends RecyclerView.ViewHolder {
        final TvFocusFrame frame;
        final FrameLayout placeholder;
        final CinemaArtworkView fallback;
        final ImageView image, preview;
        final TextView lettering, name, badge;
        final LinearLayout progress;
        final View elapsed, remaining;
        Entry bound;

        Card(LinearLayout item) {
            super(item);
            frame = new TvFocusFrame(activity, theme, TvFocusFrame.Style.CARD, Math.min(13, theme.cardRadiusPx));
            item.addView(frame, new LinearLayout.LayoutParams(WRAP, WRAP));
            placeholder = new FrameLayout(activity);
            frame.addView(placeholder, new FrameLayout.LayoutParams(FULL, FULL));
            fallback = new CinemaArtworkView(activity, theme);
            placeholder.addView(fallback, new FrameLayout.LayoutParams(FULL, FULL));
            preview = image(ImageView.ScaleType.CENTER_CROP);
            placeholder.addView(preview, new FrameLayout.LayoutParams(FULL, FULL));
            View captionShade = new View(activity);
            captionShade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0, 0x11000000, 0xCA06070B}));
            placeholder.addView(captionShade, new FrameLayout.LayoutParams(FULL, FULL));
            lettering = text("", 24, 0xFFF2EFE9);
            lettering.setMaxLines(3);
            lettering.setGravity(Gravity.BOTTOM);
            lettering.setTypeface(Typeface.SERIF, Typeface.BOLD);
            lettering.setPadding(px(18), 0, px(18), px(25));
            placeholder.addView(lettering, new FrameLayout.LayoutParams(FULL, FULL));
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
            badge = text("", 16, 0xFFFFFFFF);
            badge.setPadding(px(8), px(3), px(8), px(3));
            GradientDrawable chip = new GradientDrawable();
            chip.setColor(0xE0101218);
            chip.setCornerRadius(px(6));
            badge.setBackground(chip);
            FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP | Gravity.END);
            corner.setMargins(px(7), px(7), px(7), 0);
            frame.addView(badge, corner);
            name = text("", 22, theme.textSecondary);
            name.setGravity(Gravity.CENTER);
            name.setPadding(px(7), px(8), px(7), 0);
            item.addView(name, new LinearLayout.LayoutParams(FULL, px(38)));
            frame.setOnClickListener(v -> { if (bound != null) open(bound); });
            frame.setFocusObserver((view, focused) -> {
                name.setTextColor(focused ? theme.textPrimary : theme.textSecondary);
                if (focused && bound != null && detail == null && !statusOpen && root.isShown()) {
                    activeKey = bound.key;
                    if (grid != null) activeSlot = grid.focusedSlot();
                    prepareNextRow();
                    root.removeCallbacks(updateFocusedHero);
                    root.postDelayed(updateFocusedHero, 165);
                }
            });
        }

        void bind(Entry entry) {
            bound = entry;
            name.setText(entry.name());
            boolean multiple = entry.collection || entry.title.files.size() > 1;
            badge.setVisibility(multiple ? View.VISIBLE : View.GONE);
            if (multiple) badge.setText(entry.collection ? entry.label() : entry.title.editions());
            frame.setPaletteSeed(entry.key);
            frame.setContentDescription(entry.name() + "，" + entry.label());
            String url = entry.cover();
            art.load(image, url, COVER_EDGE, () -> placeholder.setVisibility(View.INVISIBLE));
            if (image.getDrawable() == null) {
                placeholder.setVisibility(View.VISIBLE);
                lettering.setText(entry.name());
                fallback.setVisibility(url.isEmpty() ? View.VISIBLE : View.INVISIBLE);
                if (url.isEmpty()) fallback.configure(entry.name(), theme, false, false, theme.cardRadiusPx);
            }
            PosterLibrary.Item edition = preferredFormat(entry.title);
            if (edition == null) edition = entry.title.preferred;
            JSONObject watched = entry.title.progress.get(edition.key);
            if (url.isEmpty()) PosterPreview.load(activity, edition, watched, preview, 480);
            else art.clear(preview);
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
        if (grid != null) activeSlot = grid.focusedSlot();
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
        coverGallery();
        PosterWallDetail panel = new PosterWallDetail(this, detail, selectedFile());
        if (factsOpen) panel.facts(); else panel.show();
        if (focus) focusAction(tag.isEmpty() ? (factsOpen ? "return" : "play") : tag);
        ScrollView newFacts = root.findViewWithTag("facts-scroll");
        if (newFacts != null && scrollY > 0) newFacts.post(() -> newFacts.scrollTo(0, scrollY));
    }

    private void releaseGalleryViews() {
        gallery = null;
        grid = null;
        adapter = null;
        hero = null;
        header = null;
        count = null;
        noResults = null;
        browse = null;
        emptyStatus = null;
        syncButton = null;
    }

    private void focusAction(String key) {
        int page = pageGeneration;
        root.post(() -> {
            if (closed || !observing || detail == null || page != pageGeneration) return;
            View target = overlay.findViewWithTag(key);
            if (target == null) target = overlay.findViewWithTag(factsOpen ? "return" : "play");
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
        int previousIndex = indexOf(activeKey);
        buildVisible();
        List<Entry> current = visible;
        // If a sync actually removed the selected title, stay in the same part of the wall.
        if (previousIndex >= 0 && !current.isEmpty() && indexOf(activeKey) < 0)
            activeKey = current.get(Math.min(previousIndex, current.size() - 1)).key;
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

package dev.luma.tv;

import android.Manifest;
import android.app.Activity;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.text.LineBreaker;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import dev.luma.tv.drive.QuarkDrive;
import dev.luma.tv.drive.XunleiAuth;
import dev.luma.tv.drive.XunleiCatalog;
import dev.luma.tv.ui.AuroraBackdropView;
import dev.luma.tv.ui.LumaIcons;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvDialogs;
import dev.luma.tv.ui.TvFocusFrame;
import dev.luma.tv.ui.TvNotice;
import dev.luma.tv.ui.TvProgressBar;
import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import org.json.JSONObject;

/**
 * Dual-Pane Series Detail & Cloud / Local / USB / SAF Directory Browser (Screen 2 across all 3 themes):
 * - Left pane: clean title, release details, original name, folder series stats,
 *   sidecar subtitle auto-match card, and quick playback / version selector buttons.
 * - Right pane: infinite-paginated RecyclerView with watch-history progress badges & natural episode sorting.
 */
public final class BrowserActivity extends Activity {
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_INITIAL_ID = "initialId";
    public static final String EXTRA_INITIAL_TITLE = "initialTitle";

    public static final String MODE_XUNLEI = CoreBridge.DRIVE_XUNLEI;
    public static final String MODE_QUARK = CoreBridge.DRIVE_QUARK;
    public static final String MODE_LOCAL = CoreBridge.DRIVE_LOCAL;

    private static final int REQ_STORAGE_PERM = 201;
    private static final int REQ_OPEN_SAF_TREE = 202;
    private static final int REQ_REAUTH = 203;

    private static final String LOCAL_ROOT_HUB = "__ROOT_HUB__";
    private static final String LOCAL_MEDIASTORE_ALL = "__MEDIASTORE_ALL__";
    private static final String LOCAL_ADD_SAF = "__ADD_SAF__";
    private static final String SAF_PREFIX = "saf:";

    private static final class Crumb {
        final String id;
        final String name;
        final int focusIndex;

        Crumb(String id, String name, int focusIndex) {
            this.id = id;
            this.name = name;
            this.focusIndex = focusIndex;
        }
    }

    private static final class DirItem {
        final String id;
        final String name;
        final String space;
        final String directUri;
        final boolean directory;
        final long size;
        final boolean specialAction;

        // Enriched fields
        final MediaTitleParser.Info parsed;
        final BrowserEntryLabel label;
        JSONObject historyRow;

        DirItem(String id, String name, String space, String directUri, boolean directory, long size, boolean specialAction) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.space = space == null ? "" : space;
            this.directUri = directUri == null ? "" : directUri;
            this.directory = directory;
            this.size = size;
            this.specialAction = specialAction;
            this.parsed = MediaTitleParser.parse(this.name);
            this.label = BrowserEntryLabel.from(parsed,
                    !directory && !specialAction && FolderMediaHelper.isVideoFilename(this.name), directory && !specialAction);
        }
    }

    private LumaTheme theme;
    private String mode = MODE_QUARK;
    private final Deque<Crumb> backStack = new ArrayDeque<>();
    private String currentFolderId = "";
    private String currentFolderName = "";
    private String restoreChildId;

    // Pagination state
    private int loadGen;
    private int mediaRequest;
    private boolean loadingMore = false;
    private boolean hasMorePages = false;
    private String xunleiNextCursor = "";
    private int quarkPage = 1;

    private static final class FolderPage {
        final List<DirItem> entries;
        final String nextCursor;
        final boolean hasMore;

        FolderPage(List<DirItem> entries, String nextCursor, boolean hasMore) {
            this.entries = entries;
            this.nextCursor = nextCursor;
            this.hasMore = hasMore;
        }
    }

    private final List<DirItem> allLoadedItems = new ArrayList<>();
    private final List<DirItem> visibleItems = new ArrayList<>();
    private DirItem activePreviewItem;
    private int lastFocusedAdapterPos = 0;

    // Views
    private AuroraBackdropView backdrop;
    private TextView tvBreadcrumb;
    private TextView tvClock;
    private TextView tvFilterLabel;
    private TextView tvSortLabel;
    private TextView tvEmptyStatus;

    private TextView tvKicker;
    private TextView tvDetailTitle;
    private TextView tvDetailSub;
    private TextView tvOriginalLabel;
    private TextView tvOriginalName;
    private TextView tvFolderStats;
    private LinearLayout subtitleMatchBox;
    private TextView tvSubtitleMatchFile;
    private TextView tvPrimaryBtnLabel;
    private TvFocusFrame btnPlayPrimary;
    private TvFocusFrame btnPlayRestart;
    private TvFocusFrame btnPickVariant;

    private RecyclerView recyclerView;
    private LinearLayoutManager layoutManager;
    private EntryAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LumaTheme.configureWindow(this);

        String m = getIntent().getStringExtra(EXTRA_MODE);
        if (MODE_XUNLEI.equals(m) || MODE_QUARK.equals(m) || MODE_LOCAL.equals(m)) {
            mode = m;
        }
        String initId = getIntent().getStringExtra(EXTRA_INITIAL_ID);
        String initTitle = getIntent().getStringExtra(EXTRA_INITIAL_TITLE);
        if (MODE_LOCAL.equals(mode)) {
            currentFolderId = TextUtils.isEmpty(initId) ? LOCAL_ROOT_HUB : initId;
            currentFolderName = TextUtils.isEmpty(initTitle) ? "本地影库与 USB" : initTitle;
        } else if (MODE_XUNLEI.equals(mode)) {
            currentFolderId = initId == null ? "" : initId;
            currentFolderName = TextUtils.isEmpty(initTitle) ? "迅雷云盘" : initTitle;
        } else {
            currentFolderId = TextUtils.isEmpty(initId) ? "0" : initId;
            currentFolderName = TextUtils.isEmpty(initTitle) ? "夸克网盘" : initTitle;
        }

        buildUi();
        if (MODE_LOCAL.equals(mode) && !hasLocalStoragePermission()) {
            requestLocalStoragePermission();
        }
        loadFolder(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        LumaTheme.configureWindow(this);
        updateClock();
        // Refresh watch history progress badges when returning from PlaybackActivity!
        if (!allLoadedItems.isEmpty()) {
            refreshHistoryMatches();
            adapter.notifyDataSetChanged();
            if (activePreviewItem != null) updateDetailPane(activePreviewItem);
        }
    }

    @Override
    protected void onPause() {
        mediaRequest++;
        super.onPause();
    }

    private void buildUi() {
        theme = LumaTheme.resolve(this);
        FrameLayout root = new FrameLayout(this);
        root.setClipChildren(false);

        backdrop = new AuroraBackdropView(this, theme);
        backdrop.transitionToSeed(currentFolderName);
        root.addView(backdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int padX = LumaTheme.px(this, 96);
        int padY = LumaTheme.px(this, 50);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setClipChildren(false);
        page.setClipToPadding(false);
        page.setPadding(padX, padY, padX, padY);

        // 1. Top Bar: Breadcrumb + Filter / Sort / Refresh + Clock
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setClipChildren(false);
        topBar.setClipToPadding(false);

        int srcIcon = MODE_XUNLEI.equals(mode)
                ? LumaIcons.XUNLEI
                : (MODE_QUARK.equals(mode) ? LumaIcons.QUARK : LumaIcons.STORAGE);
        ImageView ivSrc = new ImageView(this);
        ivSrc.setImageDrawable(LumaIcons.get(srcIcon, theme.accent));
        int sSz = LumaTheme.px(this, 30);
        topBar.addView(ivSrc, new LinearLayout.LayoutParams(sSz, sSz));

        tvBreadcrumb = new TextView(this);
        LumaTheme.applyTextPx(tvBreadcrumb, this, 26);
        tvBreadcrumb.setTypeface(LumaTheme.TYPE_BOLD);
        tvBreadcrumb.setTextColor(theme.textPrimary);
        tvBreadcrumb.setSingleLine(true);
        tvBreadcrumb.setEllipsize(TextUtils.TruncateAt.START);
        tvBreadcrumb.setPadding(LumaTheme.px(this, 14), 0, LumaTheme.px(this, 24), 0);
        topBar.addView(tvBreadcrumb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView[] filterOut = new TextView[1];
        TvFocusFrame btnFilter = createTopPill(filterLabelText(), LumaIcons.VIDEO, filterOut);
        tvFilterLabel = filterOut[0];
        btnFilter.setOnClickListener(v -> {
            CinemaPrefs.setBrowserVideoOnly(this, !CinemaPrefs.browserVideoOnly(this));
            tvFilterLabel.setText(filterLabelText());
            rebuildVisibleItems(true);
        });
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 54));
        flp.rightMargin = LumaTheme.px(this, 12);
        topBar.addView(btnFilter, flp);

        TextView[] sortOut = new TextView[1];
        TvFocusFrame btnSort = createTopPill(sortLabelText(), LumaIcons.LIST, sortOut);
        tvSortLabel = sortOut[0];
        btnSort.setOnClickListener(v -> {
            int next = (CinemaPrefs.browserSortMode(this) + 1) % 3;
            CinemaPrefs.setBrowserSortMode(this, next);
            tvSortLabel.setText(sortLabelText());
            rebuildVisibleItems(true);
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 54));
        slp.rightMargin = LumaTheme.px(this, 12);
        topBar.addView(btnSort, slp);

        TvFocusFrame btnRefresh = createTopPill("刷新", LumaIcons.REFRESH, null);
        btnRefresh.setOnClickListener(v -> loadFolder(false));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 54));
        rlp.rightMargin = LumaTheme.px(this, 24);
        topBar.addView(btnRefresh, rlp);

        tvClock = new TextView(this);
        LumaTheme.applyTextPx(tvClock, this, 34);
        tvClock.setTypeface(theme.isMonolith() ? LumaTheme.TYPE_LIGHT : LumaTheme.TYPE_MEDIUM);
        LumaTheme.applyTabularNums(tvClock);
        tvClock.setTextColor(theme.textPrimary);
        topBar.addView(tvClock);

        page.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2. Dual-Pane Content Body
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setClipChildren(false);
        body.setClipToPadding(false);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        bodyLp.topMargin = LumaTheme.px(this, 28);

        // ---- Left Column: Selected entry details and quick actions ----
        LinearLayout leftPane = new LinearLayout(this);
        leftPane.setOrientation(LinearLayout.VERTICAL);
        leftPane.setClipChildren(false);
        leftPane.setClipToPadding(false);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(
                LumaTheme.px(this, 680), ViewGroup.LayoutParams.MATCH_PARENT);
        leftLp.rightMargin = LumaTheme.px(this, 48);

        tvKicker = new TextView(this);
        LumaTheme.applyTextPx(tvKicker, this, 20);
        tvKicker.setTypeface(LumaTheme.TYPE_MEDIUM);
        tvKicker.setLetterSpacing(0.14f);
        tvKicker.setTextColor(theme.isMonolith() ? theme.accent : theme.textTertiary);
        leftPane.addView(tvKicker);

        tvDetailTitle = new TextView(this);
        LumaTheme.applyTextPx(tvDetailTitle, this, 46);
        tvDetailTitle.setTypeface(LumaTheme.TYPE_BOLD);
        tvDetailTitle.setTextColor(theme.textPrimary);
        tvDetailTitle.setMaxLines(2);
        tvDetailTitle.setEllipsize(TextUtils.TruncateAt.END);
        tvDetailTitle.setPadding(0, LumaTheme.px(this, 8), 0, LumaTheme.px(this, 8));
        leftPane.addView(tvDetailTitle);

        tvDetailSub = new TextView(this);
        LumaTheme.applyTextPx(tvDetailSub, this, 23);
        tvDetailSub.setTypeface(LumaTheme.TYPE_REGULAR);
        tvDetailSub.setTextColor(theme.textSecondary);
        leftPane.addView(tvDetailSub);

        tvFolderStats = new TextView(this);
        LumaTheme.applyTextPx(tvFolderStats, this, 24);
        tvFolderStats.setTypeface(theme.isMonolith() ? LumaTheme.TYPE_LIGHT : LumaTheme.TYPE_MEDIUM);
        LumaTheme.applyTabularNums(tvFolderStats);
        tvFolderStats.setTextColor(theme.textPrimary);
        tvFolderStats.setPadding(0, LumaTheme.px(this, 22), 0, 0);
        leftPane.addView(tvFolderStats);

        tvOriginalLabel = new TextView(this);
        LumaTheme.applyTextPx(tvOriginalLabel, this, 21);
        tvOriginalLabel.setTypeface(LumaTheme.TYPE_MEDIUM);
        tvOriginalLabel.setTextColor(theme.isMonolith() ? theme.accent : theme.textSecondary);
        tvOriginalLabel.setPadding(0, LumaTheme.px(this, 32), 0, LumaTheme.px(this, 6));
        leftPane.addView(tvOriginalLabel);

        tvOriginalName = new TextView(this);
        LumaTheme.applyTextPx(tvOriginalName, this, 24);
        tvOriginalName.setTextColor(theme.textPrimary);
        tvOriginalName.setMaxLines(5);
        tvOriginalName.setEllipsize(TextUtils.TruncateAt.END);
        tvOriginalName.setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE);
        tvOriginalName.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        leftPane.addView(tvOriginalName);

        // Sidecar Subtitle Auto-Match Card
        subtitleMatchBox = new LinearLayout(this);
        subtitleMatchBox.setOrientation(LinearLayout.VERTICAL);
        int sbPad = LumaTheme.px(this, 22);
        subtitleMatchBox.setPadding(sbPad, LumaTheme.px(this, 18), sbPad, LumaTheme.px(this, 18));
        subtitleMatchBox.setBackground(theme.makeGlassCard(
                this,
                theme.isMonolith() ? 0xFF151514 : 0x16FFFFFF,
                theme.surfaceBorder,
                theme.cardRadiusPx));
        LinearLayout.LayoutParams smLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        smLp.topMargin = LumaTheme.px(this, 26);

        TextView smHead = new TextView(this);
        smHead.setText("● 检测到同目录外挂字幕 · 自动匹配");
        LumaTheme.applyTextPx(smHead, this, 22);
        smHead.setTypeface(LumaTheme.TYPE_BOLD);
        smHead.setTextColor(theme.isAurora() ? 0xFF99F6E4 : theme.textPrimary);
        subtitleMatchBox.addView(smHead);

        tvSubtitleMatchFile = new TextView(this);
        LumaTheme.applyTextPx(tvSubtitleMatchFile, this, 21);
        tvSubtitleMatchFile.setTypeface(LumaTheme.TYPE_MONO);
        tvSubtitleMatchFile.setTextColor(theme.textSecondary);
        tvSubtitleMatchFile.setSingleLine(true);
        tvSubtitleMatchFile.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        tvSubtitleMatchFile.setPadding(0, LumaTheme.px(this, 6), 0, 0);
        subtitleMatchBox.addView(tvSubtitleMatchFile);

        leftPane.addView(subtitleMatchBox, smLp);

        leftPane.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));

        // Left Action Buttons Row
        LinearLayout leftActions = new LinearLayout(this);
        leftActions.setOrientation(LinearLayout.HORIZONTAL);
        leftActions.setClipChildren(false);
        leftActions.setClipToPadding(false);

        TextView[] pOut = new TextView[1];
        btnPlayPrimary = createActionButton("立即播放", LumaIcons.PLAY, true, pOut);
        tvPrimaryBtnLabel = pOut[0];
        btnPlayPrimary.setOnClickListener(v -> {
            if (activePreviewItem != null) activateItem(activePreviewItem, false, null);
        });
        LinearLayout.LayoutParams a1Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 68));
        a1Lp.rightMargin = LumaTheme.px(this, 14);
        leftActions.addView(btnPlayPrimary, a1Lp);

        btnPlayRestart = createActionButton("从头播放", LumaIcons.RESTART, false, null);
        btnPlayRestart.setOnClickListener(v -> {
            if (activePreviewItem != null) activateItem(activePreviewItem, true, null);
        });
        LinearLayout.LayoutParams a2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 68));
        a2Lp.rightMargin = LumaTheme.px(this, 14);
        leftActions.addView(btnPlayRestart, a2Lp);

        btnPickVariant = createActionButton("选择版本", LumaIcons.QUALITY, false, null);
        btnPickVariant.setOnClickListener(v -> {
            if (activePreviewItem != null) promptXunleiVariants(activePreviewItem);
        });
        leftActions.addView(btnPickVariant, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 68)));

        leftPane.addView(leftActions);
        body.addView(leftPane, leftLp);

        // ---- Right Column: Paginated Episode / Directory List ----
        FrameLayout rightPane = new FrameLayout(this);
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);

        recyclerView = new RecyclerView(this);
        // The pane clips scrolling rows below the toolbar. Focus rings can use the list's inner gutters.
        recyclerView.setClipToPadding(false);
        recyclerView.setPadding(LumaTheme.px(this, 10), LumaTheme.px(this, 6), LumaTheme.px(this, 10), LumaTheme.px(this, 20));
        layoutManager = new LinearLayoutManager(this, LinearLayoutManager.VERTICAL, false);
        recyclerView.setLayoutManager(layoutManager);
        recyclerView.setItemAnimator(null);
        adapter = new EntryAdapter();
        recyclerView.setAdapter(adapter);
        rightPane.addView(recyclerView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        tvEmptyStatus = new TextView(this);
        LumaTheme.applyTextPx(tvEmptyStatus, this, 28);
        tvEmptyStatus.setTypeface(LumaTheme.TYPE_MEDIUM);
        tvEmptyStatus.setTextColor(theme.textSecondary);
        tvEmptyStatus.setGravity(Gravity.CENTER);
        rightPane.addView(tvEmptyStatus, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        body.addView(rightPane, rightLp);
        page.addView(body, bodyLp);
        root.addView(page);
        setContentView(root);

        updateBreadcrumbText();
        updateClock();
    }

    private TvFocusFrame createTopPill(String text, int iconId, TextView[] labelOut) {
        TvFocusFrame f = new TvFocusFrame(this, theme, TvFocusFrame.Style.BUTTON, theme.buttonRadiusPx);
        f.setSurfaceColors(theme.surface, theme.surfaceBorder);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(LumaTheme.px(this, 20), 0, LumaTheme.px(this, 22), 0);

        ImageView iv = new ImageView(this);
        LumaIcons.IconDrawable ic = LumaIcons.get(iconId, theme.textPrimary);
        iv.setImageDrawable(ic);
        f.bindIcon(iv, ic, theme.textPrimary);
        int sz = LumaTheme.px(this, 22);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(sz, sz);
        ilp.rightMargin = LumaTheme.px(this, 10);
        row.addView(iv, ilp);

        TextView tv = new TextView(this);
        tv.setText(text);
        LumaTheme.applyTextPx(tv, this, 22);
        tv.setTypeface(LumaTheme.TYPE_MEDIUM);
        f.bindText(tv, theme.textPrimary);
        row.addView(tv);
        if (labelOut != null && labelOut.length > 0) labelOut[0] = tv;

        f.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        return f;
    }

    private TvFocusFrame createActionButton(String text, int iconId, boolean primary, TextView[] labelOut) {
        TvFocusFrame f = new TvFocusFrame(this, theme, TvFocusFrame.Style.BUTTON, theme.buttonRadiusPx);
        f.setPrimaryAction(primary);
        f.setSurfaceColors(primary ? 0x26FFFFFF : theme.surface, theme.surfaceBorder);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(LumaTheme.px(this, 24), 0, LumaTheme.px(this, 26), 0);

        ImageView iv = new ImageView(this);
        LumaIcons.IconDrawable ic = LumaIcons.get(iconId, theme.textPrimary);
        iv.setImageDrawable(ic);
        f.bindIcon(iv, ic, theme.textPrimary);
        int sz = LumaTheme.px(this, 24);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(sz, sz);
        ilp.rightMargin = LumaTheme.px(this, 10);
        row.addView(iv, ilp);

        TextView tv = new TextView(this);
        tv.setText(text);
        LumaTheme.applyTextPx(tv, this, 24);
        tv.setTypeface(LumaTheme.TYPE_BOLD);
        f.bindText(tv, theme.textPrimary);
        row.addView(tv);
        if (labelOut != null && labelOut.length > 0) labelOut[0] = tv;

        f.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        return f;
    }

    private String filterLabelText() {
        return CinemaPrefs.browserVideoOnly(this) ? "仅看视频" : "全部文件";
    }

    private String sortLabelText() {
        int s = CinemaPrefs.browserSortMode(this);
        return s == 0 ? "剧集排序" : (s == 1 ? "名称排序" : "体积排序");
    }

    private void updateClock() {
        if (tvClock != null) {
            tvClock.setText(new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date()));
        }
    }

    private void updateBreadcrumbText() {
        StringBuilder sb = new StringBuilder();
        for (Iterator<Crumb> it = backStack.descendingIterator(); it.hasNext();) {
            sb.append(it.next().name).append("  ›  ");
        }
        sb.append(currentFolderName);
        tvBreadcrumb.setText(sb.toString());
    }

    // ---- Directory Loading & Pagination ----

    private void loadFolder(boolean autoFocusResume) {
        TvNotice.dismiss(this);
        loadGen++;
        mediaRequest++;
        hasMorePages = false;
        xunleiNextCursor = "";
        quarkPage = 1;
        allLoadedItems.clear();
        visibleItems.clear();
        adapter.notifyDataSetChanged();

        updateDetailForEmptyFolder();
        updateBreadcrumbText();
        tvEmptyStatus.setVisibility(View.VISIBLE);
        tvEmptyStatus.setText("正在读取片库目录…");

        loadPage(autoFocusResume);
    }

    private void loadNextPageIfNeeded() {
        if (loadingMore || !hasMorePages) return;
        loadPage(false);
    }

    private void loadPage(boolean autoFocusResume) {
        loadingMore = true;
        final int gen = loadGen;
        final String folderId = currentFolderId;
        final String cursor = xunleiNextCursor;
        final int pageNumber = quarkPage;
        LumaApp.runIo(() -> {
            try {
                FolderPage page = fetchPageBlocking(folderId, cursor, pageNumber);
                matchHistory(page.entries, CoreBridge.historyAll(this));
                LumaApp.runMain(() -> {
                    if (gen != loadGen || isFinishing() || isDestroyed()) return;
                    loadingMore = false;
                    xunleiNextCursor = page.nextCursor;
                    quarkPage = pageNumber + 1;
                    hasMorePages = page.hasMore;
                    boolean focusList = pageNumber == 1 || visibleItems.isEmpty() || recyclerView.hasFocus();
                    allLoadedItems.addAll(page.entries);
                    rebuildVisibleItems(autoFocusResume, focusList);
                });
            } catch (Exception e) {
                LumaApp.runMain(() -> {
                    if (gen != loadGen || isFinishing() || isDestroyed()) return;
                    loadingMore = false;
                    if (e instanceof QuarkDrive.AuthExpiredException || e instanceof XunleiUnauthedException
                            || (e instanceof XunleiCatalog.HttpFailure && ((XunleiCatalog.HttpFailure) e).status == 401)) {
                        handleAuthExpired(mode, e.getMessage());
                    } else if (visibleItems.isEmpty()) {
                        showLoadError(e.getMessage());
                    } else {
                        LumaTheme.toast(this, "下一页读取失败，请重试或刷新目录");
                    }
                });
            }
        });
    }

    private FolderPage fetchPageBlocking(String folderId, String cursor, int pageNumber) throws Exception {
        List<DirItem> out = new ArrayList<>();
        if (MODE_XUNLEI.equals(mode)) {
            XunleiCatalog catalog = XunleiAuth.restoreCatalog(getApplicationContext());
            if (catalog == null) throw new XunleiUnauthedException("迅雷云盘未登录");
            XunleiCatalog.Page p = catalog.list(folderId, cursor);
            for (XunleiCatalog.Entry e : p.entries) {
                out.add(new DirItem(e.id, e.name, e.space, "", e.directory, e.size, false));
            }
            return new FolderPage(out, p.nextCursor, !TextUtils.isEmpty(p.nextCursor));
        }

        if (MODE_QUARK.equals(mode)) {
            QuarkDrive.Page p = QuarkDrive.list(getApplicationContext(), folderId, pageNumber);
            for (QuarkDrive.Entry e : p.entries) {
                out.add(new DirItem(e.id, e.name, "", "", e.directory, e.size, false));
            }
            return new FolderPage(out, "", p.hasMore);
        }

        // MODE_LOCAL
        return new FolderPage(listLocalDirectory(folderId), "", false);
    }

    private List<DirItem> listLocalDirectory(String folderId) throws IOException {
        List<DirItem> out = new ArrayList<>();
        if (LOCAL_ROOT_HUB.equals(folderId)) {
            out.add(new DirItem(LOCAL_MEDIASTORE_ALL, "本机全部视频合集（自动扫描）", "", "", true, 0L, false));
            File ext = Environment.getExternalStorageDirectory();
            if (ext != null && ext.exists()) {
                out.add(new DirItem(ext.getAbsolutePath(), "内部存储 · " + ext.getAbsolutePath(), "", "", true, 0L, false));
            }
            // Detect USB / OTG / external volumes
            File storageRoot = new File("/storage");
            File[] vols = storageRoot.listFiles();
            if (vols != null) {
                for (File v : vols) {
                    String n = v.getName();
                    if ("emulated".equals(n) || "self".equals(n)) continue;
                    if (v.isDirectory() && v.canRead()) {
                        out.add(new DirItem(v.getAbsolutePath(), "USB 外置存储 · " + n, "", "", true, 0L, false));
                    }
                }
            }
            for (CinemaPrefs.SavedEntry saf : CinemaPrefs.savedSafFolders(this)) {
                out.add(new DirItem(SAF_PREFIX + saf.uri, "授权目录 · " + saf.title, "", "", true, 0L, false));
            }
            out.add(new DirItem(LOCAL_ADD_SAF, "+ 添加本地 / USB / NAS 授权目录", "", "", false, 0L, true));
            return out;
        }

        if (LOCAL_MEDIASTORE_ALL.equals(folderId)) {
            String[] proj = {
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE
            };
            try (Cursor cur = getContentResolver().query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    proj,
                    null,
                    null,
                    MediaStore.Video.Media.DATE_MODIFIED + " DESC")) {
                if (cur != null) {
                    int idCol = cur.getColumnIndexOrThrow(MediaStore.Video.Media._ID);
                    int nameCol = cur.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME);
                    int sizeCol = cur.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE);
                    while (cur.moveToNext() && out.size() < 300) {
                        long id = cur.getLong(idCol);
                        String name = cur.getString(nameCol);
                        long sz = cur.getLong(sizeCol);
                        Uri uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
                        out.add(new DirItem(Long.toString(id), name, "", uri.toString(), false, sz, false));
                    }
                }
            }
            return out;
        }

        if (folderId.startsWith(SAF_PREFIX)) {
            return listSafDirectory(folderId.substring(SAF_PREFIX.length()));
        }

        File dir = new File(folderId);
        File[] files = dir.listFiles();
        if (files == null) throw new IOException("无法读取目录，请确认存储设备已连接，并检查目录访问授权。");
        for (File f : files) {
            if (f.getName().startsWith(".")) continue;
            boolean isDir = f.isDirectory();
            String uri = isDir ? "" : Uri.fromFile(f).toString();
            out.add(new DirItem(f.getAbsolutePath(), f.getName(), "", uri, isDir, isDir ? 0L : f.length(), false));
        }
        return out;
    }

    private List<DirItem> listSafDirectory(String rawUri) throws IOException {
        List<DirItem> out = new ArrayList<>();
        Uri parsed = Uri.parse(rawUri);
        String docId = DocumentsContract.isDocumentUri(this, parsed)
                ? DocumentsContract.getDocumentId(parsed)
                : DocumentsContract.getTreeDocumentId(parsed);
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(parsed, docId);
        String[] proj = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        };
        try (Cursor c = getContentResolver().query(childrenUri, proj, null, null, null)) {
            if (c == null) throw new IOException("无法读取授权目录，请确认设备已连接。");
            while (c.moveToNext()) {
                String childId = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                long size = c.isNull(3) ? 0L : c.getLong(3);
                if (TextUtils.isEmpty(name) || name.startsWith(".")) continue;
                boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                Uri docUri = DocumentsContract.buildDocumentUriUsingTree(parsed, childId);
                out.add(new DirItem(
                        isDir ? (SAF_PREFIX + docUri.toString()) : childId,
                        name,
                        "",
                        isDir ? "" : docUri.toString(),
                        isDir,
                        size,
                        false));
            }
        }
        return out;
    }

    private void refreshHistoryMatches() {
        matchHistory(allLoadedItems, CoreBridge.historyAll(this));
    }

    private void matchHistory(List<DirItem> items, List<JSONObject> history) {
        for (DirItem item : items) {
            if (item.directory || item.specialAction) {
                item.historyRow = null;
            } else {
                item.historyRow = WatchHistory.findMatch(history, mode, item.id, item.directUri, item.name);
            }
        }
    }

    private void rebuildVisibleItems(boolean focusPreferredItem) {
        rebuildVisibleItems(focusPreferredItem, true);
    }

    private void rebuildVisibleItems(boolean focusPreferredItem, boolean focusList) {
        boolean videoOnly = CinemaPrefs.browserVideoOnly(this);
        int sortMode = CinemaPrefs.browserSortMode(this);

        List<DirItem> dirs = new ArrayList<>();
        List<DirItem> files = new ArrayList<>();
        List<DirItem> actions = new ArrayList<>();

        for (DirItem it : allLoadedItems) {
            if (it.specialAction) {
                actions.add(it);
            } else if (it.directory) {
                dirs.add(it);
            } else {
                boolean isVid = FolderMediaHelper.isVideoFilename(it.name);
                if (!videoOnly || isVid) files.add(it);
            }
        }

        Collections.sort(dirs, (a, b) -> a.name.compareToIgnoreCase(b.name));
        Collections.sort(files, (a, b) -> {
            boolean va = FolderMediaHelper.isVideoFilename(a.name);
            boolean vb = FolderMediaHelper.isVideoFilename(b.name);
            if (va != vb) return va ? -1 : 1;
            if (sortMode == 2) return Long.compare(b.size, a.size);
            if (sortMode == 1) return a.name.compareToIgnoreCase(b.name);
            return FolderMediaHelper.compareEpisodeOrder(a.parsed, b.parsed);
        });

        visibleItems.clear();
        visibleItems.addAll(dirs);
        visibleItems.addAll(files);
        visibleItems.addAll(actions);
        adapter.notifyDataSetChanged();

        if (visibleItems.isEmpty()) {
            tvEmptyStatus.setVisibility(View.VISIBLE);
            updateDetailForEmptyFolder();
            if (hasMorePages) {
                tvEmptyStatus.setText("正在读取下一页…");
                loadNextPageIfNeeded();
            } else {
                tvEmptyStatus.setText(videoOnly ? "当前目录没有视频文件（可在顶部切换为「全部文件」）" : "此目录为空");
            }
            return;
        }
        tvEmptyStatus.setVisibility(View.GONE);

        int targetIdx = Math.min(Math.max(0, lastFocusedAdapterPos), visibleItems.size() - 1);
        if (focusPreferredItem) {
            // Auto-focus the most recently watched episode in this folder!
            long latestTs = -1L;
            int resumeIdx = -1;
            for (int i = 0; i < visibleItems.size(); i++) {
                JSONObject h = visibleItems.get(i).historyRow;
                if (h != null) {
                    long ts = h.optLong("updatedAt", 0L);
                    if (ts > latestTs) {
                        latestTs = ts;
                        resumeIdx = i;
                    }
                }
            }
            if (resumeIdx >= 0) targetIdx = resumeIdx;
            else targetIdx = 0;
        }

        if (!focusPreferredItem && activePreviewItem != null) {
            int previousIndex = visibleItems.indexOf(activePreviewItem);
            if (previousIndex >= 0) targetIdx = previousIndex;
        }
        if (restoreChildId != null) {
            for (int i = 0; i < visibleItems.size(); i++) {
                if (restoreChildId.equals(visibleItems.get(i).id)) {
                    targetIdx = i;
                    restoreChildId = null;
                    focusList = true;
                    break;
                }
            }
            if (restoreChildId != null && hasMorePages) {
                tvEmptyStatus.setVisibility(View.VISIBLE);
                tvEmptyStatus.setText("正在定位上次浏览的目录…");
                loadNextPageIfNeeded();
                return;
            }
            restoreChildId = null;
        }
        final int focusPos = targetIdx;
        lastFocusedAdapterPos = focusPos;
        final DirItem focusItem = visibleItems.get(focusPos);
        updateDetailPane(visibleItems.get(focusPos));
        if (!focusList) return;
        recyclerView.scrollToPosition(focusPos);
        recyclerView.post(() -> {
            if (activePreviewItem != focusItem) return;
            RecyclerView.ViewHolder vh = recyclerView.findViewHolderForAdapterPosition(focusPos);
            if (vh != null && vh.itemView != null) vh.itemView.requestFocus();
        });
    }

    private void handleAuthExpired(String driveId, String msg) {
        LumaTheme.toast(this, TextUtils.isEmpty(msg) ? "网盘授权已失效，请重新扫码" : msg);
        Intent i = new Intent(this, AuthActivity.class);
        i.putExtra(AuthActivity.EXTRA_DRIVE, driveId);
        i.putExtra(AuthActivity.EXTRA_OPEN_ON_SUCCESS, false);
        i.putExtra(AuthActivity.EXTRA_REAUTHORIZE, true);
        startActivityForResult(i, REQ_REAUTH);
    }

    private void showLoadError(String msg) {
        tvEmptyStatus.setVisibility(View.VISIBLE);
        tvEmptyStatus.setText(TextUtils.isEmpty(msg) ? "目录读取失败，请点击顶部「刷新」重试" : msg);
    }

    // ---- Left Detail Pane Live Sync ----

    private void updateDetailForEmptyFolder() {
        activePreviewItem = null;
        tvKicker.setText("DIRECTORY · 空目录");
        tvDetailTitle.setText(currentFolderName);
        tvDetailSub.setText("当前目录下没有可播放的媒体条目");
        tvOriginalLabel.setVisibility(View.GONE);
        tvOriginalName.setVisibility(View.GONE);
        tvDetailSub.setVisibility(View.VISIBLE);
        tvFolderStats.setText("0 部影片");
        subtitleMatchBox.setVisibility(View.GONE);
        btnPlayPrimary.setVisibility(View.GONE);
        btnPlayRestart.setVisibility(View.GONE);
        btnPickVariant.setVisibility(View.GONE);
    }

    private void updateDetailPane(DirItem item) {
        activePreviewItem = item;
        if (item == null) return;

        backdrop.transitionToSeed(item.label.title);
        tvDetailTitle.setText(item.label.title);
        tvDetailSub.setText(item.label.version);
        tvDetailSub.setVisibility(item.label.version.isEmpty() ? View.GONE : View.VISIBLE);
        boolean needsOriginal = !item.specialAction && (!item.label.title.equals(item.name)
                || item.name.length() > 20);
        tvOriginalLabel.setVisibility(needsOriginal ? View.VISIBLE : View.GONE);
        tvOriginalName.setVisibility(needsOriginal ? View.VISIBLE : View.GONE);
        if (needsOriginal) {
            tvOriginalLabel.setText(item.directory ? "原目录名   ·   列表中按 → 查看全文" : "原文件名   ·   列表中按 → 查看全文");
            tvOriginalName.setText(item.name);
        }
        if (item.directory || item.specialAction) {
            tvKicker.setText(item.specialAction ? "存储授权" : "目录");
            int count = 0;
            for (DirItem entry : allLoadedItems) {
                if (!entry.specialAction) count++;
            }
            tvFolderStats.setText("本层已载入 " + count + " 项");
            subtitleMatchBox.setVisibility(View.GONE);
            tvPrimaryBtnLabel.setText(item.specialAction ? "添加授权目录" : "打开目录");
            btnPlayPrimary.setVisibility(View.VISIBLE);
            btnPlayRestart.setVisibility(View.GONE);
            btnPickVariant.setVisibility(View.GONE);
            return;
        }

        boolean isVid = FolderMediaHelper.isVideoFilename(item.name);
        MediaTitleParser.Info info = item.parsed;
        boolean isEpisode = isVid && !info.episodeBadge.isEmpty();
        String typeTag = isVid ? "影片" : "文件";
        if (isEpisode) typeTag = "剧集";
        tvKicker.setText(typeTag);

        String stats = item.size > 0 ? "文件大小 " + CoreBridge.formatSize(item.size) : "";
        if (isEpisode) {
            int episodes = 0, watched = 0;
            for (DirItem entry : allLoadedItems) {
                if (entry.directory || entry.parsed.episodeBadge.isEmpty()
                        || !info.cleanTitle.equalsIgnoreCase(entry.parsed.cleanTitle)
                        || !FolderMediaHelper.isVideoFilename(entry.name)) continue;
                episodes++;
                if (entry.historyRow != null && CoreBridge.historyIsCompleted(entry.historyRow)) watched++;
            }
            if (episodes > 1) stats += (stats.isEmpty() ? "" : "\n") + "同剧已看 " + watched + "/" + episodes + " 集";
        }
        tvFolderStats.setText(stats);

        List<FolderMediaHelper.SiblingItem> subs = isVid
                ? FolderMediaHelper.findMatchingSubtitles(item.name, buildSiblingList())
                : Collections.emptyList();
        if (!subs.isEmpty()) {
            subtitleMatchBox.setVisibility(View.VISIBLE);
            tvSubtitleMatchFile.setText(subs.get(0).name + (subs.size() > 1 ? " 等 " + subs.size() + " 条字幕" : ""));
        } else {
            subtitleMatchBox.setVisibility(View.GONE);
        }

        if (isVid) {
            btnPlayPrimary.setVisibility(View.VISIBLE);
            boolean hasResume = item.historyRow != null
                    && item.historyRow.optLong("position", 0L) > 5_000L
                    && !CoreBridge.historyIsCompleted(item.historyRow);
            if (hasResume) {
                long rem = Math.max(0L, item.historyRow.optLong("duration") - item.historyRow.optLong("position"));
                tvPrimaryBtnLabel.setText("继续播放");
                if (rem > 0) {
                    tvFolderStats.setText((stats.isEmpty() ? "" : stats + "\n") + "剩余 " + CoreBridge.formatTime(rem));
                }
                btnPlayRestart.setVisibility(View.VISIBLE);
            } else {
                tvPrimaryBtnLabel.setText(info.episodeBadge.isEmpty() ? "立即播放" : ("播放 " + info.episodeBadge));
                btnPlayRestart.setVisibility(View.GONE);
            }
            btnPickVariant.setVisibility(MODE_XUNLEI.equals(mode) ? View.VISIBLE : View.GONE);
        } else {
            btnPlayPrimary.setVisibility(View.GONE);
            btnPlayRestart.setVisibility(View.GONE);
            btnPickVariant.setVisibility(View.GONE);
        }
    }

    private List<FolderMediaHelper.SiblingItem> buildSiblingList() {
        List<FolderMediaHelper.SiblingItem> out = new ArrayList<>(allLoadedItems.size());
        for (DirItem d : allLoadedItems) {
            if (!d.specialAction) {
                out.add(new FolderMediaHelper.SiblingItem(d.id, d.name, d.space, d.directUri, d.directory, d.size));
            }
        }
        return out;
    }

    // ---- Item Activation & Cloud Playback Launch ----

    private void activateItem(DirItem item, boolean forceFromBeginning, String preferredVariantLabel) {
        if (item.specialAction && LOCAL_ADD_SAF.equals(item.id)) {
            openSystemSafPicker();
            return;
        }
        if (item.directory) {
            restoreChildId = null;
            backStack.push(new Crumb(currentFolderId, currentFolderName, lastFocusedAdapterPos));
            currentFolderId = item.id;
            currentFolderName = item.name;
            lastFocusedAdapterPos = 0;
            loadFolder(true);
            return;
        }
        if (!FolderMediaHelper.isVideoFilename(item.name)) {
            if (FolderMediaHelper.isSubtitleFilename(item.name)) {
                LumaTheme.toast(this, "播放同目录影片时会自动匹配字幕");
            } else {
                LumaTheme.toast(this, "暂不支持打开此文件类型");
            }
            return;
        }

        List<FolderMediaHelper.SiblingItem> siblings = buildSiblingList();
        long resumeMs = 0L;
        if (!forceFromBeginning && item.historyRow != null && !CoreBridge.historyIsCompleted(item.historyRow)) {
            resumeMs = Math.max(0L, item.historyRow.optLong("position", 0L));
        }

        if (MODE_LOCAL.equals(mode)) {
            Intent play = new Intent(this, PlaybackActivity.class);
            play.setData(Uri.parse(item.directUri));
            play.putExtra("title", item.name);
            play.putExtra("driveId", CoreBridge.DRIVE_LOCAL);
            play.putExtra("fileId", item.id);
            play.putExtra("positionMs", resumeMs);
            if (item.directUri.startsWith("content:")) {
                play.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
            FolderMediaHelper.attachFolderPlaylist(play, item.id, item.name, siblings);
            startActivity(play);
            return;
        }

        // Cloud stream (Xunlei or Quark): resolve direct signed URL off main thread
        LumaTheme.toast(this, "正在准备播放…");
        final long startPos = resumeMs;
        final int request = ++mediaRequest;
        LumaApp.runIo(() -> {
            try {
                CoreBridge.ResolvedMedia rm = CoreBridge.resolveCloudMedia(
                        getApplicationContext(), mode, item.id, item.space, preferredVariantLabel);
                LumaApp.runMain(() -> {
                    if (request != mediaRequest || isFinishing() || isDestroyed()) return;
                    Intent play = new Intent(this, PlaybackActivity.class);
                    play.setData(Uri.parse(rm.url));
                    play.putExtra("title", item.name);
                    play.putExtra("driveId", mode);
                    play.putExtra("fileId", item.id);
                    play.putExtra("fileSpace", item.space);
                    play.putExtra("userAgent", rm.userAgent);
                    play.putExtra("variantLabel", rm.variantLabel);
                    if (!rm.subtitleGcid.isEmpty()) play.putExtra("subtitleGcid", rm.subtitleGcid);
                    play.putExtra("parallel", CinemaPrefs.parallelEnabled(this));
                    play.putExtra("positionMs", startPos);

                    FolderMediaHelper.attachFolderPlaylist(play, item.id, item.name, siblings);

                    startActivity(play);
                });
            } catch (QuarkDrive.AuthExpiredException e) {
                LumaApp.runMain(() -> {
                    if (request == mediaRequest) handleAuthExpired(MODE_QUARK, e.getMessage());
                });
            } catch (XunleiCatalog.HttpFailure e) {
                LumaApp.runMain(() -> {
                    if (request != mediaRequest) return;
                    if (e.status == 401) handleAuthExpired(MODE_XUNLEI, e.getMessage());
                    else LumaTheme.toast(this, e.getMessage());
                });
            } catch (Exception e) {
                LumaApp.runMain(() -> {
                    if (request == mediaRequest) LumaTheme.toast(
                            this, e.getMessage() == null ? "无法解析云盘播放链接" : e.getMessage());
                });
            }
        });
    }

    private void promptXunleiVariants(DirItem item) {
        if (!MODE_XUNLEI.equals(mode)) return;
        final int request = ++mediaRequest;
        LumaTheme.toast(this, "正在读取可用版本…");
        LumaApp.runIo(() -> {
            try {
                XunleiCatalog catalog = XunleiAuth.restoreCatalog(getApplicationContext());
                if (catalog == null) throw new IOException("迅雷未登录");
                List<XunleiCatalog.Variant> variants = catalog.variants(item.id, item.space);
                LumaApp.runMain(() -> {
                    if (request != mediaRequest || isFinishing() || isDestroyed()) return;
                    if (variants.isEmpty()) {
                        LumaTheme.toast(this, "暂无可选清晰度版本");
                        return;
                    }
                    List<String> labels = new ArrayList<>();
                    for (XunleiCatalog.Variant v : variants) {
                        labels.add(v.label + (v.original ? "  [原画高速]" : ""));
                    }
                    TvDialogs.showOptions(this, "STREAM VARIANT · 选择播放版本", item.parsed.cleanTitle, labels, TvDialogs.NO_SELECTION,
                            idx -> activateItem(item, false, variants.get(idx).label));
                });
            } catch (Exception e) {
                LumaApp.runMain(() -> {
                    if (request == mediaRequest) LumaTheme.toast(
                            this, e.getMessage() == null ? "获取版本失败" : e.getMessage());
                });
            }
        });
    }

    private static final class XunleiUnauthedException extends java.io.IOException {
        XunleiUnauthedException(String msg) { super(msg); }
    }

    // ---- Permissions & SAF ----

    private boolean hasLocalStoragePermission() {
        String perm = Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_VIDEO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        return checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestLocalStoragePermission() {
        String perm = Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_VIDEO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        requestPermissions(new String[] {perm}, REQ_STORAGE_PERM);
    }

    private void openSystemSafPicker() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
            startActivityForResult(intent, REQ_OPEN_SAF_TREE);
        } catch (Exception e) {
            LumaTheme.toast(this, "当前电视系统精简了目录选择器，可直接从「内部存储」或「USB 外置存储」进入");
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE_PERM) {
            loadFolder(false);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_REAUTH) {
            if (resultCode == RESULT_OK) loadFolder(true);
            else if (visibleItems.isEmpty()) showLoadError("授权未完成，请点击顶部「刷新」重新连接。");
        } else if (requestCode == REQ_OPEN_SAF_TREE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri treeUri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
            String seg = treeUri.getLastPathSegment();
            CinemaPrefs.addSafFolder(this, TextUtils.isEmpty(seg) ? "本地目录" : seg, treeUri.toString());
            loadFolder(false);
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (!backStack.isEmpty()) {
                restoreChildId = currentFolderId;
                Crumb prev = backStack.pop();
                currentFolderId = prev.id;
                currentFolderName = prev.name;
                lastFocusedAdapterPos = prev.focusIndex;
                loadFolder(false);
                return true;
            }
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && recyclerView.hasFocus()) {
            if (btnPlayPrimary.getVisibility() == View.VISIBLE) {
                btnPlayPrimary.requestFocus();
                return true;
            }
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                && (btnPlayPrimary.hasFocus() || btnPlayRestart.hasFocus() || btnPickVariant.hasFocus())) {
            if (btnPlayPrimary.hasFocus() && btnPlayRestart.isShown()) return btnPlayRestart.requestFocus();
            if (!btnPickVariant.hasFocus() && btnPickVariant.isShown()) return btnPickVariant.requestFocus();
            RecyclerView.ViewHolder vh = recyclerView.findViewHolderForAdapterPosition(lastFocusedAdapterPos);
            if (vh != null && vh.itemView != null) {
                vh.itemView.requestFocus();
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    // ---- RecyclerView Adapter for Directory / Episode List ----

    private final class EntryAdapter extends RecyclerView.Adapter<EntryAdapter.VH> {

        final class VH extends RecyclerView.ViewHolder {
            final TvFocusFrame frame;
            final TextView tvIndex;
            final ImageView ivIcon;
            final TextView tvTitle;
            final TextView tvSub;
            final TvProgressBar progressBar;
            final TextView tvSize;
            final TextView tvStatus;

            VH(TvFocusFrame frame, TextView tvIndex, ImageView ivIcon,
               TextView tvTitle, TextView tvSub, TvProgressBar progressBar, TextView tvSize, TextView tvStatus) {
                super(frame);
                this.frame = frame;
                this.tvIndex = tvIndex;
                this.ivIcon = ivIcon;
                this.tvTitle = tvTitle;
                this.tvSub = tvSub;
                this.progressBar = progressBar;
                this.tvSize = tvSize;
                this.tvStatus = tvStatus;
            }

            void setIcon(int icon, int color) {
                LumaIcons.IconDrawable drawable = LumaIcons.get(icon, color);
                ivIcon.setImageDrawable(drawable);
                frame.bindIcon(ivIcon, drawable, color);
            }
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            TvFocusFrame row = new TvFocusFrame(BrowserActivity.this, theme, TvFocusFrame.Style.ROW,
                    theme.isAurora() ? 22 : theme.cardRadiusPx);
            row.setSurfaceColors(
                    theme.isMonolith() ? 0x00000000 : theme.surface,
                    theme.isMonolith() ? theme.hairline : theme.surfaceBorder);

            LinearLayout inner = new LinearLayout(BrowserActivity.this);
            inner.setOrientation(LinearLayout.HORIZONTAL);
            inner.setGravity(Gravity.CENTER_VERTICAL);
            inner.setPadding(
                    LumaTheme.px(BrowserActivity.this, 24),
                    LumaTheme.px(BrowserActivity.this, 18),
                    LumaTheme.px(BrowserActivity.this, 24),
                    LumaTheme.px(BrowserActivity.this, 18));

            TextView tvIdx = new TextView(BrowserActivity.this);
            LumaTheme.applyTextPx(tvIdx, BrowserActivity.this, theme.isMonolith() ? 32 : 26);
            tvIdx.setTypeface(theme.isMonolith() ? LumaTheme.TYPE_LIGHT : LumaTheme.TYPE_MEDIUM);
            LumaTheme.applyTabularNums(tvIdx);
            tvIdx.setWidth(LumaTheme.px(BrowserActivity.this, 68));
            row.bindText(tvIdx, theme.textTertiary);
            inner.addView(tvIdx);

            ImageView iv = new ImageView(BrowserActivity.this);
            int isz = LumaTheme.px(BrowserActivity.this, 32);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(isz, isz);
            ilp.rightMargin = LumaTheme.px(BrowserActivity.this, 18);
            inner.addView(iv, ilp);

            LinearLayout mid = new LinearLayout(BrowserActivity.this);
            mid.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            mlp.rightMargin = LumaTheme.px(BrowserActivity.this, 20);

            TextView tvT = new TextView(BrowserActivity.this);
            LumaTheme.applyTextPx(tvT, BrowserActivity.this, 27);
            tvT.setTypeface(LumaTheme.TYPE_BOLD);
            tvT.setSingleLine(true);
            tvT.setEllipsize(TextUtils.TruncateAt.END);
            row.bindText(tvT, theme.textPrimary);
            mid.addView(tvT);

            TextView tvS = new TextView(BrowserActivity.this);
            LumaTheme.applyTextPx(tvS, BrowserActivity.this, 20);
            tvS.setTypeface(LumaTheme.TYPE_REGULAR);
            tvS.setSingleLine(true);
            tvS.setEllipsize(TextUtils.TruncateAt.END);
            tvS.setPadding(0, LumaTheme.px(BrowserActivity.this, 4), 0, 0);
            row.bindText(tvS, theme.textSecondary);
            mid.addView(tvS);

            TvProgressBar pbar = new TvProgressBar(BrowserActivity.this, theme);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    LumaTheme.px(BrowserActivity.this, 280), LumaTheme.px(BrowserActivity.this, 5));
            plp.topMargin = LumaTheme.px(BrowserActivity.this, 8);
            mid.addView(pbar, plp);

            inner.addView(mid, mlp);

            TextView tvSz = new TextView(BrowserActivity.this);
            LumaTheme.applyTextPx(tvSz, BrowserActivity.this, 22);
            tvSz.setTypeface(LumaTheme.TYPE_REGULAR);
            LumaTheme.applyTabularNums(tvSz);
            tvSz.setPadding(0, 0, LumaTheme.px(BrowserActivity.this, 22), 0);
            row.bindText(tvSz, theme.textSecondary);
            inner.addView(tvSz);

            TextView tvSt = new TextView(BrowserActivity.this);
            LumaTheme.applyTextPx(tvSt, BrowserActivity.this, 22);
            tvSt.setTypeface(LumaTheme.TYPE_MEDIUM);
            LumaTheme.applyTabularNums(tvSt);
            row.bindText(tvSt, theme.textSecondary);
            inner.addView(tvSt);

            row.addView(inner);
            RecyclerView.LayoutParams rlp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = LumaTheme.px(BrowserActivity.this, theme.isMonolith() ? 4 : 12);
            row.setLayoutParams(rlp);

            return new VH(row, tvIdx, iv, tvT, tvS, pbar, tvSz, tvSt);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            DirItem item = visibleItems.get(position);
            boolean isVid = !item.directory && FolderMediaHelper.isVideoFilename(item.name);
            h.frame.setPaletteSeed(item.label.title);
            h.tvTitle.setText(item.label.title);
            h.tvSub.setText(item.label.version);
            h.tvSub.setVisibility(item.label.version.isEmpty() ? View.GONE : View.VISIBLE);

            if (item.directory || item.specialAction) {
                h.tvIndex.setVisibility(View.GONE);
                h.ivIcon.setVisibility(View.VISIBLE);
                h.setIcon(item.specialAction ? LumaIcons.STORAGE : LumaIcons.FOLDER, theme.textSecondary);
                h.progressBar.setVisibility(View.GONE);
                h.tvSize.setText("");
                h.tvStatus.setText(item.specialAction ? "授权" : "目录 ›");
            } else if (isVid) {
                int epNo = item.parsed.episodeNumber;
                if (epNo > 0) {
                    h.tvIndex.setVisibility(View.VISIBLE);
                    h.ivIcon.setVisibility(View.GONE);
                    h.tvIndex.setText(String.format(Locale.US, "%02d", epNo));
                } else {
                    h.tvIndex.setVisibility(View.GONE);
                    h.ivIcon.setVisibility(View.VISIBLE);
                    h.setIcon(LumaIcons.VIDEO, theme.textSecondary);
                }

                h.tvSize.setText(CoreBridge.formatSize(item.size));

                if (item.historyRow != null) {
                    boolean done = CoreBridge.historyIsCompleted(item.historyRow);
                    float ratio = CoreBridge.historyProgressRatio(item.historyRow);
                    if (done) {
                        h.progressBar.setVisibility(View.GONE);
                        h.tvStatus.setText("✓ 已看完");
                    } else {
                        long rem = Math.max(0L, item.historyRow.optLong("duration") - item.historyRow.optLong("position"));
                        String version = item.label.version.isEmpty() ? "" : item.label.version + " · ";
                        h.tvSub.setText(version + "剩余 " + CoreBridge.formatTime(rem));
                        h.tvSub.setVisibility(View.VISIBLE);
                        h.progressBar.setVisibility(View.VISIBLE);
                        h.progressBar.setRatio(ratio);
                        h.tvStatus.setText(Math.round(ratio * 100f) + "%");
                    }
                } else {
                    h.progressBar.setVisibility(View.GONE);
                    h.tvStatus.setText("");
                }
            } else {
                h.tvIndex.setVisibility(View.GONE);
                h.ivIcon.setVisibility(View.VISIBLE);
                h.setIcon(FolderMediaHelper.isSubtitleFilename(item.name) ? LumaIcons.SUBTITLE : LumaIcons.LIST,
                        theme.textTertiary);
                h.progressBar.setVisibility(View.GONE);
                h.tvSize.setText(CoreBridge.formatSize(item.size));
                h.tvStatus.setText(FolderMediaHelper.isSubtitleFilename(item.name) ? "字幕" : "");
            }

            h.frame.applyFocusVisuals(h.frame.isFocused(), false);
            h.frame.setFocusObserver((frame, hasFocus) -> {
                if (hasFocus) {
                    int pos = h.getBindingAdapterPosition();
                    if (pos != RecyclerView.NO_POSITION && pos < visibleItems.size()) {
                        lastFocusedAdapterPos = pos;
                        updateDetailPane(visibleItems.get(pos));
                        if (pos >= visibleItems.size() - 6) {
                            loadNextPageIfNeeded();
                        }
                    }
                }
            });

            h.frame.setOnClickListener(v -> {
                int pos = h.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION && pos < visibleItems.size()) {
                    activateItem(visibleItems.get(pos), false, null);
                }
            });

            h.frame.setOnKeyListener((v, key, event) -> {
                if (key != KeyEvent.KEYCODE_DPAD_RIGHT || item.specialAction) return false;
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                    showOriginalName(item);
                }
                return true;
            });

            h.frame.setOnLongClickListener(v -> {
                int pos = h.getBindingAdapterPosition();
                if (pos == RecyclerView.NO_POSITION || pos >= visibleItems.size()) return false;
                DirItem target = visibleItems.get(pos);
                if (!target.directory && FolderMediaHelper.isVideoFilename(target.name)) {
                    List<String> opts = new ArrayList<>();
                    opts.add("立即播放 / 断点续播");
                    opts.add("从头开始播放");
                    if (MODE_XUNLEI.equals(mode)) opts.add("选择清晰度版本…");
                    if (target.historyRow != null) opts.add("清除此片观看进度");
                    TvDialogs.showOptions(BrowserActivity.this, "MEDIA OPTIONS · 影片操作", target.name, opts, TvDialogs.NO_SELECTION, idx -> {
                        String chosen = opts.get(idx);
                        if (chosen.startsWith("立即")) activateItem(target, false, null);
                        else if (chosen.startsWith("从头")) activateItem(target, true, null);
                        else if (chosen.startsWith("选择")) promptXunleiVariants(target);
                        else if (target.historyRow != null) {
                            CoreBridge.historyRemoveKey(BrowserActivity.this, CoreBridge.historyStableKey(target.historyRow));
                            refreshHistoryMatches();
                            notifyDataSetChanged();
                            updateDetailPane(target);
                        }
                    });
                    return true;
                }
                return false;
            });
        }

        @Override
        public int getItemCount() {
            return visibleItems.size();
        }
    }

    private void showOriginalName(DirItem item) {
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle(item.directory ? "完整目录名" : "完整文件名")
                .setMessage(item.name)
                .setPositiveButton("返回", null)
                .show();
        TextView message = dialog.findViewById(android.R.id.message);
        if (message != null) {
            LumaTheme.applyTextPx(message, this, 29);
            message.setTextColor(theme.textPrimary);
            message.setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE);
            message.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        }
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setTextColor(theme.accent);
    }
}

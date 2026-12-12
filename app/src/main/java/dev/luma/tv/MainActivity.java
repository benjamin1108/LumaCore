package dev.luma.tv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import dev.luma.tv.cast.CastService;
import dev.luma.tv.cast.CastSession;
import dev.luma.tv.drive.QuarkDrive;
import dev.luma.tv.drive.XunleiAuth;
import dev.luma.tv.ui.AuroraBackdropView;
import dev.luma.tv.ui.LumaIcons;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvDialogs;
import dev.luma.tv.ui.TvFocusFrame;
import dev.luma.tv.ui.TvNotice;
import dev.luma.tv.ui.TvPreferenceRow;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import org.json.JSONObject;

/**
 * Flagship Tri-Theme Android TV Home & Media Hub:
 * - Tab 0: Poster wall and film/series details
 * - Tab 1: Cloud Drives, Local/USB Volumes & Direct Network Streams Manager
 * - Tab 2: Filterable Encrypted Watch History
 * - Tab 3: Live Tri-Theme Studio (Obsidian / Monolith / Aurora) & Playback Engine Preferences
 */
public final class MainActivity extends Activity implements CastSession.Listener {
    private static final int TAB_HOME = 0;
    private static final int TAB_LIBRARY = 1;
    private static final int TAB_HISTORY = 2;
    private static final int TAB_SETTINGS = 3;

    private LumaTheme theme;
    private int activeTab = TAB_HOME;
    private String historyFilterDrive = ""; // "" = all

    private AuroraBackdropView backdrop;
    private TextView tvClock;
    private TextView tvNetStatus;
    private FrameLayout contentHost;
    private FrameLayout wallBackdropHost;
    private FrameLayout historyBackdropHost;
    private WatchSpotlight spotlight;
    private boolean checkingLastPlay;
    private JSONObject pendingResume;
    private boolean returningFromPlayer;
    private boolean readingHistory;
    private PosterGrid historyGrid;
    private int transition;
    private int launchTicket;
    private PosterWall posterWall;
    private int wallAccounts;
    private boolean wallNeedsRefresh;
    private final TvFocusFrame[] navTabs = new TvFocusFrame[4];
    private TvFocusFrame btnQuickTheme;
    private boolean foreground = false;
    private boolean skipFirstResumeRender = false;
    private int historyLaunchGeneration;
    private int navigation;

    private final Runnable clockTicker = new Runnable() {
        @Override
        public void run() {
            if (!foreground) return;
            refreshTopStatus();
            LumaApp.MAIN.postDelayed(this, 15_000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LumaTheme.configureWindow(this);
        skipFirstResumeRender = true;
        rebuildShell(TAB_HOME, true);
        if (savedInstanceState == null) offerLastPlay();
        checkProviderImport();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (Intent.ACTION_MAIN.equals(intent.getAction())) {
            returningFromPlayer = false;
            if (activeTab != TAB_HOME) switchTab(TAB_HOME, true);
            if (posterWall != null) posterWall.leaveOverlay();
            offerLastPlay();
        }
        checkProviderImport();
    }

    private void checkProviderImport() {
        PosterProviderImport.atLaunch(this, () -> {
            if (isFinishing() || isDestroyed()) return;
            if (!foreground) skipFirstResumeRender = false;
            else if (posterWall != null && activeTab == TAB_HOME) posterWall.refresh();
            else wallNeedsRefresh = true;
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        LumaTheme.configureWindow(this);
        foreground = true;
        CastService.start(this);
        CastSession.get().addListener(this);
        LumaApp.MAIN.removeCallbacks(clockTicker);
        LumaApp.MAIN.post(clockTicker);

        if (skipFirstResumeRender) {
            skipFirstResumeRender = false;
            return;
        }
        // Keep the last frame of the launcher intact until the player has
        // actually left the screen. onPause still participates in its entrance.
        boolean focusGallery = returningFromPlayer && activeTab == TAB_HOME;
        returningFromPlayer = false;
        if (focusGallery) dismissSpotlight();
        // If theme changed externally or history/login updated in child screen, refresh active tab cleanly
        String currentThemeId = CinemaPrefs.themeId(this);
        if (theme == null || !theme.kind.id.equals(currentThemeId)) {
            rebuildShell(activeTab, true);
        } else {
            refreshActiveTab();
        }
        if (focusGallery && posterWall != null)
            posterWall.focusContent();
    }

    @Override
    protected void onPause() {
        if (posterWall != null) posterWall.pause();
        foreground = false;
        historyLaunchGeneration++;
        CastSession.get().removeListener(this);
        LumaApp.MAIN.removeCallbacks(clockTicker);
        super.onPause();
    }

    @Override
    public void changed() {
        if (foreground) {
            refreshTopStatus();
        }
    }

    private void applyThemeAndRebuild(String nextThemeId, int focusTab, boolean focusThemeControl) {
        TvNotice.dismiss(this);
        CinemaPrefs.setThemeId(this, nextThemeId);
        rebuildShell(focusTab, !focusThemeControl);
        if (focusThemeControl && btnQuickTheme != null) {
            btnQuickTheme.post(btnQuickTheme::requestFocus);
        }
    }

    private void rebuildShell(int tab, boolean requestInitialBodyFocus) {
        dismissSpotlight();
        closePosterWall();
        this.activeTab = tab;
        this.theme = LumaTheme.resolve(this);

        FrameLayout root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        backdrop = new AuroraBackdropView(this, theme);
        root.addView(backdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Only controls belong in the TV safe area. Artwork extends behind the navigation.
        wallBackdropHost = new FrameLayout(this);
        root.addView(wallBackdropHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        historyBackdropHost = new FrameLayout(this);
        root.addView(historyBackdropHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int padX = LumaTheme.px(this, 96);
        int padTop = LumaTheme.px(this, 46);
        int padBot = LumaTheme.px(this, 42);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setClipChildren(false);
        page.setClipToPadding(false);
        page.setPadding(padX, padTop, padX, padBot);

        // ---- Top Navigation Bar ----
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setClipChildren(false);
        topBar.setClipToPadding(false);

        // Brand Mark
        ImageView brandIcon = new ImageView(this);
        int bIcon = theme.isMonolith()
                ? LumaIcons.BRAND_MONOLITH
                : (theme.isAurora() ? LumaIcons.BRAND_AURORA : LumaIcons.BRAND_OBSIDIAN);
        brandIcon.setImageDrawable(LumaIcons.get(bIcon, theme.textPrimary));
        int bSz = LumaTheme.px(this, 38);
        topBar.addView(brandIcon, new LinearLayout.LayoutParams(bSz, bSz));

        TextView brandTitle = new TextView(this);
        brandTitle.setText(theme.isMonolith() ? "  LUMA" : (theme.isAurora() ? "  流光" : "  Luma"));
        LumaTheme.applyTextPx(brandTitle, this, 32);
        brandTitle.setTypeface(LumaTheme.TYPE_BOLD);
        brandTitle.setLetterSpacing(theme.isMonolith() ? 0.14f : 0.04f);
        brandTitle.setTextColor(theme.textPrimary);
        if (theme.isAurora()) theme.applyAuroraGradientText(brandTitle);
        topBar.addView(brandTitle);

        TextView brandSub = new TextView(this);
        brandSub.setText(theme.isMonolith() ? "  流光" : (theme.isAurora() ? "  LUMA" : "  流光"));
        LumaTheme.applyTextPx(brandSub, this, 22);
        brandSub.setTypeface(LumaTheme.TYPE_REGULAR);
        brandSub.setLetterSpacing(0.12f);
        brandSub.setTextColor(theme.textTertiary);
        LinearLayout.LayoutParams bsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bsLp.rightMargin = LumaTheme.px(this, 48);
        topBar.addView(brandSub, bsLp);

        // 4 Primary Navigation Tabs
        LinearLayout navStrip = new LinearLayout(this);
        navStrip.setOrientation(LinearLayout.HORIZONTAL);
        navStrip.setGravity(Gravity.CENTER_VERTICAL);
        navStrip.setClipChildren(false);
        navStrip.setClipToPadding(false);
        if (theme.isAurora()) {
            int np = LumaTheme.px(this, 6);
            navStrip.setPadding(np, np, np, np);
            navStrip.setBackground(theme.makeGlassCard(this, 0x16FFFFFF, 0x24FFFFFF, 999));
        }

        String[] tabNames = {"海报墙", "目录", "历史", "设置"};
        for (int i = 0; i < tabNames.length; i++) {
            final int tabIdx = i;
            TvFocusFrame tabBtn = new TvFocusFrame(this, theme, TvFocusFrame.Style.BUTTON, theme.buttonRadiusPx);
            tabBtn.setSurfaceColors(0x00000000, 0x00000000);
            TextView tv = new TextView(this);
            tv.setText(tabNames[i]);
            LumaTheme.applyTextPx(tv, this, 25);
            tv.setTypeface(LumaTheme.TYPE_BOLD);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(LumaTheme.px(this, 26), 0, LumaTheme.px(this, 26), 0);
            tabBtn.bindText(tv, theme.textPrimary);
            tabBtn.addView(tv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
            tabBtn.setOnClickListener(v -> switchTab(tabIdx, true));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 54));
            if (i < tabNames.length - 1) tlp.rightMargin = LumaTheme.px(this, 8);
            navStrip.addView(tabBtn, tlp);
            navTabs[i] = tabBtn;
        }
        topBar.addView(navStrip);

        topBar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        // Live Quick Theme Switcher Pill
        btnQuickTheme = new TvFocusFrame(this, theme, TvFocusFrame.Style.BUTTON, theme.buttonRadiusPx);
        btnQuickTheme.setSurfaceColors(theme.surface, theme.surfaceBorder);
        LinearLayout qtInner = new LinearLayout(this);
        qtInner.setOrientation(LinearLayout.HORIZONTAL);
        qtInner.setGravity(Gravity.CENTER_VERTICAL);
        qtInner.setPadding(LumaTheme.px(this, 20), 0, LumaTheme.px(this, 22), 0);

        ImageView qtIcon = new ImageView(this);
        LumaIcons.IconDrawable qtDr = LumaIcons.get(LumaIcons.THEME, theme.accent);
        qtIcon.setImageDrawable(qtDr);
        btnQuickTheme.bindIcon(qtIcon, qtDr, theme.accent);
        int qSz = LumaTheme.px(this, 22);
        LinearLayout.LayoutParams qIlp = new LinearLayout.LayoutParams(qSz, qSz);
        qIlp.rightMargin = LumaTheme.px(this, 10);
        qtInner.addView(qtIcon, qIlp);

        TextView qtLabel = new TextView(this);
        qtLabel.setText("主题 · " + theme.kind.cnName);
        LumaTheme.applyTextPx(qtLabel, this, 22);
        qtLabel.setTypeface(LumaTheme.TYPE_MEDIUM);
        btnQuickTheme.bindText(qtLabel, theme.textPrimary);
        qtInner.addView(qtLabel);

        btnQuickTheme.addView(qtInner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        btnQuickTheme.setOnClickListener(v -> {
            String nextId = CinemaPrefs.cycleTheme(this);
            applyThemeAndRebuild(nextId, activeTab, true);
        });
        LinearLayout.LayoutParams qtLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 52));
        qtLp.rightMargin = LumaTheme.px(this, 24);
        topBar.addView(btnQuickTheme, qtLp);

        // Network Status + Clock
        ImageView wifiIcon = new ImageView(this);
        wifiIcon.setImageDrawable(LumaIcons.get(LumaIcons.WIFI, theme.isAurora() ? 0xFFA7F3D0 : theme.textSecondary));
        int wSz = LumaTheme.px(this, 24);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(wSz, wSz);
        wLp.rightMargin = LumaTheme.px(this, 8);
        topBar.addView(wifiIcon, wLp);

        tvNetStatus = new TextView(this);
        LumaTheme.applyTextPx(tvNetStatus, this, 22);
        tvNetStatus.setTypeface(LumaTheme.TYPE_REGULAR);
        tvNetStatus.setTextColor(theme.textSecondary);
        tvNetStatus.setPadding(0, 0, LumaTheme.px(this, 22), 0);
        topBar.addView(tvNetStatus);

        tvClock = new TextView(this);
        LumaTheme.applyTextPx(tvClock, this, 36);
        tvClock.setTypeface(theme.isMonolith() ? LumaTheme.TYPE_LIGHT : LumaTheme.TYPE_MEDIUM);
        LumaTheme.applyTabularNums(tvClock);
        tvClock.setTextColor(theme.textPrimary);
        topBar.addView(tvClock);

        page.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- Dynamic Tab Content Host ----
        contentHost = new FrameLayout(this);
        contentHost.setClipChildren(false);
        contentHost.setClipToPadding(false);
        clipViewport(contentHost);
        LinearLayout.LayoutParams hostLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        hostLp.topMargin = LumaTheme.px(this, 18);
        page.addView(contentHost, hostLp);

        root.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        refreshTopStatus();
        syncNavTabSelection();
        renderActiveTab(requestInitialBodyFocus);
    }

    private void switchTab(int nextTab, boolean focusBody) {
        if (activeTab == TAB_HOME && nextTab == TAB_HOME && (checkingLastPlay || spotlight != null)) {
            browsePosters();
            return;
        }
        if (activeTab == nextTab && contentHost.getChildCount() > 0) {
            if (focusBody && activeTab == TAB_HOME && posterWall != null) posterWall.focusContent();
            return;
        }
        TvNotice.dismiss(this);
        historyLaunchGeneration++;
        activeTab = nextTab;
        syncNavTabSelection();
        renderActiveTab(focusBody);
    }

    private static void clipViewport(View viewport) {
        // Allow focus animations inside the viewport, while keeping scrolled content off the nav bar.
        viewport.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        viewport.setClipToOutline(true);
    }

    private void syncNavTabSelection() {
        for (int i = 0; i < navTabs.length; i++) {
            if (navTabs[i] != null) navTabs[i].setSelectedState(i == activeTab);
        }
    }

    private void refreshTopStatus() {
        if (tvClock != null) {
            tvClock.setText(new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date()));
        }
        if (tvNetStatus != null) {
            tvNetStatus.setText(isNetworkConnected() ? "网络已连接" : "网络离线");
        }
    }

    @SuppressWarnings("deprecation")
    private boolean isNetworkConnected() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm == null ? null : cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Exception e) {
            return true;
        }
    }

    private void renderActiveTab(boolean requestInitialFocus) {
        renderActiveTab(requestInitialFocus, null);
    }

    void refreshCloudSources() {
        if (foreground && activeTab == TAB_LIBRARY) refreshActiveTab();
    }

    private void refreshActiveTab() {
        if (wallAccounts != CloudLogin.accountRevision()) closePosterWall();
        if (activeTab == TAB_HOME && posterWall != null) {
            posterWall.refresh();
            return;
        }
        wallNeedsRefresh = true;
        View focused = contentHost.findFocus();
        // A dialog selection, preference change or child activity may refresh the rows in place.
        // Keep the remote on the same action even if playback has reordered the history strip.
        renderActiveTab(true, focused == null ? null : focused.getTag());
    }

    private void renderActiveTab(boolean requestInitialFocus, Object previousFocusTag) {
        if (contentHost == null) return;
        transition++;
        historyGrid = null;
        readingHistory = false;
        dismissSpotlight();
        if (wallAccounts != CloudLogin.accountRevision()) closePosterWall();
        wallBackdropHost.setVisibility(activeTab == TAB_HOME ? View.VISIBLE : View.GONE);
        // Keep the measured rows and their decoded images attached between tabs.
        // A new login or logout must never reveal the previous account's wall.
        if (posterWall != null && activeTab != TAB_HOME) {
            posterWall.pause();
            posterWall.view().setVisibility(View.GONE);
        }
        for (int i = contentHost.getChildCount() - 1; i >= 0; i--) {
            if (posterWall == null || contentHost.getChildAt(i) != posterWall.view()) contentHost.removeViewAt(i);
        }
        View initialFocus = null;
        switch (activeTab) {
            case TAB_LIBRARY:
                initialFocus = buildLibraryTab();
                break;
            case TAB_HISTORY:
                readingHistory = true;
                keepPreviousFrame(430);
                buildHistoryTab(requestInitialFocus, previousFocusTag);
                return;
            case TAB_SETTINGS:
                initialFocus = buildSettingsTab();
                break;
            case TAB_HOME:
            default:
                if (posterWall == null) {
                    wallAccounts = CloudLogin.accountRevision();
                    posterWall = new PosterWall(this, this::openPosterSources, this::openPosterSettings, this::connectPosterDrive);
                    wallBackdropHost.addView(posterWall.backdrop, new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    contentHost.addView(posterWall.view(), new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                } else {
                    posterWall.view().setVisibility(View.VISIBLE);
                    if (wallNeedsRefresh) posterWall.refresh();
                    else posterWall.resumeTab();
                }
                wallNeedsRefresh = false;
                if (requestInitialFocus) posterWall.focusContent();
                break;
        }
        if (previousFocusTag != null) {
            View previous = contentHost.findViewWithTag(previousFocusTag);
            if (previous != null) initialFocus = previous;
        }
        if (requestInitialFocus && initialFocus != null) {
            final View target = initialFocus;
            target.post(target::requestFocus);
        }
    }

    // Consume exactly one launch. Background refreshes never reopen the card.
    private void offerLastPlay() {
        dismissSpotlight();
        if (posterWall == null) return;
        int ticket = launchTicket;
        checkingLastPlay = true;
        posterWall.setCovered(true);
        wallBackdropHost.setVisibility(View.GONE);
        keepPreviousFrame(1450);
        LumaApp.runIo(() -> {
            JSONObject candidate = null;
            try {
                JSONObject row = RecentPlay.atLaunch(CoreBridge.historyAll(this));
                if (row != null) {
                    String drive = row.optString("drive"), id = row.optString("fileId");
                    boolean cloud = CoreBridge.DRIVE_XUNLEI.equals(drive) || CoreBridge.DRIVE_QUARK.equals(drive);
                    if (!cloud || !id.isEmpty() && !PosterLibrary.removedFromCloud(
                            this, drive, id, row.optString("fileSpace"))) candidate = row;
                }
            } catch (RuntimeException ignored) {
                // An unavailable history store must never block access to the library.
            }
            JSONObject row = candidate;
            RecentPlay indexed = row == null ? null : RecentPlay.indexed(this, row);
            Bitmap capture = indexed == null ? null : PosterWallArtwork.get(this).prepareResume(this, indexed);
            LumaApp.runMain(() -> {
                if (launchTicket != ticket || posterWall == null || activeTab != TAB_HOME
                        || isFinishing() || isDestroyed()) return;
                if (row == null || wallAccounts != CloudLogin.accountRevision()) {
                    browsePosters();
                    return;
                }
                pendingResume = row;
                if (indexed != null && indexed.title.meta != null) presentResume(indexed, capture);
                else if (posterWall.catalogReady()) presentResume(null, null);
                else contentHost.postDelayed(() -> {
                    if (ticket == launchTicket) presentResume(indexed, capture);
                }, 950);
            });
        });
    }

    void onWallPublished(PosterWall sender) {
        if (posterWall == sender && pendingResume != null) presentResume(null, null);
    }

    // The launch card is a snapshot. A late catalog update must not replace
    // an already visible filename, insert a synopsis or move the actions.
    private void presentResume(RecentPlay indexed, Bitmap capture) {
        if (pendingResume == null || posterWall == null || activeTab != TAB_HOME || isDestroyed() || isFinishing()) return;
        if (wallAccounts != CloudLogin.accountRevision()) { browsePosters(); return; }
        RecentPlay play = indexed != null ? indexed : posterWall.recent(pendingResume);
        pendingResume = null;
        checkingLastPlay = false;
        spotlight = new WatchSpotlight(this, theme, true);
        historyBackdropHost.addView(spotlight.backdrop);
        contentHost.addView(spotlight.view);
        spotlight.bind(play, capture);
        spotlight.resume.requestFocus();
        keepPreviousFrame(360);
    }

    // Keep the last composited frame (or system launch window) while local
    // data and artwork arrive. No sleeps on the UI thread. Never wait for the
    // network, a second keystroke, or an operation that has been superseded.
    private void keepPreviousFrame(int maxMillis) {
        int ticket = ++transition, input = navigation;
        long deadline = SystemClock.uptimeMillis() + maxMillis;
        View root = getWindow().getDecorView();
        root.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            long artDeadline;
            @Override public boolean onPreDraw() {
                long now = SystemClock.uptimeMillis();
                if (ticket == transition && navigation == input && foreground && now < deadline) {
                    if (checkingLastPlay || readingHistory || activeTab == TAB_HOME && spotlight == null
                            && posterWall != null && !posterWall.catalogReady()) return false;
                    if (artDeadline == 0) artDeadline = Math.min(deadline, now + 360);
                    if (now < artDeadline && waitingForPictures()) return false;
                }
                root.getViewTreeObserver().removeOnPreDrawListener(this);
                if (ticket == transition && spotlight != null) {
                    spotlight.finishHeading();
                    if (navigation == input && spotlight.resume != null && !spotlight.view.hasFocus())
                        spotlight.resume.requestFocus();
                }
                return true;
            }
        });
    }

    private boolean waitingForPictures() {
        if (spotlight != null && !spotlight.ready()) return true;
        if (activeTab == TAB_HISTORY && historyGrid != null)
            return ((HistoryAdapter) historyGrid.getAdapter()).waitingForPictures();
        return activeTab == TAB_HOME && spotlight == null && posterWall != null && posterWall.waitingForPictures();
    }

    private void dismissSpotlight() {
        launchTicket++;
        checkingLastPlay = false;
        pendingResume = null;
        if (spotlight != null) {
            contentHost.removeView(spotlight.view);
            historyBackdropHost.removeAllViews();
            spotlight = null;
        }
        if (posterWall != null && activeTab == TAB_HOME) {
            posterWall.setCovered(false);
            wallBackdropHost.setVisibility(View.VISIBLE);
        }
    }

    void browsePosters() {
        historyLaunchGeneration++;
        boolean fromCard = spotlight != null;
        dismissSpotlight();
        if (posterWall != null) {
            posterWall.focusContent();
            if (fromCard && !posterWall.catalogReady()) keepPreviousFrame(440);
        }
    }

    void openHistory() { switchTab(TAB_HISTORY, true); }

    void continueWatching(WatchSpotlight screen) {
        if (screen == spotlight && screen.current != null) launchHistoryRow(screen.current.row, false);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            if (code != KeyEvent.KEYCODE_BACK && code != KeyEvent.KEYCODE_ENTER
                    && code != KeyEvent.KEYCODE_MENU && (code < KeyEvent.KEYCODE_DPAD_UP
                    || code > KeyEvent.KEYCODE_DPAD_CENTER)) return super.dispatchKeyEvent(event);
            navigation++;
            if (checkingLastPlay) {
                if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) return true;
                browsePosters();
                if (code == KeyEvent.KEYCODE_BACK) return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void closePosterWall() {
        if (posterWall != null) posterWall.close();
        if (wallBackdropHost != null) wallBackdropHost.removeAllViews();
        posterWall = null;
    }

    @Override
    protected void onDestroy() {
        closePosterWall();
        super.onDestroy();
    }

    private void openPosterSettings() {
        startActivity(new Intent(this, PosterSettingsActivity.class));
    }

    private void openPosterSources() {
        PosterSources.show(this, this::refreshActiveTab);
    }

    private void connectPosterDrive() {
        boolean[] connected = {XunleiAuth.hasSession(this), QuarkDrive.hasSession(this)};
        List<String> names = Arrays.asList("迅雷云盘" + (connected[0] ? " · 重新授权" : ""),
                "夸克网盘" + (connected[1] ? " · 重新授权" : ""));
        TvDialogs.showOptions(this, null, "连接网盘后自动加入海报墙", names, TvDialogs.NO_SELECTION, index -> {
            String drive = index == 0 ? CoreBridge.DRIVE_XUNLEI : CoreBridge.DRIVE_QUARK;
            startActivity(new Intent(this, AuthActivity.class)
                    .putExtra(AuthActivity.EXTRA_DRIVE, drive)
                    .putExtra(AuthActivity.EXTRA_OPEN_ON_SUCCESS, false)
                    .putExtra(AuthActivity.EXTRA_REAUTHORIZE, connected[index]));
        });
    }

    TvFocusFrame createHeroButton(String label, int iconId, boolean primary) {
        TvFocusFrame btn = new TvFocusFrame(this, theme, TvFocusFrame.Style.BUTTON, theme.buttonRadiusPx);
        btn.setTag("action:" + label);
        btn.setPrimaryAction(primary);
        btn.setSurfaceColors(primary ? 0x2AFFFFFF : theme.surface, theme.surfaceBorder);

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.HORIZONTAL);
        inner.setGravity(Gravity.CENTER_VERTICAL);
        inner.setPadding(LumaTheme.px(this, 30), 0, LumaTheme.px(this, 32), 0);

        ImageView iv = new ImageView(this);
        LumaIcons.IconDrawable ic = LumaIcons.get(iconId, theme.textPrimary);
        iv.setImageDrawable(ic);
        btn.bindIcon(iv, ic, theme.textPrimary);
        int isz = LumaTheme.px(this, 26);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(isz, isz);
        ilp.rightMargin = LumaTheme.px(this, 12);
        inner.addView(iv, ilp);

        TextView tv = new TextView(this);
        tv.setText(label);
        LumaTheme.applyTextPx(tv, this, 26);
        tv.setTypeface(LumaTheme.TYPE_BOLD);
        btn.bindText(tv, theme.textPrimary);
        inner.addView(tv);

        btn.addView(inner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        return btn;
    }

    private LinearLayout createSectionHeader(String titleText, String rightMeta) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView t = new TextView(this);
        t.setText(titleText);
        LumaTheme.applyTextPx(t, this, theme.isMonolith() ? 22 : 28);
        t.setTypeface(LumaTheme.TYPE_BOLD);
        if (theme.isMonolith()) t.setLetterSpacing(0.14f);
        t.setTextColor(theme.textPrimary);
        row.addView(t);

        row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        if (!TextUtils.isEmpty(rightMeta)) {
            TextView r = new TextView(this);
            r.setText(rightMeta);
            LumaTheme.applyTextPx(r, this, 20);
            r.setTypeface(LumaTheme.TYPE_MEDIUM);
            if (theme.isMonolith()) r.setLetterSpacing(0.12f);
            r.setTextColor(theme.textTertiary);
            row.addView(r);
        }
        return row;
    }

    // =========================================================================
    // TAB 1: CLOUD DRIVES, LOCAL VOLUMES & NETWORK STREAMS MANAGER
    // =========================================================================

    private View buildLibraryTab() {
        backdrop.transitionToSeed("远岸");
        ScrollView scroll = new ScrollView(this);
        clipViewport(scroll);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        col.setPadding(LumaTheme.px(this, 24), LumaTheme.px(this, 12), LumaTheme.px(this, 24), LumaTheme.px(this, 40));

        col.addView(createSectionHeader("我的网盘", ""));

        LinearLayout cloudGrid = new LinearLayout(this);
        cloudGrid.setOrientation(LinearLayout.HORIZONTAL);
        cloudGrid.setClipChildren(false);
        cloudGrid.setClipToPadding(false);
        LinearLayout.LayoutParams cgLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cgLp.topMargin = LumaTheme.px(this, 18);
        cgLp.bottomMargin = LumaTheme.px(this, 36);

        XunleiAuth.Session xl = XunleiAuth.loadSession(this);
        TvFocusFrame xlCard = createLargeManageCard(
                "迅雷云盘",
                CloudLogin.needsLogin(CoreBridge.DRIVE_XUNLEI) ? "登录已失效，请重新登录"
                        : xl != null ? ("已登录：" + (TextUtils.isEmpty(xl.displayName) ? xl.userId : xl.displayName)) : "未连接账号",
                "",
                LumaIcons.XUNLEI,
                CloudLogin.needsLogin(CoreBridge.DRIVE_XUNLEI) ? "重新扫码登录" : xl != null ? "进入迅雷目录" : "扫码 / 密码登录",
                () -> openCloudOrAuth(CoreBridge.DRIVE_XUNLEI),
                () -> startActivity(new Intent(this, AuthActivity.class)
                        .putExtra(AuthActivity.EXTRA_DRIVE, CoreBridge.DRIVE_XUNLEI)));
        LinearLayout.LayoutParams c1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        c1Lp.rightMargin = LumaTheme.px(this, 24);
        cloudGrid.addView(xlCard, c1Lp);

        QuarkDrive.Session qk = QuarkDrive.loadSession(this);
        TvFocusFrame qkCard = createLargeManageCard(
                "夸克网盘",
                CloudLogin.needsLogin(CoreBridge.DRIVE_QUARK) ? "登录已失效，请重新登录"
                        : qk != null ? ("已登录：" + (TextUtils.isEmpty(qk.displayName) ? "夸克会员" : qk.displayName)) : "未连接账号",
                "",
                LumaIcons.QUARK,
                CloudLogin.needsLogin(CoreBridge.DRIVE_QUARK) ? "重新扫码登录" : qk != null ? "进入夸克目录" : "手机夸克扫码登录",
                () -> openCloudOrAuth(CoreBridge.DRIVE_QUARK),
                () -> startActivity(new Intent(this, AuthActivity.class)
                        .putExtra(AuthActivity.EXTRA_DRIVE, CoreBridge.DRIVE_QUARK)));
        cloudGrid.addView(qkCard, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        col.addView(cloudGrid, cgLp);

        col.addView(createPrefRow("站点找片", "极影会、布谷 TV · 浏览最近更新，选择影片版本", "打开",
                () -> startActivity(new Intent(this, SiteDiscoveryActivity.class))));

        // Local & Direct Stream Cards
        col.addView(createSectionHeader("本地与网络", ""));

        LinearLayout localGrid = new LinearLayout(this);
        localGrid.setOrientation(LinearLayout.HORIZONTAL);
        localGrid.setClipChildren(false);
        localGrid.setClipToPadding(false);
        LinearLayout.LayoutParams lgLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lgLp.topMargin = LumaTheme.px(this, 18);
        lgLp.bottomMargin = LumaTheme.px(this, 28);

        TvFocusFrame locCard = createLargeManageCard(
                "本地与 USB",
                countLocalVolumes() + " 个可用存储源",
                "可打开已授权的文件夹，并匹配同目录字幕。",
                LumaIcons.STORAGE,
                "浏览本地与 USB",
                () -> openCloudOrLocal(CoreBridge.DRIVE_LOCAL),
                null);
        LinearLayout.LayoutParams l1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        l1Lp.rightMargin = LumaTheme.px(this, 24);
        localGrid.addView(locCard, l1Lp);

        TvFocusFrame streamCard = createLargeManageCard(
                "网络串流",
                "已收藏 " + CinemaPrefs.savedStreams(this).size() + " 条串流地址",
                "支持 HTTP 视频地址、HLS 与 DASH。",
                LumaIcons.STREAM,
                "输入播放地址",
                this::promptPlayStreamUrl,
                null);
        localGrid.addView(streamCard, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        col.addView(localGrid, lgLp);

        col.addView(createPrefRow("额外收录目录", "已连接的网盘自动加入海报墙；也可以单独收录文件夹", "管理",
                this::openPosterSources));
        col.addView(createPrefRow("投屏接收", "从手机向电视投送影片", "打开工作台",
                () -> startActivity(new Intent(this, CastStudioActivity.class))));

        // Saved Streams Quick List
        List<CinemaPrefs.SavedEntry> streams = CinemaPrefs.savedStreams(this);
        if (!streams.isEmpty()) {
            for (CinemaPrefs.SavedEntry entry : streams) {
                TvFocusFrame sRow = new TvFocusFrame(this, theme, TvFocusFrame.Style.ROW, theme.cardRadiusPx);
                sRow.setTag("stream:" + entry.uri);
                sRow.setSurfaceColors(theme.surface, theme.surfaceBorder);
                LinearLayout inner = new LinearLayout(this);
                inner.setOrientation(LinearLayout.HORIZONTAL);
                inner.setGravity(Gravity.CENTER_VERTICAL);
                inner.setPadding(LumaTheme.px(this, 24), LumaTheme.px(this, 18), LumaTheme.px(this, 24), LumaTheme.px(this, 18));

                TextView t1 = new TextView(this);
                t1.setText(entry.title);
                LumaTheme.applyTextPx(t1, this, 25);
                t1.setTypeface(LumaTheme.TYPE_BOLD);
                sRow.bindText(t1, theme.textPrimary);
                inner.addView(t1, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.4f));

                TextView t2 = new TextView(this);
                t2.setText(entry.uri);
                LumaTheme.applyTextPx(t2, this, 20);
                t2.setTypeface(LumaTheme.TYPE_MONO);
                t2.setSingleLine(true);
                t2.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                sRow.bindText(t2, theme.textSecondary);
                inner.addView(t2, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.6f));

                sRow.addView(inner);
                sRow.setOnClickListener(v -> launchDirectStream(entry.title, entry.uri));
                sRow.setOnLongClickListener(v -> {
                    TvDialogs.showOptions(this, "STREAM · 串流操作", entry.title,
                            Arrays.asList("立即播放", "删除此收藏串流"), TvDialogs.NO_SELECTION, idx -> {
                                if (idx == 0) launchDirectStream(entry.title, entry.uri);
                                else {
                                    CinemaPrefs.removeStream(this, entry.uri);
                                    renderActiveTab(true);
                                }
                            });
                    return true;
                });
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = LumaTheme.px(this, 10);
                col.addView(sRow, rlp);
            }
        }

        scroll.addView(col);
        contentHost.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return xlCard;
    }

    private TvFocusFrame createLargeManageCard(
            String title,
            String status,
            String desc,
            int iconId,
            String cta,
            Runnable onClick,
            Runnable onLongOrManage) {
        TvFocusFrame card = new TvFocusFrame(this, theme, TvFocusFrame.Style.CARD, theme.cardRadiusPx);
        card.setTag("manage:" + title);
        card.setSurfaceColors(theme.surface, theme.surfaceBorder);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = LumaTheme.px(this, 30);
        box.setPadding(pad, pad, pad, pad);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(LumaIcons.get(iconId, theme.accent));
        int isz = LumaTheme.px(this, 36);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(isz, isz);
        ilp.rightMargin = LumaTheme.px(this, 16);
        top.addView(iv, ilp);

        TextView tvT = new TextView(this);
        tvT.setText(title);
        LumaTheme.applyTextPx(tvT, this, 32);
        tvT.setTypeface(LumaTheme.TYPE_BOLD);
        tvT.setTextColor(theme.textPrimary);
        top.addView(tvT, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvSt = new TextView(this);
        tvSt.setText(status);
        tvSt.setMaxWidth(LumaTheme.px(this, 380));
        tvSt.setSingleLine(true);
        tvSt.setEllipsize(TextUtils.TruncateAt.END);
        LumaTheme.applyTextPx(tvSt, this, 21);
        tvSt.setTypeface(LumaTheme.TYPE_MEDIUM);
        tvSt.setTextColor(theme.isAurora() ? 0xFF99F6E4 : theme.textSecondary);
        top.addView(tvSt);
        box.addView(top);

        if (!desc.isEmpty()) {
            TextView tvD = new TextView(this);
            tvD.setText(desc);
            LumaTheme.applyTextPx(tvD, this, 22);
            tvD.setTextColor(theme.textSecondary);
            tvD.setPadding(0, LumaTheme.px(this, 12), 0, 0);
            box.addView(tvD);
        }
        box.addView(new View(this), new LinearLayout.LayoutParams(1, LumaTheme.px(this, 24), 1));

        LinearLayout footer = new LinearLayout(this);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvCta = new TextView(this);
        tvCta.setText(cta + "  ›");
        LumaTheme.applyTextPx(tvCta, this, 23);
        tvCta.setTypeface(LumaTheme.TYPE_BOLD);
        tvCta.setTextColor(theme.accent);
        footer.addView(tvCta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (onLongOrManage != null) {
            TextView hint = new TextView(this);
            hint.setText("长按管理账号");
            LumaTheme.applyTextPx(hint, this, 20);
            hint.setTextColor(theme.textSecondary);
            footer.addView(hint);
        }
        box.addView(footer);

        card.addView(box);
        card.setOnClickListener(v -> onClick.run());
        if (onLongOrManage != null) {
            card.setOnLongClickListener(v -> {
                onLongOrManage.run();
                return true;
            });
        }
        return card;
    }

    // =========================================================================
    // TAB 2: WATCH HISTORY
    // =========================================================================

    private void buildHistoryTab(boolean requestFocus, Object previousTag) {
        backdrop.transitionToSeed("雾港");
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setClipChildren(false);
        wrap.setClipToPadding(false);

        // Filter Bar
        LinearLayout filterBar = new LinearLayout(this);
        filterBar.setOrientation(LinearLayout.HORIZONTAL);
        filterBar.setGravity(Gravity.CENTER_VERTICAL);
        filterBar.setClipChildren(false);
        filterBar.setClipToPadding(false);
        filterBar.setPadding(0, LumaTheme.px(this, 6), 0, LumaTheme.px(this, 20));

        String[][] filters = {
            {"", "全部来源"},
            {"unfinished", "未看完"},
            {CoreBridge.DRIVE_XUNLEI, "迅雷云盘"},
            {CoreBridge.DRIVE_QUARK, "夸克网盘"},
            {CoreBridge.DRIVE_LOCAL, "本地影库"},
            {CoreBridge.DRIVE_STREAM, "网络串流"}
        };
        TvFocusFrame firstChip = null;
        int[] icons = {LumaIcons.HISTORY, LumaIcons.PLAY, LumaIcons.XUNLEI, LumaIcons.QUARK, LumaIcons.STORAGE, LumaIcons.STREAM};
        for (int i = 0; i < filters.length; i++) {
            String[] f = filters[i];
            final String fKey = f[0];
            TvFocusFrame chip = createHeroButton(f[1], icons[i], fKey.equals(historyFilterDrive));
            chip.setSelectedState(fKey.equals(historyFilterDrive));
            chip.setOnClickListener(v -> {
                historyFilterDrive = fKey;
                renderActiveTab(true);
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 56));
            clp.rightMargin = LumaTheme.px(this, 12);
            filterBar.addView(chip, clp);
            if (fKey.equals(historyFilterDrive) || firstChip == null) firstChip = chip;
        }

        filterBar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        TvFocusFrame btnClear = createHeroButton("清空全部历史", LumaIcons.TRASH, false);
        btnClear.setOnClickListener(v -> {
            TvDialogs.showOptions(this, "CLEAR HISTORY · 确认操作", "确定要清空所有加密观看进度记录吗？",
                    Arrays.asList("取消", "确认清空全部记录"), TvDialogs.NO_SELECTION, idx -> {
                        if (idx == 1) {
                            CoreBridge.historyClear(this);
                            renderActiveTab(true);
                        }
                    });
        });
        filterBar.addView(btnClear, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 56)));
        wrap.addView(filterBar);
        contentHost.addView(wrap, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        String filter = historyFilterDrive;
        TvFocusFrame chip = firstChip;
        int ticket = navigation;
        LumaApp.runIo(() -> {
            List<JSONObject> all = CoreBridge.historyAll(this);
            List<JSONObject> filtered = new ArrayList<>();
            for (JSONObject row : all) {
                if (filter.isEmpty() || filter.equals(row.optString("drive"))
                        || "unfinished".equals(filter) && row.optLong("position") > 0 && !WatchHistory.isCompleted(row))
                    filtered.add(row);
            }
            LumaApp.runMain(() -> {
                if (isDestroyed() || isFinishing() || wrap.getParent() != contentHost || activeTab != TAB_HISTORY) return;
                showHistory(wrap, filtered, chip, requestFocus && ticket == navigation, previousTag);
            });
        });
    }

    private void showHistory(LinearLayout wrap, List<JSONObject> filtered, View chip,
                             boolean requestFocus, Object previousTag) {
        readingHistory = false;
        if (filtered.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(historyFilterDrive.isEmpty() ? "还没有观看记录" : "unfinished".equals(historyFilterDrive)
                    ? "没有未看完的影片" : "这个来源还没有观看记录");
            LumaTheme.applyTextPx(empty, this, 28);
            empty.setTextColor(theme.textSecondary);
            empty.setGravity(Gravity.CENTER);
            wrap.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            if (requestFocus) chip.requestFocus();
            return;
        }
        spotlight = new WatchSpotlight(this, theme, false);
        historyBackdropHost.addView(spotlight.backdrop);
        wrap.addView(spotlight.view, 0, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, LumaTheme.px(this, 225)));
        PosterGrid history = new PosterGrid(this, 4);
        historyGrid = history;
        HistoryAdapter adapter = new HistoryAdapter(this, theme, posterWall, spotlight, filtered, history);
        history.setAdapter(adapter);
        int initial = 0;
        for (int i = 0; i < filtered.size(); i++) {
            if (("history:" + WatchHistory.stableKey(filtered.get(i))).equals(previousTag)) {
                initial = i;
                break;
            }
        }
        history.positionRow(initial, 0);
        wrap.addView(history, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        spotlight.bind(adapter.resolve(initial));
        if (requestFocus) {
            View previous = previousTag == null ? null : wrap.findViewWithTag(previousTag);
            if (previous == null || !previous.requestFocus()) history.reveal(initial, 0);
        }
    }

    // =========================================================================
    // TAB 3: SETTINGS & TRI-THEME GALLERY STUDIO
    // =========================================================================

    private View buildSettingsTab() {
        backdrop.transitionToSeed("山海");
        ScrollView scroll = new ScrollView(this);
        clipViewport(scroll);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        col.setPadding(LumaTheme.px(this, 20), LumaTheme.px(this, 10), LumaTheme.px(this, 20), LumaTheme.px(this, 48));

        // 1. Live Tri-Theme Selector Studio
        col.addView(createSectionHeader(
                "外观主题",
                "当前：" + theme.kind.cnName + " " + theme.kind.enName));

        LinearLayout themeRow = new LinearLayout(this);
        themeRow.setOrientation(LinearLayout.HORIZONTAL);
        themeRow.setClipChildren(false);
        themeRow.setClipToPadding(false);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trLp.topMargin = LumaTheme.px(this, 16);
        trLp.bottomMargin = LumaTheme.px(this, 36);

        TvFocusFrame activeThemeCard = null;
        LumaTheme.Kind[] kinds = LumaTheme.Kind.values();
        for (int i = 0; i < kinds.length; i++) {
            final LumaTheme.Kind k = kinds[i];
            boolean sel = k == theme.kind;
            TvFocusFrame tc = createThemeStudioCard(k, sel);
            if (sel) activeThemeCard = tc;
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < kinds.length - 1) tlp.rightMargin = LumaTheme.px(this, 24);
            themeRow.addView(tc, tlp);
        }
        col.addView(themeRow, trLp);

        col.addView(createPrefRow("同步片库", "检查已连接的片源，更新新增和已移除的文件", "立即同步", () -> {
            switchTab(TAB_HOME, false);
            if (posterWall != null) posterWall.syncNow();
        }));
        col.addView(createPrefRow("海报与影片资料", "TMDB、Fanart.tv、OMDb 与自定义镜像", "设置",
                this::openPosterSettings));

        // 2. Playback & Acceleration Engine Preferences
        col.addView(createSectionHeader(
                "播放与投屏",
                ""));

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        listLp.topMargin = LumaTheme.px(this, 16);

        list.addView(TvPreferenceRow.toggle(this, theme, "原画播放加速", "多连接预读网盘视频，减少播放等待",
                CinemaPrefs.parallelEnabled(this),
                (control, enabled) -> CinemaPrefs.setParallelEnabled(this, enabled)));

        int step = CinemaPrefs.seekStepSec(this);
        list.addView(createPrefRow(
                "遥控器快进 / 快退单次步长",
                "播放时按左右方向键单次跳转的秒数（长按自动倍增）",
                step + " 秒",
                () -> {
                    int[] steps = {5, 10, 15, 30};
                    List<String> opts = Arrays.asList("5 秒（精细定位）", "10 秒（推荐标准）", "15 秒", "30 秒");
                    int cur = 1;
                    for (int i = 0; i < steps.length; i++) if (steps[i] == step) cur = i;
                    TvDialogs.showOptions(this, "SEEK STEP · 快进步长", "选择遥控器单次快进/快退步长", opts, cur, idx -> {
                        CinemaPrefs.setSeekStepSec(this, steps[idx]);
                        refreshActiveTab();
                    });
                }));

        float spd = CinemaPrefs.defaultSpeed(this);
        list.addView(createPrefRow(
                "默认播放倍速",
                "打开新影片时的初始播放速度",
                String.format(Locale.US, "%.2f×", spd).replace("0×", "×").replace(".×", ".0×"),
                () -> {
                    float[] spds = {0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
                    List<String> opts = Arrays.asList("0.75×", "1.0×（原速）", "1.25×", "1.5×", "2.0×");
                    int cur = 1;
                    for (int i = 0; i < spds.length; i++) if (Math.abs(spds[i] - spd) < 0.02f) cur = i;
                    TvDialogs.showOptions(this, "PLAYBACK SPEED · 默认倍速", "选择默认播放速度", opts, cur, idx -> {
                        CinemaPrefs.setDefaultSpeed(this, spds[idx]);
                        refreshActiveTab();
                    });
                }));

        String[] aspectNames = {"自适应（保持原始电影比例）", "裁剪满屏（消除黑边）", "拉伸填充", "强制 16:9", "强制 4:3"};
        int aspect = CinemaPrefs.aspectMode(this);
        list.addView(createPrefRow(
                "默认画面比例",
                "适应 2.39:1 宽银幕电影与 16:9 剧集画幅",
                aspectNames[aspect],
                () -> TvDialogs.showOptions(this, "ASPECT RATIO · 画面比例", "选择默认画面填充方式",
                        Arrays.asList(aspectNames), aspect, idx -> {
                            CinemaPrefs.setAspectMode(this, idx);
                            refreshActiveTab();
                        })));

        list.addView(TvPreferenceRow.toggle(this, theme, "剧集自动连播下一集", "当前集结束后播放同目录的下一集",
                CinemaPrefs.autoPlayNext(this),
                (control, enabled) -> CinemaPrefs.setAutoPlayNext(this, enabled)));

        String[] subSizes = {"小", "标准", "大", "特大"};
        int subSz = CinemaPrefs.subtitleScaleIndex(this);
        list.addView(createPrefRow(
                "默认字幕字号",
                "同时缩放内嵌文本和外挂字幕，双语字幕保留中英文的字号差异",
                subSizes[subSz],
                () -> TvDialogs.showOptions(this, "SUBTITLE SIZE · 字幕字号", "选择 10 英尺观看字幕大小",
                        Arrays.asList(subSizes), subSz, idx -> {
                            CinemaPrefs.setSubtitleScaleIndex(this, idx);
                            refreshActiveTab();
                        })));

        for (CinemaPrefs.SubtitleStyle style : CinemaPrefs.SubtitleStyle.values()) {
            TvFocusFrame row = createPrefRow(style.title, style.description, style.currentLabel(this), null);
            SubtitleStyleMenu.bind(this, theme, style, contentHost, row, "  ›", null);
            list.addView(row);
            if (style == CinemaPrefs.SubtitleStyle.POSITION) {
                TvFocusFrame gap = TvPreferenceRow.value(this, theme, SubtitleStyleMenu.FINE_POSITION,
                        "按左右键调整距底比例，按确定恢复 0.8%", SubtitleStyleMenu.gapLabel(this),
                        SubtitleStyleMenu.VALUE_LABEL, null);
                SubtitleStyleMenu.bindGap(this, gap, row, "  ›", null);
                list.addView(gap);
            }
        }

        boolean castOn = CastService.enabled(this);
        String addr = CastSession.get().address();
        list.addView(createPrefRow(
                "DLNA / UPnP 局域网投屏接收",
                castOn && !TextUtils.isEmpty(addr) ? ("正在监听 http://" + addr) : "允许同局域网手机一键投屏至电视",
                castOn ? "已开启 · 打开工作台" : "已关闭",
                () -> startActivity(new Intent(this, CastStudioActivity.class))));

        list.addView(TvPreferenceRow.value(this, theme,
                "清理串流与字幕缓存",
                "不会清除你的网盘登录态与加密观看历史",
                "立即清理", null,
                () -> {
                    long bytes = CoreBridge.clearRuntimeCaches(this);
                    LumaTheme.toast(this, bytes > 0
                            ? ("已释放缓存 " + CoreBridge.formatSize(bytes))
                            : "当前缓存已处于洁净状态");
                }));

        col.addView(list, listLp);
        scroll.addView(col);
        contentHost.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return activeThemeCard;
    }

    private TvFocusFrame createThemeStudioCard(LumaTheme.Kind kind, boolean selected) {
        LumaTheme sample = LumaTheme.of(kind);
        TvFocusFrame card = new TvFocusFrame(this, theme, TvFocusFrame.Style.CARD, theme.cardRadiusPx);
        card.setSelectedState(selected);
        card.setSurfaceColors(theme.surface, theme.surfaceBorder);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = LumaTheme.px(this, 22);
        box.setPadding(pad, pad, pad, pad);

        // Mini Theme Swatch Bar
        View swatch = new View(this);
        GradientDrawable sgd = new GradientDrawable();
        sgd.setCornerRadius(LumaTheme.pxf(this, kind == LumaTheme.Kind.MONOLITH ? 2 : 12));
        if (kind == LumaTheme.Kind.AURORA) {
            sgd.setColors(new int[] {0xFF0F766E, 0xFF4F46E5, 0xFFD946EF});
            sgd.setOrientation(GradientDrawable.Orientation.LEFT_RIGHT);
        } else if (kind == LumaTheme.Kind.MONOLITH) {
            sgd.setColors(new int[] {0xFF0D0D0D, 0xFF1A1918, 0xFFFF4F1A});
            sgd.setOrientation(GradientDrawable.Orientation.LEFT_RIGHT);
        } else {
            sgd.setColors(new int[] {0xFF000000, 0xFF18181C, 0xFFE4E4E7});
            sgd.setOrientation(GradientDrawable.Orientation.LEFT_RIGHT);
        }
        swatch.setBackground(sgd);
        box.addView(swatch, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, LumaTheme.px(this, 18)));

        TextView tEn = new TextView(this);
        tEn.setText(kind.enName + (selected ? "  ·  当前使用" : ""));
        LumaTheme.applyTextPx(tEn, this, 19);
        tEn.setTypeface(LumaTheme.TYPE_MEDIUM);
        tEn.setLetterSpacing(0.14f);
        tEn.setTextColor(selected ? theme.accent : theme.textTertiary);
        tEn.setPadding(0, LumaTheme.px(this, 16), 0, LumaTheme.px(this, 4));
        box.addView(tEn);

        TextView tCn = new TextView(this);
        tCn.setText(kind.cnName);
        LumaTheme.applyTextPx(tCn, this, 27);
        tCn.setTypeface(LumaTheme.TYPE_BOLD);
        tCn.setTextColor(theme.textPrimary);
        box.addView(tCn);

        card.addView(box);
        card.setOnClickListener(v -> applyThemeAndRebuild(kind.id, TAB_SETTINGS, false));
        return card;
    }

    private TvFocusFrame createPrefRow(String title, String subtitle, String valueLabel, Runnable onClick) {
        return TvPreferenceRow.value(this, theme, title, subtitle, valueLabel + "  ›", SubtitleStyleMenu.VALUE_LABEL, onClick);
    }

    // =========================================================================
    // NAVIGATION & LAUNCH HELPERS
    // =========================================================================

    private void openCloudOrAuth(String driveId) {
        if (CloudLogin.needsLogin(driveId)) {
            CloudLogin.authorize(this, driveId);
            return;
        }
        boolean loggedIn = CoreBridge.DRIVE_XUNLEI.equals(driveId)
                ? XunleiAuth.hasSession(this)
                : QuarkDrive.hasSession(this);
        if (loggedIn) {
            openCloudOrLocal(driveId);
        } else {
            startActivity(new Intent(this, AuthActivity.class)
                    .putExtra(AuthActivity.EXTRA_DRIVE, driveId));
        }
    }

    private void openCloudOrLocal(String driveId) {
        Intent i = new Intent(this, BrowserActivity.class);
        i.putExtra(BrowserActivity.EXTRA_MODE, driveId);
        startActivity(i);
    }

    private void startHistoryPlayer(Intent intent) {
        returningFromPlayer = activeTab == TAB_HOME && spotlight != null;
        startActivity(intent);
    }

    void launchHistoryRow(JSONObject row, boolean fromBeginning) {
        final int generation = ++historyLaunchGeneration;
        String recordedDrive = row.optString("drive", "");
        String drive = "quark".equals(recordedDrive) ? CoreBridge.DRIVE_QUARK : recordedDrive;
        String fileId = row.optString("fileId", "");
        String space = row.optString("fileSpace", "");
        Intent base = CoreBridge.historyRestoreIntent(this, row, fromBeginning);
        RecentPlay play = spotlight != null && spotlight.current != null && spotlight.current.row == row
                && spotlight.current.file != null ? spotlight.current : posterWall == null ? null : posterWall.recent(row);
        if (play != null && play.file != null && play.file.mode.equals(drive)
                && RecentPlay.matches(play.file, fileId, space, row.optString("uri"))) {
            // Rebuild the playlist for this exact edition. A grouped poster can have
            // a different preferred file, especially after a newer episode arrived.
            int login = CloudLogin.generation(drive);
            JSONObject metadata = play.title.meta;
            boolean series = play.title.matchedSeries();
            TvNotice.show(this, "正在准备播放…");
            LumaApp.runIo(() -> {
                try {
                    Intent intent = PosterLibrary.playIntent(this, play.file, fromBeginning);
                    intent.putExtra("positionMs", base.getLongExtra("positionMs", 0L));
                    if (metadata != null) intent.putExtra("tmdbId", metadata.optInt("tmdbId"))
                            .putExtra("tmdbSeries", series).putExtra("originalLanguage", metadata.optString("originalLanguage"));
                    LumaApp.runMain(() -> {
                        if (generation == historyLaunchGeneration && foreground && !isFinishing()
                                && login == CloudLogin.generation(drive)) startHistoryPlayer(intent);
                    });
                } catch (Exception failure) {
                    LumaApp.runMain(() -> {
                        if (generation == historyLaunchGeneration && foreground && !isFinishing()
                                && !CloudLogin.requestFailed(drive, login, failure))
                            TvNotice.show(this, CloudLogin.failureMessage(failure, "无法打开文件，请检查来源或同步片库"));
                    });
                }
            });
            return;
        }

        // Always verify a cloud history item against the current account and obtain a fresh playback link.
        if ((CoreBridge.DRIVE_XUNLEI.equals(drive) || CoreBridge.DRIVE_QUARK.equals(drive))
                && !DiscPlayback.isDisc(base.getData())) {
            base.putExtra("driveId", drive);
            int loginCheck = CloudLogin.generation(drive);
            LumaTheme.toast(this, "正在准备播放…");
            LumaApp.runIo(() -> {
                try {
                    String id = fileId, fileSpace = space;
                    if (id.isEmpty()) {
                        FolderMediaHelper.SiblingItem file = PosterLibrary.legacyHistoryFile(this, drive, row.optString("title"), space);
                        if (file == null) throw new java.io.IOException("旧记录未对应到唯一片源");
                        id = file.id;
                        fileSpace = file.space;
                    }
                    if (PosterLibrary.removedFromCloud(this, drive, id, fileSpace)) {
                        LumaApp.runMain(() -> {
                            if (generation == historyLaunchGeneration && foreground && !isFinishing())
                                TvNotice.show(this, "同步时已确认此文件从网盘移除");
                        });
                        return;
                    }
                    CoreBridge.ResolvedMedia rm = CoreBridge.resolveCloudMedia(
                            getApplicationContext(), drive, id, fileSpace, null);
                    base.putExtra("fileId", id).putExtra("fileSpace", fileSpace);
                    LumaApp.runMain(() -> {
                        if (generation != historyLaunchGeneration || !foreground || isFinishing()) return;
                        base.setData(Uri.parse(rm.url));
                        base.putExtra("userAgent", rm.userAgent);
                        base.putExtra("variantLabel", rm.variantLabel);
                        if (!rm.subtitleGcid.isEmpty()) base.putExtra("subtitleGcid", rm.subtitleGcid);
                        base.putExtra("parallel", CinemaPrefs.parallelEnabled(this));
                        startHistoryPlayer(base);
                    });
                } catch (Exception e) {
                    LumaApp.runMain(() -> {
                        if (generation == historyLaunchGeneration && foreground && !isFinishing()
                                && !CloudLogin.requestFailed(drive, loginCheck, e))
                            TvNotice.show(this, CloudLogin.failureMessage(e,
                                    "网盘未提供当前文件的播放地址，请检查来源或同步片库"));
                    });
                }
            });
            return;
        }
        startHistoryPlayer(base);
    }

    void showHistoryContextMenu(JSONObject row) {
        String title = row.optString("title", "观看记录");
        TvDialogs.showOptions(
                this,
                "WATCH HISTORY · 历史记录",
                title,
                Arrays.asList("断点继续播放", "从头开始播放", "删除此条记录"),
                TvDialogs.NO_SELECTION,
                idx -> {
                    if (idx == 0) launchHistoryRow(row, false);
                    else if (idx == 1) launchHistoryRow(row, true);
                    else {
                        CoreBridge.historyRemoveKey(this, CoreBridge.historyStableKey(row));
                        renderActiveTab(true);
                    }
                });
    }

    private void promptPlayStreamUrl() {
        TvDialogs.showStreamInput(this,
                (url, customTitle) -> {
                    String name = TextUtils.isEmpty(customTitle)
                            ? Uri.parse(url).getLastPathSegment()
                            : customTitle;
                    if (TextUtils.isEmpty(name)) name = "网络串流影片";
                    CinemaPrefs.addStream(this, name, url);
                    launchDirectStream(name, url);
                });
    }

    private void launchDirectStream(String title, String url) {
        Intent i = new Intent(this, PlaybackActivity.class);
        i.setData(Uri.parse(url));
        i.putExtra("title", title);
        i.putExtra("driveId", CoreBridge.DRIVE_STREAM);
        i.putExtra("parallel", CinemaPrefs.parallelEnabled(this));
        startActivity(i);
    }

    private int countLocalVolumes() {
        int count = 1; // Internal storage + MediaStore
        File storage = new File("/storage");
        File[] vols = storage.listFiles();
        if (vols != null) {
            for (File v : vols) {
                String n = v.getName();
                if (!"emulated".equals(n) && !"self".equals(n) && v.isDirectory() && v.canRead()) {
                    count++;
                }
            }
        }
        count += CinemaPrefs.savedSafFolders(this).size();
        return count;
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && activeTab == TAB_HOME && spotlight != null) {
            browsePosters();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.getRepeatCount() == 0) {
                String nextId = CinemaPrefs.cycleTheme(this);
                applyThemeAndRebuild(nextId, activeTab, false);
            }
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && activeTab == TAB_HOME && posterWall != null && posterWall.onBack()) return true;
        if (keyCode == KeyEvent.KEYCODE_BACK && activeTab != TAB_HOME) {
            switchTab(TAB_HOME, true);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}

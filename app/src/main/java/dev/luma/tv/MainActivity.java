package dev.luma.tv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import dev.luma.tv.cast.CastService;
import dev.luma.tv.cast.CastSession;
import dev.luma.tv.drive.QuarkDrive;
import dev.luma.tv.drive.XunleiAuth;
import dev.luma.tv.ui.AuroraBackdropView;
import dev.luma.tv.ui.CinemaArtworkView;
import dev.luma.tv.ui.LumaIcons;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvDialogs;
import dev.luma.tv.ui.TvFocusFrame;
import dev.luma.tv.ui.TvProgressBar;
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
 * - Tab 0: Home (Hero Showcase + Continue Watching Deck + Cloud/Local/Stream/Cast Library Deck)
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
    private CinemaArtworkView fullBleedHeroArt;
    private TextView tvClock;
    private TextView tvNetStatus;
    private FrameLayout contentHost;
    private final TvFocusFrame[] navTabs = new TvFocusFrame[4];
    private TvFocusFrame btnQuickTheme;
    private TextView tvCastCardSub;
    private boolean foreground = false;
    private boolean skipFirstResumeRender = false;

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
            refreshCastSubtitleInPlace();
            return;
        }
        // If theme changed externally or history/login updated in child screen, refresh active tab cleanly
        String currentThemeId = CinemaPrefs.themeId(this);
        if (theme == null || !theme.kind.id.equals(currentThemeId)) {
            rebuildShell(activeTab, true);
        } else {
            renderActiveTab(true);
        }
    }

    @Override
    protected void onPause() {
        foreground = false;
        CastSession.get().removeListener(this);
        LumaApp.MAIN.removeCallbacks(clockTicker);
        super.onPause();
    }

    @Override
    public void changed() {
        if (foreground) {
            refreshTopStatus();
            refreshCastSubtitleInPlace();
        }
    }

    private void refreshCastSubtitleInPlace() {
        if (tvCastCardSub == null) return;
        String castAddr = CastSession.get().address();
        boolean castOn = CastService.enabled(this);
        tvCastCardSub.setText(!castOn ? "已关闭 · 点击开启"
                : (TextUtils.isEmpty(castAddr) ? "正在启动局域网监听…" : ("等待投屏 · " + castAddr)));
    }

    private void applyThemeAndRebuild(String nextThemeId, int focusTab, boolean focusThemeControl) {
        CinemaPrefs.setThemeId(this, nextThemeId);
        LumaTheme next = LumaTheme.resolve(this);
        LumaTheme.toast(this, "已切换至「" + next.kind.cnName + " " + next.kind.enName + "」主题");
        rebuildShell(focusTab, !focusThemeControl);
        if (focusThemeControl && btnQuickTheme != null) {
            btnQuickTheme.post(btnQuickTheme::requestFocus);
        }
    }

    private void rebuildShell(int tab, boolean requestInitialBodyFocus) {
        this.activeTab = tab;
        this.theme = LumaTheme.resolve(this);

        FrameLayout root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        backdrop = new AuroraBackdropView(this, theme);
        root.addView(backdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Full-bleed cinema hero layer used on Home tab for Obsidian & Aurora
        fullBleedHeroArt = new CinemaArtworkView(this, theme);
        root.addView(fullBleedHeroArt, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, LumaTheme.px(this, 680), Gravity.TOP));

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

        String[] tabNames = {"首页", "网盘", "历史", "设置"};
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
        if (activeTab == nextTab && contentHost.getChildCount() > 0) return;
        activeTab = nextTab;
        syncNavTabSelection();
        renderActiveTab(focusBody);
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
            tvNetStatus.setText(isNetworkConnected() ? "已连接" : "离线");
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
        if (contentHost == null) return;
        contentHost.removeAllViews();
        View initialFocus = null;
        switch (activeTab) {
            case TAB_LIBRARY:
                fullBleedHeroArt.setVisibility(View.GONE);
                initialFocus = buildLibraryTab();
                break;
            case TAB_HISTORY:
                fullBleedHeroArt.setVisibility(View.GONE);
                initialFocus = buildHistoryTab();
                break;
            case TAB_SETTINGS:
                fullBleedHeroArt.setVisibility(View.GONE);
                initialFocus = buildSettingsTab();
                break;
            case TAB_HOME:
            default:
                initialFocus = buildHomeTab();
                break;
        }
        if (requestInitialFocus && initialFocus != null) {
            final View target = initialFocus;
            target.post(target::requestFocus);
        }
    }

    // =========================================================================
    // TAB 0: HOME (Screen 1 across Obsidian, Monolith & Aurora)
    // =========================================================================

    private View buildHomeTab() {
        List<JSONObject> history = CoreBridge.historyAll(this);
        JSONObject heroRow = history.isEmpty() ? null : history.get(0);
        String heroRawName = heroRow == null ? "" : heroRow.optString("title", "");
        MediaTitleParser.Info heroInfo = MediaTitleParser.parse(heroRawName);
        String heroClean = heroRow == null
                ? "流光私人影院"
                : (heroInfo.cleanTitle.isEmpty() ? heroRawName : heroInfo.cleanTitle);

        backdrop.transitionToSeed(heroClean);
        if (theme.isMonolith()) {
            fullBleedHeroArt.setVisibility(View.GONE);
        } else {
            fullBleedHeroArt.setVisibility(View.VISIBLE);
            fullBleedHeroArt.configure(heroClean, theme, false, true, 0f);
        }

        LinearLayout home = new LinearLayout(this);
        home.setOrientation(LinearLayout.VERTICAL);
        home.setClipChildren(false);
        home.setClipToPadding(false);

        // ---- 1. Hero Showcase ----
        final TvFocusFrame primaryHeroBtn;
        if (theme.isMonolith()) {
            primaryHeroBtn = buildMonolithHero(home, heroRow, heroInfo, heroClean);
        } else {
            primaryHeroBtn = buildCinemaHero(home, heroRow, heroInfo, heroClean);
        }

        home.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));

        // ---- 2. Continue Watching Horizontal Row (when history exists) ----
        if (!history.isEmpty()) {
            LinearLayout secHeader = createSectionHeader(
                    theme.isMonolith() ? "02 / CONTINUE / 继续观看" : "继续观看",
                    theme.isMonolith() ? (String.format(Locale.US, "%02d ITEMS", history.size())) : ("共 " + history.size() + " 部"));
            LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            shLp.bottomMargin = LumaTheme.px(this, 14);
            home.addView(secHeader, shLp);

            HorizontalScrollView hScroll = new HorizontalScrollView(this);
            hScroll.setHorizontalScrollBarEnabled(false);
            hScroll.setClipChildren(false);
            hScroll.setClipToPadding(false);

            LinearLayout strip = new LinearLayout(this);
            strip.setOrientation(LinearLayout.HORIZONTAL);
            strip.setClipChildren(false);
            strip.setClipToPadding(false);
            strip.setPadding(LumaTheme.px(this, 6), LumaTheme.px(this, 8), LumaTheme.px(this, 24), LumaTheme.px(this, 10));

            int limit = Math.min(12, history.size());
            for (int i = 0; i < limit; i++) {
                JSONObject row = history.get(i);
                TvFocusFrame card = createHistoryCard(row, i + 1);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        LumaTheme.px(this, 396), LumaTheme.px(this, 196));
                clp.rightMargin = LumaTheme.px(this, 24);
                strip.addView(card, clp);
            }

            if (history.size() > 3) {
                TvFocusFrame allCard = new TvFocusFrame(this, theme, TvFocusFrame.Style.CARD, theme.cardRadiusPx);
                allCard.setSurfaceColors(theme.surface, theme.surfaceBorder);
                LinearLayout inner = new LinearLayout(this);
                inner.setOrientation(LinearLayout.VERTICAL);
                inner.setGravity(Gravity.CENTER);
                ImageView iv = new ImageView(this);
                iv.setImageDrawable(LumaIcons.get(LumaIcons.HISTORY, theme.textPrimary));
                int isz = LumaTheme.px(this, 36);
                inner.addView(iv, new LinearLayout.LayoutParams(isz, isz));
                TextView t1 = new TextView(this);
                t1.setText("全部历史");
                LumaTheme.applyTextPx(t1, this, 24);
                t1.setTypeface(LumaTheme.TYPE_BOLD);
                t1.setTextColor(theme.textPrimary);
                t1.setPadding(0, LumaTheme.px(this, 12), 0, LumaTheme.px(this, 4));
                inner.addView(t1);
                TextView t2 = new TextView(this);
                t2.setText("共 " + history.size() + " 部");
                LumaTheme.applyTextPx(t2, this, 20);
                t2.setTextColor(theme.textTertiary);
                inner.addView(t2);
                allCard.addView(inner);
                allCard.setOnClickListener(v -> switchTab(TAB_HISTORY, true));
                strip.addView(allCard, new LinearLayout.LayoutParams(
                        LumaTheme.px(this, 200), LumaTheme.px(this, 196)));
            }

            hScroll.addView(strip);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = LumaTheme.px(this, 20);
            home.addView(hScroll, rowLp);
        }

        // ---- 3. Library Sources Row ----
        LinearLayout libHeader = createSectionHeader(
                theme.isMonolith() ? (history.isEmpty() ? "02 / LIBRARY / 片库来源" : "03 / LIBRARY / 片库来源") : "片库来源",
                theme.isMonolith() ? "05 SOURCES" : "云盘 · 本地 · 串流 · 投屏");
        LinearLayout.LayoutParams lhLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lhLp.bottomMargin = LumaTheme.px(this, 14);
        home.addView(libHeader, lhLp);

        HorizontalScrollView srcScroll = new HorizontalScrollView(this);
        srcScroll.setHorizontalScrollBarEnabled(false);
        srcScroll.setClipChildren(false);
        srcScroll.setClipToPadding(false);

        LinearLayout srcRow = new LinearLayout(this);
        srcRow.setOrientation(LinearLayout.HORIZONTAL);
        srcRow.setClipChildren(false);
        srcRow.setClipToPadding(false);
        srcRow.setPadding(LumaTheme.px(this, 6), LumaTheme.px(this, 6), LumaTheme.px(this, 24), LumaTheme.px(this, 6));

        XunleiAuth.Session xl = XunleiAuth.loadSession(this);
        String xlSub = xl != null
                ? ((TextUtils.isEmpty(xl.displayName) ? "已授权用户" : xl.displayName) + " · 已登录")
                : "扫码连接 · 多清晰度直链";
        srcRow.addView(createSourceCard("迅雷云盘", xlSub, LumaIcons.XUNLEI, 0xFF2563EB, "远岸",
                () -> openCloudOrAuth(CoreBridge.DRIVE_XUNLEI)), sourceCardLp());

        QuarkDrive.Session qk = QuarkDrive.loadSession(this);
        String qkSub = qk != null
                ? ((TextUtils.isEmpty(qk.displayName) ? "已授权用户" : qk.displayName) + " · 已登录")
                : "扫码连接 · 4K 原画直链";
        srcRow.addView(createSourceCard("夸克网盘", qkSub, LumaIcons.QUARK, 0xFF7C3AED, "雾港",
                () -> openCloudOrAuth(CoreBridge.DRIVE_QUARK)), sourceCardLp());

        int volCount = countLocalVolumes();
        srcRow.addView(createSourceCard("本地影库 · USB", volCount + " 个存储源 · 自动匹配字幕", LumaIcons.STORAGE, 0xFF0D9488, "长夜将尽",
                () -> startActivity(new Intent(this, BrowserActivity.class)
                        .putExtra(BrowserActivity.EXTRA_MODE, BrowserActivity.MODE_LOCAL))), sourceCardLp());

        int streamCount = CinemaPrefs.savedStreams(this).size();
        srcRow.addView(createSourceCard("网络串流 · 直链",
                streamCount > 0 ? ("已存 " + streamCount + " 条直链 / HLS") : "输入 HTTP / M3U8 / MPD",
                LumaIcons.STREAM, 0xFFD97706, "深空回响",
                this::promptPlayStreamUrl), sourceCardLp());

        String castAddr = CastSession.get().address();
        boolean castOn = CastService.enabled(this);
        String castSub = !castOn ? "已关闭 · 点击开启"
                : (TextUtils.isEmpty(castAddr) ? "正在启动局域网监听…" : ("等待投屏 · " + castAddr));
        TextView[] castSubOut = new TextView[1];
        LinearLayout.LayoutParams lastLp = sourceCardLp();
        lastLp.rightMargin = 0;
        srcRow.addView(createSourceCard("投屏接收", castSub, LumaIcons.CAST, 0xFFDB2777, "白鲸之歌",
                () -> startActivity(new Intent(this, CastStudioActivity.class)), castSubOut), lastLp);
        tvCastCardSub = castSubOut[0];

        srcScroll.addView(srcRow);
        home.addView(srcScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        contentHost.addView(home, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return primaryHeroBtn;
    }

    private LinearLayout.LayoutParams sourceCardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LumaTheme.px(this, 360), LumaTheme.px(this, 108));
        lp.rightMargin = LumaTheme.px(this, 22);
        return lp;
    }

    private TvFocusFrame buildCinemaHero(
            LinearLayout parent, JSONObject heroRow, MediaTitleParser.Info info, String cleanTitle) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setClipToPadding(false);
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                LumaTheme.px(this, 1060), ViewGroup.LayoutParams.WRAP_CONTENT);
        boxLp.topMargin = LumaTheme.px(this, 14);

        TextView kicker = new TextView(this);
        if (heroRow != null) {
            String src = CoreBridge.historySourceLabel(heroRow);
            int pct = Math.round(CoreBridge.historyProgressRatio(heroRow) * 100f);
            kicker.setText((theme.isAurora() ? "● 继续观看  ·  " : "— CONTINUE WATCHING  ·  ") + src + "  ·  已看 " + pct + "%");
        } else {
            kicker.setText(theme.isAurora() ? "● 4K PARALLEL ENGINE  ·  6 线程原画加速引擎已就绪" : "— LUMACORE 4K CINEMA  ·  原画云盘直链影院");
        }
        LumaTheme.applyTextPx(kicker, this, 21);
        kicker.setTypeface(LumaTheme.TYPE_MEDIUM);
        kicker.setLetterSpacing(0.08f);
        kicker.setTextColor(theme.isAurora() ? 0xFF99F6E4 : theme.textSecondary);
        box.addView(kicker);

        TextView title = new TextView(this);
        title.setText(cleanTitle);
        LumaTheme.applyTextPx(title, this, heroRow != null ? 82 : 76);
        title.setTypeface(LumaTheme.TYPE_BOLD);
        title.setTextColor(theme.textPrimary);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(0, LumaTheme.px(this, 6), 0, LumaTheme.px(this, 8));
        box.addView(title);

        // Subtitle + Spec Badges Row
        LinearLayout metaLine = new LinearLayout(this);
        metaLine.setOrientation(LinearLayout.HORIZONTAL);
        metaLine.setGravity(Gravity.CENTER_VERTICAL);

        TextView subInfo = new TextView(this);
        if (heroRow != null) {
            List<String> parts = new ArrayList<>();
            if (!info.episodeBadge.isEmpty()) parts.add(info.episodeBadge);
            if (!info.year.isEmpty()) parts.add(info.year);
            parts.add(CoreBridge.historySourceLabel(heroRow));
            subInfo.setText(TextUtils.join("  ·  ", parts));
        } else {
            subInfo.setText("迅雷云盘  ·  夸克网盘  ·  本地 USB  ·  零重载字幕  ·  DLNA 投屏");
        }
        LumaTheme.applyTextPx(subInfo, this, 25);
        subInfo.setTypeface(LumaTheme.TYPE_MEDIUM);
        subInfo.setTextColor(theme.textSecondary);
        subInfo.setPadding(0, 0, LumaTheme.px(this, 18), 0);
        metaLine.addView(subInfo);

        List<String> specs = heroRow != null && !info.specs.isEmpty()
                ? info.specs
                : Arrays.asList("4K", "Dolby Vision", "HDR", "Atmos");
        for (int i = 0; i < Math.min(4, specs.size()); i++) {
            TextView b = theme.createSpecBadge(this, specs.get(i), i == 0);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.rightMargin = LumaTheme.px(this, 8);
            metaLine.addView(b, blp);
        }
        box.addView(metaLine);

        TextView desc = new TextView(this);
        desc.setText(heroRow != null
                ? heroRow.optString("title", "")
                : "连接你的迅雷云盘或夸克网盘，6 线程并行预读无损 4K 原盘直链，自动匹配同目录外挂字幕并加密保存跨源观看进度。");
        LumaTheme.applyTextPx(desc, this, 23);
        desc.setTextColor(theme.textSecondary);
        desc.setMaxLines(2);
        desc.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        desc.setPadding(0, LumaTheme.px(this, 12), 0, LumaTheme.px(this, 22));
        box.addView(desc);

        // Hero Action Buttons
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setClipChildren(false);
        actions.setClipToPadding(false);

        TvFocusFrame primaryBtn = buildHeroActionButtons(actions, heroRow, info);
        box.addView(actions);
        parent.addView(box, boxLp);
        return primaryBtn;
    }

    private TvFocusFrame buildMonolithHero(
            LinearLayout parent, JSONObject heroRow, MediaTitleParser.Info info, String cleanTitle) {
        LinearLayout split = new LinearLayout(this);
        split.setOrientation(LinearLayout.HORIZONTAL);
        split.setGravity(Gravity.CENTER_VERTICAL);
        split.setClipChildren(false);
        split.setClipToPadding(false);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.topMargin = LumaTheme.px(this, 8);

        // Left Editorial Column
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setClipChildren(false);
        left.setClipToPadding(false);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.18f);
        leftLp.rightMargin = LumaTheme.px(this, 48);

        TextView kicker = new TextView(this);
        kicker.setText(heroRow != null
                ? ("01 / LATEST / 最近播放  ·  " + CoreBridge.historySourceLabel(heroRow))
                : "01 / SYSTEM READY / 流光 4K 原画引擎");
        LumaTheme.applyTextPx(kicker, this, 20);
        kicker.setTypeface(LumaTheme.TYPE_MEDIUM);
        kicker.setLetterSpacing(0.14f);
        kicker.setTextColor(theme.textTertiary);
        left.addView(kicker);

        LinearLayout numAndTitle = new LinearLayout(this);
        numAndTitle.setOrientation(LinearLayout.HORIZONTAL);
        numAndTitle.setGravity(Gravity.CENTER_VERTICAL);
        numAndTitle.setPadding(0, LumaTheme.px(this, 6), 0, LumaTheme.px(this, 10));

        TextView bigNum = new TextView(this);
        int dispNum = (heroRow != null && info.episodeNumber > 0) ? info.episodeNumber : 1;
        bigNum.setText(String.format(Locale.US, "%02d", dispNum));
        LumaTheme.applyTextPx(bigNum, this, 142);
        bigNum.setTypeface(LumaTheme.TYPE_LIGHT);
        LumaTheme.applyTabularNums(bigNum);
        bigNum.setTextColor(theme.textPrimary);
        bigNum.setPadding(0, 0, LumaTheme.px(this, 32), 0);
        numAndTitle.addView(bigNum);

        LinearLayout titleStack = new LinearLayout(this);
        titleStack.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText(cleanTitle);
        LumaTheme.applyTextPx(title, this, 68);
        title.setTypeface(LumaTheme.TYPE_BOLD);
        title.setTextColor(theme.textPrimary);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        titleStack.addView(title);

        LinearLayout badgeRow = new LinearLayout(this);
        badgeRow.setOrientation(LinearLayout.HORIZONTAL);
        badgeRow.setPadding(0, LumaTheme.px(this, 10), 0, 0);
        List<String> specs = heroRow != null && !info.specs.isEmpty()
                ? info.specs
                : Arrays.asList("4K", "DOLBY VISION", "HDR", "ATMOS");
        for (int i = 0; i < Math.min(4, specs.size()); i++) {
            TextView b = theme.createSpecBadge(this, specs.get(i), i == 0);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.rightMargin = LumaTheme.px(this, 8);
            badgeRow.addView(b, blp);
        }
        titleStack.addView(badgeRow);
        numAndTitle.addView(titleStack);
        left.addView(numAndTitle);

        TextView desc = new TextView(this);
        desc.setText(heroRow != null
                ? heroRow.optString("title", "")
                : "6 线程 HTTP Range 并行直链预读 · 同目录外挂字幕零重载偏移 · 迅雷与夸克原生加密会话。");
        LumaTheme.applyTextPx(desc, this, 23);
        desc.setTextColor(theme.textSecondary);
        desc.setSingleLine(true);
        desc.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        desc.setPadding(0, 0, 0, LumaTheme.px(this, 20));
        left.addView(desc);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setClipChildren(false);
        actions.setClipToPadding(false);
        TvFocusFrame primaryBtn = buildHeroActionButtons(actions, heroRow, info);
        left.addView(actions);
        split.addView(left, leftLp);

        // Right Monochrome Viewfinder Frame
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(
                LumaTheme.px(this, 620), ViewGroup.LayoutParams.WRAP_CONTENT);

        CinemaArtworkView vf = new CinemaArtworkView(this, theme);
        vf.configure(cleanTitle, theme, true, false, 2f);
        right.addView(vf, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, LumaTheme.px(this, 250)));

        TvProgressBar vfBar = new TvProgressBar(this, theme);
        vfBar.setRatio(heroRow != null ? CoreBridge.historyProgressRatio(heroRow) : 0.62f);
        LinearLayout.LayoutParams vbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, LumaTheme.px(this, 3));
        vbLp.topMargin = LumaTheme.px(this, 10);
        right.addView(vfBar, vbLp);

        TextView fig = new TextView(this);
        if (heroRow != null) {
            long pos = heroRow.optLong("position", 0L);
            long dur = heroRow.optLong("duration", 0L);
            int pct = Math.round(CoreBridge.historyProgressRatio(heroRow) * 100f);
            fig.setText("FIG.01 / " + (info.episodeBadge.isEmpty() ? "FEATURE" : info.episodeBadge)
                    + "    " + CoreBridge.formatTime(pos) + " / " + CoreBridge.formatTime(dur) + " / " + pct + "%");
        } else {
            fig.setText("FIG.01 / LUMACORE 1.0  ·  6-THREAD RANGE  ·  32MB RING CACHE");
        }
        LumaTheme.applyTextPx(fig, this, 19);
        fig.setTypeface(LumaTheme.TYPE_MONO);
        fig.setTextColor(theme.textSecondary);
        fig.setPadding(0, LumaTheme.px(this, 8), 0, 0);
        right.addView(fig);

        split.addView(right, rightLp);
        parent.addView(split, spLp);
        return primaryBtn;
    }

    private TvFocusFrame buildHeroActionButtons(
            LinearLayout actions, JSONObject heroRow, MediaTitleParser.Info info) {
        if (heroRow != null) {
            long rem = Math.max(0L, heroRow.optLong("duration") - heroRow.optLong("position"));
            String epTag = info.episodeBadge.isEmpty() ? "" : (" " + info.episodeBadge);
            String label = CoreBridge.historyIsCompleted(heroRow)
                    ? ("再次播放" + epTag)
                    : ("继续播放" + epTag + (rem > 0 ? "  ·  剩余 " + CoreBridge.formatTime(rem) : ""));

            TvFocusFrame btnResume = createHeroButton(label, LumaIcons.PLAY, true);
            btnResume.setOnClickListener(v -> launchHistoryRow(heroRow, false));
            LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 70));
            lp1.rightMargin = LumaTheme.px(this, 16);
            actions.addView(btnResume, lp1);

            TvFocusFrame btnRestart = createHeroButton("从头播放", LumaIcons.RESTART, false);
            btnRestart.setOnClickListener(v -> launchHistoryRow(heroRow, true));
            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 70));
            lp2.rightMargin = LumaTheme.px(this, 16);
            actions.addView(btnRestart, lp2);

            String drive = heroRow.optString("drive", "");
            if (CoreBridge.DRIVE_XUNLEI.equals(drive) || CoreBridge.DRIVE_QUARK.equals(drive)
                    || CoreBridge.DRIVE_LOCAL.equals(drive)) {
                TvFocusFrame btnDir = createHeroButton("浏览片库", LumaIcons.LIST, false);
                btnDir.setOnClickListener(v -> openCloudOrLocal(drive));
                actions.addView(btnDir, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 70)));
            }
            return btnResume;
        } else {
            TvFocusFrame btnQuark = createHeroButton("连接夸克网盘", LumaIcons.QUARK, true);
            btnQuark.setOnClickListener(v -> openCloudOrAuth(CoreBridge.DRIVE_QUARK));
            LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 70));
            lp1.rightMargin = LumaTheme.px(this, 16);
            actions.addView(btnQuark, lp1);

            TvFocusFrame btnXl = createHeroButton("连接迅雷云盘", LumaIcons.XUNLEI, false);
            btnXl.setOnClickListener(v -> openCloudOrAuth(CoreBridge.DRIVE_XUNLEI));
            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 70));
            lp2.rightMargin = LumaTheme.px(this, 16);
            actions.addView(btnXl, lp2);

            TvFocusFrame btnLocal = createHeroButton("本地影库 · USB", LumaIcons.STORAGE, false);
            btnLocal.setOnClickListener(v -> openCloudOrLocal(CoreBridge.DRIVE_LOCAL));
            actions.addView(btnLocal, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 70)));
            return btnQuark;
        }
    }

    private TvFocusFrame createHeroButton(String label, int iconId, boolean primary) {
        TvFocusFrame btn = new TvFocusFrame(this, theme, TvFocusFrame.Style.BUTTON, theme.buttonRadiusPx);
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

    private TvFocusFrame createHistoryCard(JSONObject row, int index1Based) {
        String rawTitle = row.optString("title", "未命名影片");
        MediaTitleParser.Info info = MediaTitleParser.parse(rawTitle);
        String clean = info.cleanTitle.isEmpty() ? rawTitle : info.cleanTitle;

        TvFocusFrame card = new TvFocusFrame(this, theme, TvFocusFrame.Style.CARD, theme.cardRadiusPx);
        card.setPaletteSeed(clean);
        card.setSurfaceColors(theme.surface, theme.surfaceBorder);
        card.setFocusObserver((f, hasFocus) -> {
            if (hasFocus) backdrop.transitionToSeed(clean);
        });

        if (theme.isMonolith()) {
            // Swiss horizontal poster-thumbnail + metadata table card
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.HORIZONTAL);
            box.setGravity(Gravity.CENTER_VERTICAL);
            int pad = LumaTheme.px(this, 16);
            box.setPadding(pad, pad, pad, pad);

            CinemaArtworkView pst = new CinemaArtworkView(this, theme);
            pst.configure(clean, theme, false, false, 2f);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    LumaTheme.px(this, 108), ViewGroup.LayoutParams.MATCH_PARENT);
            plp.rightMargin = LumaTheme.px(this, 18);
            box.addView(pst, plp);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);

            TextView top = new TextView(this);
            top.setText(CoreBridge.historySourceLabel(row) + String.format(Locale.US, "  ·  %02d", index1Based));
            LumaTheme.applyTextPx(top, this, 19);
            top.setTextColor(theme.textTertiary);
            col.addView(top);

            TextView tt = new TextView(this);
            tt.setText(info.episodeBadge.isEmpty() ? clean : (clean + " · " + info.episodeBadge));
            LumaTheme.applyTextPx(tt, this, 26);
            tt.setTypeface(LumaTheme.TYPE_BOLD);
            tt.setTextColor(theme.textPrimary);
            tt.setSingleLine(true);
            tt.setEllipsize(TextUtils.TruncateAt.END);
            tt.setPadding(0, LumaTheme.px(this, 6), 0, LumaTheme.px(this, 10));
            col.addView(tt);

            TvProgressBar pb = new TvProgressBar(this, theme);
            pb.setRatio(CoreBridge.historyProgressRatio(row));
            col.addView(pb, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, LumaTheme.px(this, 4)));

            long rem = Math.max(0L, row.optLong("duration") - row.optLong("position"));
            TextView bot = new TextView(this);
            bot.setText(CoreBridge.historyIsCompleted(row) ? "已看完" : ("剩余 " + CoreBridge.formatTime(rem)));
            LumaTheme.applyTextPx(bot, this, 20);
            LumaTheme.applyTabularNums(bot);
            bot.setTextColor(theme.textSecondary);
            bot.setPadding(0, LumaTheme.px(this, 10), 0, 0);
            col.addView(bot);

            box.addView(col, clp);
            card.addView(box, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            // Obsidian & Aurora full-artwork cinema card
            CinemaArtworkView art = new CinemaArtworkView(this, theme);
            art.configure(clean, theme, false, false, theme.cardRadiusPx);
            card.addView(art, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // Source pill top-left
            TextView srcBadge = new TextView(this);
            srcBadge.setText(CoreBridge.historySourceLabel(row));
            LumaTheme.applyTextPx(srcBadge, this, 19);
            srcBadge.setTypeface(LumaTheme.TYPE_MEDIUM);
            srcBadge.setTextColor(0xFFFFFFFF);
            srcBadge.setPadding(LumaTheme.px(this, 14), LumaTheme.px(this, 5), LumaTheme.px(this, 14), LumaTheme.px(this, 5));
            GradientDrawable sbg = new GradientDrawable();
            sbg.setCornerRadius(LumaTheme.pxf(this, 999));
            sbg.setColor(0x88080A14);
            sbg.setStroke(1, 0x38FFFFFF);
            srcBadge.setBackground(sbg);
            FrameLayout.LayoutParams sLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            sLp.setMargins(LumaTheme.px(this, 16), LumaTheme.px(this, 14), 0, 0);
            card.addView(srcBadge, sLp);

            // Bottom title + progress bar + remaining time
            LinearLayout bottom = new LinearLayout(this);
            bottom.setOrientation(LinearLayout.VERTICAL);
            int bp = LumaTheme.px(this, 18);
            bottom.setPadding(bp, 0, bp, LumaTheme.px(this, 16));

            TextView tt = new TextView(this);
            tt.setText(info.episodeBadge.isEmpty() ? clean : (clean + "  " + info.episodeBadge));
            LumaTheme.applyTextPx(tt, this, 26);
            tt.setTypeface(LumaTheme.TYPE_BOLD);
            tt.setTextColor(0xFFFFFFFF);
            tt.setSingleLine(true);
            tt.setEllipsize(TextUtils.TruncateAt.END);
            bottom.addView(tt);

            LinearLayout progRow = new LinearLayout(this);
            progRow.setOrientation(LinearLayout.HORIZONTAL);
            progRow.setGravity(Gravity.CENTER_VERTICAL);
            progRow.setPadding(0, LumaTheme.px(this, 8), 0, 0);

            TvProgressBar pb = new TvProgressBar(this, theme);
            pb.setRatio(CoreBridge.historyProgressRatio(row));
            LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(0, LumaTheme.px(this, 5), 1f);
            pblp.rightMargin = LumaTheme.px(this, 14);
            progRow.addView(pb, pblp);

            long rem = Math.max(0L, row.optLong("duration") - row.optLong("position"));
            TextView remTv = new TextView(this);
            remTv.setText(CoreBridge.historyIsCompleted(row) ? "已看完" : ("剩余 " + CoreBridge.formatTime(rem)));
            LumaTheme.applyTextPx(remTv, this, 19);
            LumaTheme.applyTabularNums(remTv);
            remTv.setTextColor(0xD8FFFFFF);
            progRow.addView(remTv);

            bottom.addView(progRow);
            card.addView(bottom, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        }

        card.setOnClickListener(v -> launchHistoryRow(row, false));
        card.setOnLongClickListener(v -> {
            showHistoryContextMenu(row);
            return true;
        });
        return card;
    }

    private TvFocusFrame createSourceCard(
            String name, String subtitle, int iconId, int orbColor, String auroraSeed, Runnable onClick) {
        return createSourceCard(name, subtitle, iconId, orbColor, auroraSeed, onClick, null);
    }

    private TvFocusFrame createSourceCard(
            String name, String subtitle, int iconId, int orbColor, String auroraSeed, Runnable onClick,
            TextView[] subOut) {
        TvFocusFrame card = new TvFocusFrame(this, theme, TvFocusFrame.Style.CARD,
                theme.isAurora() ? 28 : theme.cardRadiusPx);
        card.setPaletteSeed(auroraSeed);
        card.setSurfaceColors(theme.surface, theme.surfaceBorder);
        card.setFocusObserver((f, hasFocus) -> {
            if (hasFocus) backdrop.transitionToSeed(auroraSeed);
        });

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int padH = LumaTheme.px(this, 22);
        row.setPadding(padH, 0, padH, 0);

        FrameLayout iconBox = new FrameLayout(this);
        GradientDrawable ibg = new GradientDrawable();
        ibg.setCornerRadius(LumaTheme.pxf(this, theme.isAurora() ? 999 : (theme.isMonolith() ? 2 : 14)));
        ibg.setColor(theme.isAurora() ? ((orbColor & 0x00FFFFFF) | 0xCC000000) : 0x16FFFFFF);
        if (!theme.isAurora()) ibg.setStroke(1, theme.surfaceBorder);
        iconBox.setBackground(ibg);

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(LumaIcons.get(iconId, 0xFFFFFFFF));
        int isz = LumaTheme.px(this, 26);
        iconBox.addView(iv, new FrameLayout.LayoutParams(isz, isz, Gravity.CENTER));
        int bsz = LumaTheme.px(this, 54);
        LinearLayout.LayoutParams ibLp = new LinearLayout.LayoutParams(bsz, bsz);
        ibLp.rightMargin = LumaTheme.px(this, 18);
        row.addView(iconBox, ibLp);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);

        TextView t1 = new TextView(this);
        t1.setText(name);
        LumaTheme.applyTextPx(t1, this, 25);
        t1.setTypeface(LumaTheme.TYPE_BOLD);
        t1.setTextColor(theme.textPrimary);
        t1.setSingleLine(true);
        textCol.addView(t1);

        TextView t2 = new TextView(this);
        t2.setText(subtitle);
        LumaTheme.applyTextPx(t2, this, 20);
        t2.setTextColor(theme.textSecondary);
        t2.setSingleLine(true);
        t2.setEllipsize(TextUtils.TruncateAt.END);
        t2.setPadding(0, LumaTheme.px(this, 3), 0, 0);
        textCol.addView(t2);
        if (subOut != null && subOut.length > 0) subOut[0] = t2;

        row.addView(textCol, tlp);
        card.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        card.setOnClickListener(v -> onClick.run());
        return card;
    }

    // =========================================================================
    // TAB 1: CLOUD DRIVES, LOCAL VOLUMES & NETWORK STREAMS MANAGER
    // =========================================================================

    private View buildLibraryTab() {
        backdrop.transitionToSeed("远岸");
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        col.setPadding(LumaTheme.px(this, 6), LumaTheme.px(this, 12), LumaTheme.px(this, 6), LumaTheme.px(this, 40));

        col.addView(createSectionHeader(
                theme.isMonolith() ? "01 / CLOUD DRIVES / 云端原画网盘" : "云端原画网盘",
                "Android Keystore AES-GCM 硬件级加密存储"));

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
                xl != null ? ("已登录：" + (TextUtils.isEmpty(xl.displayName) ? xl.userId : xl.displayName)) : "未连接账号",
                "支持原画直链与多清晰度版本切换、自动刷新令牌、在线字幕哈希精准匹配。",
                LumaIcons.XUNLEI,
                xl != null ? "进入迅雷目录" : "扫码 / 密码登录",
                () -> openCloudOrAuth(CoreBridge.DRIVE_XUNLEI),
                () -> startActivity(new Intent(this, AuthActivity.class)
                        .putExtra(AuthActivity.EXTRA_DRIVE, CoreBridge.DRIVE_XUNLEI)));
        LinearLayout.LayoutParams c1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        c1Lp.rightMargin = LumaTheme.px(this, 24);
        cloudGrid.addView(xlCard, c1Lp);

        QuarkDrive.Session qk = QuarkDrive.loadSession(this);
        TvFocusFrame qkCard = createLargeManageCard(
                "夸克网盘",
                qk != null ? ("已登录：" + (TextUtils.isEmpty(qk.displayName) ? "夸克会员" : qk.displayName)) : "未连接账号",
                "支持 4K 原盘无损直链解析、6 线程 HTTP Range 并行预读与自动 Cookie 续期。",
                LumaIcons.QUARK,
                qk != null ? "进入夸克目录" : "手机夸克扫码登录",
                () -> openCloudOrAuth(CoreBridge.DRIVE_QUARK),
                () -> startActivity(new Intent(this, AuthActivity.class)
                        .putExtra(AuthActivity.EXTRA_DRIVE, CoreBridge.DRIVE_QUARK)));
        cloudGrid.addView(qkCard, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(cloudGrid, cgLp);

        // Local & Direct Stream Cards
        col.addView(createSectionHeader(
                theme.isMonolith() ? "02 / LOCAL & STREAM / 本地存储与网络串流" : "本地存储与网络串流",
                "支持 MKV / MP4 / TS / M2TS / HLS / DASH"));

        LinearLayout localGrid = new LinearLayout(this);
        localGrid.setOrientation(LinearLayout.HORIZONTAL);
        localGrid.setClipChildren(false);
        localGrid.setClipToPadding(false);
        LinearLayout.LayoutParams lgLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lgLp.topMargin = LumaTheme.px(this, 18);
        lgLp.bottomMargin = LumaTheme.px(this, 28);

        TvFocusFrame locCard = createLargeManageCard(
                "本地影库 · USB 外置存储",
                countLocalVolumes() + " 个可用存储源",
                "自动扫描本机视频、外接 USB 移动硬盘与 SAF 授权目录，自动挂载同目录 .ass/.srt/.vtt 字幕。",
                LumaIcons.STORAGE,
                "浏览本地与 USB",
                () -> openCloudOrLocal(CoreBridge.DRIVE_LOCAL),
                null);
        LinearLayout.LayoutParams l1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        l1Lp.rightMargin = LumaTheme.px(this, 24);
        localGrid.addView(locCard, l1Lp);

        TvFocusFrame streamCard = createLargeManageCard(
                "网络串流直链 (HTTP / HLS / DASH)",
                "已收藏 " + CinemaPrefs.savedStreams(this).size() + " 条串流地址",
                "直接播放局域网 HTTP 文件服务器、Alist 直链、M3U8 直播流或 MPD 自适应流。",
                LumaIcons.STREAM,
                "+ 输入并播放串流地址",
                this::promptPlayStreamUrl,
                null);
        localGrid.addView(streamCard, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(localGrid, lgLp);

        // Saved Streams Quick List
        List<CinemaPrefs.SavedEntry> streams = CinemaPrefs.savedStreams(this);
        if (!streams.isEmpty()) {
            for (CinemaPrefs.SavedEntry entry : streams) {
                TvFocusFrame sRow = new TvFocusFrame(this, theme, TvFocusFrame.Style.ROW, theme.cardRadiusPx);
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
                            Arrays.asList("立即播放", "删除此收藏串流"), 0, idx -> {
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
        LumaTheme.applyTextPx(tvSt, this, 21);
        tvSt.setTypeface(LumaTheme.TYPE_MEDIUM);
        tvSt.setTextColor(theme.isAurora() ? 0xFF99F6E4 : theme.textSecondary);
        top.addView(tvSt);
        box.addView(top);

        TextView tvD = new TextView(this);
        tvD.setText(desc);
        LumaTheme.applyTextPx(tvD, this, 22);
        tvD.setTextColor(theme.textSecondary);
        tvD.setPadding(0, LumaTheme.px(this, 16), 0, LumaTheme.px(this, 22));
        box.addView(tvD);

        TextView tvCta = new TextView(this);
        tvCta.setText(cta + (onLongOrManage != null ? "    (长按 OK 管理账号)" : ""));
        LumaTheme.applyTextPx(tvCta, this, 23);
        tvCta.setTypeface(LumaTheme.TYPE_BOLD);
        tvCta.setTextColor(theme.accent);
        box.addView(tvCta);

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

    private View buildHistoryTab() {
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
            {CoreBridge.DRIVE_XUNLEI, "迅雷云盘"},
            {CoreBridge.DRIVE_QUARK, "夸克网盘"},
            {CoreBridge.DRIVE_LOCAL, "本地影库"},
            {CoreBridge.DRIVE_STREAM, "网络串流"}
        };
        TvFocusFrame firstChip = null;
        for (String[] f : filters) {
            final String fKey = f[0];
            TvFocusFrame chip = createHeroButton(f[1], LumaIcons.HISTORY, fKey.equals(historyFilterDrive));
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
                    Arrays.asList("取消", "确认清空全部记录"), 0, idx -> {
                        if (idx == 1) {
                            CoreBridge.historyClear(this);
                            LumaTheme.toast(this, "已清空全部观看历史");
                            renderActiveTab(true);
                        }
                    });
        });
        filterBar.addView(btnClear, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 56)));
        wrap.addView(filterBar);

        List<JSONObject> all = CoreBridge.historyAll(this);
        List<JSONObject> filtered = new ArrayList<>();
        for (JSONObject row : all) {
            if (historyFilterDrive.isEmpty() || historyFilterDrive.equals(row.optString("drive", ""))) {
                filtered.add(row);
            }
        }

        if (filtered.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂无观看历史记录 · 播放任意云盘或本地视频后将自动加密记录进度");
            LumaTheme.applyTextPx(empty, this, 28);
            empty.setTextColor(theme.textSecondary);
            empty.setGravity(Gravity.CENTER);
            wrap.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            contentHost.addView(wrap, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return firstChip;
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);

        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        grid.setPadding(LumaTheme.px(this, 6), LumaTheme.px(this, 6), LumaTheme.px(this, 6), LumaTheme.px(this, 36));

        TvFocusFrame firstCard = null;
        LinearLayout currentRow = null;
        for (int i = 0; i < filtered.size(); i++) {
            if (i % 4 == 0) {
                currentRow = new LinearLayout(this);
                currentRow.setOrientation(LinearLayout.HORIZONTAL);
                currentRow.setClipChildren(false);
                currentRow.setClipToPadding(false);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = LumaTheme.px(this, 24);
                grid.addView(currentRow, rlp);
            }
            TvFocusFrame card = createHistoryCard(filtered.get(i), i + 1);
            if (firstCard == null) firstCard = card;
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, LumaTheme.px(this, 200), 1f);
            if (i % 4 != 3) clp.rightMargin = LumaTheme.px(this, 22);
            currentRow.addView(card, clp);
        }
        int remSlots = (4 - (filtered.size() % 4)) % 4;
        for (int s = 0; s < remSlots && currentRow != null; s++) {
            View ph = new View(this);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, LumaTheme.px(this, 200), 1f);
            if (s < remSlots - 1) clp.rightMargin = LumaTheme.px(this, 22);
            currentRow.addView(ph, clp);
        }

        scroll.addView(grid);
        wrap.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        contentHost.addView(wrap, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return firstCard != null ? firstCard : firstChip;
    }

    // =========================================================================
    // TAB 3: SETTINGS & TRI-THEME GALLERY STUDIO
    // =========================================================================

    private View buildSettingsTab() {
        backdrop.transitionToSeed("山海");
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        col.setPadding(LumaTheme.px(this, 6), LumaTheme.px(this, 10), LumaTheme.px(this, 6), LumaTheme.px(this, 48));

        // 1. Live Tri-Theme Selector Studio
        col.addView(createSectionHeader(
                theme.isMonolith() ? "01 / VISUAL THEME / 三套高定视觉主题" : "视觉主题风格（实时切换）",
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

        // 2. Playback & Acceleration Engine Preferences
        col.addView(createSectionHeader(
                theme.isMonolith() ? "02 / PLAYBACK ENGINE / 播放、加速与投屏参数" : "播放、加速与投屏设置",
                "LumaCore 1.0 · Media3 ExoPlayer 1.8.0"));

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        listLp.topMargin = LumaTheme.px(this, 16);

        list.addView(createPrefRow(
                "6 线程并行 HTTP Range 原画加速",
                "1MB 分片多连接预读 + 慢连接自动熔断 + 32MB 双级环形缓存",
                CinemaPrefs.parallelEnabled(this) ? "已开启" : "已关闭",
                () -> {
                    CinemaPrefs.setParallelEnabled(this, !CinemaPrefs.parallelEnabled(this));
                    renderActiveTab(false);
                }));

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
                        renderActiveTab(false);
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
                        renderActiveTab(false);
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
                            renderActiveTab(false);
                        })));

        list.addView(createPrefRow(
                "剧集自动连播下一集",
                "同目录多集视频播完后自动无缝衔接下一集",
                CinemaPrefs.autoPlayNext(this) ? "已开启" : "已关闭",
                () -> {
                    CinemaPrefs.setAutoPlayNext(this, !CinemaPrefs.autoPlayNext(this));
                    renderActiveTab(false);
                }));

        String[] subSizes = {"小", "标准", "大", "特大"};
        int subSz = CinemaPrefs.subtitleScaleIndex(this);
        list.addView(createPrefRow(
                "默认字幕字号",
                "同时作用于内嵌字幕与零重载外挂 .srt / .ass / .vtt 字幕",
                subSizes[subSz],
                () -> TvDialogs.showOptions(this, "SUBTITLE SIZE · 字幕字号", "选择 10 英尺观看字幕大小",
                        Arrays.asList(subSizes), subSz, idx -> {
                            CinemaPrefs.setSubtitleScaleIndex(this, idx);
                            renderActiveTab(false);
                        })));

        boolean castOn = CastService.enabled(this);
        String addr = CastSession.get().address();
        list.addView(createPrefRow(
                "DLNA / UPnP 局域网投屏接收",
                castOn && !TextUtils.isEmpty(addr) ? ("正在监听 http://" + addr) : "允许同局域网手机一键投屏至电视",
                castOn ? "已开启 · 打开工作台" : "已关闭",
                () -> startActivity(new Intent(this, CastStudioActivity.class))));

        list.addView(createPrefRow(
                "清理串流环形缓存与下载字幕缓存",
                "不会清除你的网盘登录态与加密观看历史",
                "立即清理",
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
        int pad = LumaTheme.px(this, 26);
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
                ViewGroup.LayoutParams.MATCH_PARENT, LumaTheme.px(this, 44)));

        TextView tEn = new TextView(this);
        tEn.setText(kind.enName + (selected ? "  ·  当前使用" : ""));
        LumaTheme.applyTextPx(tEn, this, 19);
        tEn.setTypeface(LumaTheme.TYPE_MEDIUM);
        tEn.setLetterSpacing(0.14f);
        tEn.setTextColor(selected ? theme.accent : theme.textTertiary);
        tEn.setPadding(0, LumaTheme.px(this, 16), 0, LumaTheme.px(this, 4));
        box.addView(tEn);

        TextView tCn = new TextView(this);
        tCn.setText(kind.cnName + "  ·  " + kind.subtitle);
        LumaTheme.applyTextPx(tCn, this, 27);
        tCn.setTypeface(LumaTheme.TYPE_BOLD);
        tCn.setTextColor(theme.textPrimary);
        box.addView(tCn);

        TextView desc = new TextView(this);
        if (kind == LumaTheme.Kind.OBSIDIAN) {
            desc.setText("Apple TV / Infuse 纯黑暗室银幕哲学，零人工彩色干扰，视差纯白描边焦点。");
        } else if (kind == LumaTheme.Kind.MONOLITH) {
            desc.setText("Braun / 瑞士国际主义网格，暖米白反白焦点块 + 唯一信号橙导轨 + 仪表盘 OSD。");
        } else {
            desc.setText("visionOS 悬浮毛玻璃胶囊 + 随焦点海报实时流动的深海极光环境光晕。");
        }
        LumaTheme.applyTextPx(desc, this, 21);
        desc.setTextColor(theme.textSecondary);
        desc.setPadding(0, LumaTheme.px(this, 10), 0, 0);
        box.addView(desc);

        card.addView(box);
        card.setOnClickListener(v -> applyThemeAndRebuild(kind.id, TAB_SETTINGS, false));
        return card;
    }

    private TvFocusFrame createPrefRow(String title, String subtitle, String valueLabel, Runnable onClick) {
        TvFocusFrame row = new TvFocusFrame(this, theme, TvFocusFrame.Style.ROW, theme.cardRadiusPx);
        row.setSurfaceColors(theme.surface, theme.surfaceBorder);

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.HORIZONTAL);
        inner.setGravity(Gravity.CENTER_VERTICAL);
        inner.setPadding(LumaTheme.px(this, 26), LumaTheme.px(this, 20), LumaTheme.px(this, 26), LumaTheme.px(this, 20));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);

        TextView t1 = new TextView(this);
        t1.setText(title);
        LumaTheme.applyTextPx(t1, this, 26);
        t1.setTypeface(LumaTheme.TYPE_BOLD);
        row.bindText(t1, theme.textPrimary);
        left.addView(t1);

        TextView t2 = new TextView(this);
        t2.setText(subtitle);
        LumaTheme.applyTextPx(t2, this, 20);
        row.bindText(t2, theme.textSecondary);
        t2.setPadding(0, LumaTheme.px(this, 4), 0, 0);
        left.addView(t2);
        inner.addView(left, llp);

        TextView val = new TextView(this);
        val.setText(valueLabel + "  ›");
        LumaTheme.applyTextPx(val, this, 24);
        val.setTypeface(LumaTheme.TYPE_BOLD);
        row.bindText(val, theme.accent);
        inner.addView(val);

        row.addView(inner);
        row.setOnClickListener(v -> onClick.run());

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = LumaTheme.px(this, 10);
        row.setLayoutParams(rlp);
        return row;
    }

    // =========================================================================
    // NAVIGATION & LAUNCH HELPERS
    // =========================================================================

    private void openCloudOrAuth(String driveId) {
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

    private void launchHistoryRow(JSONObject row, boolean fromBeginning) {
        String drive = row.optString("drive", "");
        String fileId = row.optString("fileId", "");
        String space = row.optString("fileSpace", "");
        Intent base = CoreBridge.historyRestoreIntent(this, row, fromBeginning);

        // For cloud items, proactively re-resolve a fresh CDN link so expired links never fail on resume!
        if ((CoreBridge.DRIVE_XUNLEI.equals(drive) || CoreBridge.DRIVE_QUARK.equals(drive))
                && !TextUtils.isEmpty(fileId)) {
            LumaTheme.toast(this, "正在刷新云盘高速直链…");
            LumaApp.runIo(() -> {
                try {
                    CoreBridge.ResolvedMedia rm = CoreBridge.resolveCloudMedia(
                            getApplicationContext(), drive, fileId, space, null);
                    LumaApp.runMain(() -> {
                        base.setData(Uri.parse(rm.url));
                        base.putExtra("userAgent", rm.userAgent);
                        base.putExtra("variantLabel", rm.variantLabel);
                        if (!rm.subtitleGcid.isEmpty()) base.putExtra("subtitleGcid", rm.subtitleGcid);
                        base.putExtra("parallel", CinemaPrefs.parallelEnabled(this));
                        startActivity(base);
                    });
                } catch (Exception e) {
                    // Fallback to stored URI or PlaybackActivity's own recovery
                    LumaApp.runMain(() -> startActivity(base));
                }
            });
            return;
        }
        startActivity(base);
    }

    private void showHistoryContextMenu(JSONObject row) {
        String title = row.optString("title", "观看记录");
        TvDialogs.showOptions(
                this,
                "WATCH HISTORY · 历史记录",
                title,
                Arrays.asList("断点继续播放", "从头开始播放", "删除此条记录"),
                0,
                idx -> {
                    if (idx == 0) launchHistoryRow(row, false);
                    else if (idx == 1) launchHistoryRow(row, true);
                    else {
                        CoreBridge.historyRemoveKey(this, CoreBridge.historyStableKey(row));
                        LumaTheme.toast(this, "已移除该观看记录");
                        renderActiveTab(true);
                    }
                });
    }

    private void promptPlayStreamUrl() {
        TvDialogs.showDualInput(
                this,
                "DIRECT STREAM · 网络串流直链",
                "播放并收藏网络视频直链",
                "视频 URL（http / https / .m3u8 / .mpd / .mkv / .mp4）",
                "",
                "影片自定义标题（选填）",
                "",
                false,
                "立即播放",
                (url, customTitle) -> {
                    if (TextUtils.isEmpty(url) || (!url.startsWith("http://") && !url.startsWith("https://"))) {
                        LumaTheme.toast(this, "请输入以 http:// 或 https:// 开头的有效视频地址");
                        return;
                    }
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
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            String nextId = CinemaPrefs.cycleTheme(this);
            applyThemeAndRebuild(nextId, activeTab, false);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && activeTab != TAB_HOME) {
            switchTab(TAB_HOME, true);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}

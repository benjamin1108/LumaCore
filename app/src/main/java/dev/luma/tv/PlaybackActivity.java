package dev.luma.tv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.Cue;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.CaptionStyleCompat;
import androidx.media3.ui.SubtitleView;
import dev.luma.tv.cast.CastSession;
import dev.luma.tv.drive.SubtitleSearch;
import dev.luma.tv.drive.XunleiCatalog;
import dev.luma.tv.ui.CinemaSeekBar;
import dev.luma.tv.ui.LumaIcons;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvDialogs;
import dev.luma.tv.ui.TvFocusFrame;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Flagship 4K Android TV Cinema Player built on LumaPlayerFactory (Media3 ExoPlayer 1.8.0):
 * - 6-thread parallel HTTP Range throughput HUD + automatic expired-CDN link recovery
 * - Dual zero-reload subtitle engine: embedded Media3 tracks + external/cloud/online SidecarSubtitle
 *   with real-time ±0.1s / ±0.5s sync offset preview
 * - Tri-Theme OSD & Settings Drawer (Obsidian frosted cinema, Monolith instrument matrix, Aurora floating glass)
 * - Full sibling episode queue, Auto-Play Next, and DLNA CastSession.Player integration.
 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class PlaybackActivity extends Activity implements CastSession.Player {

    private static final int DRAWER_SUBTITLE = 0;
    private static final int DRAWER_AUDIO = 1;
    private static final int DRAWER_QUALITY = 2;
    private static final int DRAWER_SPEED = 3;
    private static final int DRAWER_ASPECT = 4;
    private static final int DRAWER_EPISODES = 5;

    private static final long OSD_AUTO_HIDE_MS = 5500L;

    private static final class ExternalSubOption {
        final String label;
        final String tag;
        final String localOrHttpUri;
        final String cloudFileId;
        final String cloudSpace;
        CoreBridge.SubtitleDeck loadedDeck;

        ExternalSubOption(String label, String tag, String localOrHttpUri, String cloudFileId, String cloudSpace,
                          CoreBridge.SubtitleDeck preloaded) {
            this.label = label;
            this.tag = tag;
            this.localOrHttpUri = localOrHttpUri == null ? "" : localOrHttpUri;
            this.cloudFileId = cloudFileId == null ? "" : cloudFileId;
            this.cloudSpace = cloudSpace == null ? "" : cloudSpace;
            this.loadedDeck = preloaded;
        }
    }

    private static final class EmbeddedTrackRef {
        final TrackGroup group;
        final int trackIndex;
        final String label;
        final String detail;
        final boolean selected;

        EmbeddedTrackRef(TrackGroup group, int trackIndex, String label, String detail, boolean selected) {
            this.group = group;
            this.trackIndex = trackIndex;
            this.label = label;
            this.detail = detail;
            this.selected = selected;
        }
    }

    private LumaTheme theme;
    private ExoPlayer player;
    private final AtomicInteger mediaSessionGen = new AtomicInteger(0);

    // Active Media State
    private Intent currentMediaIntent;
    private String mediaUriString = "";
    private String rawTitle = "";
    private MediaTitleParser.Info parsedTitle = MediaTitleParser.parse("");
    private String driveId = "";
    private String fileId = "";
    private String fileSpace = "";
    private String userAgent = "";
    private String subtitleGcid = "";
    private String activeVariantLabel = "";
    private boolean parallelStream = true;
    private boolean castMode = false;
    private long pendingStartPositionMs = 0L;
    private boolean retriedExpiredUrl = false;
    private long lastHistorySaveElapsedMs = 0L;
    private long lastBackPressMs = 0L;

    // Playlist State
    private ArrayList<String> playlistTitles = new ArrayList<>();
    private ArrayList<String> playlistUris = new ArrayList<>();
    private ArrayList<String> playlistFileIds = new ArrayList<>();
    private ArrayList<String> playlistSpaces = new ArrayList<>();
    private ArrayList<String> playlistSubUris = new ArrayList<>();
    private ArrayList<String> playlistSubNames = new ArrayList<>();
    private int playlistIndex = -1;

    // Cloud variants & subtitle tracks
    private final List<XunleiCatalog.Variant> cloudVariants = new ArrayList<>();
    private final List<ExternalSubOption> externalSubs = new ArrayList<>();
    private int activeExternalSubIdx = -1;
    private CoreBridge.SubtitleDeck activeSidecarDeck = null;
    private long subtitleOffsetMs = 0L;
    private boolean subtitlesDisabled = false;
    private float currentSpeed = 1.0f;
    private int currentAspectMode = 0;
    private float naturalVideoAspect = 16f / 9f;
    private String liveVideoSpec = "";
    private String liveAudioSpec = "";

    // Quick-seek accumulator when OSD is hidden
    private long pendingQuickSeekTargetMs = -1L;

    // UI Views
    private AspectRatioFrameLayout aspectFrame;
    private SurfaceView surfaceView;
    private SubtitleView embeddedSubtitleView;
    private TextView sidecarSubtitleView;
    private TextView subtitlePreviewTag;
    private LinearLayout loadingOverlay;
    private TextView tvLoadingStatus;
    private TextView quickSeekPill;

    // OSD Layer
    private FrameLayout osdLayer;
    private boolean osdVisible = false;
    private TextView tvOsdTitle;
    private TextView tvOsdEpisode;
    private LinearLayout osdBadgeRow;
    private TextView tvOsdClock;
    private TextView tvOsdFinishAt;
    private TextView tvOsdSpeedHud;
    private CinemaSeekBar seekBar;
    private TextView tvTimeCurrent;
    private TextView tvTimeTotal;
    private TvFocusFrame btnPlayPause;
    private ImageView ivPlayPause;
    private LumaIcons.IconDrawable playPauseDrawable;
    private TvFocusFrame btnPrevEp;
    private TvFocusFrame btnNextEp;
    private TextView tvMonolithTechVideo;
    private TextView tvMonolithTechAudio;
    private TextView tvMonolithTechSub;
    private TextView tvMonolithTechFile;

    // Settings Drawer Layer
    private FrameLayout drawerLayer;
    private boolean drawerVisible = false;
    private int activeDrawerTab = DRAWER_SUBTITLE;
    private final TvFocusFrame[] drawerTabs = new TvFocusFrame[6];
    private LinearLayout drawerBodyHost;
    private TextView tvDrawerLeftStatus;
    private TextView tvMonolithCueDelta;

    // Periodic UI & Subtitle Tickers
    private final Runnable uiTick = new Runnable() {
        @Override
        public void run() {
            onPeriodicUiUpdate();
            LumaApp.MAIN.postDelayed(this, 500L);
        }
    };

    private final Runnable subtitleTick = new Runnable() {
        @Override
        public void run() {
            renderSidecarSubtitles();
            LumaApp.MAIN.postDelayed(this, 65L);
        }
    };

    private final Runnable autoHideOsdTask = this::hideOsd;

    private final Runnable commitQuickSeekTask = () -> {
        if (player != null && pendingQuickSeekTargetMs >= 0L) {
            player.seekTo(pendingQuickSeekTargetMs);
            pendingQuickSeekTargetMs = -1L;
        }
        if (quickSeekPill != null) quickSeekPill.setVisibility(View.GONE);
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LumaTheme.configureWindow(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        currentSpeed = CinemaPrefs.defaultSpeed(this);
        currentAspectMode = CinemaPrefs.aspectMode(this);

        buildPlayerUi();
        parseAndStartIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        saveWatchProgressNow();
        setIntent(intent);
        parseAndStartIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        LumaTheme.configureWindow(this);
        LumaApp.MAIN.removeCallbacks(uiTick);
        LumaApp.MAIN.removeCallbacks(subtitleTick);
        LumaApp.MAIN.post(uiTick);
        LumaApp.MAIN.post(subtitleTick);
    }

    @Override
    protected void onPause() {
        saveWatchProgressNow();
        if (player != null && player.isPlaying() && !castMode) {
            player.pause();
        }
        super.onPause();
    }

    @Override
    protected void onStop() {
        saveWatchProgressNow();
        LumaApp.MAIN.removeCallbacks(uiTick);
        LumaApp.MAIN.removeCallbacks(subtitleTick);
        LumaApp.MAIN.removeCallbacks(autoHideOsdTask);
        LumaApp.MAIN.removeCallbacks(commitQuickSeekTask);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        mediaSessionGen.incrementAndGet();
        if (castMode) {
            CastSession.get().detach(this);
        }
        releasePlayer();
        super.onDestroy();
    }

    // =========================================================================
    // UI CONSTRUCTION (TRI-THEME OSD + SUBTITLE STAGE + SETTINGS DRAWER)
    // =========================================================================

    private void buildPlayerUi() {
        theme = LumaTheme.resolve(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setClipChildren(false);

        // 1. Video Stage (Hardware SurfaceView inside AspectRatioFrameLayout)
        aspectFrame = new AspectRatioFrameLayout(this);
        surfaceView = new SurfaceView(this);
        aspectFrame.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        root.addView(aspectFrame, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        // 2. Embedded Media3 SubtitleView
        embeddedSubtitleView = new SubtitleView(this);
        embeddedSubtitleView.setStyle(new CaptionStyleCompat(
                Color.WHITE,
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                0xDD000000,
                LumaTheme.TYPE_MEDIUM));
        root.addView(embeddedSubtitleView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 3. Zero-Reload Sidecar Subtitle Overlay + Live Offset Tag
        LinearLayout subStack = new LinearLayout(this);
        subStack.setOrientation(LinearLayout.VERTICAL);
        subStack.setGravity(Gravity.CENTER_HORIZONTAL);
        subStack.setPadding(LumaTheme.px(this, 160), 0, LumaTheme.px(this, 160), 0);

        subtitlePreviewTag = new TextView(this);
        LumaTheme.applyTextPx(subtitlePreviewTag, this, 20);
        subtitlePreviewTag.setTypeface(LumaTheme.TYPE_MEDIUM);
        subtitlePreviewTag.setTextColor(theme.isAurora() ? 0xFF99F6E4 : theme.textSecondary);
        subtitlePreviewTag.setPadding(LumaTheme.px(this, 16), LumaTheme.px(this, 6), LumaTheme.px(this, 16), LumaTheme.px(this, 6));
        subtitlePreviewTag.setBackground(theme.makeGlassCard(this, 0xCC10121C, theme.surfaceBorder, 999));
        subtitlePreviewTag.setVisibility(View.GONE);
        subStack.addView(subtitlePreviewTag, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sidecarSubtitleView = new TextView(this);
        sidecarSubtitleView.setGravity(Gravity.CENTER);
        sidecarSubtitleView.setTypeface(LumaTheme.TYPE_MEDIUM);
        sidecarSubtitleView.setTextColor(0xFFFFFFFF);
        sidecarSubtitleView.setShadowLayer(LumaTheme.pxf(this, 10f), 0f, LumaTheme.pxf(this, 3f), 0xEE000000);
        sidecarSubtitleView.setPadding(0, LumaTheme.px(this, 10), 0, 0);
        subStack.addView(sidecarSubtitleView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams subLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        root.addView(subStack, subLp);
        applySubtitleStylePrefs();

        // 4. Buffering / Resolving HUD
        loadingOverlay = new LinearLayout(this);
        loadingOverlay.setOrientation(LinearLayout.VERTICAL);
        loadingOverlay.setGravity(Gravity.CENTER);
        int lPadH = LumaTheme.px(this, 34);
        int lPadV = LumaTheme.px(this, 22);
        loadingOverlay.setPadding(lPadH, lPadV, lPadH, lPadV);
        loadingOverlay.setBackground(theme.makeGlassCard(
                this,
                theme.isMonolith() ? 0xE6121211 : 0xD80E101C,
                theme.surfaceBorder,
                theme.isAurora() ? 28 : theme.cardRadiusPx));

        tvLoadingStatus = new TextView(this);
        tvLoadingStatus.setText("正在连接高速缓冲…");
        LumaTheme.applyTextPx(tvLoadingStatus, this, 25);
        tvLoadingStatus.setTypeface(LumaTheme.TYPE_MEDIUM);
        LumaTheme.applyTabularNums(tvLoadingStatus);
        tvLoadingStatus.setTextColor(theme.textPrimary);
        loadingOverlay.addView(tvLoadingStatus);
        root.addView(loadingOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // 5. Quick-Seek Center Pill (when OSD is hidden)
        quickSeekPill = new TextView(this);
        LumaTheme.applyTextPx(quickSeekPill, this, 32);
        quickSeekPill.setTypeface(LumaTheme.TYPE_BOLD);
        LumaTheme.applyTabularNums(quickSeekPill);
        quickSeekPill.setTextColor(theme.textPrimary);
        quickSeekPill.setPadding(LumaTheme.px(this, 36), LumaTheme.px(this, 18), LumaTheme.px(this, 36), LumaTheme.px(this, 18));
        quickSeekPill.setBackground(theme.makeGlassCard(
                this,
                theme.isMonolith() ? 0xF0141413 : 0xE6101324,
                theme.isMonolith() ? theme.accent : theme.surfaceBorder,
                theme.isAurora() ? 999 : theme.cardRadiusPx));
        quickSeekPill.setVisibility(View.GONE);
        root.addView(quickSeekPill, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // 6. Full Cinema OSD Layer (Screen 3)
        osdLayer = buildOsdLayer();
        osdLayer.setVisibility(View.GONE);
        root.addView(osdLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 7. Right-Side Playback Settings Drawer Layer (Screen 4)
        drawerLayer = buildDrawerLayer();
        drawerLayer.setVisibility(View.GONE);
        root.addView(drawerLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
        applyAspectRatioMode();
    }

    private FrameLayout buildOsdLayer() {
        FrameLayout layer = new FrameLayout(this);
        layer.setClipChildren(false);
        layer.setClipToPadding(false);

        // Top Scrim
        View topScrim = new View(this);
        topScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0xD8000000, 0x77000000, 0x00000000}));
        layer.addView(topScrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, LumaTheme.px(this, 260), Gravity.TOP));

        // Bottom Scrim
        View botScrim = new View(this);
        botScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                new int[] {0xEE000000, 0x99000000, 0x00000000}));
        layer.addView(botScrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, LumaTheme.px(this, 360), Gravity.BOTTOM));

        int padX = LumaTheme.px(this, 96);
        int padY = LumaTheme.px(this, 50);

        // ---- Top HUD Header ----
        LinearLayout topHud = new LinearLayout(this);
        topHud.setOrientation(LinearLayout.HORIZONTAL);
        topHud.setPadding(padX, padY, padX, 0);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);

        LinearLayout titleLine = new LinearLayout(this);
        titleLine.setOrientation(LinearLayout.HORIZONTAL);
        titleLine.setGravity(Gravity.BOTTOM);

        tvOsdTitle = new TextView(this);
        LumaTheme.applyTextPx(tvOsdTitle, this, 48);
        tvOsdTitle.setTypeface(LumaTheme.TYPE_BOLD);
        tvOsdTitle.setTextColor(0xFFFFFFFF);
        tvOsdTitle.setSingleLine(true);
        tvOsdTitle.setEllipsize(TextUtils.TruncateAt.END);
        titleLine.addView(tvOsdTitle);

        tvOsdEpisode = new TextView(this);
        LumaTheme.applyTextPx(tvOsdEpisode, this, 32);
        tvOsdEpisode.setTypeface(LumaTheme.TYPE_LIGHT);
        tvOsdEpisode.setTextColor(0xD8FFFFFF);
        tvOsdEpisode.setSingleLine(true);
        tvOsdEpisode.setPadding(LumaTheme.px(this, 18), 0, 0, LumaTheme.px(this, 3));
        titleLine.addView(tvOsdEpisode);
        titleCol.addView(titleLine);

        osdBadgeRow = new LinearLayout(this);
        osdBadgeRow.setOrientation(LinearLayout.HORIZONTAL);
        osdBadgeRow.setPadding(0, LumaTheme.px(this, 12), 0, 0);
        titleCol.addView(osdBadgeRow);

        topHud.addView(titleCol, tclp);

        // Top-right Clock + Finish Time + Live 6-Thread Speed Pill
        LinearLayout rightTelemetry = new LinearLayout(this);
        rightTelemetry.setOrientation(LinearLayout.VERTICAL);
        rightTelemetry.setGravity(Gravity.END);

        tvOsdClock = new TextView(this);
        LumaTheme.applyTextPx(tvOsdClock, this, 48);
        tvOsdClock.setTypeface(LumaTheme.TYPE_LIGHT);
        LumaTheme.applyTabularNums(tvOsdClock);
        tvOsdClock.setTextColor(0xFFFFFFFF);
        rightTelemetry.addView(tvOsdClock);

        tvOsdFinishAt = new TextView(this);
        LumaTheme.applyTextPx(tvOsdFinishAt, this, 21);
        LumaTheme.applyTabularNums(tvOsdFinishAt);
        tvOsdFinishAt.setTextColor(0xB8FFFFFF);
        tvOsdFinishAt.setPadding(0, LumaTheme.px(this, 4), 0, LumaTheme.px(this, 10));
        rightTelemetry.addView(tvOsdFinishAt);

        tvOsdSpeedHud = new TextView(this);
        LumaTheme.applyTextPx(tvOsdSpeedHud, this, 20);
        tvOsdSpeedHud.setTypeface(LumaTheme.TYPE_MEDIUM);
        LumaTheme.applyTabularNums(tvOsdSpeedHud);
        tvOsdSpeedHud.setTextColor(theme.isAurora() ? 0xFF99F6E4 : 0xFFFFFFFF);
        tvOsdSpeedHud.setPadding(LumaTheme.px(this, 16), LumaTheme.px(this, 7), LumaTheme.px(this, 16), LumaTheme.px(this, 7));
        tvOsdSpeedHud.setBackground(theme.makeGlassCard(
                this,
                theme.isMonolith() ? 0xCC161615 : 0x44000000,
                theme.surfaceBorder,
                theme.isAurora() ? 999 : theme.badgeRadiusPx));
        rightTelemetry.addView(tvOsdSpeedHud);

        topHud.addView(rightTelemetry);
        layer.addView(topHud, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // ---- Bottom Controls Deck (Theme-Specific Geometry!) ----
        LinearLayout bottomWrap = new LinearLayout(this);
        bottomWrap.setOrientation(LinearLayout.VERTICAL);
        bottomWrap.setClipChildren(false);
        bottomWrap.setClipToPadding(false);

        if (theme.isAurora()) {
            // Floating Aurora Glass Pod
            int dockPadH = LumaTheme.px(this, 36);
            int dockPadV = LumaTheme.px(this, 24);
            bottomWrap.setPadding(dockPadH, dockPadV, dockPadH, dockPadV);
            bottomWrap.setBackground(theme.makeGlassCard(this, 0xCC0E1124, 0x42818CF8, 32));
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
            dlp.setMargins(padX, 0, padX, LumaTheme.px(this, 44));
            layer.addView(bottomWrap, dlp);
        } else {
            bottomWrap.setPadding(padX, 0, padX, LumaTheme.px(this, 44));
            layer.addView(bottomWrap, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        }

        // Interactive Timeline SeekBar
        seekBar = new CinemaSeekBar(this, theme);
        seekBar.setStepSec(CinemaPrefs.seekStepSec(this));
        seekBar.setSeekListener(new CinemaSeekBar.SeekListener() {
            @Override
            public void onScrubChanged(long targetPositionMs, boolean fromUser) {
                bumpOsdTimeout();
            }

            @Override
            public void onScrubCommitted(long targetPositionMs) {
                if (player != null) {
                    player.seekTo(targetPositionMs);
                    if (castMode) reportCastState();
                }
                bumpOsdTimeout();
            }
        });
        bottomWrap.addView(seekBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, LumaTheme.px(this, 108)));

        // Transport + Track Controls Bar
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClipChildren(false);
        bar.setClipToPadding(false);
        bar.setPadding(0, LumaTheme.px(this, 8), 0, 0);

        if (theme.isMonolith()) {
            // Monolith Left: Giant Tabular Timecode
            LinearLayout timeStack = new LinearLayout(this);
            timeStack.setOrientation(LinearLayout.VERTICAL);
            timeStack.setPadding(0, 0, LumaTheme.px(this, 36), 0);

            tvTimeCurrent = new TextView(this);
            LumaTheme.applyTextPx(tvTimeCurrent, this, 64);
            tvTimeCurrent.setTypeface(LumaTheme.TYPE_LIGHT);
            LumaTheme.applyTabularNums(tvTimeCurrent);
            tvTimeCurrent.setTextColor(theme.textPrimary);
            timeStack.addView(tvTimeCurrent);

            tvTimeTotal = new TextView(this);
            LumaTheme.applyTextPx(tvTimeTotal, this, 21);
            LumaTheme.applyTabularNums(tvTimeTotal);
            tvTimeTotal.setTextColor(theme.textSecondary);
            timeStack.addView(tvTimeTotal);
            bar.addView(timeStack);
        } else if (theme.isObsidian()) {
            // Obsidian Left: Clean inline 34:21 / 58:40
            LinearLayout inlineTime = new LinearLayout(this);
            inlineTime.setOrientation(LinearLayout.HORIZONTAL);
            tvTimeCurrent = new TextView(this);
            LumaTheme.applyTextPx(tvTimeCurrent, this, 26);
            tvTimeCurrent.setTypeface(LumaTheme.TYPE_BOLD);
            LumaTheme.applyTabularNums(tvTimeCurrent);
            tvTimeCurrent.setTextColor(0xFFFFFFFF);
            inlineTime.addView(tvTimeCurrent);

            tvTimeTotal = new TextView(this);
            LumaTheme.applyTextPx(tvTimeTotal, this, 26);
            LumaTheme.applyTabularNums(tvTimeTotal);
            tvTimeTotal.setTextColor(0x88FFFFFF);
            inlineTime.addView(tvTimeTotal);
            bar.addView(inlineTime, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        // Transport Deck (Prev / Play-Pause / Next)
        btnPrevEp = createOsdControl(LumaIcons.PREV, theme.isMonolith() ? "上一集" : "", false);
        btnPrevEp.setOnClickListener(v -> playAdjacentEpisode(-1));
        bar.addView(btnPrevEp, osdControlLp(false));

        btnPlayPause = createPlayPauseControl();
        btnPlayPause.setOnClickListener(v -> togglePlayPause());
        bar.addView(btnPlayPause, osdControlLp(true));

        btnNextEp = createOsdControl(LumaIcons.NEXT, theme.isMonolith() ? "下一集" : "", false);
        btnNextEp.setOnClickListener(v -> playAdjacentEpisode(1));
        LinearLayout.LayoutParams nextLp = osdControlLp(false);
        nextLp.rightMargin = LumaTheme.px(this, 24);
        bar.addView(btnNextEp, nextLp);

        if (theme.isObsidian()) {
            bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        }

        // Feature Pills (Subtitles / Audio / Quality / Speed / Aspect / Episodes)
        boolean showTextInBar = !theme.isObsidian();
        int[][] tools = {
            {LumaIcons.SUBTITLE, DRAWER_SUBTITLE},
            {LumaIcons.AUDIO, DRAWER_AUDIO},
            {LumaIcons.QUALITY, DRAWER_QUALITY},
            {LumaIcons.SPEED, DRAWER_SPEED},
            {LumaIcons.ASPECT, DRAWER_ASPECT},
            {LumaIcons.LIST, DRAWER_EPISODES}
        };
        String[] toolLabels = {"字幕", "音轨", "画质", "倍速", "画面", "选集"};
        for (int i = 0; i < tools.length; i++) {
            final int tabIdx = tools[i][1];
            TvFocusFrame btn = createOsdControl(tools[i][0], showTextInBar ? toolLabels[i] : "", false);
            btn.setOnClickListener(v -> openSettingsDrawer(tabIdx));
            LinearLayout.LayoutParams tlp = osdControlLp(false);
            if (i == tools.length - 1) tlp.rightMargin = 0;
            bar.addView(btn, tlp);
        }

        if (theme.isAurora()) {
            bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
            tvTimeCurrent = new TextView(this);
            LumaTheme.applyTextPx(tvTimeCurrent, this, 26);
            tvTimeCurrent.setTypeface(LumaTheme.TYPE_BOLD);
            LumaTheme.applyTabularNums(tvTimeCurrent);
            tvTimeCurrent.setTextColor(0xFFFFFFFF);
            bar.addView(tvTimeCurrent);

            tvTimeTotal = new TextView(this);
            LumaTheme.applyTextPx(tvTimeTotal, this, 26);
            LumaTheme.applyTabularNums(tvTimeTotal);
            tvTimeTotal.setTextColor(0x88FFFFFF);
            bar.addView(tvTimeTotal);
        } else if (theme.isMonolith()) {
            bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
            // Monolith Right: 4-row Technical Telemetry Matrix
            LinearLayout matrix = new LinearLayout(this);
            matrix.setOrientation(LinearLayout.VERTICAL);
            matrix.setGravity(Gravity.END);
            tvMonolithTechVideo = addMonolithMatrixRow(matrix);
            tvMonolithTechAudio = addMonolithMatrixRow(matrix);
            tvMonolithTechSub = addMonolithMatrixRow(matrix);
            tvMonolithTechFile = addMonolithMatrixRow(matrix);
            bar.addView(matrix);
        }

        bottomWrap.addView(bar);
        return layer;
    }

    private TextView addMonolithMatrixRow(LinearLayout parent) {
        TextView tv = new TextView(this);
        LumaTheme.applyTextPx(tv, this, 18);
        tv.setTypeface(LumaTheme.TYPE_MONO);
        LumaTheme.applyTabularNums(tv);
        tv.setTextColor(theme.textSecondary);
        tv.setSingleLine(true);
        tv.setPadding(0, LumaTheme.px(this, 2), 0, LumaTheme.px(this, 2));
        parent.addView(tv);
        return tv;
    }

    private LinearLayout.LayoutParams osdControlLp(boolean playCenter) {
        int h = LumaTheme.px(this, playCenter ? 68 : 58);
        int w = playCenter ? LumaTheme.px(this, 68) : ViewGroup.LayoutParams.WRAP_CONTENT;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.rightMargin = LumaTheme.px(this, 12);
        return lp;
    }

    private TvFocusFrame createPlayPauseControl() {
        TvFocusFrame f = new TvFocusFrame(this, theme, TvFocusFrame.Style.BUTTON, 999);
        f.setPrimaryAction(true);
        f.setSurfaceColors(theme.isAurora() ? 0xFFFFFFFF : 0x26FFFFFF, theme.surfaceBorder);
        ivPlayPause = new ImageView(this);
        int iconCol = theme.isAurora() ? 0xFF0A0C18 : theme.textPrimary;
        playPauseDrawable = LumaIcons.get(LumaIcons.PAUSE, iconCol);
        ivPlayPause.setImageDrawable(playPauseDrawable);
        if (!theme.isAurora()) f.bindIcon(ivPlayPause, playPauseDrawable, theme.textPrimary);
        int sz = LumaTheme.px(this, 28);
        f.addView(ivPlayPause, new FrameLayout.LayoutParams(sz, sz, Gravity.CENTER));
        f.setNextFocusUpId(View.NO_ID);
        return f;
    }

    private TvFocusFrame createOsdControl(int iconId, String label, boolean primary) {
        TvFocusFrame f = new TvFocusFrame(this, theme, TvFocusFrame.Style.BUTTON, theme.buttonRadiusPx);
        f.setPrimaryAction(primary);
        f.setSurfaceColors(theme.isObsidian() ? 0x16FFFFFF : theme.surface,
                theme.isObsidian() ? 0x00000000 : theme.surfaceBorder);

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.HORIZONTAL);
        inner.setGravity(Gravity.CENTER);
        int padH = TextUtils.isEmpty(label) ? LumaTheme.px(this, 16) : LumaTheme.px(this, 18);
        inner.setPadding(padH, 0, padH, 0);

        ImageView iv = new ImageView(this);
        LumaIcons.IconDrawable ic = LumaIcons.get(iconId, theme.textPrimary);
        iv.setImageDrawable(ic);
        f.bindIcon(iv, ic, theme.textPrimary);
        int sz = LumaTheme.px(this, 24);
        inner.addView(iv, new LinearLayout.LayoutParams(sz, sz));

        if (!TextUtils.isEmpty(label)) {
            TextView tv = new TextView(this);
            tv.setText(label);
            LumaTheme.applyTextPx(tv, this, 21);
            tv.setTypeface(LumaTheme.TYPE_MEDIUM);
            tv.setPadding(LumaTheme.px(this, 8), 0, 0, 0);
            f.bindText(tv, theme.textPrimary);
            inner.addView(tv);
        }

        f.addView(inner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        return f;
    }

    // ---- Screen 4: Right-Side Playback Settings Drawer ----

    private FrameLayout buildDrawerLayer() {
        FrameLayout layer = new FrameLayout(this);
        layer.setClipChildren(false);
        layer.setClipToPadding(false);
        // Subtle gradient dim on right side while keeping left video & live subtitle preview crystal clear!
        layer.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {0x44000000, 0x99000000, 0xE604050A}));

        // Top-left Paused / Playing status badge
        tvDrawerLeftStatus = new TextView(this);
        LumaTheme.applyTextPx(tvDrawerLeftStatus, this, 22);
        tvDrawerLeftStatus.setTypeface(LumaTheme.TYPE_MEDIUM);
        tvDrawerLeftStatus.setTextColor(theme.textPrimary);
        tvDrawerLeftStatus.setPadding(LumaTheme.px(this, 22), LumaTheme.px(this, 12), LumaTheme.px(this, 22), LumaTheme.px(this, 12));
        tvDrawerLeftStatus.setBackground(theme.makeGlassCard(this, 0xCC12131A, theme.surfaceBorder, theme.buttonRadiusPx));
        FrameLayout.LayoutParams stLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        stLp.setMargins(LumaTheme.px(this, 96), LumaTheme.px(this, 54), 0, 0);
        layer.addView(tvDrawerLeftStatus, stLp);

        if (theme.isMonolith()) {
            tvMonolithCueDelta = new TextView(this);
            LumaTheme.applyTextPx(tvMonolithCueDelta, this, 20);
            tvMonolithCueDelta.setTypeface(LumaTheme.TYPE_MONO);
            tvMonolithCueDelta.setTextColor(theme.accent);
            tvMonolithCueDelta.setPadding(LumaTheme.px(this, 20), LumaTheme.px(this, 14), LumaTheme.px(this, 20), LumaTheme.px(this, 14));
            tvMonolithCueDelta.setBackground(theme.makeGlassCard(this, 0xE6141413, theme.surfaceBorder, 2));
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            dlp.setMargins(LumaTheme.px(this, 96), LumaTheme.px(this, 124), 0, 0);
            layer.addView(tvMonolithCueDelta, dlp);
        }

        // Right Drawer Card
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setClipChildren(false);
        panel.setClipToPadding(false);
        int pPad = LumaTheme.px(this, 36);
        panel.setPadding(pPad, pPad, pPad, pPad);
        panel.setBackground(theme.makeGlassCard(
                this,
                theme.isMonolith() ? 0xF7131312 : (theme.isAurora() ? 0xEE0E1124 : 0xF2121216),
                theme.isAurora() ? 0x40818CF8 : theme.surfaceBorder,
                theme.panelRadiusPx));

        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(
                LumaTheme.px(this, 880), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        int margin = theme.isMonolith() ? 0 : LumaTheme.px(this, 36);
        panelLp.setMargins(0, margin, margin, margin);

        // Drawer Header
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView headTitle = new TextView(this);
        headTitle.setText("播放设置");
        LumaTheme.applyTextPx(headTitle, this, 38);
        headTitle.setTypeface(LumaTheme.TYPE_BOLD);
        headTitle.setTextColor(theme.textPrimary);
        head.addView(headTitle);

        head.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        TextView hint = new TextView(this);
        hint.setText("按返回键关闭");
        LumaTheme.applyTextPx(hint, this, 20);
        hint.setTextColor(theme.textTertiary);
        head.addView(hint);
        panel.addView(head);

        // 6 Category Tabs Strip
        HorizontalScrollView tabScroll = new HorizontalScrollView(this);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabScroll.setClipChildren(false);
        tabScroll.setClipToPadding(false);

        LinearLayout tabStrip = new LinearLayout(this);
        tabStrip.setOrientation(LinearLayout.HORIZONTAL);
        tabStrip.setClipChildren(false);
        tabStrip.setClipToPadding(false);
        tabStrip.setPadding(0, LumaTheme.px(this, 20), 0, LumaTheme.px(this, 20));

        String[] catNames = {"字幕", "音轨", "画质", "倍速", "画面", "选集"};
        for (int i = 0; i < catNames.length; i++) {
            final int cIdx = i;
            TvFocusFrame tab = new TvFocusFrame(this, theme, TvFocusFrame.Style.BUTTON, theme.buttonRadiusPx);
            tab.setSurfaceColors(theme.surface, theme.surfaceBorder);
            TextView tv = new TextView(this);
            tv.setText(catNames[i]);
            LumaTheme.applyTextPx(tv, this, 23);
            tv.setTypeface(LumaTheme.TYPE_BOLD);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(LumaTheme.px(this, 24), 0, LumaTheme.px(this, 24), 0);
            tab.bindText(tv, theme.textPrimary);
            tab.addView(tv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
            tab.setOnClickListener(v -> selectDrawerTab(cIdx, false));
            tab.setFocusObserver((f, hasFocus) -> {
                if (hasFocus && activeDrawerTab != cIdx) {
                    selectDrawerTab(cIdx, false);
                }
            });
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 54));
            if (i < catNames.length - 1) tlp.rightMargin = LumaTheme.px(this, 10);
            tabStrip.addView(tab, tlp);
            drawerTabs[i] = tab;
        }
        tabScroll.addView(tabStrip);
        panel.addView(tabScroll);

        // Scrollable Drawer Body
        ScrollView bodyScroll = new ScrollView(this);
        bodyScroll.setVerticalScrollBarEnabled(false);
        bodyScroll.setClipChildren(false);
        bodyScroll.setClipToPadding(false);

        drawerBodyHost = new LinearLayout(this);
        drawerBodyHost.setOrientation(LinearLayout.VERTICAL);
        drawerBodyHost.setClipChildren(false);
        drawerBodyHost.setClipToPadding(false);
        drawerBodyHost.setPadding(LumaTheme.px(this, 4), LumaTheme.px(this, 4), LumaTheme.px(this, 4), LumaTheme.px(this, 24));
        bodyScroll.addView(drawerBodyHost);
        panel.addView(bodyScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        layer.addView(panel, panelLp);
        return layer;
    }

    // =========================================================================
    // MEDIA LOADING, PLAYLIST QUEUE & EXPIRED CLOUD URL RECOVERY
    // =========================================================================

    private void parseAndStartIntent(Intent intent) {
        if (intent == null) {
            finish();
            return;
        }
        this.currentMediaIntent = new Intent(intent);
        Uri data = intent.getData();
        this.mediaUriString = data == null ? "" : data.toString();
        this.rawTitle = intent.getStringExtra("title");
        if (TextUtils.isEmpty(this.rawTitle) && data != null) {
            this.rawTitle = data.getLastPathSegment();
        }
        if (TextUtils.isEmpty(this.rawTitle)) this.rawTitle = "流光影片";
        this.parsedTitle = MediaTitleParser.parse(this.rawTitle);

        this.driveId = intent.getStringExtra("driveId");
        if (TextUtils.isEmpty(this.driveId)) this.driveId = CoreBridge.DRIVE_LOCAL;
        this.fileId = intent.getStringExtra("fileId");
        if (this.fileId == null) this.fileId = "";
        this.fileSpace = intent.getStringExtra("fileSpace");
        if (this.fileSpace == null) this.fileSpace = "";
        this.userAgent = intent.getStringExtra("userAgent");
        this.subtitleGcid = intent.getStringExtra("subtitleGcid");
        this.activeVariantLabel = intent.getStringExtra("variantLabel");
        this.parallelStream = intent.getBooleanExtra("parallel", CinemaPrefs.parallelEnabled(this));
        this.castMode = intent.getBooleanExtra("cast", false);
        this.pendingStartPositionMs = Math.max(0L, intent.getLongExtra("positionMs", 0L));

        // Restore saved watch position if positionMs wasn't explicitly set by caller
        if (this.pendingStartPositionMs == 0L && !castMode && !intent.hasExtra("positionMs")) {
            org.json.JSONObject saved = CoreBridge.historyFindMatch(this, driveId, fileId, mediaUriString, rawTitle);
            if (saved != null && !CoreBridge.historyIsCompleted(saved)) {
                this.pendingStartPositionMs = Math.max(0L, saved.optLong("position", 0L));
            }
        }

        // Extract folder episode playlist if present
        playlistTitles = listExtra(intent, FolderMediaHelper.EXTRA_PLAYLIST_TITLES);
        playlistUris = listExtra(intent, FolderMediaHelper.EXTRA_PLAYLIST_URIS);
        playlistFileIds = listExtra(intent, FolderMediaHelper.EXTRA_PLAYLIST_FILE_IDS);
        playlistSpaces = listExtra(intent, FolderMediaHelper.EXTRA_PLAYLIST_SPACES);
        playlistSubUris = listExtra(intent, FolderMediaHelper.EXTRA_PLAYLIST_SUB_URIS);
        playlistSubNames = listExtra(intent, FolderMediaHelper.EXTRA_PLAYLIST_SUB_NAMES);
        playlistIndex = intent.getIntExtra(FolderMediaHelper.EXTRA_PLAYLIST_INDEX, -1);

        // Collect sidecar subtitles (local/direct + cloud sibling IDs)
        externalSubs.clear();
        activeExternalSubIdx = -1;
        activeSidecarDeck = null;
        subtitleOffsetMs = 0L;
        subtitlesDisabled = false;
        cloudVariants.clear();
        retriedExpiredUrl = false;
        liveVideoSpec = "";
        liveAudioSpec = "";

        ArrayList<String> sUris = intent.getStringArrayListExtra("subtitleUris");
        ArrayList<String> sNames = intent.getStringArrayListExtra("subtitleNames");
        if (sUris != null) {
            for (int i = 0; i < sUris.size(); i++) {
                String u = sUris.get(i);
                if (TextUtils.isEmpty(u)) continue;
                String nm = (sNames != null && i < sNames.size() && !TextUtils.isEmpty(sNames.get(i)))
                        ? sNames.get(i) : "外挂字幕 " + (i + 1);
                externalSubs.add(new ExternalSubOption("外挂 · " + nm, "同目录匹配", u, "", "", null));
            }
        }

        ArrayList<String> cSubIds = intent.getStringArrayListExtra(CoreBridge.EXTRA_CLOUD_SUB_IDS);
        ArrayList<String> cSubSpaces = intent.getStringArrayListExtra(CoreBridge.EXTRA_CLOUD_SUB_SPACES);
        ArrayList<String> cSubNames = intent.getStringArrayListExtra(CoreBridge.EXTRA_CLOUD_SUB_NAMES);
        if (cSubIds != null) {
            for (int i = 0; i < cSubIds.size(); i++) {
                String cid = cSubIds.get(i);
                if (TextUtils.isEmpty(cid)) continue;
                String csp = (cSubSpaces != null && i < cSubSpaces.size()) ? cSubSpaces.get(i) : "";
                String cnm = (cSubNames != null && i < cSubNames.size() && !TextUtils.isEmpty(cSubNames.get(i)))
                        ? cSubNames.get(i) : "云盘外挂字幕";
                externalSubs.add(new ExternalSubOption("外挂 · " + cnm, "云盘同目录匹配", "", cid, csp, null));
            }
        }

        refreshHeaderMetadata();
        updateEpisodeTransportVisibility();

        if (castMode) {
            CastSession.get().attach(this, mediaUriString);
        }

        if (TextUtils.isEmpty(mediaUriString) && !TextUtils.isEmpty(fileId) && isCloudDrive()) {
            resolveAndStartCloudEpisode(false);
        } else {
            startExoPlayerWithCurrentUri();
            if (CoreBridge.DRIVE_XUNLEI.equals(driveId) && !TextUtils.isEmpty(fileId)) {
                prefetchXunleiVariantsQuietly();
            }
        }

        // Auto-mount first matched sidecar subtitle!
        if (!externalSubs.isEmpty()) {
            activateExternalSubtitle(0, true);
        }
    }

    private static ArrayList<String> listExtra(Intent i, String key) {
        ArrayList<String> list = i.getStringArrayListExtra(key);
        return list == null ? new ArrayList<>() : new ArrayList<>(list);
    }

    private boolean isCloudDrive() {
        return CoreBridge.DRIVE_XUNLEI.equals(driveId) || CoreBridge.DRIVE_QUARK.equals(driveId);
    }

    private void startExoPlayerWithCurrentUri() {
        releasePlayer();
        if (TextUtils.isEmpty(mediaUriString)) {
            LumaTheme.toast(this, "无效的视频播放地址");
            return;
        }

        showLoadingOverlay("正在建立 4K 高速缓冲通道…");
        Uri uri = Uri.parse(mediaUriString);
        player = LumaPlayerFactory.create(this, uri, driveId, userAgent, parallelStream);
        player.setVideoSurfaceView(surfaceView);
        player.setPlaybackParameters(new PlaybackParameters(currentSpeed));

        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_BUFFERING) {
                    showLoadingOverlay("正在缓冲…");
                } else if (state == Player.STATE_READY) {
                    hideLoadingOverlay();
                    updatePlayPauseIcon();
                    extractLiveTrackSpecs();
                } else if (state == Player.STATE_ENDED) {
                    hideLoadingOverlay();
                    onMediaPlaybackEnded();
                }
                if (castMode) reportCastState();
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                updatePlayPauseIcon();
                if (!isPlaying) {
                    saveWatchProgressNow();
                }
                if (castMode) reportCastState();
            }

            @Override
            public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    naturalVideoAspect = (videoSize.width * videoSize.pixelWidthHeightRatio) / (float) videoSize.height;
                    applyAspectRatioMode();
                    liveVideoSpec = videoSize.width + "×" + videoSize.height;
                    refreshHeaderMetadata();
                }
            }

            @Override
            public void onCues(@NonNull androidx.media3.common.text.CueGroup cueGroup) {
                if (activeSidecarDeck == null && !subtitlesDisabled) {
                    embeddedSubtitleView.setCues(cueGroup.cues);
                } else {
                    embeddedSubtitleView.setCues(Collections.emptyList());
                }
            }

            @Override
            public void onTracksChanged(@NonNull Tracks tracks) {
                extractLiveTrackSpecs();
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                // Automatic expired cloud CDN link recovery!
                if (isCloudDrive() && !TextUtils.isEmpty(fileId) && !retriedExpiredUrl) {
                    retriedExpiredUrl = true;
                    if (player != null && player.getCurrentPosition() > 0) {
                        pendingStartPositionMs = player.getCurrentPosition();
                    }
                    showLoadingOverlay("云盘直链已过期，正在自动重新签发高速直链…");
                    resolveAndStartCloudEpisode(true);
                    return;
                }
                hideLoadingOverlay();
                LumaTheme.toast(PlaybackActivity.this,
                        "播放出错：" + (error.getMessage() == null ? error.getErrorCodeName() : error.getMessage()));
            }
        });

        player.setMediaItem(MediaItem.fromUri(uri), Math.max(0L, pendingStartPositionMs));
        player.prepare();
        player.play();
    }

    private void resolveAndStartCloudEpisode(boolean silentToast) {
        final int gen = mediaSessionGen.incrementAndGet();
        showLoadingOverlay("正在解析原画高速直链…");
        LumaApp.runIo(() -> {
            try {
                CoreBridge.ResolvedMedia rm = CoreBridge.resolveCloudMedia(
                        getApplicationContext(), driveId, fileId, fileSpace, activeVariantLabel);
                if (gen != mediaSessionGen.get()) return;
                LumaApp.runMain(() -> {
                    if (gen != mediaSessionGen.get()) return;
                    mediaUriString = rm.url;
                    userAgent = rm.userAgent;
                    activeVariantLabel = rm.variantLabel;
                    if (!rm.subtitleGcid.isEmpty()) subtitleGcid = rm.subtitleGcid;
                    cloudVariants.clear();
                    cloudVariants.addAll(rm.variants);
                    if (currentMediaIntent != null) {
                        currentMediaIntent.setData(Uri.parse(mediaUriString));
                        currentMediaIntent.putExtra("userAgent", userAgent);
                        if (!TextUtils.isEmpty(subtitleGcid)) {
                            currentMediaIntent.putExtra("subtitleGcid", subtitleGcid);
                        }
                    }
                    refreshHeaderMetadata();
                    startExoPlayerWithCurrentUri();
                });
            } catch (Exception e) {
                if (gen != mediaSessionGen.get()) return;
                LumaApp.runMain(() -> {
                    hideLoadingOverlay();
                    if (!silentToast) {
                        LumaTheme.toast(this, e.getMessage() == null ? "无法解析云盘播放地址" : e.getMessage());
                    }
                });
            }
        });
    }

    private void prefetchXunleiVariantsQuietly() {
        final int gen = mediaSessionGen.get();
        final String fid = fileId;
        final String sp = fileSpace;
        LumaApp.runIo(() -> {
            try {
                CoreBridge.ResolvedMedia rm = CoreBridge.resolveCloudMedia(
                        getApplicationContext(), CoreBridge.DRIVE_XUNLEI, fid, sp, activeVariantLabel);
                if (gen != mediaSessionGen.get()) return;
                LumaApp.runMain(() -> {
                    if (gen != mediaSessionGen.get()) return;
                    cloudVariants.clear();
                    cloudVariants.addAll(rm.variants);
                    if (TextUtils.isEmpty(subtitleGcid) && !rm.subtitleGcid.isEmpty()) {
                        subtitleGcid = rm.subtitleGcid;
                    }
                });
            } catch (Exception ignored) {
            }
        });
    }

    private void onMediaPlaybackEnded() {
        saveWatchProgressNow();
        if (castMode) {
            CastSession.Media next = CastSession.get().advance(this);
            if (next != null && !TextUtils.isEmpty(next.uri)) {
                castLoad(next);
                return;
            }
            reportCastState();
            return;
        }
        if (CinemaPrefs.autoPlayNext(this) && hasNextEpisode()) {
            playAdjacentEpisode(1);
        } else {
            showOsd(true);
        }
    }

    private boolean hasPrevEpisode() {
        return playlistIndex > 0 && playlistIndex < playlistTitles.size();
    }

    private boolean hasNextEpisode() {
        return playlistIndex >= 0 && (playlistIndex + 1) < playlistTitles.size();
    }

    private void playAdjacentEpisode(int delta) {
        int nextIdx = playlistIndex + delta;
        if (nextIdx < 0 || nextIdx >= playlistTitles.size()) {
            LumaTheme.toast(this, delta > 0 ? "已经是最后一集" : "已经是第一集");
            return;
        }
        switchToEpisodeIndex(nextIdx);
    }

    private void switchToEpisodeIndex(int targetIdx) {
        if (targetIdx < 0 || targetIdx >= playlistTitles.size()) return;
        saveWatchProgressNow();

        playlistIndex = targetIdx;
        rawTitle = playlistTitles.get(targetIdx);
        parsedTitle = MediaTitleParser.parse(rawTitle);
        mediaUriString = targetIdx < playlistUris.size() ? playlistUris.get(targetIdx) : "";
        fileId = targetIdx < playlistFileIds.size() ? playlistFileIds.get(targetIdx) : "";
        fileSpace = targetIdx < playlistSpaces.size() ? playlistSpaces.get(targetIdx) : "";
        pendingStartPositionMs = 0L;
        retriedExpiredUrl = false;
        activeSidecarDeck = null;
        activeExternalSubIdx = -1;
        externalSubs.clear();

        // Check if this episode already has recorded resume progress
        org.json.JSONObject saved = CoreBridge.historyFindMatch(this, driveId, fileId, mediaUriString, rawTitle);
        if (saved != null && !CoreBridge.historyIsCompleted(saved)) {
            pendingStartPositionMs = Math.max(0L, saved.optLong("position", 0L));
        }

        if (targetIdx < playlistSubUris.size() && !TextUtils.isEmpty(playlistSubUris.get(targetIdx))) {
            String sn = targetIdx < playlistSubNames.size() ? playlistSubNames.get(targetIdx) : "外挂字幕";
            externalSubs.add(new ExternalSubOption("外挂 · " + sn, "同目录匹配", playlistSubUris.get(targetIdx), "", "", null));
        }

        if (currentMediaIntent != null) {
            currentMediaIntent.putExtra("title", rawTitle);
            currentMediaIntent.putExtra("fileId", fileId);
            currentMediaIntent.putExtra("fileSpace", fileSpace);
            currentMediaIntent.putExtra(FolderMediaHelper.EXTRA_PLAYLIST_INDEX, playlistIndex);
            if (!TextUtils.isEmpty(mediaUriString)) {
                currentMediaIntent.setData(Uri.parse(mediaUriString));
            }
        }

        LumaTheme.toast(this, "正在播放：" + (parsedTitle.episodeBadge.isEmpty() ? rawTitle : (parsedTitle.cleanTitle + " " + parsedTitle.episodeBadge)));
        refreshHeaderMetadata();
        updateEpisodeTransportVisibility();
        if (drawerVisible) renderDrawerBody(false);

        if (TextUtils.isEmpty(mediaUriString) && isCloudDrive() && !TextUtils.isEmpty(fileId)) {
            resolveAndStartCloudEpisode(false);
        } else {
            startExoPlayerWithCurrentUri();
        }
        if (!externalSubs.isEmpty()) {
            activateExternalSubtitle(0, true);
        }
    }

    private void releasePlayer() {
        if (player != null) {
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
    }

    private void saveWatchProgressNow() {
        if (player == null || currentMediaIntent == null) return;
        long pos = player.getCurrentPosition();
        long dur = player.getDuration();
        if (dur > 1000L && pos >= 0L && currentMediaIntent.getData() != null) {
            CoreBridge.historyRecord(this, currentMediaIntent, pos, dur);
            lastHistorySaveElapsedMs = System.currentTimeMillis();
        }
    }

    // =========================================================================
    // ZERO-RELOAD SUBTITLE ENGINE (SIDECAR + CLOUD + XUNLEI ONLINE SEARCH)
    // =========================================================================

    private void renderSidecarSubtitles() {
        if (sidecarSubtitleView == null) return;
        if (subtitlesDisabled || activeSidecarDeck == null || player == null) {
            if (sidecarSubtitleView.getVisibility() != View.GONE) {
                sidecarSubtitleView.setVisibility(View.GONE);
            }
            subtitlePreviewTag.setVisibility(View.GONE);
            return;
        }

        long pos = player.getCurrentPosition();
        List<Cue> cues = activeSidecarDeck.cuesAt(pos, subtitleOffsetMs);
        if (cues.isEmpty()) {
            if (drawerVisible && activeDrawerTab == DRAWER_SUBTITLE) {
                sidecarSubtitleView.setVisibility(View.VISIBLE);
                sidecarSubtitleView.setText("字幕实时预览  ·  当前时间点暂无对白");
                updateOffsetTagVisibility(true);
            } else {
                sidecarSubtitleView.setVisibility(View.GONE);
                subtitlePreviewTag.setVisibility(View.GONE);
            }
            return;
        }

        StringBuilder sb = new StringBuilder();
        for (Cue cue : cues) {
            if (cue.text == null) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(cue.text);
        }
        sidecarSubtitleView.setVisibility(View.VISIBLE);
        sidecarSubtitleView.setText(sb.toString());
        updateOffsetTagVisibility(drawerVisible && activeDrawerTab == DRAWER_SUBTITLE);
    }

    private void updateOffsetTagVisibility(boolean show) {
        if (!show) {
            subtitlePreviewTag.setVisibility(View.GONE);
            return;
        }
        subtitlePreviewTag.setVisibility(View.VISIBLE);
        subtitlePreviewTag.setText(String.format(Locale.US, "实时预览 · 偏移 %+.1fs", subtitleOffsetMs / 1000f));
    }

    private void activateExternalSubtitle(int idx, boolean quietAuto) {
        if (idx < 0 || idx >= externalSubs.size()) return;
        ExternalSubOption opt = externalSubs.get(idx);
        subtitlesDisabled = false;
        activeExternalSubIdx = idx;
        setEmbeddedTextRendererDisabled(true);

        if (opt.loadedDeck != null) {
            activeSidecarDeck = opt.loadedDeck;
            if (!quietAuto) LumaTheme.toast(this, "已切换字幕：" + opt.label);
            if (drawerVisible) renderDrawerBody(false);
            return;
        }

        final int gen = mediaSessionGen.get();
        LumaApp.runIo(() -> {
            try {
                CoreBridge.SubtitleDeck deck;
                if (!opt.cloudFileId.isEmpty()) {
                    deck = CoreBridge.loadCloudSidecarSubtitle(
                            getApplicationContext(), driveId, opt.cloudFileId, opt.cloudSpace, opt.label);
                } else {
                    deck = CoreBridge.loadLocalOrContentSubtitle(
                            getApplicationContext(), opt.localOrHttpUri, opt.label);
                }
                if (gen != mediaSessionGen.get()) return;
                LumaApp.runMain(() -> {
                    if (gen != mediaSessionGen.get()) return;
                    opt.loadedDeck = deck;
                    if (activeExternalSubIdx == idx) {
                        activeSidecarDeck = deck;
                        LumaTheme.toast(this, (quietAuto ? "已自动挂载外挂字幕：" : "已加载字幕：") + opt.label);
                        if (drawerVisible) renderDrawerBody(false);
                    }
                });
            } catch (Exception e) {
                if (!quietAuto) {
                    LumaApp.runMain(() -> LumaTheme.toast(
                            this, e.getMessage() == null ? "加载外挂字幕失败" : e.getMessage()));
                }
            }
        });
    }

    private void setEmbeddedTextRendererDisabled(boolean disabled) {
        if (player == null) return;
        player.setTrackSelectionParameters(
                player.getTrackSelectionParameters()
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, disabled)
                        .build());
        if (disabled) embeddedSubtitleView.setCues(Collections.emptyList());
    }

    private void applySubtitleStylePrefs() {
        int szIdx = CinemaPrefs.subtitleScaleIndex(this);
        float[] pxSizes = {32f, 40f, 48f, 58f};
        float[] fracSizes = {0.042f, 0.053f, 0.064f, 0.076f};
        LumaTheme.applyTextPx(sidecarSubtitleView, this, pxSizes[szIdx]);
        embeddedSubtitleView.setFractionalTextSize(fracSizes[szIdx]);

        int posIdx = CinemaPrefs.subtitlePositionIndex(this);
        int[] bottomMargins = {74, 150, 820};
        float[] bottomFractions = {0.07f, 0.14f, 0.76f};
        View parent = (View) sidecarSubtitleView.getParent();
        if (parent != null && parent.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) parent.getLayoutParams();
            lp.bottomMargin = LumaTheme.px(this, bottomMargins[posIdx]);
            parent.setLayoutParams(lp);
        }
        embeddedSubtitleView.setBottomPaddingFraction(bottomFractions[posIdx]);
    }

    private void launchOnlineSubtitleSearch(String queryTitle) {
        String query = TextUtils.isEmpty(queryTitle) ? parsedTitle.subtitleQuery : queryTitle.trim();
        if (TextUtils.isEmpty(query)) query = rawTitle;
        final String finalQuery = query;
        final long durMs = player != null ? Math.max(0L, player.getDuration()) : 0L;
        final String gcid = subtitleGcid;

        LumaTheme.toast(this, "正在迅雷字幕库检索：" + finalQuery);
        LumaApp.runIo(() -> {
            try {
                List<SubtitleSearch.Hit> hits = SubtitleSearch.search(finalQuery, gcid, durMs);
                LumaApp.runMain(() -> showOnlineSubtitleHitsDialog(finalQuery, hits));
            } catch (Exception e) {
                LumaApp.runMain(() -> LumaTheme.toast(
                        this, e.getMessage() == null ? "在线字幕搜索失败" : e.getMessage()));
            }
        });
    }

    private void showOnlineSubtitleHitsDialog(String usedQuery, List<SubtitleSearch.Hit> hits) {
        List<String> labels = new ArrayList<>();
        labels.add("✎ 输入自定义片名重新搜索…");
        for (SubtitleSearch.Hit h : hits) {
            String lang = TextUtils.isEmpty(h.language) ? "字幕" : h.language;
            labels.add("[" + lang + "]  " + h.name);
        }
        String heading = hits.isEmpty()
                ? ("未找到「" + usedQuery + "」的匹配字幕")
                : ("找到 " + hits.size() + " 条在线字幕 · 选择后即刻零重载挂载");

        TvDialogs.showOptions(this, "XUNLEI SUBTITLE ORACLE · 在线字幕库", heading, labels, hits.isEmpty() ? 0 : 1, idx -> {
            if (idx == 0) {
                TvDialogs.showDualInput(
                        this,
                        "CUSTOM SEARCH · 自定义搜索",
                        "输入片名搜索在线字幕",
                        "片名（例如：雾港 S01E04 或 Dune 2024）",
                        usedQuery,
                        null,
                        null,
                        false,
                        "开始搜索",
                        (q, unused) -> {
                            if (!TextUtils.isEmpty(q)) launchOnlineSubtitleSearch(q);
                        });
                return;
            }
            SubtitleSearch.Hit chosen = hits.get(idx - 1);
            LumaTheme.toast(this, "正在下载并转码字幕：" + chosen.name);
            LumaApp.runIo(() -> {
                try {
                    String localFileUri = SubtitleSearch.download(getApplicationContext(), chosen);
                    CoreBridge.SubtitleDeck deck = CoreBridge.loadLocalOrContentSubtitle(
                            getApplicationContext(), localFileUri, chosen.name);
                    LumaApp.runMain(() -> {
                        ExternalSubOption added = new ExternalSubOption(
                                "在线 · " + chosen.name,
                                TextUtils.isEmpty(chosen.language) ? "迅雷字幕" : chosen.language,
                                localFileUri,
                                "",
                                "",
                                deck);
                        externalSubs.add(0, added);
                        activateExternalSubtitle(0, false);
                    });
                } catch (Exception e) {
                    LumaApp.runMain(() -> LumaTheme.toast(
                            this, e.getMessage() == null ? "下载字幕失败" : e.getMessage()));
                }
            });
        });
    }

    // =========================================================================
    // TRACKS, QUALITY, SPEED, ASPECT & DRAWER TAB RENDERING
    // =========================================================================

    private List<EmbeddedTrackRef> collectEmbeddedTracks(int trackType) {
        List<EmbeddedTrackRef> out = new ArrayList<>();
        if (player == null) return out;
        Tracks tracks = player.getCurrentTracks();
        int seq = 1;
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != trackType) continue;
            TrackGroup mediaGroup = g.getMediaTrackGroup();
            for (int i = 0; i < g.length; i++) {
                if (!g.isTrackSupported(i)) continue;
                Format fmt = g.getTrackFormat(i);
                String label = !TextUtils.isEmpty(fmt.label) ? fmt.label : "";
                String lang = !TextUtils.isEmpty(fmt.language) && !"und".equalsIgnoreCase(fmt.language)
                        ? new Locale(fmt.language).getDisplayLanguage(Locale.SIMPLIFIED_CHINESE)
                        : "";
                String main = !label.isEmpty() ? label : (!lang.isEmpty() ? lang : ("轨道 " + seq));
                if (!label.isEmpty() && !lang.isEmpty() && !label.contains(lang)) {
                    main = lang + " · " + label;
                }
                String detail = formatTrackDetail(fmt, trackType);
                out.add(new EmbeddedTrackRef(mediaGroup, i, "内嵌 · " + main, detail, g.isTrackSelected(i)));
                seq++;
            }
        }
        return out;
    }

    private static String formatTrackDetail(Format f, int trackType) {
        List<String> tags = new ArrayList<>(3);
        if (f.sampleMimeType != null) {
            String m = f.sampleMimeType.toLowerCase(Locale.ROOT);
            if (m.contains("true-hd")) tags.add("TrueHD Atmos");
            else if (m.contains("eac3")) tags.add("Dolby E-AC3");
            else if (m.contains("ac3")) tags.add("AC3");
            else if (m.contains("dts")) tags.add("DTS");
            else if (m.contains("flac")) tags.add("FLAC");
            else if (m.contains("aac")) tags.add("AAC");
            else if (m.contains("pgs")) tags.add("PGS");
            else if (m.contains("ssa") || m.contains("ass")) tags.add("ASS");
            else if (m.contains("subrip")) tags.add("SRT");
            else if (m.contains("vtt")) tags.add("VTT");
        }
        if (trackType == C.TRACK_TYPE_AUDIO && f.channelCount > 0) {
            if (f.channelCount >= 8) tags.add("7.1");
            else if (f.channelCount >= 6) tags.add("5.1");
            else if (f.channelCount == 2) tags.add("2.0");
            else tags.add(f.channelCount + "ch");
        }
        return TextUtils.join(" · ", tags);
    }

    private void extractLiveTrackSpecs() {
        if (player == null) return;
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            if (!g.isSelected()) continue;
            for (int i = 0; i < g.length; i++) {
                if (!g.isTrackSelected(i)) continue;
                Format f = g.getTrackFormat(i);
                if (g.getType() == C.TRACK_TYPE_VIDEO && f.width > 0) {
                    String codec = "";
                    if (f.sampleMimeType != null) {
                        if (f.sampleMimeType.contains("hevc")) codec = "HEVC";
                        else if (f.sampleMimeType.contains("av01")) codec = "AV1";
                        else if (f.sampleMimeType.contains("avc")) codec = "H.264";
                        else if (f.sampleMimeType.contains("dolby-vision")) codec = "DV";
                    }
                    liveVideoSpec = f.width + "×" + f.height + (codec.isEmpty() ? "" : " " + codec);
                } else if (g.getType() == C.TRACK_TYPE_AUDIO) {
                    liveAudioSpec = formatTrackDetail(f, C.TRACK_TYPE_AUDIO);
                }
            }
        }
        refreshHeaderMetadata();
    }

    private void refreshHeaderMetadata() {
        if (tvOsdTitle == null) return;
        String clean = parsedTitle.cleanTitle.isEmpty() ? rawTitle : parsedTitle.cleanTitle;
        tvOsdTitle.setText(clean);
        String ep = parsedTitle.episodeBadge;
        if (castMode) ep = ep.isEmpty() ? "DLNA 无线投屏" : (ep + " · DLNA");
        tvOsdEpisode.setText(ep);

        osdBadgeRow.removeAllViews();
        List<String> badges = new ArrayList<>(parsedTitle.specs);
        if (!TextUtils.isEmpty(activeVariantLabel) && !badges.contains(activeVariantLabel)) {
            badges.add(activeVariantLabel);
        }
        if (!TextUtils.isEmpty(liveVideoSpec) && badges.isEmpty()) {
            badges.add(liveVideoSpec);
        }
        for (int i = 0; i < Math.min(5, badges.size()); i++) {
            TextView b = theme.createSpecBadge(this, badges.get(i), i == 0);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.rightMargin = LumaTheme.px(this, 8);
            osdBadgeRow.addView(b, blp);
        }
    }

    private void updateEpisodeTransportVisibility() {
        boolean multi = playlistTitles.size() > 1;
        if (btnPrevEp != null) btnPrevEp.setVisibility(multi ? View.VISIBLE : View.GONE);
        if (btnNextEp != null) btnNextEp.setVisibility(multi ? View.VISIBLE : View.GONE);
    }

    private void applyAspectRatioMode() {
        if (aspectFrame == null) return;
        switch (currentAspectMode) {
            case 1: // Crop / Zoom
                aspectFrame.setAspectRatio(naturalVideoAspect);
                aspectFrame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_ZOOM);
                break;
            case 2: // Stretch fill
                aspectFrame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FILL);
                break;
            case 3: // Force 16:9
                aspectFrame.setAspectRatio(16f / 9f);
                aspectFrame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH);
                break;
            case 4: // Force 4:3
                aspectFrame.setAspectRatio(4f / 3f);
                aspectFrame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT);
                break;
            case 0: // Fit natural
            default:
                aspectFrame.setAspectRatio(naturalVideoAspect);
                aspectFrame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
                break;
        }
    }

    private void openSettingsDrawer(int tabIndex) {
        hideOsd();
        drawerVisible = true;
        drawerLayer.setVisibility(View.VISIBLE);
        selectDrawerTab(tabIndex, true);
    }

    private void closeSettingsDrawer() {
        drawerVisible = false;
        drawerLayer.setVisibility(View.GONE);
        renderSidecarSubtitles();
    }

    private void selectDrawerTab(int tabIdx, boolean focusFirstContentControl) {
        activeDrawerTab = tabIdx;
        for (int i = 0; i < drawerTabs.length; i++) {
            if (drawerTabs[i] != null) drawerTabs[i].setSelectedState(i == tabIdx);
        }
        renderDrawerBody(focusFirstContentControl);
    }

    private void renderDrawerBody(boolean focusBody) {
        if (drawerBodyHost == null) return;
        drawerBodyHost.removeAllViews();

        String statePrefix = (player != null && player.isPlaying()) ? "▶ 播放中  ·  " : "II 已暂停  ·  ";
        String clean = parsedTitle.cleanTitle.isEmpty() ? rawTitle : parsedTitle.cleanTitle;
        tvDrawerLeftStatus.setText(statePrefix + clean
                + (parsedTitle.episodeBadge.isEmpty() ? "" : (" " + parsedTitle.episodeBadge)));
        if (tvMonolithCueDelta != null) {
            tvMonolithCueDelta.setText(String.format(Locale.US, "DELTA / 零重载偏移   %+06.3f s", subtitleOffsetMs / 1000.0));
            tvMonolithCueDelta.setVisibility(activeDrawerTab == DRAWER_SUBTITLE ? View.VISIBLE : View.GONE);
        }

        View focusTarget = null;
        switch (activeDrawerTab) {
            case DRAWER_SUBTITLE:
                focusTarget = buildDrawerSubtitles();
                break;
            case DRAWER_AUDIO:
                focusTarget = buildDrawerAudio();
                break;
            case DRAWER_QUALITY:
                focusTarget = buildDrawerQuality();
                break;
            case DRAWER_SPEED:
                focusTarget = buildDrawerSpeed();
                break;
            case DRAWER_ASPECT:
                focusTarget = buildDrawerAspect();
                break;
            case DRAWER_EPISODES:
                focusTarget = buildDrawerEpisodesAndMore();
                break;
        }

        if (focusBody) {
            final View target = focusTarget != null ? focusTarget : drawerTabs[activeDrawerTab];
            if (target != null) target.post(target::requestFocus);
        }
    }

    private View buildDrawerSubtitles() {
        addDrawerSectionLabel("SUBTITLE TRACKS · 字幕轨道");

        List<EmbeddedTrackRef> embedded = collectEmbeddedTracks(C.TRACK_TYPE_TEXT);
        TvFocusFrame offRow = createDrawerOptionRow("关闭字幕", "OFF", subtitlesDisabled, () -> {
            subtitlesDisabled = true;
            activeSidecarDeck = null;
            activeExternalSubIdx = -1;
            setEmbeddedTextRendererDisabled(true);
            renderDrawerBody(false);
        });
        drawerBodyHost.addView(offRow);
        View preferredFocus = subtitlesDisabled ? offRow : null;

        for (int i = 0; i < externalSubs.size(); i++) {
            final int sIdx = i;
            ExternalSubOption ext = externalSubs.get(i);
            boolean sel = !subtitlesDisabled && activeExternalSubIdx == i;
            TvFocusFrame r = createDrawerOptionRow(ext.label, ext.tag, sel, () -> activateExternalSubtitle(sIdx, false));
            drawerBodyHost.addView(r);
            if (sel) preferredFocus = r;
        }

        for (EmbeddedTrackRef emb : embedded) {
            boolean sel = !subtitlesDisabled && activeSidecarDeck == null && emb.selected;
            TvFocusFrame r = createDrawerOptionRow(emb.label, emb.detail, sel, () -> {
                if (player == null) return;
                subtitlesDisabled = false;
                activeSidecarDeck = null;
                activeExternalSubIdx = -1;
                player.setTrackSelectionParameters(
                        player.getTrackSelectionParameters()
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .setOverrideForType(new TrackSelectionOverride(emb.group, emb.trackIndex))
                                .build());
                renderDrawerBody(false);
            });
            drawerBodyHost.addView(r);
            if (sel) preferredFocus = r;
        }

        // Online Subtitle Search Entry
        TvFocusFrame searchRow = createDrawerOptionRow(
                "在线搜索字幕…",
                "迅雷字幕库 ›",
                false,
                () -> launchOnlineSubtitleSearch(parsedTitle.subtitleQuery));
        drawerBodyHost.addView(searchRow);

        // Zero-Reload Subtitle Offset Stepper Pod (Screen 4 centerpiece!)
        addDrawerSectionLabel("SUBTITLE OFFSET · 零重载时间偏移（实时生效）");
        LinearLayout offsetPod = new LinearLayout(this);
        offsetPod.setOrientation(LinearLayout.HORIZONTAL);
        offsetPod.setGravity(Gravity.CENTER_VERTICAL);
        offsetPod.setClipChildren(false);
        offsetPod.setClipToPadding(false);
        int opPad = LumaTheme.px(this, 20);
        offsetPod.setPadding(opPad, LumaTheme.px(this, 16), opPad, LumaTheme.px(this, 16));
        offsetPod.setBackground(theme.makeGlassCard(
                this,
                theme.isMonolith() ? 0xFF181816 : 0x1AFFFFFF,
                theme.surfaceBorder,
                theme.cardRadiusPx));

        TvFocusFrame btnMinus = createStepperPill("−0.5s", () -> adjustSubtitleOffset(-500L));
        offsetPod.addView(btnMinus, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 56)));

        TvFocusFrame btnMinusFine = createStepperPill("−0.1s", () -> adjustSubtitleOffset(-100L));
        LinearLayout.LayoutParams mfLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 56));
        mfLp.leftMargin = LumaTheme.px(this, 8);
        offsetPod.addView(btnMinusFine, mfLp);

        LinearLayout readoutCol = new LinearLayout(this);
        readoutCol.setOrientation(LinearLayout.VERTICAL);
        readoutCol.setGravity(Gravity.CENTER);
        TextView tvOffsetVal = new TextView(this);
        tvOffsetVal.setText(String.format(Locale.US, "%+.1fs", subtitleOffsetMs / 1000f));
        LumaTheme.applyTextPx(tvOffsetVal, this, 42);
        tvOffsetVal.setTypeface(theme.isMonolith() ? LumaTheme.TYPE_LIGHT : LumaTheme.TYPE_BOLD);
        LumaTheme.applyTabularNums(tvOffsetVal);
        tvOffsetVal.setTextColor(subtitleOffsetMs == 0L ? theme.textPrimary : theme.accent);
        readoutCol.addView(tvOffsetVal);

        TextView tvOffsetSub = new TextView(this);
        tvOffsetSub.setText(subtitleOffsetMs == 0L
                ? "原始时间轴同步"
                : (subtitleOffsetMs > 0 ? "字幕延后显示" : "字幕提前显示"));
        LumaTheme.applyTextPx(tvOffsetSub, this, 18);
        tvOffsetSub.setTextColor(theme.textSecondary);
        readoutCol.addView(tvOffsetSub);
        offsetPod.addView(readoutCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TvFocusFrame btnPlusFine = createStepperPill("+0.1s", () -> adjustSubtitleOffset(100L));
        LinearLayout.LayoutParams pfLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 56));
        pfLp.rightMargin = LumaTheme.px(this, 8);
        offsetPod.addView(btnPlusFine, pfLp);

        TvFocusFrame btnPlus = createStepperPill("+0.5s", () -> adjustSubtitleOffset(500L));
        offsetPod.addView(btnPlus, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 56)));

        LinearLayout.LayoutParams podLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        podLp.bottomMargin = LumaTheme.px(this, 16);
        drawerBodyHost.addView(offsetPod, podLp);

        if (subtitleOffsetMs != 0L) {
            drawerBodyHost.addView(createDrawerOptionRow("重置时间偏移为 0.0s", "RESET", false, () -> {
                subtitleOffsetMs = 0L;
                renderSidecarSubtitles();
                renderDrawerBody(false);
            }));
        }

        // Subtitle Size & Position Quick Selector Rows
        addDrawerSectionLabel("STYLE · 字号与位置");
        String[] sizes = {"小", "标准", "大", "特大"};
        int curSz = CinemaPrefs.subtitleScaleIndex(this);
        drawerBodyHost.addView(createDrawerOptionRow("字幕字号", sizes[curSz] + " · 点击切换", false, () -> {
            CinemaPrefs.setSubtitleScaleIndex(this, (curSz + 1) % sizes.length);
            applySubtitleStylePrefs();
            renderDrawerBody(false);
        }));

        String[] positions = {"底部", "偏上", "顶部"};
        int curPos = CinemaPrefs.subtitlePositionIndex(this);
        drawerBodyHost.addView(createDrawerOptionRow("字幕位置", positions[curPos] + " · 点击切换", false, () -> {
            CinemaPrefs.setSubtitlePositionIndex(this, (curPos + 1) % positions.length);
            applySubtitleStylePrefs();
            renderDrawerBody(false);
        }));

        return preferredFocus != null ? preferredFocus : btnPlus;
    }

    private void adjustSubtitleOffset(long deltaMs) {
        subtitleOffsetMs = Math.max(-30_000L, Math.min(30_000L, subtitleOffsetMs + deltaMs));
        renderSidecarSubtitles();
        renderDrawerBody(false);
    }

    private TvFocusFrame createStepperPill(String text, Runnable onClick) {
        TvFocusFrame btn = new TvFocusFrame(this, theme, TvFocusFrame.Style.BUTTON, theme.buttonRadiusPx);
        btn.setSurfaceColors(0x22FFFFFF, theme.surfaceBorder);
        TextView tv = new TextView(this);
        tv.setText(text);
        LumaTheme.applyTextPx(tv, this, 22);
        tv.setTypeface(LumaTheme.TYPE_BOLD);
        LumaTheme.applyTabularNums(tv);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(LumaTheme.px(this, 18), 0, LumaTheme.px(this, 18), 0);
        btn.bindText(tv, theme.textPrimary);
        btn.addView(tv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    private View buildDrawerAudio() {
        addDrawerSectionLabel("AUDIO TRACKS · 多声道音轨切换");
        List<EmbeddedTrackRef> audios = collectEmbeddedTracks(C.TRACK_TYPE_AUDIO);
        if (audios.isEmpty()) {
            addDrawerInfoNote("当前流未检测到可切换的多音轨（或正在缓冲解析中）。");
            return null;
        }
        View focus = null;
        for (EmbeddedTrackRef a : audios) {
            TvFocusFrame r = createDrawerOptionRow(a.label, a.detail, a.selected, () -> {
                if (player == null) return;
                player.setTrackSelectionParameters(
                        player.getTrackSelectionParameters()
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                                .setOverrideForType(new TrackSelectionOverride(a.group, a.trackIndex))
                                .build());
                extractLiveTrackSpecs();
                renderDrawerBody(false);
            });
            drawerBodyHost.addView(r);
            if (a.selected) focus = r;
        }
        return focus;
    }

    private View buildDrawerQuality() {
        addDrawerSectionLabel("STREAM QUALITY · 播放版本与加速引擎");
        View focus = null;
        if (CoreBridge.DRIVE_XUNLEI.equals(driveId) && !cloudVariants.isEmpty()) {
            for (XunleiCatalog.Variant v : cloudVariants) {
                boolean sel = v.label.equals(activeVariantLabel) || v.url.equals(mediaUriString);
                TvFocusFrame r = createDrawerOptionRow(
                        v.label,
                        v.original ? "无损原画" : "云端转码",
                        sel,
                        () -> {
                            if (sel) return;
                            if (player != null) pendingStartPositionMs = player.getCurrentPosition();
                            activeVariantLabel = v.label;
                            mediaUriString = v.url;
                            if (!v.subtitleGcid.isEmpty()) subtitleGcid = v.subtitleGcid;
                            refreshHeaderMetadata();
                            startExoPlayerWithCurrentUri();
                            renderDrawerBody(false);
                        });
                drawerBodyHost.addView(r);
                if (sel) focus = r;
            }
        } else {
            TvFocusFrame orig = createDrawerOptionRow(
                    "原文件 · 原画无损直链",
                    TextUtils.isEmpty(liveVideoSpec) ? "ORIGINAL" : liveVideoSpec,
                    true,
                    () -> {});
            drawerBodyHost.addView(orig);
            focus = orig;
        }

        addDrawerSectionLabel("ACCELERATION · 多连接并行预读");
        TvFocusFrame parRow = createDrawerOptionRow(
                "6 线程 HTTP Range 并行直链预读",
                parallelStream ? "已开启 · 32MB 环形缓存" : "单连接标准模式",
                parallelStream,
                () -> {
                    parallelStream = !parallelStream;
                    CinemaPrefs.setParallelEnabled(this, parallelStream);
                    if (player != null) pendingStartPositionMs = player.getCurrentPosition();
                    startExoPlayerWithCurrentUri();
                    renderDrawerBody(false);
                });
        drawerBodyHost.addView(parRow);
        return focus;
    }

    private View buildDrawerSpeed() {
        addDrawerSectionLabel("PLAYBACK SPEED · 播放倍速");
        float[] speeds = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f};
        View focus = null;
        for (float sp : speeds) {
            boolean sel = Math.abs(currentSpeed - sp) < 0.02f;
            String label = String.format(Locale.US, "%.2f×", sp).replace("0×", "×").replace(".×", ".0×");
            TvFocusFrame r = createDrawerOptionRow(
                    label + (Math.abs(sp - 1.0f) < 0.01f ? "  （标准原速）" : ""),
                    sel ? "当前" : "",
                    sel,
                    () -> {
                        currentSpeed = sp;
                        if (player != null) player.setPlaybackParameters(new PlaybackParameters(sp));
                        renderDrawerBody(false);
                    });
            drawerBodyHost.addView(r);
            if (sel) focus = r;
        }
        return focus;
    }

    private View buildDrawerAspect() {
        addDrawerSectionLabel("ASPECT RATIO · 画面比例与裁切");
        String[][] modes = {
            {"自适应（原始电影比例）", "FIT"},
            {"裁剪满屏（消除上下黑边）", "ZOOM"},
            {"拉伸满屏", "STRETCH"},
            {"强制 16 : 9", "16:9"},
            {"强制 4 : 3", "4:3"}
        };
        View focus = null;
        for (int i = 0; i < modes.length; i++) {
            final int m = i;
            boolean sel = currentAspectMode == i;
            TvFocusFrame r = createDrawerOptionRow(modes[i][0], modes[i][1], sel, () -> {
                currentAspectMode = m;
                CinemaPrefs.setAspectMode(this, m);
                applyAspectRatioMode();
                renderDrawerBody(false);
            });
            drawerBodyHost.addView(r);
            if (sel) focus = r;
        }
        return focus;
    }

    private View buildDrawerEpisodesAndMore() {
        View focus = null;
        if (playlistTitles.size() > 1) {
            addDrawerSectionLabel("EPISODES · 同目录剧集队列（共 " + playlistTitles.size() + " 集）");
            for (int i = 0; i < playlistTitles.size(); i++) {
                final int epIdx = i;
                boolean cur = i == playlistIndex;
                MediaTitleParser.Info info = MediaTitleParser.parse(playlistTitles.get(i));
                String title = !info.episodeBadge.isEmpty()
                        ? (info.episodeBadge + "  ·  " + info.cleanTitle)
                        : playlistTitles.get(i);
                TvFocusFrame r = createDrawerOptionRow(title, cur ? "正在播放" : "", cur,
                        () -> switchToEpisodeIndex(epIdx));
                drawerBodyHost.addView(r);
                if (cur) focus = r;
            }
        }

        addDrawerSectionLabel("PREFERENCES · 连续播放与媒体诊断");
        boolean autoNext = CinemaPrefs.autoPlayNext(this);
        TvFocusFrame autoRow = createDrawerOptionRow(
                "剧集自动连播下一集",
                autoNext ? "开启" : "关闭",
                autoNext,
                () -> {
                    CinemaPrefs.setAutoPlayNext(this, !autoNext);
                    renderDrawerBody(false);
                });
        drawerBodyHost.addView(autoRow);
        if (focus == null) focus = autoRow;

        long bps = LumaPlayerFactory.currentBytesPerSecond();
        addDrawerInfoNote(
                "视频规格：" + (liveVideoSpec.isEmpty() ? "解析中" : liveVideoSpec)
                        + "\n音频规格：" + (liveAudioSpec.isEmpty() ? "立体声 / 直通" : liveAudioSpec)
                        + "\n并行吞吐：" + CoreBridge.formatSpeed(bps)
                        + "\n原始文件：" + rawTitle);
        return focus;
    }

    private void addDrawerSectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        LumaTheme.applyTextPx(tv, this, 19);
        tv.setTypeface(LumaTheme.TYPE_MEDIUM);
        tv.setLetterSpacing(0.12f);
        tv.setTextColor(theme.isMonolith() ? theme.accent : theme.textTertiary);
        tv.setPadding(LumaTheme.px(this, 6), LumaTheme.px(this, 14), 0, LumaTheme.px(this, 10));
        drawerBodyHost.addView(tv);
    }

    private void addDrawerInfoNote(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        LumaTheme.applyTextPx(tv, this, 20);
        tv.setTypeface(LumaTheme.TYPE_MONO);
        tv.setTextColor(theme.textSecondary);
        tv.setLineSpacing(LumaTheme.pxf(this, 6f), 1f);
        int pad = LumaTheme.px(this, 20);
        tv.setPadding(pad, pad, pad, pad);
        tv.setBackground(theme.makeGlassCard(this, 0x12FFFFFF, theme.surfaceBorder, theme.cardRadiusPx));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = LumaTheme.px(this, 12);
        drawerBodyHost.addView(tv, lp);
    }

    private TvFocusFrame createDrawerOptionRow(String title, String tag, boolean selected, Runnable onClick) {
        TvFocusFrame row = new TvFocusFrame(this, theme, TvFocusFrame.Style.ROW,
                theme.isAurora() ? 20 : theme.cardRadiusPx);
        row.setSelectedState(selected);
        row.setSurfaceColors(theme.surface, theme.surfaceBorder);

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.HORIZONTAL);
        inner.setGravity(Gravity.CENTER_VERTICAL);
        inner.setPadding(LumaTheme.px(this, 22), LumaTheme.px(this, 16), LumaTheme.px(this, 22), LumaTheme.px(this, 16));

        if (selected) {
            ImageView iv = new ImageView(this);
            LumaIcons.IconDrawable ck = LumaIcons.get(LumaIcons.CHECK, theme.accent);
            iv.setImageDrawable(ck);
            row.bindIcon(iv, ck, theme.accent);
            int sz = LumaTheme.px(this, 24);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(sz, sz);
            ilp.rightMargin = LumaTheme.px(this, 14);
            inner.addView(iv, ilp);
        }

        TextView tvT = new TextView(this);
        tvT.setText(title);
        LumaTheme.applyTextPx(tvT, this, 24);
        tvT.setTypeface(selected ? LumaTheme.TYPE_BOLD : LumaTheme.TYPE_MEDIUM);
        tvT.setSingleLine(true);
        tvT.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        row.bindText(tvT, theme.textPrimary);
        inner.addView(tvT, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (!TextUtils.isEmpty(tag)) {
            TextView tvTag = new TextView(this);
            tvTag.setText(tag);
            LumaTheme.applyTextPx(tvTag, this, 19);
            tvTag.setTypeface(LumaTheme.TYPE_MEDIUM);
            tvTag.setPadding(LumaTheme.px(this, 14), 0, 0, 0);
            row.bindText(tvTag, theme.textSecondary);
            inner.addView(tvTag);
        }

        row.addView(inner);
        row.setOnClickListener(v -> onClick.run());

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = LumaTheme.px(this, 8);
        row.setLayoutParams(rlp);
        return row;
    }

    // =========================================================================
    // OSD VISIBILITY, TELEMETRY TICKER & SILKY D-PAD KEY HANDLING
    // =========================================================================

    private void showOsd(boolean focusPlayButton) {
        if (drawerVisible) closeSettingsDrawer();
        osdVisible = true;
        osdLayer.setVisibility(View.VISIBLE);
        onPeriodicUiUpdate();
        if (focusPlayButton && btnPlayPause != null) {
            btnPlayPause.post(btnPlayPause::requestFocus);
        }
        bumpOsdTimeout();
    }

    private void hideOsd() {
        LumaApp.MAIN.removeCallbacks(autoHideOsdTask);
        osdVisible = false;
        if (seekBar != null) seekBar.cancelScrub();
        if (osdLayer != null) osdLayer.setVisibility(View.GONE);
    }

    private void bumpOsdTimeout() {
        LumaApp.MAIN.removeCallbacks(autoHideOsdTask);
        if (osdVisible && player != null && player.isPlaying()) {
            LumaApp.MAIN.postDelayed(autoHideOsdTask, OSD_AUTO_HIDE_MS);
        }
    }

    private void togglePlayPause() {
        if (player == null) return;
        if (player.getPlaybackState() == Player.STATE_ENDED) {
            player.seekTo(0L);
            player.play();
        } else if (player.isPlaying()) {
            player.pause();
            LumaApp.MAIN.removeCallbacks(autoHideOsdTask);
        } else {
            player.play();
            bumpOsdTimeout();
        }
        updatePlayPauseIcon();
    }

    private void updatePlayPauseIcon() {
        if (ivPlayPause == null || player == null) return;
        boolean playing = player.isPlaying();
        int iconCol = theme.isAurora() ? 0xFF0A0C18 : (btnPlayPause.isFocused() && !theme.isAurora() ? 0xFF08080A : theme.textPrimary);
        playPauseDrawable = LumaIcons.get(playing ? LumaIcons.PAUSE : LumaIcons.PLAY, iconCol);
        ivPlayPause.setImageDrawable(playPauseDrawable);
        if (!theme.isAurora()) btnPlayPause.bindIcon(ivPlayPause, playPauseDrawable, theme.textPrimary);
    }

    private void showLoadingOverlay(String msg) {
        if (loadingOverlay == null) return;
        tvLoadingStatus.setText(msg);
        loadingOverlay.setVisibility(View.VISIBLE);
    }

    private void hideLoadingOverlay() {
        if (loadingOverlay != null) loadingOverlay.setVisibility(View.GONE);
    }

    private void onPeriodicUiUpdate() {
        long now = System.currentTimeMillis();
        long bps = LumaPlayerFactory.currentBytesPerSecond();

        if (loadingOverlay != null && loadingOverlay.getVisibility() == View.VISIBLE && bps > 0) {
            tvLoadingStatus.setText("正在高速缓冲…  " + CoreBridge.formatSpeed(bps));
        }

        if (player == null) return;
        long pos = Math.max(0L, player.getCurrentPosition());
        long buf = Math.max(pos, player.getBufferedPosition());
        long dur = Math.max(0L, player.getDuration());

        // Periodic 10-second encrypted WatchHistory checkpoint
        if (player.isPlaying() && now - lastHistorySaveElapsedMs > 10_000L) {
            saveWatchProgressNow();
        }
        if (castMode) {
            reportCastState();
        }

        if (!osdVisible) return;

        if (!seekBar.isScrubbing()) {
            seekBar.setStepSec(CinemaPrefs.seekStepSec(this));
            seekBar.updateTimeline(pos, buf, dur);
        }

        tvOsdClock.setText(new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(now)));
        if (dur > pos && dur > 1000L) {
            long remWallMs = Math.round((dur - pos) / Math.max(0.25f, currentSpeed));
            String finishTime = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(now + remWallMs));
            tvOsdFinishAt.setText("预计 " + finishTime + " 播完");
        } else {
            tvOsdFinishAt.setText("");
        }

        boolean isHttp = mediaUriString.startsWith("http://") || mediaUriString.startsWith("https://");
        if (isHttp) {
            tvOsdSpeedHud.setVisibility(View.VISIBLE);
            tvOsdSpeedHud.setText("↓ " + CoreBridge.formatSpeed(bps)
                    + (parallelStream ? "  ·  6 线程" : "  ·  直连"));
        } else {
            tvOsdSpeedHud.setVisibility(View.GONE);
        }

        tvTimeCurrent.setText(CoreBridge.formatTime(pos));
        if (theme.isMonolith()) {
            long rem = Math.max(0L, dur - pos);
            tvTimeTotal.setText("/ " + CoreBridge.formatTime(dur) + "   剩余 " + CoreBridge.formatTime(rem));
            tvMonolithTechVideo.setText("VIDEO   " + (liveVideoSpec.isEmpty() ? "DIRECT" : liveVideoSpec));
            tvMonolithTechAudio.setText("AUDIO   " + (liveAudioSpec.isEmpty() ? "PCM / STEREO" : liveAudioSpec));
            String subDesc = subtitlesDisabled ? "OFF"
                    : (activeSidecarDeck != null
                            ? String.format(Locale.US, "外挂 %+.1fs", subtitleOffsetMs / 1000f)
                            : "内嵌轨道");
            tvMonolithTechSub.setText("SUB     " + subDesc);
            tvMonolithTechFile.setText(String.format(Locale.US, "SPEED   %.2f× · %s",
                    currentSpeed, isHttp ? CoreBridge.formatSpeed(bps) : "LOCAL"));
        } else {
            tvTimeTotal.setText(" / " + CoreBridge.formatTime(dur));
        }
    }

    private void triggerQuickSeekWhenHidden(int direction) {
        if (player == null) return;
        long dur = player.getDuration();
        if (dur <= 0L) return;

        int stepSec = CinemaPrefs.seekStepSec(this);
        long cur = player.getCurrentPosition();
        long base = pendingQuickSeekTargetMs >= 0L ? pendingQuickSeekTargetMs : cur;
        pendingQuickSeekTargetMs = Math.max(0L, Math.min(dur, base + direction * stepSec * 1000L));

        long deltaSec = (pendingQuickSeekTargetMs - cur) / 1000L;
        String sign = deltaSec >= 0 ? "+" : "-";
        quickSeekPill.setText(sign + CoreBridge.formatTime(Math.abs(deltaSec) * 1000L)
                + "   →   " + CoreBridge.formatTime(pendingQuickSeekTargetMs) + " / " + CoreBridge.formatTime(dur));
        quickSeekPill.setVisibility(View.VISIBLE);

        LumaApp.MAIN.removeCallbacks(commitQuickSeekTask);
        LumaApp.MAIN.postDelayed(commitQuickSeekTask, 320L);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (osdVisible) bumpOsdTimeout();

            int keyCode = event.getKeyCode();
            // Global media hardware keys on TV remotes
            if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                togglePlayPause();
                showOsd(false);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY && player != null && !player.isPlaying()) {
                togglePlayPause();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE && player != null && player.isPlaying()) {
                togglePlayPause();
                showOsd(true);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) {
                playAdjacentEpisode(1);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                playAdjacentEpisode(-1);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                if (drawerVisible) closeSettingsDrawer();
                else openSettingsDrawer(DRAWER_SUBTITLE);
                return true;
            }

            if (drawerVisible) {
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    closeSettingsDrawer();
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }

            if (osdVisible) {
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    hideOsd();
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }

            // Fullscreen unobstructed playback controls when both OSD & Drawer are hidden:
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    togglePlayPause();
                    showOsd(true);
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_MEDIA_REWIND:
                    triggerQuickSeekWhenHidden(-1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    triggerQuickSeekWhenHidden(1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (playlistTitles.size() > 1) openSettingsDrawer(DRAWER_EPISODES);
                    else showOsd(true);
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    openSettingsDrawer(DRAWER_SUBTITLE);
                    return true;
                case KeyEvent.KEYCODE_BACK:
                    long now = System.currentTimeMillis();
                    if (now - lastBackPressMs < 2000L) {
                        saveWatchProgressNow();
                        finish();
                    } else {
                        lastBackPressMs = now;
                        LumaTheme.toast(this, "再按一次返回键退出播放");
                    }
                    return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // =========================================================================
    // DLNA CAST RENDERER PLAYER INTERFACE (CastSession.Player)
    // =========================================================================

    private void reportCastState() {
        if (!castMode || player == null) return;
        String st;
        int ps = player.getPlaybackState();
        if (ps == Player.STATE_BUFFERING) st = CastSession.TRANSITIONING;
        else if (ps == Player.STATE_ENDED) st = CastSession.STOPPED;
        else if (player.isPlaying()) st = CastSession.PLAYING;
        else st = CastSession.PAUSED;
        CastSession.get().report(this, st, player.getCurrentPosition(), Math.max(0L, player.getDuration()));
    }

    @Override
    public void castLoad(CastSession.Media media) {
        if (media == null || TextUtils.isEmpty(media.uri)) return;
        Intent next = new Intent(this, PlaybackActivity.class);
        next.setData(Uri.parse(media.uri));
        next.putExtra("cast", true);
        next.putExtra("title", TextUtils.isEmpty(media.title) ? "手机投屏影片" : media.title);
        next.putExtra("driveId", CoreBridge.DRIVE_STREAM);
        parseAndStartIntent(next);
    }

    @Override
    public void castPlay() {
        if (player != null && !player.isPlaying()) {
            player.play();
            reportCastState();
        }
    }

    @Override
    public void castPause() {
        if (player != null && player.isPlaying()) {
            player.pause();
            reportCastState();
        }
    }

    @Override
    public void castStop() {
        finish();
    }

    @Override
    public void castSeek(long positionMs) {
        if (player != null) {
            player.seekTo(Math.max(0L, positionMs));
            reportCastState();
        }
    }
}

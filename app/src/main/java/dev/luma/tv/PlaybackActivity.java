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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.Cue;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.CaptionStyleCompat;
import androidx.media3.ui.SubtitleView;
import dev.luma.tv.cast.CastSession;
import dev.luma.tv.drive.SubtitleSearch;
import dev.luma.tv.drive.XunleiCatalog;
import dev.luma.tv.ui.CinemaSeekBar;
import dev.luma.tv.ui.SeekFeedback;
import dev.luma.tv.ui.LumaIcons;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvDialogs;
import dev.luma.tv.ui.TvFocusFrame;
import dev.luma.tv.ui.TvNotice;
import dev.luma.tv.ui.TvPreferenceRow;
import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * Flagship 4K Android TV Cinema Player built on LumaPlayerFactory (Media3 ExoPlayer 1.8.0):
 * - 6-thread parallel HTTP Range throughput HUD + automatic expired-CDN link recovery
 * - Dual zero-reload subtitle engine: embedded Media3 tracks + external/cloud/online SidecarSubtitle
 *   with real-time ±0.1s / ±0.5s sync offset preview
 * - Tri-Theme OSD & Settings Drawer (Obsidian frosted cinema, Monolith instrument matrix, Aurora floating glass)
 * - Full sibling episode queue, Auto-Play Next, and DLNA CastSession.Player integration.
 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class PlaybackActivity extends Activity implements CastSession.Player, TvNotice.Host {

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
        JSONObject onlineChoice;
        boolean failedAutoLoad;
        SubtitleTimeline.Match timing = SubtitleTimeline.Match.NONE;
        SubtitleTimeline.Reference checkedReference;
        Long manualOffset;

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
        final boolean supported;

        EmbeddedTrackRef(TrackGroup group, int trackIndex, String label, String detail, boolean selected, boolean supported) {
            this.group = group;
            this.trackIndex = trackIndex;
            this.label = label;
            this.detail = detail;
            this.selected = selected;
            this.supported = supported;
        }
    }

    private LumaTheme theme;
    private ExoPlayer player;
    private Player.Listener playerListener;
    private boolean activityPaused;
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
    private int playlistIndex = -1;

    // Cloud variants & subtitle tracks
    private final List<XunleiCatalog.Variant> cloudVariants = new ArrayList<>();
    private final List<ExternalSubOption> externalSubs = new ArrayList<>();
    private int activeExternalSubIdx = -1;
    private ExternalSubOption pendingSubtitle;
    private SubtitleMemory subtitleMemory;
    private EmbeddedSubtitleTimeline embeddedTimeline = new EmbeddedSubtitleTimeline();
    private String subtitleMovieKey = "";
    private JSONObject rememberedSubtitle, activeEmbeddedChoice;
    private boolean subtitleChoiceStarted, manualSubtitleControl, reapplyEmbeddedChoice, waitingForEmbeddedChoice;
    private volatile int autoSubtitleAttempt;
    private enum SubtitlePage { TRACKS, SEARCHING, RESULTS, LANGUAGES, SEARCH_ERROR, DOWNLOADING, DOWNLOAD_ERROR }
    private SubtitlePage subtitlePage = SubtitlePage.TRACKS;
    private volatile int subtitleRequest = 0;
    private OnlineSubtitleRanking subtitleRanking;
    private Runnable compareWhenBuffered;
    private List<SubtitleSearch.Hit> subtitleHits = Collections.emptyList();
    private final Map<String, List<Integer>> subtitleLanguages = new LinkedHashMap<>();
    private String subtitleLanguage = "";
    private static final String LANGUAGE_FILTER = "筛选语言";
    private final Map<String, ExternalSubOption> downloadedSubs = new LinkedHashMap<>();
    private String subtitleQuery = "", subtitleError = "";
    private boolean manualSubtitleQuery;
    private int selectedHit;
    private CoreBridge.SubtitleDeck activeSidecarDeck = null;
    private long subtitleOffsetMs = 0L;
    private boolean subtitlesDisabled = false;
    private float currentSpeed = 1.0f;
    private boolean pcmOnlyPlayer, stretchableOutput;
    private boolean trueHdPcm;
    private int audioOutput = C.ENCODING_INVALID;
    private TrackSelectionOverride nativeAudioOverride;
    private String audioFileKey = "", originalLanguage = "";
    private JSONObject rememberedAudio;
    private boolean languageRequested;
    private int currentAspectMode = 0;
    private float naturalVideoAspect = 16f / 9f;
    private String liveVideoSpec = "";
    private String liveAudioSpec = "";

    // Quick-seek accumulator when OSD is hidden
    private long pendingQuickSeekTargetMs = -1L;

    // UI Views
    private AspectRatioFrameLayout aspectFrame;
    private SurfaceView surfaceView;
    private WatchArtwork.Capture watchCapture;
    private SubtitleView embeddedSubtitleView;
    private SubtitleView bitmapSubtitleView;
    private List<Cue> embeddedTextCues = Collections.emptyList();
    private List<Cue> embeddedBitmaps = Collections.emptyList();
    private BilingualSubtitles subtitleStyle;
    private FrameLayout playerRoot;
    private FrameLayout playbackNoticeArea;
    private FrameLayout drawerSubtitleArea;
    private LinearLayout sidecarStack;
    private boolean previewInDrawer;
    private TextView sidecarSubtitleView;
    private List<Cue> lastRenderedSidecarCues = Collections.emptyList();
    private boolean showingPositionedSidecar;
    private TextView subtitlePreviewTag;
    private LinearLayout loadingOverlay;
    private TextView tvLoadingStatus;
    private TvFocusFrame btnRetry;
    private SeekFeedback quickSeekPill;
    private long quickSeekOrigin;
    private final Runnable showBuffering = () -> {
        if (player != null && player.getPlaybackState() == Player.STATE_BUFFERING) showLoadingOverlay("正在缓冲");
    };

    // OSD Layer
    private FrameLayout osdLayer;
    private FrameLayout osdNoticeArea;
    private FrameLayout osdSubtitleArea;
    private View osdDock;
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
    private TvFocusFrame btnSpeedShortcut;
    private TextView speedShortcutLabel;
    private TextView osdMediaDetails;

    // Settings Drawer Layer
    private FrameLayout drawerLayer;
    private boolean drawerVisible = false;
    private int activeDrawerTab = DRAWER_SUBTITLE;
    private final TvFocusFrame[] drawerTabs = new TvFocusFrame[6];
    private LinearLayout drawerBodyHost;
    private ScrollView drawerScroll;
    private LinearLayout resultToolbar;
    private TextView resultQueryLabel, resultCountLabel, resultKeyHint;
    private TvFocusFrame resultEdit, resultFilter;
    private int scrollBeforeLanguagePicker;
    private TextView drawerBackHint;
    private boolean rebuildingDrawer;
    private View drawerOpener;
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
            checkBufferedSubtitles();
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
        if (quickSeekPill != null) quickSeekPill.committed();
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        subtitleMemory = new SubtitleMemory(getApplicationContext());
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
        activityPaused = false;
        LumaTheme.configureWindow(this);
        LumaApp.MAIN.removeCallbacks(uiTick);
        LumaApp.MAIN.removeCallbacks(subtitleTick);
        LumaApp.MAIN.post(uiTick);
        LumaApp.MAIN.post(subtitleTick);
    }

    @Override
    protected void onPause() {
        activityPaused = true;
        sampleWatchArtwork(true);
        if (subtitlePage == SubtitlePage.SEARCHING || subtitlePage == SubtitlePage.DOWNLOADING) {
            leaveSubtitlePage();
            renderDrawerBody(false);
        }
        saveWatchProgressNow();
        if (player != null && !castMode) {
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
        LumaApp.MAIN.removeCallbacks(showBuffering);
        quickSeekPill.dismiss();
        pendingQuickSeekTargetMs = -1L;
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        mediaSessionGen.incrementAndGet();
        if (castMode) {
            CastSession.get().detach(this);
        }
        // A submitted final copy can finish after this activity's surface is retired.
        watchCapture = null;
        releasePlayer();
        super.onDestroy();
    }

    // =========================================================================
    // UI CONSTRUCTION (TRI-THEME OSD + SUBTITLE STAGE + SETTINGS DRAWER)
    // =========================================================================

    private void buildPlayerUi() {
        theme = LumaTheme.resolve(this);
        FrameLayout root = new FrameLayout(this);
        playerRoot = root;
        root.setBackgroundColor(Color.BLACK);
        root.setClipChildren(false);

        // 1. Video Stage (Hardware SurfaceView inside AspectRatioFrameLayout)
        aspectFrame = new AspectRatioFrameLayout(this);
        surfaceView = new SurfaceView(this);
        aspectFrame.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        root.addView(aspectFrame, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        playbackNoticeArea = new FrameLayout(this);
        root.addView(playbackNoticeArea, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 2. Embedded Media3 SubtitleView
        // Bitmap tracks use video-frame coordinates even while the text preview occupies a side pane.
        bitmapSubtitleView = new SubtitleView(this);
        bitmapSubtitleView.setVisibility(View.GONE);
        root.addView(bitmapSubtitleView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        embeddedSubtitleView = new SubtitleView(this);
        root.addView(embeddedSubtitleView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 3. Zero-Reload Sidecar Subtitle Overlay + Live Offset Tag
        LinearLayout subStack = new LinearLayout(this);
        sidecarStack = subStack;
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
        sidecarSubtitleView.setTypeface(LumaTheme.TYPE_REGULAR);
        sidecarSubtitleView.setIncludeFontPadding(false);
        sidecarSubtitleView.setShadowLayer(LumaTheme.pxf(this, 2.6f), 0f, LumaTheme.pxf(this, 1.4f), 0xF0181818);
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
        int lPadV = LumaTheme.px(this, 16);
        loadingOverlay.setPadding(lPadH, lPadV, lPadH, lPadV);
        loadingOverlay.setBackground(TvNotice.surface(this, theme));

        tvLoadingStatus = new TextView(this);
        tvLoadingStatus.setText("正在连接");
        LumaTheme.applyTextPx(tvLoadingStatus, this, 24);
        tvLoadingStatus.setTypeface(LumaTheme.TYPE_MEDIUM);
        LumaTheme.applyTabularNums(tvLoadingStatus);
        tvLoadingStatus.setTextColor(theme.textPrimary);
        tvLoadingStatus.setGravity(Gravity.CENTER);
        loadingOverlay.addView(tvLoadingStatus);
        btnRetry = createOsdControl(LumaIcons.RESTART, "重试播放", true);
        btnRetry.setVisibility(View.GONE);
        btnRetry.setOnClickListener(v -> {
            releasePlayer();
            if (isCloudDrive() && !DiscPlayback.isDisc(Uri.parse(mediaUriString)) && !TextUtils.isEmpty(fileId)) {
                retriedExpiredUrl = true;
                resolveAndStartCloudEpisode();
            } else {
                startExoPlayerWithCurrentUri();
            }
        });
        LinearLayout.LayoutParams retryLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 62));
        retryLp.topMargin = LumaTheme.px(this, 20);
        loadingOverlay.addView(btnRetry, retryLp);
        root.addView(loadingOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // 5. Quick-Seek Center Pill (when OSD is hidden)
        quickSeekPill = new SeekFeedback(this);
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
        osdSubtitleArea = new FrameLayout(this);
        layer.addView(osdSubtitleArea, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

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
        osdBadgeRow.setGravity(Gravity.CENTER_VERTICAL);
        osdBadgeRow.setBaselineAligned(false);
        osdBadgeRow.setPadding(0, LumaTheme.px(this, 12), 0, 0);
        titleCol.addView(osdBadgeRow);
        if (theme.isMonolith()) {
            osdMediaDetails = new TextView(this);
            osdMediaDetails.setSingleLine(true);
            osdMediaDetails.setEllipsize(TextUtils.TruncateAt.END);
            osdMediaDetails.setTextColor(0xFFE1DFDA);
            osdMediaDetails.setShadowLayer(LumaTheme.pxf(this, 4), 0, 1, 0xFF000000);
            LumaTheme.applyTextPx(osdMediaDetails, this, 22);
            osdMediaDetails.setPadding(0, LumaTheme.px(this, 12), LumaTheme.px(this, 30), 0);
            titleCol.addView(osdMediaDetails);
        }

        topHud.addView(titleCol, tclp);

        // Reserve the right side for the two time labels.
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

        tvOsdSpeedHud = theme.createSpecBadge(this, "", false);
        tvOsdSpeedHud.setVisibility(View.GONE);
        tvOsdSpeedHud.setLetterSpacing(0);
        LumaTheme.applyTabularNums(tvOsdSpeedHud);
        LumaIcons.IconDrawable download = LumaIcons.get(LumaIcons.DOWNLOAD, tvOsdSpeedHud.getCurrentTextColor());
        int icon = LumaTheme.px(this, 21);
        download.setBounds(0, 0, icon, icon);
        tvOsdSpeedHud.setCompoundDrawables(download, null, null, null);
        tvOsdSpeedHud.setCompoundDrawablePadding(LumaTheme.px(this, 7));

        topHud.addView(rightTelemetry);
        layer.addView(topHud, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        osdNoticeArea = new FrameLayout(this);
        layer.addView(osdNoticeArea, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- Bottom Controls Deck (Theme-Specific Geometry!) ----
        LinearLayout bottomWrap = new LinearLayout(this);
        osdDock = bottomWrap;
        bottomWrap.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (osdVisible && (t != oldT || b != oldB)) updateSubtitleInsets();
        });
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

        LinearLayout bar = controlGroup(Gravity.CENTER);
        bar.setPadding(0, LumaTheme.px(this, 8), 0, 0);
        LinearLayout left = controlGroup(Gravity.END);
        LinearLayout right = controlGroup(Gravity.START);
        bar.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        btnPlayPause = createPlayPauseControl();
        btnPlayPause.setId(View.generateViewId());
        btnPlayPause.setOnClickListener(v -> togglePlayPause());
        bar.addView(btnPlayPause, osdControlLp(true));
        bar.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        seekBar.setNextFocusDownId(btnPlayPause.getId());

        if (theme.isMonolith()) {
            // Monolith Left: Giant Tabular Timecode
            LinearLayout timeStack = new LinearLayout(this);
            timeStack.setOrientation(LinearLayout.VERTICAL);
            timeStack.setPadding(0, 0, LumaTheme.px(this, 8), 0);

            tvTimeCurrent = new TextView(this);
            LumaTheme.applyTextPx(tvTimeCurrent, this, 46);
            tvTimeCurrent.setTypeface(LumaTheme.TYPE_LIGHT);
            LumaTheme.applyTabularNums(tvTimeCurrent);
            tvTimeCurrent.setTextColor(theme.textPrimary);
            timeStack.addView(tvTimeCurrent);

            tvTimeTotal = new TextView(this);
            LumaTheme.applyTextPx(tvTimeTotal, this, 18);
            LumaTheme.applyTabularNums(tvTimeTotal);
            tvTimeTotal.setTextColor(theme.textSecondary);
            timeStack.addView(tvTimeTotal);
            left.addView(timeStack, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        } else {
            // Keep elapsed and total time clear of the episode controls.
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
            left.addView(inlineTime, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }

        addOsdTool(left, LumaIcons.QUALITY, "画质", DRAWER_QUALITY);
        addOsdTool(left, LumaIcons.AUDIO, "音轨", DRAWER_AUDIO);
        addOsdTool(left, LumaIcons.SUBTITLE, "字幕", DRAWER_SUBTITLE);
        btnPrevEp = createOsdControl(LumaIcons.PREV, "", false);
        btnPrevEp.setContentDescription("上一集");
        btnPrevEp.setOnClickListener(v -> playAdjacentEpisode(-1));
        left.addView(btnPrevEp, osdControlLp(false));

        int step = CinemaPrefs.seekStepSec(this);
        addOsdSeek(left, -1, step);
        addOsdSeek(right, 1, step);

        btnNextEp = createOsdControl(LumaIcons.NEXT, "", false);
        btnNextEp.setContentDescription("下一集");
        btnNextEp.setOnClickListener(v -> playAdjacentEpisode(1));
        right.addView(btnNextEp, osdControlLp(false));
        btnSpeedShortcut = createOsdControl(LumaIcons.SPEED, "倍速", false);
        btnSpeedShortcut.setSurfaceColors(theme.surface, theme.surfaceBorder);
        btnSpeedShortcut.setOnClickListener(v -> openSettingsDrawer(DRAWER_SPEED));
        refreshSpeedShortcut();
        right.addView(btnSpeedShortcut, osdControlLp(false));
        addOsdTool(right, LumaIcons.ASPECT, "画面", DRAWER_ASPECT);
        addOsdTool(right, LumaIcons.LIST, "选集", DRAWER_EPISODES);

        tvTimeCurrent.setSingleLine();
        tvTimeTotal.setSingleLine();
        tvTimeTotal.setEllipsize(TextUtils.TruncateAt.END);
        bottomWrap.addView(bar);
        return layer;
    }

    private LinearLayout controlGroup(int horizontalGravity) {
        LinearLayout group = new LinearLayout(this);
        group.setGravity(horizontalGravity | Gravity.CENTER_VERTICAL);
        group.setBaselineAligned(false);
        group.setClipChildren(false);
        group.setClipToPadding(false);
        return group;
    }

    private void addOsdTool(LinearLayout group, int icon, String label, int tab) {
        TvFocusFrame button = createOsdControl(icon, theme.isObsidian() ? "" : label, false);
        button.setContentDescription(label);
        button.setOnClickListener(v -> openSettingsDrawer(tab));
        group.addView(button, osdControlLp(false));
    }

    private void addOsdSeek(LinearLayout group, int direction, int seconds) {
        TvFocusFrame button = createOsdControl(direction < 0 ? LumaIcons.REWIND : LumaIcons.FAST_FORWARD,
                seconds + "s", false);
        button.setContentDescription((direction < 0 ? "快退" : "快进") + seconds + "秒");
        button.setOnClickListener(v -> triggerQuickSeek(direction));
        group.addView(button, osdControlLp(false));
    }

    private static String speedLabel(float speed) {
        return (speed == (int) speed ? Integer.toString((int) speed) : Float.toString(speed)) + "×";
    }

    private void refreshSpeedShortcut() {
        if (speedShortcutLabel == null || btnSpeedShortcut == null) return;
        String label = "倍速 " + speedLabel(currentSpeed);
        speedShortcutLabel.setText(label);
        btnSpeedShortcut.setContentDescription(label);
    }

    private LinearLayout.LayoutParams osdControlLp(boolean playCenter) {
        int h = LumaTheme.px(this, playCenter ? 68 : 58);
        int w = playCenter ? LumaTheme.px(this, 68) : ViewGroup.LayoutParams.WRAP_CONTENT;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.leftMargin = lp.rightMargin = LumaTheme.px(this, 5);
        return lp;
    }

    private TvFocusFrame createPlayPauseControl() {
        TvFocusFrame f = new TvFocusFrame(this, theme, TvFocusFrame.Style.BUTTON, 999);
        f.setPrimaryAction(true);
        f.setSurfaceColors(0x26FFFFFF, theme.surfaceBorder);
        ivPlayPause = new ImageView(this);
        playPauseDrawable = LumaIcons.get(LumaIcons.PAUSE, theme.textPrimary);
        ivPlayPause.setImageDrawable(playPauseDrawable);
        f.bindIcon(ivPlayPause, playPauseDrawable, theme.textPrimary);
        int sz = LumaTheme.px(this, 32);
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
        int padH = LumaTheme.px(this, 14);
        inner.setPadding(padH, 0, padH, 0);

        ImageView iv = new ImageView(this);
        LumaIcons.IconDrawable ic = LumaIcons.get(iconId, theme.textPrimary);
        iv.setImageDrawable(ic);
        f.bindIcon(iv, ic, theme.textPrimary);
        int sz = LumaTheme.px(this, 24);
        inner.addView(iv, new LinearLayout.LayoutParams(sz, sz));

        if (!TextUtils.isEmpty(label)) {
            TextView tv = new TextView(this);
            if (iconId == LumaIcons.SPEED) speedShortcutLabel = tv;
            tv.setText(label);
            tv.setSingleLine();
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
        panel.setClipChildren(true);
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

        drawerBackHint = new TextView(this);
        LumaTheme.applyTextPx(drawerBackHint, this, 20);
        drawerBackHint.setTextColor(theme.textTertiary);
        head.addView(drawerBackHint);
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
            tab.setOnClickListener(v -> selectDrawerTab(cIdx, true));
            tab.setFocusObserver((f, hasFocus) -> {
                if (hasFocus && !rebuildingDrawer && activeDrawerTab != cIdx) {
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
        panel.addView(buildResultToolbar());

        // Scrollable Drawer Body
        ScrollView bodyScroll = new ScrollView(this);
        drawerScroll = bodyScroll;
        bodyScroll.setVerticalScrollBarEnabled(true);
        bodyScroll.setFocusable(false);
        bodyScroll.setClipChildren(true);
        bodyScroll.setClipToPadding(true);

        drawerBodyHost = new LinearLayout(this);
        drawerBodyHost.setOrientation(LinearLayout.VERTICAL);
        drawerBodyHost.setClipChildren(false);
        drawerBodyHost.setClipToPadding(false);
        drawerBodyHost.setPadding(LumaTheme.px(this, 12), LumaTheme.px(this, 8), LumaTheme.px(this, 12), LumaTheme.px(this, 24));
        bodyScroll.addView(drawerBodyHost);
        panel.addView(bodyScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        drawerSubtitleArea = new FrameLayout(this);
        FrameLayout.LayoutParams previewLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        previewLp.rightMargin = panelLp.width + margin;
        layer.addView(drawerSubtitleArea, previewLp);
        layer.addView(panel, panelLp);
        return layer;
    }

    private View buildResultToolbar() {
        resultToolbar = new LinearLayout(this);
        resultToolbar.setOrientation(LinearLayout.VERTICAL);
        resultToolbar.setClipChildren(false);
        resultToolbar.setVisibility(View.GONE);
        int inset = LumaTheme.px(this, 12);
        resultToolbar.setPadding(inset, 0, inset, inset);

        LinearLayout status = new LinearLayout(this);
        status.setGravity(Gravity.CENTER_VERTICAL);
        resultQueryLabel = new TextView(this);
        resultQueryLabel.setSingleLine(true);
        resultQueryLabel.setEllipsize(TextUtils.TruncateAt.END);
        resultQueryLabel.setTypeface(LumaTheme.TYPE_BOLD);
        LumaTheme.applyTextPx(resultQueryLabel, this, 24);
        resultQueryLabel.setTextColor(theme.textPrimary);
        status.addView(resultQueryLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        resultCountLabel = new TextView(this);
        resultCountLabel.setPadding(inset, 0, 0, 0);
        LumaTheme.applyTextPx(resultCountLabel, this, 20);
        resultCountLabel.setTextColor(theme.textSecondary);
        status.addView(resultCountLabel);
        resultToolbar.addView(status);

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setClipChildren(false);
        actions.setPadding(0, LumaTheme.px(this, 8), 0, 0);
        actions.setClipToPadding(false);
        int height = LumaTheme.px(this, 48);
        resultEdit = createStepperPill("修改搜索片名", this::editSubtitleQuery);
        actions.addView(resultEdit, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, height));
        resultFilter = createStepperPill(LANGUAGE_FILTER, () -> {
            scrollBeforeLanguagePicker = drawerScroll.getScrollY();
            subtitlePage = SubtitlePage.LANGUAGES;
            renderDrawerBody(true);
        });
        LinearLayout.LayoutParams filterLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, height);
        filterLp.leftMargin = inset;
        actions.addView(resultFilter, filterLp);
        resultKeyHint = new TextView(this);
        resultKeyHint.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LumaTheme.applyTextPx(resultKeyHint, this, 18);
        resultKeyHint.setTextColor(theme.textSecondary);
        actions.addView(resultKeyHint, new LinearLayout.LayoutParams(0, height, 1f));
        resultToolbar.addView(actions);
        return resultToolbar;
    }

    // =========================================================================
    // MEDIA LOADING, PLAYLIST QUEUE & EXPIRED CLOUD URL RECOVERY
    // =========================================================================

    private void parseAndStartIntent(Intent intent) {
        if (intent == null) {
            finish();
            return;
        }
        if (castMode && !intent.getBooleanExtra("cast", false)) CastSession.get().detach(this);
        beginMediaChange();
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
        if (TextUtils.isEmpty(this.driveId)) this.driveId = WatchHistory.sourceForUri(data);
        currentMediaIntent.putExtra("driveId", driveId);
        currentMediaIntent.putExtra("title", rawTitle);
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

        readExternalSubtitles(intent);

        refreshHeaderMetadata();
        updateEpisodeTransportVisibility();

        initializeSubtitleMemory();
        initializeAudioMemory();
        if (castMode) {
            CastSession.get().attach(this, mediaUriString);
        }

        if (TextUtils.isEmpty(mediaUriString) && !TextUtils.isEmpty(fileId) && isCloudDrive()) {
            resolveAndStartCloudEpisode();
        } else {
            startExoPlayerWithCurrentUri();
            if (CoreBridge.DRIVE_XUNLEI.equals(driveId) && !DiscPlayback.isDisc(data) && !TextUtils.isEmpty(fileId)) {
                prefetchXunleiVariantsQuietly();
            }
        }

        if (drawerVisible) renderDrawerBody(true);
    }

    private void readExternalSubtitles(Intent intent) {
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
    }

    private static ArrayList<String> listExtra(Intent i, String key) {
        ArrayList<String> list = i.getStringArrayListExtra(key);
        return list == null ? new ArrayList<>() : new ArrayList<>(list);
    }

    private boolean isCloudDrive() {
        return CoreBridge.DRIVE_XUNLEI.equals(driveId) || CoreBridge.DRIVE_QUARK.equals(driveId);
    }

    private void applyPlaybackSpeed(float speed) {
        if (!(speed >= 0.5f && speed <= 3f) || currentSpeed == speed) return;
        currentSpeed = speed;
        if (player != null) {
            boolean videoOnly = player.getPlaybackState() == Player.STATE_READY && !player.getCurrentTracks().containsType(C.TRACK_TYPE_AUDIO);
            if ((speed == 1f && pcmOnlyPlayer) || (speed != 1f && !pcmOnlyPlayer && !stretchableOutput && !videoOnly)) {
                rebuildForSpeed();
            } else {
                player.setPlaybackParameters(new PlaybackParameters(speed));
            }
        }
        refreshSpeedShortcut();
        if (drawerVisible && activeDrawerTab == DRAWER_SPEED) renderDrawerBody(false);
    }

    private void rebuildForSpeed() {
        if (player == null) return;
        pendingStartPositionMs = Math.max(0L, player.getCurrentPosition());
        startExoPlayerWithCurrentUri();
    }

    private void rememberTrueHdPcm(boolean enabled) {
        trueHdPcm = enabled;
        if (castMode || audioFileKey.isEmpty()) return;
        android.content.SharedPreferences.Editor prefs = getSharedPreferences("truehd-pcm", MODE_PRIVATE).edit();
        if (enabled) prefs.putBoolean(audioFileKey, true);
        else prefs.remove(audioFileKey);
        prefs.apply();
    }

    private void restoreTrueHdOutput(ExoPlayer started) {
        // Retry once with the original output policy. A callback from an old
        // episode must not restart playback or change the new episode's choice.
        LumaApp.MAIN.post(() -> {
            if (player != started || !trueHdPcm || pcmOnlyPlayer || isFinishing() || isDestroyed()) return;
            rememberTrueHdPcm(false);
            pendingStartPositionMs = Math.max(0L, started.getCurrentPosition());
            startExoPlayerWithCurrentUri();
            TvNotice.show(this, "本机无法解码此音轨，已恢复自动输出");
        });
    }

    private void ensureSpeedAudio(ExoPlayer started, Tracks tracks) {
        if (!pcmOnlyPlayer || !tracks.containsType(C.TRACK_TYPE_AUDIO) || tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
                || started.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO)) return;
        if (!tracks.isTypeSupported(C.TRACK_TYPE_AUDIO)) {
            returnToNativeAudio(started);
            return;
        }
        // A manual override can refer to a passthrough-only track even when an alternate track is decodable.
        for (TrackSelectionOverride override : started.getTrackSelectionParameters().overrides.values()) {
            if (override.getType() != C.TRACK_TYPE_AUDIO) continue;
            LumaApp.MAIN.post(() -> {
                if (player != started || !pcmOnlyPlayer || started.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO)
                        || !started.getTrackSelectionParameters().overrides.containsValue(override)) return;
                nativeAudioOverride = override;
                started.setTrackSelectionParameters(started.getTrackSelectionParameters().buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO).build());
            });
            break;
        }
    }

    private void returnToNativeAudio(ExoPlayer started) {
        LumaApp.MAIN.post(() -> {
            if (player != started || !pcmOnlyPlayer || isFinishing() || isDestroyed()) return;
            applyPlaybackSpeed(1f);
            LumaTheme.toast(this, "当前音轨无法以此倍速输出声音，已恢复原速");
        });
    }

    private void startExoPlayerWithCurrentUri() {
        startExoPlayerWithCurrentUri(null);
    }

    private void startExoPlayerWithCurrentUri(TrackSelectionOverride keepAudio) {
        boolean playWhenReady = player == null || player.getPlayWhenReady();
        TrackSelectionParameters previousTracks = player == null ? null : player.getTrackSelectionParameters();
        releasePlayer();
        if (TextUtils.isEmpty(mediaUriString)) {
            showPlaybackError("无效的视频播放地址");
            return;
        }

        showLoadingOverlay("正在准备播放");
        Uri uri = Uri.parse(mediaUriString);
        pcmOnlyPlayer = currentSpeed != 1f;
        stretchableOutput = false;
        audioOutput = C.ENCODING_INVALID;
        final EmbeddedSubtitleTimeline timeline = embeddedTimeline;
        player = LumaPlayerFactory.create(this, uri, driveId, userAgent, parallelStream, pcmOnlyPlayer, trueHdPcm, timeline);
        if (previousTracks != null) {
            TrackSelectionParameters.Builder tracks = previousTracks.buildUpon();
            if (!pcmOnlyPlayer && nativeAudioOverride != null) {
                tracks.setOverrideForType(nativeAudioOverride);
                nativeAudioOverride = null;
            }
            if (keepAudio != null) tracks.setOverrideForType(keepAudio);
            player.setTrackSelectionParameters(tracks.build());
        } else {
            String preferred = rememberedAudio == null ? "" : rememberedAudio.optString("language");
            if (preferred.isEmpty()) preferred = AudioTracks.baseLanguage(originalLanguage);
            if (!preferred.isEmpty()) player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                    .setPreferredAudioLanguage(preferred).build());
        }
        final ExoPlayer started = player;
        started.addAnalyticsListener(new AnalyticsListener() {
            @Override
            public void onAudioDecoderInitialized(EventTime time, String name, long initializedMs, long durationMs) {
                if (player == started) android.util.Log.d("LumaAudio", "decoder=" + name);
            }

            @Override
            public void onAudioPositionAdvancing(EventTime time, long startMs) {
                if (player == started) android.util.Log.d("LumaAudio", "output=advancing");
            }

            @Override
            public void onAudioTrackInitialized(EventTime time, AudioSink.AudioTrackConfig config) {
                if (player != started) return;
                audioOutput = config.encoding;
                stretchableOutput = config.encoding == C.ENCODING_PCM_16BIT && !config.offload && !config.tunneling;
                android.util.Log.d("LumaAudio", "encoding=" + config.encoding + " rate=" + config.sampleRate
                        + " mask=" + config.channelConfig + " buffer=" + config.bufferSize + " offload=" + config.offload
                        + " tunneling=" + config.tunneling + " speed=" + currentSpeed);
                extractLiveTrackSpecs();
                if (!stretchableOutput && !pcmOnlyPlayer && currentSpeed != 1f) {
                    LumaApp.MAIN.post(() -> {
                        if (player == started && !stretchableOutput && currentSpeed != 1f) rebuildForSpeed();
                    });
                }
            }

            @Override public void onAudioUnderrun(EventTime time, int bytes, long bufferMs, long elapsedMs) {
                if (player == started) android.util.Log.w("LumaAudio", "underrun encoding=" + audioOutput
                        + " positionMs=" + time.currentPlaybackPositionMs + " bufferedMs=" + time.totalBufferedDurationMs
                        + " sinceFeedMs=" + elapsedMs + " bufferBytes=" + bytes);
            }

            @Override public void onAudioSinkError(EventTime time, Exception error) {
                if (player == started) android.util.Log.w("LumaAudio", "sink=" + error.getClass().getSimpleName()
                        + " positionMs=" + time.currentPlaybackPositionMs + " encoding=" + audioOutput);
            }

            @Override public void onAudioTrackReleased(EventTime time, AudioSink.AudioTrackConfig config) {
                if (player == started) android.util.Log.d("LumaAudio", "released encoding=" + config.encoding
                        + " positionMs=" + time.currentPlaybackPositionMs);
            }
        });
        reapplyEmbeddedChoice = activeEmbeddedChoice != null;
        player.setVideoSurfaceView(surfaceView);
        player.setPlaybackParameters(new PlaybackParameters(currentSpeed));
        setEmbeddedTextRendererDisabled(subtitlesDisabled || activeSidecarDeck != null);

        playerListener = new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (player != started) return;
                LumaApp.MAIN.removeCallbacks(showBuffering);
                if (state == Player.STATE_BUFFERING) {
                    if (!loadingOverlay.isShown()) LumaApp.MAIN.postDelayed(showBuffering, 480L);
                } else if (state == Player.STATE_READY) {
                    chooseSubtitlesWhenReady();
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
                if (isPlaying && osdVisible) bumpOsdTimeout();
                if (!isPlaying) {
                    sampleWatchArtwork(true);
                    saveWatchProgressNow();
                }
                if (castMode) reportCastState();
            }

            @Override
            public void onRenderedFirstFrame() {
                if (started != player) return;
                if (watchCapture == null) watchCapture = WatchArtwork.begin(PlaybackActivity.this, currentMediaIntent);
                else watchCapture.renderedFirstFrame();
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
                    showingPositionedSidecar = false;
                    setEmbeddedCues(cueGroup.cues);
                } else if (!showingPositionedSidecar) {
                    setEmbeddedCues(Collections.emptyList());
                }
            }

            @Override
            public void onTracksChanged(@NonNull Tracks tracks) {
                if (started != player) return;
                if (trueHdPcm && !pcmOnlyPlayer && AudioTracks.missingTrueHdDecoder(tracks)) {
                    restoreTrueHdOutput(started);
                    return;
                }
                applyAudioChoice(started, tracks);
                extractLiveTrackSpecs();
                ensureSpeedAudio(started, tracks);
                if (subtitleChoiceStarted && (waitingForEmbeddedChoice || reapplyEmbeddedChoice)) {
                    restoreEmbeddedWhenAvailable(collectEmbeddedTracks(C.TRACK_TYPE_TEXT));
                }
                if (drawerVisible && !rebuildingDrawer && (activeDrawerTab == DRAWER_AUDIO
                        || (activeDrawerTab == DRAWER_SUBTITLE && subtitlePage == SubtitlePage.TRACKS))) {
                    renderDrawerBody(false);
                }
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                if (started != player) return;
                if (player.getCurrentPosition() > 0) {
                    pendingStartPositionMs = player.getCurrentPosition();
                }
                Format failedFormat = error instanceof ExoPlaybackException ? ((ExoPlaybackException) error).rendererFormat : null;
                if (failedFormat != null && MimeTypes.isAudio(failedFormat.sampleMimeType)
                        || error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
                        || error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED) {
                    if (pcmOnlyPlayer) returnToNativeAudio(started);
                    else if (trueHdPcm && (failedFormat != null && MimeTypes.AUDIO_TRUEHD.equals(failedFormat.sampleMimeType)
                            || AudioTracks.selectedTrueHd(started.getCurrentTracks()) != null)) restoreTrueHdOutput(started);
                    else showPlaybackError(playbackErrorText(error));
                    return;
                }
                // Automatic expired cloud CDN link recovery!
                if (isCloudDrive() && !DiscPlayback.isDisc(uri) && !TextUtils.isEmpty(fileId) && !retriedExpiredUrl) {
                    retriedExpiredUrl = true;
                    showLoadingOverlay("正在更新播放地址");
                    resolveAndStartCloudEpisode();
                    return;
                }
                showPlaybackError(playbackErrorText(error));
            }
        };
        player.addListener(playerListener);

        if (DiscPlayback.isDisc(uri)) {
            showLoadingOverlay("正在读取蓝光正片播放列表…");
            String mode = driveId, id = fileId;
            LumaApp.runIo(() -> {
                try {
                    String manifest = PosterLibrary.discManifest(this, mode, id);
                    androidx.media3.exoplayer.source.MediaSource movie = DiscPlayback.source(getApplicationContext(), mode, manifest, uri, timeline);
                    LumaApp.runMain(() -> {
                        if (player != started) return;
                        started.setMediaSource(movie, Math.max(0L, pendingStartPositionMs));
                        started.prepare();
                        started.setPlayWhenReady(playWhenReady && (!activityPaused || castMode));
                    });
                } catch (Exception e) {
                    LumaApp.runMain(() -> {
                        if (player == started) showPlaybackError("无法读取蓝光正片：" + e.getMessage());
                    });
                }
            });
            return;
        }
        player.setMediaItem(MediaItem.fromUri(uri), Math.max(0L, pendingStartPositionMs));
        player.prepare();
        player.setPlayWhenReady(playWhenReady && (!activityPaused || castMode));
    }

    private void resolveAndStartCloudEpisode() {
        final int gen = mediaSessionGen.get();
        final String drive = driveId, id = fileId, space = fileSpace, variant = activeVariantLabel;
        final int loginCheck = CloudLogin.generation(drive);
        showLoadingOverlay("正在获取原画");
        LumaApp.runIo(() -> {
            try {
                CoreBridge.ResolvedMedia rm = CoreBridge.resolveCloudMedia(
                        getApplicationContext(), drive, id, space, variant);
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
                    if (gen != mediaSessionGen.get()) return;
                    if (CloudLogin.requestFailed(drive, loginCheck, e)) {
                        showPlaybackError("网盘登录已失效，重新登录后请重试播放");
                    } else {
                        showPlaybackError(CloudLogin.failureMessage(e, "无法取得云盘播放地址，请检查网络连接和文件权限"));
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
        beginMediaChange();

        playlistIndex = targetIdx;
        rawTitle = playlistTitles.get(targetIdx);
        parsedTitle = MediaTitleParser.parse(rawTitle);
        mediaUriString = targetIdx < playlistUris.size() ? playlistUris.get(targetIdx) : "";
        fileId = targetIdx < playlistFileIds.size() ? playlistFileIds.get(targetIdx) : "";
        fileSpace = targetIdx < playlistSpaces.size() ? playlistSpaces.get(targetIdx) : "";
        pendingStartPositionMs = 0L;
        retriedExpiredUrl = false;
        subtitleGcid = "";
        activeVariantLabel = "";
        cloudVariants.clear();
        activeSidecarDeck = null;
        activeExternalSubIdx = -1;
        externalSubs.clear();

        // Check if this episode already has recorded resume progress
        org.json.JSONObject saved = CoreBridge.historyFindMatch(this, driveId, fileId, mediaUriString, rawTitle);
        if (saved != null && !CoreBridge.historyIsCompleted(saved)) {
            pendingStartPositionMs = Math.max(0L, saved.optLong("position", 0L));
        }

        if (currentMediaIntent != null) {
            currentMediaIntent.putExtra("title", rawTitle);
            currentMediaIntent.putExtra("fileId", fileId);
            currentMediaIntent.putExtra("fileSpace", fileSpace);
            currentMediaIntent.removeExtra("subtitleGcid");
            currentMediaIntent.removeExtra("originalLanguage");
            currentMediaIntent.removeExtra("tmdbId");
            currentMediaIntent.removeExtra("tmdbSeries");
            FolderMediaHelper.applyEpisodeSubtitles(currentMediaIntent, targetIdx);
            readExternalSubtitles(currentMediaIntent);
            currentMediaIntent.putExtra(FolderMediaHelper.EXTRA_PLAYLIST_INDEX, playlistIndex);
            currentMediaIntent.setData(TextUtils.isEmpty(mediaUriString) ? null : Uri.parse(mediaUriString));
        }

        if (!osdVisible && !drawerVisible) {
            String title = TextUtils.isEmpty(parsedTitle.cleanTitle) ? rawTitle : parsedTitle.cleanTitle;
            LumaTheme.toast(this, "正在播放 " + title + (parsedTitle.episodeBadge.isEmpty() ? "" : " " + parsedTitle.episodeBadge));
        }
        refreshHeaderMetadata();
        updateEpisodeTransportVisibility();
        initializeSubtitleMemory();
        initializeAudioMemory();
        if (drawerVisible) renderDrawerBody(false);

        if (TextUtils.isEmpty(mediaUriString) && isCloudDrive() && !TextUtils.isEmpty(fileId)) {
            resolveAndStartCloudEpisode();
        } else {
            startExoPlayerWithCurrentUri();
        }
    }

    private void beginMediaChange() {
        TvNotice.dismiss(this);
        nativeAudioOverride = null;
        resetSubtitleSearch();
        downloadedSubs.clear();
        btnRetry.setVisibility(View.GONE);
        mediaSessionGen.incrementAndGet();
        activeEmbeddedChoice = null;
        embeddedTimeline = new EmbeddedSubtitleTimeline();
        compareWhenBuffered = null;
        manualSubtitleControl = false;
        subtitleChoiceStarted = false;
        pendingSubtitle = null;
        LumaApp.MAIN.removeCallbacks(commitQuickSeekTask);
        pendingQuickSeekTargetMs = -1L;
        quickSeekPill.dismiss();
        setEmbeddedCues(Collections.emptyList());
        releasePlayer();
    }

    private void releasePlayer() {
        LumaApp.MAIN.removeCallbacks(showBuffering);
        if (watchCapture != null) watchCapture.cancel();
        watchCapture = null;
        if (player != null) {
            if (playerListener != null) player.removeListener(playerListener);
            playerListener = null;
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
    }

    private void sampleWatchArtwork(boolean force) {
        if (watchCapture == null || player == null) return;
        if ((getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) {
            watchCapture.cancel();
            return;
        }
        watchCapture.sample(player, surfaceView, force);
    }

    private void saveWatchProgressNow() {
        if (player == null || currentMediaIntent == null) return;
        long pos = player.getCurrentPosition();
        if (player.getPlayerError() != null && pos <= 0) pos = pendingStartPositionMs;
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
            clearPositionedSidecar();
            lastRenderedSidecarCues = Collections.emptyList();
            if (sidecarSubtitleView.getVisibility() != View.GONE) {
                sidecarSubtitleView.setVisibility(View.GONE);
            }
            subtitlePreviewTag.setVisibility(View.GONE);
            return;
        }

        boolean offsetPreview = previewInDrawer && activeDrawerTab == DRAWER_SUBTITLE && subtitlePage == SubtitlePage.TRACKS;
        long pos = player.getCurrentPosition();
        List<Cue> cues = activeSidecarDeck.cuesAt(pos, subtitleOffsetMs);
        if (cues.isEmpty()) {
            clearPositionedSidecar();
            lastRenderedSidecarCues = Collections.emptyList();
            if (offsetPreview) {
                sidecarSubtitleView.setVisibility(View.VISIBLE);
                String preview = "字幕实时预览  ·  当前时间点暂无对白";
                if (!TextUtils.equals(sidecarSubtitleView.getText(), preview)) sidecarSubtitleView.setText(preview);
                updateOffsetTagVisibility(true);
            } else {
                sidecarSubtitleView.setVisibility(View.GONE);
                subtitlePreviewTag.setVisibility(View.GONE);
            }
            return;
        }

        if (!BilingualSubtitles.sameCues(lastRenderedSidecarCues, cues)) {
            if (!previewInDrawer && BilingualSubtitles.needsCueLayout(cues)) {
                embeddedSubtitleView.setCues(subtitleStyle.styledCues(cues));
                showingPositionedSidecar = true;
            } else {
                clearPositionedSidecar();
                sidecarSubtitleView.setText(subtitleStyle.style(BilingualSubtitles.joined(cues)));
            }
            lastRenderedSidecarCues = cues;
        }
        sidecarSubtitleView.setVisibility(showingPositionedSidecar ? View.GONE : View.VISIBLE);
        updateOffsetTagVisibility(offsetPreview);
    }

    private void setEmbeddedCues(List<Cue> cues) {
        List<Cue> text = new ArrayList<>(), images = new ArrayList<>();
        for (Cue cue : cues) {
            if (cue.bitmap != null) images.add(cue);
            else if (cue.text != null) text.add(cue);
        }
        embeddedTextCues = text;
        embeddedBitmaps = images;
        bitmapSubtitleView.setVisibility(images.isEmpty() ? View.GONE : View.VISIBLE);
        layoutBitmaps();
        renderEmbeddedText();
    }

    private void renderEmbeddedText() {
        if (!embeddedTextCues.isEmpty() && (previewInDrawer || !BilingualSubtitles.needsCueLayout(embeddedTextCues))) {
            CharSequence text = subtitleStyle.style(BilingualSubtitles.joined(embeddedTextCues));
            embeddedSubtitleView.setCues(Collections.singletonList(new Cue.Builder().setText(text).build()));
        } else {
            embeddedSubtitleView.setCues(subtitleStyle.styledCues(embeddedTextCues));
        }
    }

    private void clearPositionedSidecar() {
        if (showingPositionedSidecar) {
            embeddedSubtitleView.setCues(Collections.emptyList());
            showingPositionedSidecar = false;
        }
    }

    private void updateOffsetTagVisibility(boolean show) {
        if (!show) {
            subtitlePreviewTag.setVisibility(View.GONE);
            return;
        }
        subtitlePreviewTag.setVisibility(View.VISIBLE);
        subtitlePreviewTag.setText(String.format(Locale.US, "实时预览 · 偏移 %+.1fs", subtitleOffsetMs / 1000f));
    }

    private void initializeSubtitleMemory() {
        subtitleMovieKey = SubtitleMemory.movieKey(driveId, fileId, fileSpace, mediaUriString);
        rememberedSubtitle = subtitleMemory.read(subtitleMovieKey);
        subtitlesDisabled = rememberedSubtitle != null && SubtitleMemory.OFF.equals(rememberedSubtitle.optString("type"));
        waitingForEmbeddedChoice = rememberedSubtitle != null && SubtitleMemory.EMBEDDED.equals(rememberedSubtitle.optString("type"));
        subtitleOffsetMs = 0;
    }

    private void initializeAudioMemory() {
        String scope = isCloudDrive() ? PosterLibrary.account(this, driveId) : "";
        audioFileKey = subtitleMovieKey.isEmpty() || isCloudDrive() && scope.isEmpty() ? ""
                : SubtitleMemory.digest(scope + "/" + subtitleMovieKey);
        String saved = getSharedPreferences("audio-tracks", MODE_PRIVATE).getString(audioFileKey, null);
        trueHdPcm = !castMode && !audioFileKey.isEmpty()
                && getSharedPreferences("truehd-pcm", MODE_PRIVATE).getBoolean(audioFileKey, false);
        try { rememberedAudio = saved == null ? null : new JSONObject(saved); }
        catch (org.json.JSONException invalid) { rememberedAudio = null; }
        originalLanguage = currentMediaIntent.getStringExtra("originalLanguage");
        if (originalLanguage == null) originalLanguage = "";
        languageRequested = false;
    }

    private void applyAudioChoice(ExoPlayer started, Tracks tracks) {
        if (pcmOnlyPlayer && nativeAudioOverride != null) return;
        if (originalLanguage.isEmpty() && !languageRequested && !castMode && AudioTracks.needsOriginalLanguage(tracks, rememberedAudio)) {
            languageRequested = true;
            int gen = mediaSessionGen.get();
            int id = currentMediaIntent.getIntExtra("tmdbId", 0);
            boolean tv = currentMediaIntent.getBooleanExtra("tmdbSeries", false);
            String drive = driveId, file = fileId, space = fileSpace, uri = mediaUriString, title = rawTitle;
            LumaApp.runIo(() -> {
                try {
                    String language = PosterMetadata.playbackLanguage(getApplicationContext(), id, tv, drive, file, space, uri, title);
                    if (language.isEmpty()) return;
                    LumaApp.runMain(() -> {
                        if (gen != mediaSessionGen.get() || isDestroyed() || isFinishing()) return;
                        originalLanguage = language;
                        if (player != null) applyAudioChoice(player, player.getCurrentTracks());
                    });
                } catch (Exception unavailable) { /* Use the file's own track flags when metadata is offline. */ }
            });
        }
        TrackSelectionOverride choice = AudioTracks.choose(tracks, rememberedAudio, originalLanguage);
        if (choice == null || choice.equals(started.getTrackSelectionParameters().overrides.get(choice.mediaTrackGroup))) return;
        for (Tracks.Group group : tracks.getGroups()) {
            if (choice.mediaTrackGroup.equals(group.getMediaTrackGroup()) && group.isTrackSelected(choice.trackIndices.get(0))) return;
        }
        started.setTrackSelectionParameters(started.getTrackSelectionParameters().buildUpon().setOverrideForType(choice).build());
    }

    private void rememberSubtitle(JSONObject choice) {
        rememberedSubtitle = choice;
        subtitleMemory.remember(subtitleMovieKey, choice);
    }

    private void takeSubtitleControl() {
        manualSubtitleControl = true;
        compareWhenBuffered = null;
        autoSubtitleAttempt++;
        waitingForEmbeddedChoice = false;
        pendingSubtitle = null;
    }

    private static String sidecarId(ExternalSubOption opt) {
        return SubtitleMemory.digest(opt.cloudFileId.isEmpty() ? opt.localOrHttpUri : opt.cloudSpace + "\n" + opt.cloudFileId);
    }

    private JSONObject sidecarChoice(ExternalSubOption opt) {
        if (opt.onlineChoice != null) return opt.onlineChoice;
        JSONObject choice = SubtitleMemory.choice(SubtitleMemory.EXTERNAL, sidecarId(opt));
        SubtitleMemory.put(choice, "label", opt.label);
        SubtitleMemory.put(choice, "detail", opt.tag);
        if (!opt.cloudFileId.isEmpty()) {
            SubtitleMemory.put(choice, "id", opt.cloudFileId);
            SubtitleMemory.put(choice, "space", opt.cloudSpace);
        } else if (opt.localOrHttpUri.startsWith("file:") || opt.localOrHttpUri.startsWith("content:")) {
            SubtitleMemory.put(choice, "uri", opt.localOrHttpUri);
        }
        return choice;
    }

    private static JSONObject embeddedChoice(EmbeddedTrackRef track) {
        Format f = track.group.getFormat(track.trackIndex);
        String semantic = SubtitleMemory.digest(f.language + "\n" + f.label + "\n" + f.sampleMimeType + "\n" + f.roleFlags);
        String exact = SubtitleMemory.digest(semantic + "\n" + track.group.id + "\n" + f.id + "\n" + track.trackIndex);
        return SubtitleMemory.put(SubtitleMemory.choice(SubtitleMemory.EMBEDDED, exact), "semantic", semantic);
    }

    private EmbeddedTrackRef findEmbedded(List<EmbeddedTrackRef> tracks, JSONObject choice) {
        EmbeddedTrackRef match = null;
        int count = 0;
        for (EmbeddedTrackRef track : tracks) {
            JSONObject candidate = embeddedChoice(track);
            if (candidate.optString("ref").equals(choice.optString("ref"))) return track;
            if (candidate.optString("semantic").equals(choice.optString("semantic"))) {
                match = track;
                count++;
            }
        }
        return count == 1 ? match : null;
    }

    private void selectEmbedded(EmbeddedTrackRef track, boolean manual) {
        if (player == null) return;
        if (manual) takeSubtitleControl();
        pendingSubtitle = null;
        activeSidecarDeck = null;
        activeExternalSubIdx = -1;
        subtitleOffsetMs = 0;
        subtitlesDisabled = false;
        activeEmbeddedChoice = embeddedChoice(track);
        if (manual) rememberSubtitle(activeEmbeddedChoice);
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(new TrackSelectionOverride(track.group, track.trackIndex)).build());
    }

    private boolean restoreEmbeddedWhenAvailable(List<EmbeddedTrackRef> tracks) {
        JSONObject choice = waitingForEmbeddedChoice ? rememberedSubtitle : (reapplyEmbeddedChoice ? activeEmbeddedChoice : null);
        if (choice == null || subtitlesDisabled) return false;
        EmbeddedTrackRef track = findEmbedded(tracks, choice);
        if (track == null) return false;
        waitingForEmbeddedChoice = false;
        reapplyEmbeddedChoice = false;
        autoSubtitleAttempt++;
        selectEmbedded(track, false);
        return true;
    }

    private void chooseSubtitlesWhenReady() {
        if (subtitlesDisabled) return;
        if (restoreEmbeddedWhenAvailable(collectEmbeddedTracks(C.TRACK_TYPE_TEXT))) {
            subtitleChoiceStarted = true;
            return;
        }
        if (subtitleChoiceStarted || manualSubtitleControl) return;
        subtitleChoiceStarted = true;
        JSONObject choice = rememberedSubtitle;
        if (choice != null) {
            String type = choice.optString("type");
            if (SubtitleMemory.ONLINE.equals(type) || SubtitleMemory.EXTERNAL.equals(type)) {
                ExternalSubOption opt = restoreSidecar(choice);
                if (opt != null) {
                    activateExternalSubtitle(externalSubs.indexOf(opt), true, () -> chooseDefaultSubtitles(choice, opt));
                    return;
                }
            }
        }
        chooseDefaultSubtitles(choice, null);
    }

    private ExternalSubOption restoreSidecar(JSONObject choice) {
        boolean online = SubtitleMemory.ONLINE.equals(choice.optString("type"));
        if (!online) {
            for (ExternalSubOption opt : externalSubs) {
                if (sidecarId(opt).equals(choice.optString("ref"))) return opt;
            }
        }
        File cached = online ? subtitleMemory.cached(choice.optString("file")) : null;
        String uri = cached == null ? choice.optString("uri") : Uri.fromFile(cached).toString();
        if (uri.isEmpty() && choice.optString("id").isEmpty()) return null;
        ExternalSubOption opt = new ExternalSubOption(choice.optString("label"), choice.optString("detail"),
                uri, choice.optString("id"), choice.optString("space"), null);
        if (online) opt.onlineChoice = choice;
        externalSubs.add(0, opt);
        return opt;
    }

    private void chooseDefaultSubtitles(JSONObject unavailable, ExternalSubOption failed) {
        if (manualSubtitleControl || player == null || subtitlesDisabled) return;
        if (failed != null) failed.failedAutoLoad = true;
        final int attempt = ++autoSubtitleAttempt;
        int bestRank = Integer.MAX_VALUE;
        EmbeddedTrackRef preferredTrack = null;
        for (EmbeddedTrackRef track : collectEmbeddedTracks(C.TRACK_TYPE_TEXT)) {
            Format f = track.group.getFormat(track.trackIndex);
            int rank = SubtitleSearch.preferenceRank(f.label, f.language, f.sampleMimeType);
            if (rank >= 0 && rank < bestRank) { bestRank = rank; preferredTrack = track; }
        }
        int externalIndex = -1;
        for (int i = 0; i < externalSubs.size(); i++) {
            ExternalSubOption opt = externalSubs.get(i);
            if (opt.failedAutoLoad) continue;
            int rank = SubtitleSearch.preferenceRank(opt.label, "", "");
            if (rank < 0) rank = Integer.MAX_VALUE - 1;
            if (rank < bestRank || (rank == bestRank && externalIndex < 0)) { bestRank = rank; externalIndex = i; }
        }
        boolean repair = unavailable != null && SubtitleMemory.ONLINE.equals(unavailable.optString("type"));
        if (externalIndex >= 0) {
            ExternalSubOption selected = externalSubs.get(externalIndex);
            activateExternalSubtitle(externalIndex, true, () -> {
                if (!manualSubtitleControl) chooseDefaultSubtitles(unavailable, selected);
            });
        } else if (preferredTrack != null) {
            selectEmbedded(preferredTrack, false);
        }
        if (castMode || player.isCurrentMediaItemLive() || (bestRank == 0 && !repair)) return;
        String query = repair ? unavailable.optString("query") : parsedTitle.subtitleQuery;
        if (TextUtils.isEmpty(query) || "流光影片".equals(query)) return;
        final int gen = mediaSessionGen.get(), localRank = bestRank;
        final String wanted = repair ? unavailable.optString("ref") : "";
        boolean manual = repair && "1".equals(unavailable.optString("manual"));
        final String gcid = manual ? "" : subtitleGcid;
        final long duration = manual ? 0 : Math.max(0L, player.getDuration());
        EmbeddedSubtitleTimeline timeline = embeddedTimeline;
        LumaApp.runIo(() -> {
            try {
                if (gen != mediaSessionGen.get() || attempt != autoSubtitleAttempt) return;
                List<SubtitleSearch.Hit> hits = SubtitleSearch.search(query, gcid, duration);
                List<SubtitleSearch.Hit> candidates = SubtitleSearch.automaticCandidates(hits, wanted, localRank, hits.size());
                chooseOnline(candidates, query, manual, wanted, unavailable == null, timeline, gen, attempt, null);
            } catch (IOException ignored) {
                // Keep the current local/embedded track when the service or chosen file is unavailable.
            }
        });
    }

    private void chooseOnline(List<SubtitleSearch.Hit> candidates, String query, boolean manual, String wanted,
                              boolean persist, EmbeddedSubtitleTimeline timeline, int gen, int attempt,
                              ExternalSubOption provisional) {
        OnlineSubtitleRanking.Current current = () -> gen == mediaSessionGen.get() && attempt == autoSubtitleAttempt;
        if (!current.check() || candidates.isEmpty()) return;
        boolean restore = !wanted.isEmpty() && wanted.equals(candidates.get(0).stableId());
        SubtitleTimeline.Reference reference = timeline.reference();
        boolean compare = !restore && candidates.size() > 1 && reference.size >= 3;
        List<SubtitleSearch.Hit> order = compare
                ? new OnlineSubtitleRanking(candidates, reference, current).hits : candidates;
        for (int i = 0; i < Math.min(3, order.size()) && current.check(); i++) {
            SubtitleSearch.Hit hit = order.get(i);
            if (provisional != null && hit.stableId().equals(provisional.onlineChoice.optString("ref"))) return;
            ExternalSubOption opt;
            try {
                opt = loadOnlineOption(hit, query, manual, hit.languageLabel + "  ·  " + hit.format);
            } catch (IOException unreadable) {
                continue;
            }
            LumaApp.runMain(() -> {
                if (!current.check() || manualSubtitleControl || isFinishing() || isDestroyed()
                        || provisional != null && activeSidecarDeck != provisional.loadedDeck) return;
                externalSubs.add(0, opt);
                applyLoadedSubtitle(opt, true);
                if (persist || wanted.equals(hit.stableId())) rememberSubtitle(opt.onlineChoice);
                // Video often starts before the first dialogue has even been demuxed.
                // Revisit a provisional automatic pick once, never a user's selection.
                if (!restore && provisional == null && candidates.size() > 1 && reference.size < 6) {
                    compareWhenBuffered = () -> LumaApp.runIo(() ->
                            chooseOnline(candidates, query, manual, wanted, persist, timeline, gen, attempt, opt));
                }
            });
            return;
        }
    }

    private void checkBufferedSubtitles() {
        if (activeSidecarDeck == null || activeExternalSubIdx < 0 || activeExternalSubIdx >= externalSubs.size()) return;
        ExternalSubOption opt = externalSubs.get(activeExternalSubIdx);
        if (opt.onlineChoice == null || opt.manualOffset != null) return;
        SubtitleTimeline.Reference reference = embeddedTimeline.reference();
        if (reference.size < 3) return;
        if (opt.checkedReference != reference) {
            SubtitleTimeline.Match previous = opt.timing;
            alignOnline(opt, reference);
            if ((previous.shift != opt.timing.shift || previous.count != opt.timing.count)
                    && drawerVisible && activeDrawerTab == DRAWER_SUBTITLE && subtitlePage == SubtitlePage.TRACKS)
                renderDrawerBody(false);
        }
        if (reference.size >= 6 && compareWhenBuffered != null) {
            Runnable compare = compareWhenBuffered;
            compareWhenBuffered = null;
            if (!opt.timing.exact()) compare.run();
        }
    }

    private void alignOnline(ExternalSubOption opt, SubtitleTimeline.Reference reference) {
        if (opt.manualOffset != null) return;
        opt.checkedReference = reference;
        // New evidence can invalidate an early guess. NONE restores the original clock.
        opt.timing = opt.loadedDeck.compareTiming(reference);
        subtitleOffsetMs = opt.timing.shift;
    }

    private ExternalSubOption loadOnlineOption(SubtitleSearch.Hit hit, String query, boolean manual, String detail) throws IOException {
        String uri = SubtitleSearch.download(getApplicationContext(), hit);
        CoreBridge.SubtitleDeck deck;
        try {
            deck = CoreBridge.loadLocalOrContentSubtitle(getApplicationContext(), uri, hit.name);
        } catch (IllegalArgumentException | IndexOutOfBoundsException invalid) {
            throw new IOException("所选字幕的时间轴或格式无效", invalid);
        }
        if (deck.isEmpty()) throw new IOException("所选字幕没有可显示的对白");
        JSONObject choice = SubtitleMemory.choice(SubtitleMemory.ONLINE, hit.stableId());
        File original = new File(Uri.parse(uri).getPath());
        try {
            File pinned = SubtitleMemory.pin(subtitleMemory.library, original);
            SubtitleMemory.put(choice, "file", pinned.getName());
            uri = Uri.fromFile(pinned).toString();
        } catch (IOException ignored) {
            // The downloaded track can still play and its stable provider ID can be resolved again.
        }
        ExternalSubOption opt = new ExternalSubOption("在线 · " + hit.name, detail, uri, "", "", deck);
        SubtitleMemory.put(choice, "query", query);
        SubtitleMemory.put(choice, "manual", manual ? "1" : "0");
        SubtitleMemory.put(choice, "label", opt.label);
        opt.onlineChoice = SubtitleMemory.put(choice, "detail", detail);
        return opt;
    }

    private void activateExternalSubtitle(int idx, boolean quietAuto) {
        activateExternalSubtitle(idx, quietAuto, null);
    }

    private void activateExternalSubtitle(int idx, boolean quietAuto, Runnable onFailure) {
        if (idx < 0 || idx >= externalSubs.size()) return;
        if (!quietAuto) takeSubtitleControl();
        ExternalSubOption opt = externalSubs.get(idx);
        pendingSubtitle = opt;
        if (opt.loadedDeck != null) {
            applyLoadedSubtitle(opt, quietAuto);
            return;
        }

        final int gen = mediaSessionGen.get();
        final String drive = driveId;
        LumaApp.runIo(() -> {
            try {
                CoreBridge.SubtitleDeck deck;
                if (!opt.cloudFileId.isEmpty()) {
                    deck = CoreBridge.loadCloudSidecarSubtitle(
                            getApplicationContext(), drive, opt.cloudFileId, opt.cloudSpace, opt.label);
                } else {
                    deck = CoreBridge.loadLocalOrContentSubtitle(
                            getApplicationContext(), opt.localOrHttpUri, opt.label);
                }
                if (deck.isEmpty()) throw new java.io.IOException("字幕文件中没有可显示的对白");
                if (gen != mediaSessionGen.get()) return;
                LumaApp.runMain(() -> {
                    if (gen != mediaSessionGen.get()) return;
                    if (isFinishing() || isDestroyed()) return;
                    opt.loadedDeck = deck;
                    if (pendingSubtitle == opt) applyLoadedSubtitle(opt, quietAuto);
                });
            } catch (Exception e) {
                LumaApp.runMain(() -> {
                    if (gen != mediaSessionGen.get() || pendingSubtitle != opt) return;
                    pendingSubtitle = null;
                    if (onFailure != null) onFailure.run();
                    if (!quietAuto) LumaTheme.toast(this, e.getMessage() == null ? "加载外挂字幕失败" : e.getMessage());
                });
            }
        });
    }

    private void applyLoadedSubtitle(ExternalSubOption opt, boolean quietAuto) {
        pendingSubtitle = null;
        activeExternalSubIdx = externalSubs.indexOf(opt);
        activeSidecarDeck = opt.loadedDeck;
        activeEmbeddedChoice = null;
        subtitleOffsetMs = opt.manualOffset == null ? 0L : opt.manualOffset;
        if (opt.onlineChoice != null) {
            downloadedSubs.put(opt.onlineChoice.optString("ref"), opt);
            if (SubtitleMemory.clearLegacyAlignment(opt.onlineChoice) && quietAuto && rememberedSubtitle == opt.onlineChoice)
                rememberSubtitle(opt.onlineChoice);
            alignOnline(opt, embeddedTimeline.reference());
        }
        subtitlesDisabled = false;
        if (!quietAuto) rememberSubtitle(sidecarChoice(opt));
        setEmbeddedTextRendererDisabled(true);
        if (!quietAuto && !drawerVisible) LumaTheme.toast(this, "已加载字幕：" + opt.label);
        if (drawerVisible && activeDrawerTab == DRAWER_SUBTITLE && subtitlePage == SubtitlePage.TRACKS) {
            renderDrawerBody(false);
        }
    }

    private void setEmbeddedTextRendererDisabled(boolean disabled) {
        if (player == null) return;
        player.setTrackSelectionParameters(
                player.getTrackSelectionParameters()
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, disabled)
                        .build());
        if (disabled) {
            setEmbeddedCues(Collections.emptyList());
            showingPositionedSidecar = false;
            lastRenderedSidecarCues = Collections.emptyList();
        }
    }

    private void applySubtitleStylePrefs() {
        subtitleStyle = BilingualSubtitles.fromPrefs(this, theme.kind);
        sidecarSubtitleView.setTextColor(subtitleStyle.primaryColor);
        int bg = CinemaPrefs.subtitleBackground(CinemaPrefs.SubtitleStyle.TRANSPARENCY.selected(this));
        android.graphics.drawable.GradientDrawable plate = new android.graphics.drawable.GradientDrawable();
        plate.setCornerRadius(LumaTheme.pxf(this, 6));
        plate.setColor(bg);
        sidecarSubtitleView.setBackground(plate);
        int padX = LumaTheme.px(this, 10), padY = LumaTheme.px(this, 3);
        sidecarSubtitleView.setPadding(padX, padY, padX, padY);
        embeddedSubtitleView.setStyle(new CaptionStyleCompat(subtitleStyle.primaryColor, bg,
                Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW, 0xF0181818, LumaTheme.TYPE_REGULAR));
        int szIdx = CinemaPrefs.subtitleScaleIndex(this);
        float[] pxSizes = {32f, 40f, 48f, 58f};
        float size = pxSizes[szIdx] * (previewInDrawer ? 0.86f : 1f);
        LumaTheme.applyTextPx(sidecarSubtitleView, this, size);
        embeddedSubtitleView.setFixedTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, LumaTheme.pxf(this, size));

        updateSubtitleInsets();
        lastRenderedSidecarCues = Collections.emptyList();
        if (activeSidecarDeck == null && !subtitlesDisabled) renderEmbeddedText();
        renderSidecarSubtitles();
    }

    private float subtitleInset() {
        return CinemaPrefs.subtitleInset(CinemaPrefs.subtitlePositionIndex(this), CinemaPrefs.bottomGap(this));
    }

    private void layoutBitmaps() {
        bitmapSubtitleView.setCues(BilingualSubtitles.placeBitmaps(embeddedBitmaps, subtitleInset()));
    }

    private void updateSubtitleInsets() {
        float fraction = subtitleInset();
        int dockInset = 0;
        int height = playerRoot.getHeight();
        if (height <= 0) height = getResources().getDisplayMetrics().heightPixels;
        if (!previewInDrawer && osdVisible && osdDock != null && osdDock.getHeight() > 0) {
            dockInset = Math.max(0, height - osdDock.getTop() + LumaTheme.px(this, 14));
        }
        FrameLayout.LayoutParams text = (FrameLayout.LayoutParams) sidecarStack.getLayoutParams();
        int bottom = Math.max(dockInset, Math.round(height * fraction));
        if (text.bottomMargin != bottom) {
            text.bottomMargin = bottom;
            sidecarStack.setLayoutParams(text);
        }
        FrameLayout.LayoutParams cues = (FrameLayout.LayoutParams) embeddedSubtitleView.getLayoutParams();
        if (cues.bottomMargin != dockInset) {
            cues.bottomMargin = dockInset;
            embeddedSubtitleView.setLayoutParams(cues);
        }
        layoutBitmaps();
        if (dockInset > 0 && height > dockInset) {
            fraction = Math.max(0, (height * fraction - dockInset) / (height - dockInset));
        }
        embeddedSubtitleView.setBottomPaddingFraction(fraction);
    }

    private void updateSubtitlePreviewLayout() {
        boolean preview = drawerVisible;
        FrameLayout destination = preview ? drawerSubtitleArea : (osdVisible ? osdSubtitleArea : playerRoot);
        if (destination == null || embeddedSubtitleView == null || embeddedSubtitleView.getParent() == destination) return;
        previewInDrawer = preview;
        int index = destination == playerRoot ? playerRoot.indexOfChild(bitmapSubtitleView) + 1 : 0;
        ((ViewGroup) embeddedSubtitleView.getParent()).removeView(embeddedSubtitleView);
        ((ViewGroup) sidecarStack.getParent()).removeView(sidecarStack);
        destination.addView(embeddedSubtitleView, index, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        destination.addView(sidecarStack, index + 1, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        int inset = LumaTheme.px(this, preview ? 42 : 160);
        sidecarStack.setPadding(inset, 0, inset, 0);
        applySubtitleStylePrefs();
    }

    private void resetSubtitleSearch() {
        subtitleRanking = null;
        subtitleRequest++;
        subtitlePage = SubtitlePage.TRACKS;
        subtitleQuery = "";
        subtitleError = "";
        subtitleHits = Collections.emptyList();
        subtitleLanguages.clear();
        subtitleLanguage = "";
        selectedHit = 0;
    }

    private void leaveSubtitlePage() {
        subtitleRequest++;
        if (subtitlePage == SubtitlePage.DOWNLOADING || subtitlePage == SubtitlePage.DOWNLOAD_ERROR
                || subtitlePage == SubtitlePage.LANGUAGES) {
            subtitlePage = SubtitlePage.RESULTS;
        } else {
            subtitlePage = SubtitlePage.TRACKS;
        }
    }

    private boolean subtitleRequestIsCurrent(int request) {
        return request == subtitleRequest && drawerVisible && activeDrawerTab == DRAWER_SUBTITLE
                && !activityPaused && !isFinishing() && !isDestroyed();
    }

    private void editSubtitleQuery() {
        final int request = subtitleRequest;
        TvDialogs.showSubtitleQuery(this, subtitleQuery, (input, ignored) -> {
            if (subtitleRequestIsCurrent(request) && input != null && !input.trim().isEmpty()) {
                launchOnlineSubtitleSearch(input.trim(), true);
            }
        });
    }

    private void launchOnlineSubtitleSearch(String query, boolean manual) {
        takeSubtitleControl();
        final int request = ++subtitleRequest;
        subtitleQuery = query;
        manualSubtitleQuery = manual;
        subtitlePage = SubtitlePage.SEARCHING;
        subtitleHits = Collections.emptyList();
        subtitleLanguages.clear();
        subtitleLanguage = "";
        selectedHit = 0;
        final String gcid = manual ? "" : subtitleGcid;
        final long duration = manual || player == null ? 0L : Math.max(0L, player.getDuration());
        EmbeddedSubtitleTimeline timeline = embeddedTimeline;
        renderDrawerBody(true);
        LumaApp.runIo(() -> {
            try {
                List<SubtitleSearch.Hit> hits = SubtitleSearch.search(query, gcid, duration);
                OnlineSubtitleRanking ranked = new OnlineSubtitleRanking(hits, timeline.reference(), () -> request == subtitleRequest);
                LumaApp.runMain(() -> {
                    if (!subtitleRequestIsCurrent(request)) return;
                    subtitleRanking = ranked;
                    subtitleHits = ranked.hits;
                    subtitleLanguages.putAll(SubtitleSearch.groupByLanguage(subtitleHits));
                    subtitlePage = SubtitlePage.RESULTS;
                    renderDrawerBody(true);
                });
            } catch (Exception e) {
                showSubtitleFailure(request, SubtitlePage.SEARCH_ERROR, e);
            }
        });
    }

    private void downloadSubtitle(int index) {
        takeSubtitleControl();
        selectedHit = index;
        SubtitleSearch.Hit hit = subtitleHits.get(index);
        ExternalSubOption existing = downloadedSubs.get(hit.stableId());
        if (existing != null) {
            selectOnlineSubtitle(existing);
            return;
        }
        final int request = ++subtitleRequest;
        final String query = subtitleQuery;
        final String detail = (index + 1) + " / " + subtitleHits.size() + "  ·  " + hit.languageLabel + "  ·  " + hit.format;
        final boolean manualQuery = manualSubtitleQuery;
        subtitlePage = SubtitlePage.DOWNLOADING;
        renderDrawerBody(true);
        LumaApp.runIo(() -> {
            try {
                ExternalSubOption opt = loadOnlineOption(hit, query, manualQuery, detail);
                LumaApp.runMain(() -> {
                    if (!subtitleRequestIsCurrent(request)) return;
                    externalSubs.add(0, opt);
                    selectOnlineSubtitle(opt);
                });
            } catch (Exception e) {
                showSubtitleFailure(request, SubtitlePage.DOWNLOAD_ERROR, e);
            }
        });
    }

    private void showSubtitleFailure(int request, SubtitlePage page, Exception error) {
        LumaApp.runMain(() -> {
            if (!subtitleRequestIsCurrent(request)) return;
            subtitlePage = page;
            subtitleError = TextUtils.isEmpty(error.getMessage()) ? "请检查网络连接后重试。" : error.getMessage();
            renderDrawerBody(true);
        });
    }

    private void selectOnlineSubtitle(ExternalSubOption opt) {
        subtitlePage = SubtitlePage.TRACKS;
        subtitleRequest++;
        applyLoadedSubtitle(opt, false);
        View activeRow = drawerBodyHost.findViewWithTag(opt);
        if (activeRow != null) activeRow.requestFocus();
    }

    private TvFocusFrame addSubtitleAction(String label, String detail, Runnable action) {
        TvFocusFrame row = createDrawerOptionRow(label, detail, false, action);
        drawerBodyHost.addView(row);
        return row;
    }

    private void returnFromSubtitlePage() {
        boolean fromLanguages = subtitlePage == SubtitlePage.LANGUAGES;
        leaveSubtitlePage();
        renderDrawerBody(true);
        if (fromLanguages) {
            resultFilter.requestFocus();
            final int restoreY = scrollBeforeLanguagePicker;
            drawerScroll.post(() -> {
                if (resultFilter.isFocused() && subtitlePage == SubtitlePage.RESULTS) drawerScroll.scrollTo(0, restoreY);
            });
        }
    }

    private TvFocusFrame addLanguageChoice(String language, int count) {
        boolean selected = language.equals(subtitleLanguage);
        TvFocusFrame choice = createDrawerOptionRow(language.isEmpty() ? "全部语言" : language,
                count + " 条", selected, () -> {
                    subtitleLanguage = language;
                    selectedHit = language.isEmpty() ? 0 : subtitleLanguages.get(language).get(0);
                    subtitlePage = SubtitlePage.RESULTS;
                    renderDrawerBody(true);
                });
        drawerBodyHost.addView(choice);
        return choice;
    }

    private void showSubtitleFilename(SubtitleSearch.Hit hit) {
        new android.app.AlertDialog.Builder(this)
                .setTitle(hit.languageLabel + " · " + hit.format)
                .setMessage(hit.name)
                .setPositiveButton("返回", null)
                .show();
    }

    private View buildOnlineSubtitlePage() {
        if (subtitlePage != SubtitlePage.RESULTS || subtitleHits.isEmpty()) {
            addDrawerSectionLabel("在线字幕  ·  " + subtitleQuery);
        }
        switch (subtitlePage) {
            case LANGUAGES:
                addDrawerSectionLabel("筛选语言");
                TvFocusFrame current = addLanguageChoice("", subtitleHits.size());
                for (Map.Entry<String, List<Integer>> group : subtitleLanguages.entrySet()) {
                    TvFocusFrame choice = addLanguageChoice(group.getKey(), group.getValue().size());
                    if (group.getKey().equals(subtitleLanguage)) current = choice;
                }
                return current;
            case SEARCHING:
                addDrawerInfoNote(embeddedTimeline.reference().size >= 3 ? "正在搜索并比对原片时间轴…" : "正在搜索字幕…");
                return addSubtitleAction("取消搜索", "", this::returnFromSubtitlePage);
            case SEARCH_ERROR:
                addDrawerInfoNote("搜索失败：" + subtitleError);
                TvFocusFrame retry = addSubtitleAction("重试搜索", "",
                        () -> launchOnlineSubtitleSearch(subtitleQuery, manualSubtitleQuery));
                addSubtitleAction("修改搜索片名", "", this::editSubtitleQuery);
                return retry;
            case DOWNLOADING:
            case DOWNLOAD_ERROR:
                addDrawerInfoNote(subtitleHits.get(selectedHit).name);
                if (subtitlePage == SubtitlePage.DOWNLOADING) {
                    addDrawerInfoNote("正在下载字幕…");
                    return addSubtitleAction("返回搜索结果", "", this::returnFromSubtitlePage);
                }
                addDrawerInfoNote("下载失败：" + subtitleError);
                TvFocusFrame retryDownload = addSubtitleAction("重试下载", "", () -> downloadSubtitle(selectedHit));
                addSubtitleAction("返回搜索结果", "", this::returnFromSubtitlePage);
                return retryDownload;
            default:
                if (subtitleHits.isEmpty()) {
                    addDrawerInfoNote("没有找到匹配字幕");
                    TvFocusFrame edit = addSubtitleAction("修改搜索片名", "", this::editSubtitleQuery);
                    addSubtitleAction("重新搜索", "", () -> launchOnlineSubtitleSearch(subtitleQuery, manualSubtitleQuery));
                    return edit;
                }
                List<Integer> filtered = subtitleLanguages.get(subtitleLanguage);
                int count = filtered == null ? subtitleHits.size() : filtered.size();
                boolean canFilter = subtitleHits.size() >= 8 && subtitleLanguages.size() >= 2;
                resultQueryLabel.setText(subtitleQuery);
                String language = subtitleLanguage.isEmpty() ? "全部" : subtitleLanguage;
                resultCountLabel.setText(language + "　" + count + " / " + subtitleHits.size() + " 条");
                resultFilter.setVisibility(canFilter ? View.VISIBLE : View.GONE);
                resultKeyHint.setText((canFilter ? "← 筛选" : "← 改词") + "　→ 全名　↓ 结果");
                TvFocusFrame focus = resultEdit;
                for (int i = 0; i < count; i++) {
                    final int index = filtered == null ? i : filtered.get(i);
                    SubtitleSearch.Hit hit = subtitleHits.get(index);
                    ExternalSubOption downloaded = downloadedSubs.get(hit.stableId());
                    boolean active = downloaded != null && activeSidecarDeck == downloaded.loadedDeck && !subtitlesDisabled;
                    String ordinal = (i + 1) + " / " + count;
                    if (downloaded != null) ordinal += active ? "\n使用中" : "\n已下载";
                    else if (subtitleRanking != null && subtitleRanking.timing(hit).count > 0)
                        ordinal += subtitleRanking.timing(hit).exact() ? "\n时间吻合" : "\n可校准";
                    TvFocusFrame row = createDrawerOptionRow(hit.languageLabel + " · " + hit.format,
                            hit.name, active, true, ordinal, () -> downloadSubtitle(index));
                    row.setOnKeyListener((view, keyCode, event) -> {
                        if (keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                        if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) showSubtitleFilename(hit);
                        return true;
                    });
                    row.setTag(hit);
                    row.setFocusObserver((view, hasFocus) -> {
                        if (hasFocus && !rebuildingDrawer && subtitlePage == SubtitlePage.RESULTS) selectedHit = index;
                    });
                    drawerBodyHost.addView(row);
                    if (index == selectedHit) focus = row;
                }
                return focus;
        }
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
                boolean supported = g.isTrackSupported(i);
                if (!supported && trackType != C.TRACK_TYPE_AUDIO) continue;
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
                out.add(new EmbeddedTrackRef(mediaGroup, i, "内嵌 · " + main, detail, g.isTrackSelected(i), supported));
                seq++;
            }
        }
        return out;
    }

    private static String formatTrackDetail(Format f, int trackType) {
        List<String> tags = new ArrayList<>(3);
        if (f.sampleMimeType != null) {
            String m = f.sampleMimeType.toLowerCase(Locale.ROOT);
            if (MimeTypes.AUDIO_TRUEHD.equals(m)) tags.add("Dolby TrueHD");
            else if (MimeTypes.AUDIO_E_AC3_JOC.equals(m)) tags.add("Dolby Digital Plus · Atmos");
            else if (m.contains("eac3")) tags.add("Dolby E-AC3");
            else if (m.contains("ac3")) tags.add("AC3");
            else if (m.contains("dts")) tags.add("DTS");
            else if (m.contains("flac")) tags.add("FLAC");
            else if (MimeTypes.AUDIO_AAC.equals(m) || m.contains("aac")) tags.add("AAC");
            else if (trackType == C.TRACK_TYPE_AUDIO) tags.add(m.replaceFirst("^audio/", "").toUpperCase(Locale.ROOT));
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
        liveAudioSpec = "";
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
                    if (MimeTypes.AUDIO_TRUEHD.equals(f.sampleMimeType)) {
                        if (audioOutput == C.ENCODING_DOLBY_TRUEHD) liveAudioSpec += " · 直通";
                        else if (audioOutput == C.ENCODING_PCM_16BIT || audioOutput == C.ENCODING_PCM_FLOAT)
                            liveAudioSpec += " · PCM 输出";
                    }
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
            b.setMaxWidth(LumaTheme.px(this, 230));
            b.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.rightMargin = LumaTheme.px(this, 8);
            osdBadgeRow.addView(b, blp);
        }
        osdBadgeRow.addView(tvOsdSpeedHud);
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

    @Override public FrameLayout noticeArea() {
        if (drawerVisible) return drawerSubtitleArea;
        return osdVisible ? osdNoticeArea : playbackNoticeArea;
    }

    @Override public int noticeBottomInset() {
        int h = playerRoot.getHeight();
        int dock = osdVisible && osdDock.getTop() > 0 ? h - osdDock.getTop() : 0;
        int base = dock + LumaTheme.px(this, 48);
        float bottom = subtitleInset();
        if (!subtitlesDisabled && bottom < 0.5f) {
            int subtitles = Math.max(Math.round(h * bottom), dock) + LumaTheme.px(this, drawerVisible ? 194 : 160);
            base = Math.max(base, subtitles);
        }
        return base;
    }

    private void openSettingsDrawer(int tabIndex) {
        TvNotice.dismiss(this);
        drawerOpener = osdVisible ? getCurrentFocus() : null;
        hideOsd();
        drawerVisible = true;
        drawerLayer.setVisibility(View.VISIBLE);
        selectDrawerTab(tabIndex, true);
    }

    private void closeSettingsDrawer() {
        TvNotice.dismiss(this);
        resetSubtitleSearch();
        drawerVisible = false;
        drawerLayer.setVisibility(View.GONE);
        updateSubtitlePreviewLayout();
        renderSidecarSubtitles();
    }

    private void returnToDrawerOpener() {
        View opener = drawerOpener;
        drawerOpener = null;
        closeSettingsDrawer();
        if (opener != null) {
            showOsd(false);
            opener.requestFocus();
        }
    }

    private void selectDrawerTab(int tabIdx, boolean focusFirstContentControl) {
        if (tabIdx != activeDrawerTab) TvNotice.dismiss(this);
        if (activeDrawerTab == DRAWER_SUBTITLE && tabIdx != DRAWER_SUBTITLE) resetSubtitleSearch();
        activeDrawerTab = tabIdx;
        for (int i = 0; i < drawerTabs.length; i++) {
            if (drawerTabs[i] != null) drawerTabs[i].setSelectedState(i == tabIdx);
        }
        renderDrawerBody(focusFirstContentControl);
    }

    private void renderDrawerBody(boolean focusBody) {
        if (drawerBodyHost == null) return;
        View oldFocus = drawerBodyHost.findFocus();
        Object previousTag = oldFocus == null ? null : oldFocus.getTag();
        rebuildingDrawer = true;
        updateSubtitlePreviewLayout();
        resultToolbar.setVisibility(activeDrawerTab == DRAWER_SUBTITLE && subtitlePage == SubtitlePage.RESULTS
                && !subtitleHits.isEmpty() ? View.VISIBLE : View.GONE);
        drawerBodyHost.removeAllViews();

        boolean searching = activeDrawerTab == DRAWER_SUBTITLE && subtitlePage != SubtitlePage.TRACKS;
        boolean toResults = subtitlePage == SubtitlePage.LANGUAGES || subtitlePage == SubtitlePage.DOWNLOADING
                || subtitlePage == SubtitlePage.DOWNLOAD_ERROR;
        drawerBackHint.setText(searching ? (toResults ? "返回搜索结果" : "返回字幕轨道") : "按返回键关闭");
        String statePrefix = player != null && player.getPlaybackState() == Player.STATE_BUFFERING
                ? "缓冲中  ·  " : (player != null && player.isPlaying() ? "▶ 播放中  ·  " : "II 已暂停  ·  ");
        String clean = parsedTitle.cleanTitle.isEmpty() ? rawTitle : parsedTitle.cleanTitle;
        tvDrawerLeftStatus.setText(statePrefix + clean
                + (parsedTitle.episodeBadge.isEmpty() ? "" : (" " + parsedTitle.episodeBadge)));
        if (tvMonolithCueDelta != null) {
            tvMonolithCueDelta.setText(String.format(Locale.US, "DELTA / 零重载偏移   %+06.3f s", subtitleOffsetMs / 1000.0));
            tvMonolithCueDelta.setVisibility(activeDrawerTab == DRAWER_SUBTITLE && !searching && activeSidecarDeck != null
                    ? View.VISIBLE : View.GONE);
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

        if (focusBody || previousTag != null) {
            View target = focusBody ? null : drawerBodyHost.findViewWithTag(previousTag);
            if (target == null) target = focusTarget != null ? focusTarget : drawerTabs[activeDrawerTab];
            if (target != null && !target.requestFocus()) {
                View deferred = target;
                deferred.post(() -> {
                    if (drawerVisible && deferred.isShown() && deferred.isAttachedToWindow()) deferred.requestFocus();
                });
            }
        }
        rebuildingDrawer = false;
    }

    private View buildDrawerSubtitles() {
        if (subtitlePage != SubtitlePage.TRACKS) return buildOnlineSubtitlePage();
        TvFocusFrame searchRow = addSubtitleAction("在线搜索字幕", "迅雷字幕库", () -> {
            if (!subtitleHits.isEmpty()) {
                subtitlePage = SubtitlePage.RESULTS;
                renderDrawerBody(true);
            } else {
                String query = TextUtils.isEmpty(parsedTitle.subtitleQuery) ? rawTitle : parsedTitle.subtitleQuery;
                launchOnlineSubtitleSearch(query, false);
            }
        });
        addSubtitleAction("自定义片名搜索", "", () -> {
            if (TextUtils.isEmpty(subtitleQuery)) {
                subtitleQuery = TextUtils.isEmpty(parsedTitle.subtitleQuery) ? rawTitle : parsedTitle.subtitleQuery;
            }
            editSubtitleQuery();
        });
        addDrawerSectionLabel("字幕轨道");

        List<EmbeddedTrackRef> embedded = collectEmbeddedTracks(C.TRACK_TYPE_TEXT);
        TvFocusFrame offRow = createDrawerOptionRow("关闭字幕", "OFF", subtitlesDisabled, () -> {
            takeSubtitleControl();
            activeEmbeddedChoice = null;
            subtitlesDisabled = true;
            rememberSubtitle(SubtitleMemory.choice(SubtitleMemory.OFF, ""));
            activeSidecarDeck = null;
            activeExternalSubIdx = -1;
            subtitleOffsetMs = 0L;
            setEmbeddedTextRendererDisabled(true);
            renderDrawerBody(false);
        });
        drawerBodyHost.addView(offRow);

        for (int i = 0; i < externalSubs.size(); i++) {
            final int sIdx = i;
            ExternalSubOption ext = externalSubs.get(i);
            boolean sel = !subtitlesDisabled && activeExternalSubIdx == i;
            String detail = ext.manualOffset != null || ext.timing.count == 0 ? ext.tag : ext.timing.label();
            TvFocusFrame r = createDrawerOptionRow(ext.label, detail, sel, true, () -> activateExternalSubtitle(sIdx, false));
            r.setTag(ext);
            drawerBodyHost.addView(r);
        }

        for (EmbeddedTrackRef emb : embedded) {
            boolean sel = !subtitlesDisabled && activeSidecarDeck == null && emb.selected;
            TvFocusFrame r = createDrawerOptionRow(emb.label, emb.detail, sel, () -> {
                selectEmbedded(emb, true);
                renderDrawerBody(false);
            });
            drawerBodyHost.addView(r);
            r.setTag(emb.group.id + "/" + emb.trackIndex);
        }

        addDrawerSectionLabel("SUBTITLE OFFSET · 字幕时间偏移");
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
        offsetPod.addView(btnMinus, offsetButtonLayout());

        TvFocusFrame btnMinusFine = createStepperPill("−0.1s", () -> adjustSubtitleOffset(-100L));
        offsetPod.addView(btnMinusFine, offsetButtonLayout());

        LinearLayout readoutCol = new LinearLayout(this);
        readoutCol.setOrientation(LinearLayout.VERTICAL);
        readoutCol.setGravity(Gravity.CENTER);
        TextView tvOffsetVal = new TextView(this);
        tvOffsetVal.setText(String.format(Locale.US, "%+.1fs", subtitleOffsetMs / 1000f));
        tvOffsetVal.setGravity(Gravity.CENTER);
        tvOffsetVal.setSingleLine();
        LumaTheme.applyTextPx(tvOffsetVal, this, 42);
        tvOffsetVal.setTypeface(theme.isMonolith() ? LumaTheme.TYPE_LIGHT : LumaTheme.TYPE_BOLD);
        LumaTheme.applyTabularNums(tvOffsetVal);
        tvOffsetVal.setTextColor(subtitleOffsetMs == 0L ? theme.textPrimary : theme.accent);
        readoutCol.addView(tvOffsetVal);

        TextView tvOffsetSub = new TextView(this);
        tvOffsetSub.setText(subtitleOffsetMs == 0L
                ? "无额外偏移"
                : (subtitleOffsetMs > 0 ? "字幕延后显示" : "字幕提前显示"));
        LumaTheme.applyTextPx(tvOffsetSub, this, 18);
        tvOffsetSub.setGravity(Gravity.CENTER);
        tvOffsetSub.setTextColor(theme.textSecondary);
        readoutCol.addView(tvOffsetSub);
        offsetPod.addView(readoutCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.8f));

        TvFocusFrame btnPlusFine = createStepperPill("+0.1s", () -> adjustSubtitleOffset(100L));
        offsetPod.addView(btnPlusFine, offsetButtonLayout());

        TvFocusFrame btnPlus = createStepperPill("+0.5s", () -> adjustSubtitleOffset(500L));
        offsetPod.addView(btnPlus, offsetButtonLayout());

        LinearLayout.LayoutParams podLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        podLp.bottomMargin = LumaTheme.px(this, 16);
        drawerBodyHost.addView(offsetPod, podLp);

        if (subtitleOffsetMs != 0L) {
            drawerBodyHost.addView(createDrawerOptionRow("重置时间偏移为 0.0s", "RESET", false, () -> {
                adjustSubtitleOffset(-subtitleOffsetMs);
            }));
        }

        // Subtitle Size & Position Quick Selector Rows
        addDrawerSectionLabel("STYLE · 字号、颜色与位置");
        String[] sizes = {"小", "标准", "大", "特大"};
        int curSz = CinemaPrefs.subtitleScaleIndex(this);
        drawerBodyHost.addView(createDrawerOptionRow("字幕字号", sizes[curSz] + " · 点击切换", false, () -> {
            CinemaPrefs.setSubtitleScaleIndex(this, (curSz + 1) % sizes.length);
            applySubtitleStylePrefs();
            renderDrawerBody(false);
        }));

        for (CinemaPrefs.SubtitleStyle style : CinemaPrefs.SubtitleStyle.values()) {
            String value = style.currentLabel(this);
            TvFocusFrame row = createDrawerOptionRow(style.title, value, false, null);
            SubtitleStyleMenu.bind(this, theme, style, drawerBodyHost, row, "", this::applySubtitleStylePrefs);
            drawerBodyHost.addView(row);
            if (style == CinemaPrefs.SubtitleStyle.POSITION) {
                TvFocusFrame gap = createDrawerOptionRow(SubtitleStyleMenu.FINE_POSITION,
                        SubtitleStyleMenu.gapLabel(this), false, true, "确定复位", null);
                SubtitleStyleMenu.bindGap(this, gap, row, "", this::applySubtitleStylePrefs);
                drawerBodyHost.addView(gap);
            }
        }

        return searchRow;
    }

    private LinearLayout.LayoutParams offsetButtonLayout() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LumaTheme.px(this, 56), 1);
        lp.leftMargin = lp.rightMargin = LumaTheme.px(this, 4);
        return lp;
    }

    private void adjustSubtitleOffset(long deltaMs) {
        takeSubtitleControl();
        subtitleOffsetMs = Math.max(-120_000L, Math.min(120_000L, subtitleOffsetMs + deltaMs));
        if (activeExternalSubIdx >= 0 && activeExternalSubIdx < externalSubs.size())
            externalSubs.get(activeExternalSubIdx).manualOffset = subtitleOffsetMs;
        renderSidecarSubtitles();
        renderDrawerBody(false);
    }

    private TvFocusFrame createStepperPill(String text, Runnable onClick) {
        TvFocusFrame btn = new TvFocusFrame(this, theme, TvFocusFrame.Style.BUTTON, theme.buttonRadiusPx);
        btn.setTag(text);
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

    private String audioStatus() {
        if (player == null) return "正在读取音轨…";
        String status = AudioTracks.status(player.getCurrentTracks());
        return status.isEmpty() ? "已选择音轨" : status;
    }

    private View buildDrawerAudio() {
        addDrawerSectionLabel("AUDIO TRACKS · 音轨选择");
        List<EmbeddedTrackRef> audios = collectEmbeddedTracks(C.TRACK_TYPE_AUDIO);
        if (audios.isEmpty()) {
            addDrawerInfoNote(audioStatus());
            return null;
        }
        View focus = null;
        for (EmbeddedTrackRef a : audios) {
            if (!a.supported && !a.selected) {
                addDrawerInfoNote(a.label + (a.detail.isEmpty() ? "" : " · " + a.detail) + " · 当前设备不支持");
                continue;
            }
            TvFocusFrame r = createDrawerOptionRow(a.label, a.detail, a.selected, () -> {
                if (player == null) return;
                nativeAudioOverride = null;
                rememberedAudio = AudioTracks.remember(a.group, a.trackIndex);
                if (!audioFileKey.isEmpty()) getSharedPreferences("audio-tracks", MODE_PRIVATE).edit()
                        .putString(audioFileKey, rememberedAudio.toString()).apply();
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
        if (player != null && !castMode && !audioFileKey.isEmpty()
                && AudioTracks.selectedTrueHd(player.getCurrentTracks()) != null) {
            addDrawerSectionLabel("本文件的声音输出");
            TvFocusFrame compatibility = TvPreferenceRow.toggle(this, theme, "TrueHD 兼容模式",
                    "反复断音时可开启。保留原音轨，改由本机解码为 PCM，不再传送 Atmos。", trueHdPcm,
                    (button, checked) -> {
                        if (player == null || checked == trueHdPcm) return;
                        TrackSelectionOverride keep = AudioTracks.selectedTrueHd(player.getCurrentTracks());
                        if (keep == null) return;
                        rememberTrueHdPcm(checked);
                        if (pcmOnlyPlayer) {
                            TvNotice.show(this, "倍速播放已使用 PCM，设置将在恢复原速后生效");
                            return;
                        }
                        pendingStartPositionMs = Math.max(0, player.getCurrentPosition());
                        startExoPlayerWithCurrentUri(keep);
                    });
            drawerBodyHost.addView(compatibility);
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
        TvFocusFrame parRow = TvPreferenceRow.toggle(this, theme, "多连接并行预读",
                "支持 HTTP Range 的视频使用 6 线程预读和 32 MB 缓存", parallelStream,
                (button, checked) -> {
                    parallelStream = checked;
                    CinemaPrefs.setParallelEnabled(this, checked);
                    if (player != null) pendingStartPositionMs = player.getCurrentPosition();
                    startExoPlayerWithCurrentUri();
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
            String label = speedLabel(sp);
            TvFocusFrame r = createDrawerOptionRow(
                    label + (Math.abs(sp - 1.0f) < 0.01f ? "  （标准原速）" : ""),
                    sel ? "当前" : "",
                    sel,
                    () -> {
                        boolean fromShortcut = drawerOpener == btnSpeedShortcut;
                        applyPlaybackSpeed(sp);
                        if (fromShortcut) returnToDrawerOpener();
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
        TvFocusFrame autoRow = TvPreferenceRow.toggle(this, theme, "自动连播下一集",
                "本集结束后继续播放", autoNext, (button, checked) -> CinemaPrefs.setAutoPlayNext(this, checked));
        drawerBodyHost.addView(autoRow);
        if (focus == null) focus = autoRow;

        long bps = LumaPlayerFactory.currentBytesPerSecond();
        addDrawerInfoNote(
                "视频规格：" + (liveVideoSpec.isEmpty() ? "解析中" : liveVideoSpec)
                        + "\n音频规格：" + (liveAudioSpec.isEmpty() ? audioStatus() : liveAudioSpec)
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
        return createDrawerOptionRow(title, tag, selected, false, onClick);
    }

    private TvFocusFrame createDrawerOptionRow(String title, String tag, boolean selected, boolean stacked, Runnable onClick) {
        return createDrawerOptionRow(title, tag, selected, stacked, "", onClick);
    }

    private TvFocusFrame createDrawerOptionRow(String title, String tag, boolean selected, boolean stacked,
            String trailing, Runnable onClick) {
        TvFocusFrame row = new TvFocusFrame(this, theme, TvFocusFrame.Style.ROW,
                theme.isAurora() ? 20 : theme.cardRadiusPx);
        row.setTag(title);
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

        LinearLayout labels = inner;
        if (stacked) {
            labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            inner.addView(labels, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        TextView tvT = new TextView(this);
        tvT.setText(title);
        LumaTheme.applyTextPx(tvT, this, 24);
        tvT.setTypeface(selected ? LumaTheme.TYPE_BOLD : LumaTheme.TYPE_MEDIUM);
        tvT.setMaxLines(stacked ? 3 : 1);
        tvT.setEllipsize(stacked ? TextUtils.TruncateAt.END : TextUtils.TruncateAt.MIDDLE);
        row.bindText(tvT, theme.textPrimary);
        if (stacked) labels.addView(tvT);
        else labels.addView(tvT, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (!TextUtils.isEmpty(tag)) {
            TextView tvTag = new TextView(this);
            tvTag.setTag(SubtitleStyleMenu.VALUE_LABEL);
            tvTag.setText(tag);
            if (!trailing.isEmpty()) {
                tvTag.setMaxLines(3);
                tvTag.setEllipsize(TextUtils.TruncateAt.END);
            }
            LumaTheme.applyTextPx(tvTag, this, 19);
            tvTag.setTypeface(LumaTheme.TYPE_MEDIUM);
            tvTag.setPadding(stacked ? 0 : LumaTheme.px(this, 14), stacked ? LumaTheme.px(this, 5) : 0, 0, 0);
            row.bindText(tvTag, theme.textSecondary);
            labels.addView(tvTag);
        }

        if (!trailing.isEmpty()) {
            TextView ordinal = new TextView(this);
            ordinal.setText(trailing);
            LumaTheme.applyTextPx(ordinal, this, 18);
            LumaTheme.applyTabularNums(ordinal);
            ordinal.setGravity(Gravity.END);
            ordinal.setPadding(LumaTheme.px(this, 12), 0, 0, 0);
            row.bindText(ordinal, theme.textSecondary);
            inner.addView(ordinal);
        }

        row.addView(inner);
        if (onClick != null) row.setOnClickListener(v -> onClick.run());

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
        updateSubtitlePreviewLayout();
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
        updateSubtitlePreviewLayout();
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
        } else if (player.getPlayWhenReady()) {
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
        btnPlayPause.setContentDescription(playing ? "暂停" : "播放");
        // The triangle's centroid is 11.2 in a 24-unit glyph; the pause bars are centered.
        ivPlayPause.setTranslationX(playing ? 0f : ivPlayPause.getLayoutParams().width * (0.8f / 24f));
        playPauseDrawable = LumaIcons.get(playing ? LumaIcons.PAUSE : LumaIcons.PLAY, theme.textPrimary);
        ivPlayPause.setImageDrawable(playPauseDrawable);
        btnPlayPause.bindIcon(ivPlayPause, playPauseDrawable, theme.textPrimary);
    }

    private void showLoadingOverlay(String msg) {
        if (loadingOverlay == null) return;
        quickSeekPill.dismiss();
        btnRetry.setVisibility(View.GONE);
        tvLoadingStatus.setText(msg);
        loadingOverlay.setVisibility(View.VISIBLE);
    }

    private void hideLoadingOverlay() {
        if (loadingOverlay != null) loadingOverlay.setVisibility(View.GONE);
    }

    private static String playbackErrorText(PlaybackException error) {
        Pattern httpCode = Pattern.compile("\\bHTTP\\s+(\\d{3})\\b");
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpDataSource.InvalidResponseCodeException) {
                return "视频服务器返回 HTTP " + ((HttpDataSource.InvalidResponseCodeException) cause).responseCode;
            }
            String message = cause.getMessage();
            if (message != null) {
                Matcher match = httpCode.matcher(message);
                if (match.find()) return "视频服务器返回 HTTP " + match.group(1);
            }
        }
        return "无法播放此视频（" + error.getErrorCodeName() + "）";
    }

    private void showPlaybackError(String message) {
        if (drawerVisible) closeSettingsDrawer();
        hideOsd();
        LumaApp.MAIN.removeCallbacks(commitQuickSeekTask);
        pendingQuickSeekTargetMs = -1L;
        LumaApp.MAIN.removeCallbacks(showBuffering);
        quickSeekPill.dismiss();
        tvLoadingStatus.setText(message + "\n按返回键退出播放");
        loadingOverlay.setVisibility(View.VISIBLE);
        btnRetry.setVisibility(View.VISIBLE);
        btnRetry.requestFocus();
    }

    private void onPeriodicUiUpdate() {
        long now = System.currentTimeMillis();
        long bps = LumaPlayerFactory.currentBytesPerSecond();

        if (loadingOverlay != null && loadingOverlay.getVisibility() == View.VISIBLE
                && btnRetry.getVisibility() != View.VISIBLE && bps > 0) {
            tvLoadingStatus.setText("正在缓冲   ·   " + CoreBridge.formatSpeed(bps));
        }

        if (player == null) return;
        long pos = Math.max(0L, player.getCurrentPosition());
        if (player.getPlaybackState() == Player.STATE_READY) pendingStartPositionMs = pos;
        long buf = Math.max(pos, player.getBufferedPosition());
        long dur = Math.max(0L, player.getDuration());

        // Periodic 10-second encrypted WatchHistory checkpoint
        sampleWatchArtwork(false);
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
            String speed = CoreBridge.formatSpeed(bps);
            if (!TextUtils.equals(tvOsdSpeedHud.getText(), speed)) tvOsdSpeedHud.setText(speed);
            tvOsdSpeedHud.setContentDescription("下载速度 " + speed);
        } else {
            tvOsdSpeedHud.setVisibility(View.GONE);
        }

        tvTimeCurrent.setText(CoreBridge.formatTime(pos));
        if (theme.isMonolith()) {
            long rem = Math.max(0L, dur - pos);
            tvTimeTotal.setText("/ " + CoreBridge.formatTime(dur) + "   剩余 " + CoreBridge.formatTime(rem));
            List<String> details = new ArrayList<>(3);
            if (!liveVideoSpec.isEmpty()) details.add("视频  " + liveVideoSpec);
            if (!liveAudioSpec.isEmpty()) details.add("音频  " + liveAudioSpec);
            if (subtitlesDisabled) details.add("字幕已关闭");
            else if (activeSidecarDeck != null) details.add(subtitleOffsetMs == 0 ? "外挂字幕"
                    : String.format(Locale.US, "外挂字幕  %+.1fs", subtitleOffsetMs / 1000f));
            else if (player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_TEXT)) details.add("内嵌字幕");
            osdMediaDetails.setText(TextUtils.join("     ·     ", details));
        } else {
            tvTimeTotal.setText(" / " + CoreBridge.formatTime(dur));
        }
    }

    private void triggerQuickSeek(int direction) {
        if (player == null) return;
        long dur = player.getDuration();
        if (dur <= 0L || !player.isCurrentMediaItemSeekable()) return;

        int stepSec = CinemaPrefs.seekStepSec(this);
        long cur = player.getCurrentPosition();
        if (pendingQuickSeekTargetMs < 0L) quickSeekOrigin = cur;
        long base = pendingQuickSeekTargetMs >= 0L ? pendingQuickSeekTargetMs : cur;
        pendingQuickSeekTargetMs = Math.max(0L, Math.min(dur, base + direction * stepSec * 1000L));

        hideLoadingOverlay();
        quickSeekPill.preview(quickSeekOrigin, pendingQuickSeekTargetMs, dur);
        if (osdVisible) {
            seekBar.updateTimeline(pendingQuickSeekTargetMs, player.getBufferedPosition(), dur);
            bumpOsdTimeout();
        }

        LumaApp.MAIN.removeCallbacks(commitQuickSeekTask);
        LumaApp.MAIN.postDelayed(commitQuickSeekTask, 320L);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {

        if (btnRetry != null && btnRetry.isShown()
                && event.getKeyCode() != KeyEvent.KEYCODE_MEDIA_NEXT
                && event.getKeyCode() != KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) finish();
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (osdVisible) bumpOsdTimeout();

            int keyCode = event.getKeyCode();
            // Global media hardware keys on TV remotes
            if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                togglePlayPause();
                showOsd(false);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY && player != null) {
                if (!player.getPlayWhenReady() || player.getPlaybackState() == Player.STATE_ENDED) togglePlayPause();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE && player != null) {
                player.pause();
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
                if (resultToolbar.isShown()) {
                    View focused = getCurrentFocus();
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && focused != null && focused.getTag() instanceof SubtitleSearch.Hit) {
                        (resultFilter.isShown() ? resultFilter : resultEdit).requestFocus();
                        return true;
                    }
                    if ((focused == resultFilter || focused == resultEdit) && (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                            || (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && (focused == resultFilter || !resultFilter.isShown())))) {
                        View current = drawerBodyHost.findViewWithTag(subtitleHits.get(selectedHit));
                        if (current != null) current.requestFocus();
                        return true;
                    }
                }
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.getRepeatCount() != 0) return true;
                    if (activeDrawerTab == DRAWER_SUBTITLE && subtitlePage != SubtitlePage.TRACKS) {
                        returnFromSubtitlePage();
                    } else {
                        returnToDrawerOpener();
                    }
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
                    triggerQuickSeek(-1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    triggerQuickSeek(1);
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
        if (player != null) {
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

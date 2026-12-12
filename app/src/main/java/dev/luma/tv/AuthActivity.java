package dev.luma.tv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import dev.luma.tv.drive.QuarkDrive;
import dev.luma.tv.drive.XunleiAuth;
import dev.luma.tv.ui.AuroraBackdropView;
import dev.luma.tv.ui.LumaIcons;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.ThemedQrView;
import dev.luma.tv.ui.TvDialogs;
import dev.luma.tv.ui.TvFocusFrame;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * High-fidelity Cloud Drive Authentication Screen (Screen 5 across Obsidian, Monolith & Aurora):
 * - Native Xunlei OAuth2 device-code QR login + optional username/password login.
 * - Native Quark CAS QR login with automatic service_ticket -> __puus exchange.
 * - Live 3-step visual progress, expiration countdown, and one-key refresh.
 */
public final class AuthActivity extends Activity {
    public static final String EXTRA_DRIVE = "driveId";
    public static final String EXTRA_OPEN_ON_SUCCESS = "openBrowserOnSuccess";
    static final String EXTRA_REAUTHORIZE = "reauthorize";

    private LumaTheme theme;
    private String activeDrive = CoreBridge.DRIVE_QUARK;
    private boolean openBrowserOnSuccess = true;
    private boolean reauthorize;

    private final AtomicInteger pollGeneration = new AtomicInteger(0);
    private volatile boolean active = false;
    private long qrExpiresAtMs = 0L;
    private String currentUserCode = "";

    private AuroraBackdropView backdrop;
    private ThemedQrView qrView;
    private TextView tvClock;
    private TextView tvTitle;
    private TextView tvSubtitle;
    private TextView tvStatusHeadline;
    private TextView tvStatusSub;
    private TextView tvCountdown;
    private TextView tvDeviceCode;
    private TextView[] stepBadges = new TextView[3];
    private TextView[] stepTitles = new TextView[3];
    private TvFocusFrame tabXunlei;
    private TvFocusFrame tabQuark;
    private TvFocusFrame btnPassword;
    private TvFocusFrame btnEnterDrive;
    private TvFocusFrame btnLogout;

    private final Runnable clockAndCountdownTick = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            updateClockAndCountdown();
            LumaApp.MAIN.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LumaTheme.configureWindow(this);
        String req = getIntent().getStringExtra(EXTRA_DRIVE);
        if (CoreBridge.DRIVE_XUNLEI.equals(req) || CoreBridge.DRIVE_QUARK.equals(req)) {
            activeDrive = req;
        }
        openBrowserOnSuccess = getIntent().getBooleanExtra(EXTRA_OPEN_ON_SUCCESS, true);
        reauthorize = getIntent().getBooleanExtra(EXTRA_REAUTHORIZE, false);
        rebuildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        LumaTheme.configureWindow(this);
        active = true;
        LumaApp.MAIN.removeCallbacks(clockAndCountdownTick);
        LumaApp.MAIN.post(clockAndCountdownTick);
        startQrSession();
    }

    @Override
    protected void onPause() {
        active = false;
        pollGeneration.incrementAndGet();
        LumaApp.MAIN.removeCallbacks(clockAndCountdownTick);
        super.onPause();
    }

    private void rebuildUi() {
        theme = LumaTheme.resolve(this);
        FrameLayout root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        backdrop = new AuroraBackdropView(this, theme);
        backdrop.transitionToSeed(isXunlei() ? "远岸" : "深空回响");
        root.addView(backdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int padX = LumaTheme.px(this, 96);
        int padY = LumaTheme.px(this, 54);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setClipChildren(false);
        page.setClipToPadding(false);
        page.setPadding(padX, padY, padX, padY);

        // 1. Top Header Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setClipChildren(false);

        ImageView brandIcon = new ImageView(this);
        int bIcon = theme.isMonolith()
                ? LumaIcons.BRAND_MONOLITH
                : (theme.isAurora() ? LumaIcons.BRAND_AURORA : LumaIcons.BRAND_OBSIDIAN);
        brandIcon.setImageDrawable(LumaIcons.get(bIcon, theme.textPrimary));
        int bSz = LumaTheme.px(this, 40);
        topBar.addView(brandIcon, new LinearLayout.LayoutParams(bSz, bSz));

        TextView brandText = new TextView(this);
        brandText.setText(theme.isMonolith() ? "  LUMA  流光" : "  流光 Luma");
        LumaTheme.applyTextPx(brandText, this, 30);
        brandText.setTypeface(LumaTheme.TYPE_BOLD);
        brandText.setTextColor(theme.textPrimary);
        if (theme.isAurora()) theme.applyAuroraGradientText(brandText);
        topBar.addView(brandText);

        View spacer = new View(this);
        topBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TvFocusFrame btnBack = createActionPill("返回", LumaIcons.BACK, false);
        btnBack.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 56));
        backLp.rightMargin = LumaTheme.px(this, 24);
        topBar.addView(btnBack, backLp);

        tvClock = new TextView(this);
        LumaTheme.applyTextPx(tvClock, this, 34);
        tvClock.setTypeface(theme.isMonolith() ? LumaTheme.TYPE_LIGHT : LumaTheme.TYPE_MEDIUM);
        LumaTheme.applyTabularNums(tvClock);
        tvClock.setTextColor(theme.textPrimary);
        topBar.addView(tvClock);

        page.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2. Main 2-Column Content
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setGravity(Gravity.CENTER_VERTICAL);
        body.setClipChildren(false);
        body.setClipToPadding(false);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        bodyLp.topMargin = LumaTheme.px(this, 28);

        // ---- Left Column: Provider switcher, Headline, 3-step visual flow, Actions ----
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setClipChildren(false);
        left.setClipToPadding(false);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.12f);
        leftLp.rightMargin = LumaTheme.px(this, 64);

        TextView kicker = new TextView(this);
        kicker.setText(theme.isMonolith() ? "CONNECT / 连接云端影视库 / AES-GCM VAULT" : "CONNECT CLOUD · 添加云端影视库");
        LumaTheme.applyTextPx(kicker, this, 21);
        kicker.setTypeface(LumaTheme.TYPE_MEDIUM);
        kicker.setLetterSpacing(0.16f);
        kicker.setTextColor(theme.isMonolith() ? theme.accent : theme.textTertiary);
        left.addView(kicker);

        tvTitle = new TextView(this);
        LumaTheme.applyTextPx(tvTitle, this, 74);
        tvTitle.setTypeface(LumaTheme.TYPE_BOLD);
        tvTitle.setTextColor(theme.textPrimary);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = LumaTheme.px(this, 10);
        left.addView(tvTitle, titleLp);

        tvSubtitle = new TextView(this);
        LumaTheme.applyTextPx(tvSubtitle, this, 25);
        tvSubtitle.setTypeface(LumaTheme.TYPE_REGULAR);
        tvSubtitle.setTextColor(theme.textSecondary);
        tvSubtitle.setLineSpacing(LumaTheme.pxf(this, 8f), 1f);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = LumaTheme.px(this, 14);
        left.addView(tvSubtitle, subLp);

        // Provider Switcher Row (Xunlei vs Quark)
        LinearLayout providerRow = new LinearLayout(this);
        providerRow.setOrientation(LinearLayout.HORIZONTAL);
        providerRow.setClipChildren(false);
        providerRow.setClipToPadding(false);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.topMargin = LumaTheme.px(this, 28);

        tabXunlei = createActionPill("迅雷云盘", LumaIcons.XUNLEI, false);
        tabXunlei.setOnClickListener(v -> switchDrive(CoreBridge.DRIVE_XUNLEI));
        LinearLayout.LayoutParams t1Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 68));
        t1Lp.rightMargin = LumaTheme.px(this, 16);
        providerRow.addView(tabXunlei, t1Lp);

        tabQuark = createActionPill("夸克网盘", LumaIcons.QUARK, false);
        tabQuark.setOnClickListener(v -> switchDrive(CoreBridge.DRIVE_QUARK));
        providerRow.addView(tabQuark, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 68)));

        left.addView(providerRow, prLp);

        // 3-Step Visual Guide
        LinearLayout stepsBox = new LinearLayout(this);
        stepsBox.setOrientation(theme.isMonolith() ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sbLp.topMargin = LumaTheme.px(this, 34);

        for (int i = 0; i < 3; i++) {
            LinearLayout stepItem = new LinearLayout(this);
            stepItem.setOrientation(theme.isMonolith() ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            stepItem.setGravity(theme.isMonolith() ? Gravity.START : Gravity.CENTER_VERTICAL);

            TextView badge = new TextView(this);
            stepBadges[i] = badge;
            if (theme.isMonolith()) {
                badge.setText(String.format(Locale.US, "0%d", i + 1));
                LumaTheme.applyTextPx(badge, this, 48);
                badge.setTypeface(LumaTheme.TYPE_LIGHT);
                LumaTheme.applyTabularNums(badge);
                badge.setTextColor(theme.textTertiary);
                stepItem.addView(badge);
            } else {
                badge.setText(Integer.toString(i + 1));
                LumaTheme.applyTextPx(badge, this, 22);
                badge.setTypeface(LumaTheme.TYPE_BOLD);
                badge.setGravity(Gravity.CENTER);
                int bsz = LumaTheme.px(this, 42);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(bsz, bsz);
                blp.rightMargin = LumaTheme.px(this, 18);
                stepItem.addView(badge, blp);
            }

            TextView stTitle = new TextView(this);
            stepTitles[i] = stTitle;
            LumaTheme.applyTextPx(stTitle, this, 25);
            stTitle.setTypeface(LumaTheme.TYPE_MEDIUM);
            stTitle.setTextColor(theme.textSecondary);
            stepItem.addView(stTitle);

            if (theme.isMonolith()) {
                stepItem.setPadding(0, LumaTheme.px(this, 12), LumaTheme.px(this, 24), 0);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                stepsBox.addView(stepItem, ilp);
            } else {
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ilp.bottomMargin = LumaTheme.px(this, 18);
                stepsBox.addView(stepItem, ilp);
            }
        }
        left.addView(stepsBox, sbLp);

        // Bottom Action Buttons (Refresh QR, Password Login, Open Catalog if logged in, Logout)
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setClipChildren(false);
        actions.setClipToPadding(false);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.topMargin = LumaTheme.px(this, 24);

        TvFocusFrame btnRefresh = createActionPill("刷新二维码", LumaIcons.REFRESH, false);
        btnRefresh.setOnClickListener(v -> startQrSession());
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 64));
        rlp.rightMargin = LumaTheme.px(this, 14);
        actions.addView(btnRefresh, rlp);

        btnPassword = createActionPill("账号密码登录", LumaIcons.LOCK, false);
        btnPassword.setOnClickListener(v -> promptXunleiPasswordLogin());
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 64));
        plp.rightMargin = LumaTheme.px(this, 14);
        actions.addView(btnPassword, plp);

        btnEnterDrive = createActionPill("进入网盘目录", LumaIcons.FOLDER, true);
        btnEnterDrive.setOnClickListener(v -> openDriveBrowserAndFinish());
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 64));
        elp.rightMargin = LumaTheme.px(this, 14);
        actions.addView(btnEnterDrive, elp);

        btnLogout = createActionPill("退出账号", LumaIcons.TRASH, false);
        btnLogout.setOnClickListener(v -> logoutCurrentDrive());
        actions.addView(btnLogout, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 64)));

        left.addView(actions, actLp);
        body.addView(left, leftLp);

        // ---- Right Column: QR Card + Live Status Pod + Countdown ----
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setGravity(Gravity.CENTER_HORIZONTAL);
        right.setClipChildren(false);
        if (theme.isAurora()) {
            int rPad = LumaTheme.px(this, 36);
            right.setPadding(rPad, rPad, rPad, rPad);
            right.setBackground(theme.makeGlassCard(this, 0x22161A36, 0x38818CF8, 34));
        }
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(
                LumaTheme.px(this, 600), ViewGroup.LayoutParams.WRAP_CONTENT);

        qrView = new ThemedQrView(this, theme);
        int qrPx = LumaTheme.px(this, 460);
        right.addView(qrView, new LinearLayout.LayoutParams(qrPx, qrPx));

        // Status Card below QR
        LinearLayout statusPod = new LinearLayout(this);
        statusPod.setOrientation(LinearLayout.VERTICAL);
        int sPadH = LumaTheme.px(this, 26);
        int sPadV = LumaTheme.px(this, 18);
        statusPod.setPadding(sPadH, sPadV, sPadH, sPadV);
        statusPod.setBackground(theme.makeGlassCard(
                this,
                theme.isMonolith() ? 0xFF171715 : 0x1EFFFFFF,
                theme.surfaceBorder,
                theme.isAurora() ? 999 : theme.cardRadiusPx));
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.topMargin = LumaTheme.px(this, 24);

        tvStatusHeadline = new TextView(this);
        LumaTheme.applyTextPx(tvStatusHeadline, this, 25);
        tvStatusHeadline.setTypeface(LumaTheme.TYPE_BOLD);
        tvStatusHeadline.setTextColor(theme.textPrimary);
        tvStatusHeadline.setGravity(Gravity.CENTER);
        statusPod.addView(tvStatusHeadline);

        tvStatusSub = new TextView(this);
        LumaTheme.applyTextPx(tvStatusSub, this, 21);
        tvStatusSub.setTypeface(LumaTheme.TYPE_REGULAR);
        tvStatusSub.setTextColor(theme.textSecondary);
        tvStatusSub.setGravity(Gravity.CENTER);
        tvStatusSub.setPadding(0, LumaTheme.px(this, 4), 0, 0);
        statusPod.addView(tvStatusSub);

        right.addView(statusPod, spLp);

        // Countdown & Device Code Footer
        LinearLayout metaRow = new LinearLayout(this);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mrLp.topMargin = LumaTheme.px(this, 14);

        tvDeviceCode = new TextView(this);
        LumaTheme.applyTextPx(tvDeviceCode, this, 21);
        tvDeviceCode.setTypeface(LumaTheme.TYPE_MONO);
        tvDeviceCode.setTextColor(theme.textTertiary);
        metaRow.addView(tvDeviceCode);

        tvCountdown = new TextView(this);
        LumaTheme.applyTextPx(tvCountdown, this, 21);
        tvCountdown.setTypeface(LumaTheme.TYPE_MEDIUM);
        LumaTheme.applyTabularNums(tvCountdown);
        tvCountdown.setTextColor(theme.textTertiary);
        tvCountdown.setPadding(LumaTheme.px(this, 18), 0, 0, 0);
        metaRow.addView(tvCountdown);

        right.addView(metaRow, mrLp);
        body.addView(right, rightLp);
        page.addView(body, bodyLp);

        root.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        syncProviderLabels();
        updateClockAndCountdown();
        (isXunlei() ? tabXunlei : tabQuark).post(() -> (isXunlei() ? tabXunlei : tabQuark).requestFocus());
    }

    private TvFocusFrame createActionPill(String label, int iconId, boolean primary) {
        TvFocusFrame btn = new TvFocusFrame(this, theme, TvFocusFrame.Style.BUTTON, theme.buttonRadiusPx);
        btn.setPrimaryAction(primary);
        btn.setSurfaceColors(primary ? 0x28FFFFFF : theme.surface, theme.surfaceBorder);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(LumaTheme.px(this, 24), 0, LumaTheme.px(this, 26), 0);

        ImageView iv = new ImageView(this);
        LumaIcons.IconDrawable ic = LumaIcons.get(iconId, theme.textPrimary);
        iv.setImageDrawable(ic);
        btn.bindIcon(iv, ic, theme.textPrimary);
        int isz = LumaTheme.px(this, 26);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(isz, isz);
        ilp.rightMargin = LumaTheme.px(this, 12);
        row.addView(iv, ilp);

        TextView tv = new TextView(this);
        tv.setText(label);
        LumaTheme.applyTextPx(tv, this, 24);
        tv.setTypeface(LumaTheme.TYPE_BOLD);
        btn.bindText(tv, theme.textPrimary);
        row.addView(tv);

        btn.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        return btn;
    }

    private boolean isXunlei() {
        return CoreBridge.DRIVE_XUNLEI.equals(activeDrive);
    }

    private void switchDrive(String nextDrive) {
        if (nextDrive.equals(activeDrive)) {
            startQrSession();
            return;
        }
        activeDrive = nextDrive;
        backdrop.transitionToSeed(isXunlei() ? "远岸" : "深空回响");
        syncProviderLabels();
        startQrSession();
    }

    private void syncProviderLabels() {
        boolean xl = isXunlei();
        tabXunlei.setSelectedState(xl);
        tabQuark.setSelectedState(!xl);
        tabXunlei.setVisibility(reauthorize && !xl ? View.GONE : View.VISIBLE);
        tabQuark.setVisibility(reauthorize && xl ? View.GONE : View.VISIBLE);
        qrView.setCenterIcon(xl ? LumaIcons.XUNLEI : LumaIcons.QUARK);

        tvTitle.setText(xl ? "连接迅雷云盘" : "连接夸克网盘");
        boolean hasSession;
        String nick = "";
        if (xl) {
            XunleiAuth.Session s = XunleiAuth.loadSession(this);
            hasSession = s != null;
            if (s != null) nick = TextUtils.isEmpty(s.displayName) ? s.userId : s.displayName;
        } else {
            QuarkDrive.Session s = QuarkDrive.loadSession(this);
            hasSession = s != null;
            if (s != null) nick = s.displayName;
        }

        if (reauthorize) {
            tvSubtitle.setText("请重新扫码登录。成功后将返回上一页并同步影视库。");
        } else if (hasSession) {
            tvSubtitle.setText("当前已登录账号：" + (TextUtils.isEmpty(nick) ? "已授权用户" : nick)
                    + "。你可以直接进入网盘目录，或重新扫码切换账号。");
        } else {
            tvSubtitle.setText(xl
                    ? "扫码登录后即可浏览迅雷云盘，支持原画直链与多清晰度版本切换。账号凭据仅加密保存在本机。"
                    : "扫码登录后即可浏览夸克网盘目录，以原画直链 + 6 线程并行高速播放 4K 影片。");
        }

        String appName = xl ? "手机迅雷 App" : "手机夸克 App";
        stepTitles[0].setText("打开" + appName + " · 点击右上角「扫一扫」");
        stepTitles[1].setText("将相机对准右侧电视二维码");
        stepTitles[2].setText("在手机上点击「确认登录」");

        btnPassword.setVisibility(xl ? View.VISIBLE : View.GONE);
        btnEnterDrive.setVisibility(hasSession && !reauthorize ? View.VISIBLE : View.GONE);
        btnLogout.setVisibility(hasSession ? View.VISIBLE : View.GONE);
        setStepVisualState(1);
    }

    private void setStepVisualState(int currentStep1To3) {
        for (int i = 0; i < 3; i++) {
            boolean done = (i + 1) < currentStep1To3;
            boolean cur = (i + 1) == currentStep1To3;
            TextView b = stepBadges[i];
            if (theme.isMonolith()) {
                b.setTextColor(cur ? theme.accent : (done ? theme.textPrimary : theme.textTertiary));
            } else {
                GradientDrawable gd = new GradientDrawable();
                gd.setCornerRadius(LumaTheme.pxf(this, 999));
                if (done || cur) {
                    gd.setColor(theme.isAurora() ? 0x66818CF8 : 0xFFFFFFFF);
                    b.setTextColor(theme.isAurora() ? 0xFFFFFFFF : 0xFF09090B);
                } else {
                    gd.setColor(0x18FFFFFF);
                    gd.setStroke(Math.max(1, LumaTheme.px(this, 1.2f)), theme.surfaceBorder);
                    b.setTextColor(theme.textTertiary);
                }
                b.setBackground(gd);
                b.setText(done ? "✓" : Integer.toString(i + 1));
            }
            stepTitles[i].setTextColor(cur ? theme.textPrimary : (done ? theme.textSecondary : theme.textTertiary));
        }
    }

    private void startQrSession() {
        final int gen = pollGeneration.incrementAndGet();
        final String drive = activeDrive;
        qrExpiresAtMs = 0L;
        currentUserCode = "";
        qrView.setQrContent(null);
        tvDeviceCode.setText("");
        tvStatusHeadline.setText("正在获取安全登录二维码…");
        tvStatusSub.setText(CoreBridge.DRIVE_XUNLEI.equals(drive) ? "正在连接迅雷授权中心" : "正在连接夸克 CAS 授权中心");
        setStepVisualState(1);

        LumaApp.runIo(() -> {
            if (CoreBridge.DRIVE_XUNLEI.equals(drive)) {
                runXunleiQrFlow(gen);
            } else {
                runQuarkQrFlow(gen);
            }
        });
    }

    private void runXunleiQrFlow(int gen) {
        try {
            XunleiAuth.DeviceCode dc = XunleiAuth.requestDeviceCode(getApplicationContext());
            if (gen != pollGeneration.get() || !active) return;
            LumaApp.runMain(() -> {
                if (gen != pollGeneration.get()) return;
                currentUserCode = dc.userCode == null ? "" : dc.userCode;
                qrExpiresAtMs = System.currentTimeMillis() + dc.expiresInSec * 1000L;
                qrView.setQrContent(dc.qrContent);
                tvDeviceCode.setText(currentUserCode.isEmpty() ? "" : ("CODE " + currentUserCode));
                tvStatusHeadline.setText("请使用手机迅雷 App 扫码");
                tvStatusSub.setText("打开迅雷 → 我的 / 首页右上角扫一扫");
                setStepVisualState(2);
                updateClockAndCountdown();
            });

            long sleepMs = Math.max(2000L, dc.intervalSec * 1000L);
            while (active && gen == pollGeneration.get()) {
                Thread.sleep(sleepMs);
                if (!active || gen != pollGeneration.get()) return;
                XunleiAuth.PollResult res = XunleiAuth.pollDeviceToken(getApplicationContext(), dc.deviceCode);
                if (gen != pollGeneration.get()) return;
                if (res.state == XunleiAuth.PollState.SCANNED) {
                    LumaApp.runMain(() -> {
                        if (gen != pollGeneration.get()) return;
                        tvStatusHeadline.setText("扫码成功，请在手机上点击确认");
                        tvStatusSub.setText("手机端确认后电视将自动进入云盘");
                        setStepVisualState(3);
                    });
                } else if (res.state == XunleiAuth.PollState.AUTHORIZED) {
                    LumaApp.runMain(() -> {
                        if (gen == pollGeneration.get()) onLoginSuccess(CoreBridge.DRIVE_XUNLEI);
                    });
                    return;
                } else if (res.state == XunleiAuth.PollState.EXPIRED || res.state == XunleiAuth.PollState.DENIED) {
                    String msg = TextUtils.isEmpty(res.message) ? "二维码已失效" : res.message;
                    LumaApp.runMain(() -> {
                        if (gen != pollGeneration.get()) return;
                        qrExpiresAtMs = 0L;
                        tvStatusHeadline.setText(msg);
                        tvStatusSub.setText("点击「刷新二维码」或按遥控器 OK 重新获取");
                    });
                    return;
                }
            }
        } catch (InterruptedException ignored) {
        } catch (Exception e) {
            if (gen != pollGeneration.get()) return;
            LumaApp.runMain(() -> {
                if (gen != pollGeneration.get()) return;
                tvStatusHeadline.setText("二维码获取失败");
                tvStatusSub.setText(e.getMessage() == null ? "请检查网络连接后重试" : e.getMessage());
            });
        }
    }

    private void runQuarkQrFlow(int gen) {
        try {
            QuarkDrive.QrToken qt = QuarkDrive.requestQrToken();
            if (gen != pollGeneration.get() || !active) return;
            LumaApp.runMain(() -> {
                if (gen != pollGeneration.get()) return;
                qrExpiresAtMs = System.currentTimeMillis() + 300_000L;
                qrView.setQrContent(qt.qrContent);
                tvDeviceCode.setText("QUARK CAS V1.2");
                tvStatusHeadline.setText("请使用手机夸克 App 扫码");
                tvStatusSub.setText("打开夸克 App → 首页搜索框旁扫一扫");
                setStepVisualState(2);
                updateClockAndCountdown();
            });

            while (active && gen == pollGeneration.get()) {
                Thread.sleep(2200L);
                if (!active || gen != pollGeneration.get()) return;
                QuarkDrive.PollResult res = QuarkDrive.pollQrToken(getApplicationContext(), qt.token);
                if (gen != pollGeneration.get()) return;
                if (res.state == QuarkDrive.PollState.AUTHORIZED) {
                    LumaApp.runMain(() -> {
                        if (gen == pollGeneration.get()) onLoginSuccess(CoreBridge.DRIVE_QUARK);
                    });
                    return;
                } else if (res.state == QuarkDrive.PollState.EXPIRED) {
                    LumaApp.runMain(() -> {
                        if (gen != pollGeneration.get()) return;
                        qrExpiresAtMs = 0L;
                        tvStatusHeadline.setText("二维码已过期");
                        tvStatusSub.setText("正在为你自动刷新二维码…");
                        startQrSession();
                    });
                    return;
                }
            }
        } catch (InterruptedException ignored) {
        } catch (Exception e) {
            if (gen != pollGeneration.get()) return;
            LumaApp.runMain(() -> {
                if (gen != pollGeneration.get()) return;
                tvStatusHeadline.setText("夸克二维码获取失败");
                tvStatusSub.setText(e.getMessage() == null ? "请检查网络连接后重试" : e.getMessage());
            });
        }
    }

    private void promptXunleiPasswordLogin() {
        TvDialogs.showDualInput(
                this,
                "XUNLEI ACCOUNT · 密码登录",
                "登录迅雷云盘",
                "手机号 / 邮箱 / 迅雷账号",
                "",
                "登录密码",
                "",
                true,
                "立即登录",
                (user, pass) -> {
                    if (TextUtils.isEmpty(user) || TextUtils.isEmpty(pass)) {
                        LumaTheme.toast(this, "请输入完整的账号与密码");
                        return;
                    }
                    final int gen = pollGeneration.incrementAndGet();
                    qrView.setQrContent(null);
                    qrExpiresAtMs = 0L;
                    tvDeviceCode.setText("");
                    tvStatusHeadline.setText("正在验证迅雷账号…");
                    tvStatusSub.setText("正在生成安全设备签名并换取访问令牌");
                    LumaApp.runIo(() -> {
                        try {
                            XunleiAuth.loginWithPassword(getApplicationContext(), user, pass);
                            LumaApp.runMain(() -> {
                                if (gen == pollGeneration.get()) onLoginSuccess(CoreBridge.DRIVE_XUNLEI);
                            });
                        } catch (Exception e) {
                            LumaApp.runMain(() -> {
                                if (gen != pollGeneration.get()) return;
                                String err = e.getMessage() == null ? "登录失败" : e.getMessage();
                                tvStatusHeadline.setText("密码登录未通过");
                                tvStatusSub.setText(err);
                            });
                        }
                    });
                });
    }

    private void logoutCurrentDrive() {
        if (isXunlei()) {
            XunleiAuth.clearSession(this);
        } else {
            QuarkDrive.clearSession(this);
        }
        CloudLogin.connected(activeDrive);
        syncProviderLabels();
        startQrSession();
    }

    private void onLoginSuccess(String driveId) {
        pollGeneration.incrementAndGet();
        setStepVisualState(4);
        CloudLogin.connected(driveId);
        PosterAutoSync.manualSync(this);
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_DRIVE, driveId));
        if (openBrowserOnSuccess) {
            openDriveBrowserAndFinish();
        } else {
            finish();
        }
    }

    private void openDriveBrowserAndFinish() {
        Intent i = new Intent(this, BrowserActivity.class);
        i.putExtra(BrowserActivity.EXTRA_MODE,
                isXunlei() ? BrowserActivity.MODE_XUNLEI : BrowserActivity.MODE_QUARK);
        i.putExtra(BrowserActivity.EXTRA_PICK_LIBRARY, getIntent().getBooleanExtra(BrowserActivity.EXTRA_PICK_LIBRARY, false));
        startActivity(i);
        finish();
    }

    private void updateClockAndCountdown() {
        if (tvClock != null) {
            tvClock.setText(new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date()));
        }
        if (tvCountdown != null) {
            if (qrExpiresAtMs > 0L) {
                long remSec = Math.max(0L, (qrExpiresAtMs - System.currentTimeMillis()) / 1000L);
                tvCountdown.setText(String.format(Locale.US, "有效期 %02d:%02d", remSec / 60L, remSec % 60L));
            } else {
                tvCountdown.setText("");
            }
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            startQrSession();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}

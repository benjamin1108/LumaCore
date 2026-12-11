package dev.luma.tv;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import dev.luma.tv.cast.CastService;
import dev.luma.tv.cast.CastSession;
import dev.luma.tv.ui.AuroraBackdropView;
import dev.luma.tv.ui.LumaIcons;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvFocusFrame;

/**
 * Dedicated DLNA / UPnP Cast Receiver Studio:
 * displays real-time SSDP/HTTP endpoint, friendly renderer name, active casting session,
 * service enable/disable toggle, and phone casting walkthrough across all 3 themes.
 */
public final class CastStudioActivity extends Activity implements CastSession.Listener {
    private LumaTheme theme;
    private TextView tvStatusBadge;
    private TextView tvDeviceName;
    private TextView tvEndpoint;
    private TextView tvSessionInfo;
    private TextView tvToggleLabel;
    private TvFocusFrame btnResumeCast;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LumaTheme.configureWindow(this);
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        LumaTheme.configureWindow(this);
        CastService.start(this);
        CastSession.get().addListener(this);
        refreshSnapshot();
    }

    @Override
    protected void onPause() {
        CastSession.get().removeListener(this);
        super.onPause();
    }

    @Override
    public void changed() {
        refreshSnapshot();
    }

    private void buildUi() {
        theme = LumaTheme.resolve(this);
        FrameLayout root = new FrameLayout(this);

        AuroraBackdropView backdrop = new AuroraBackdropView(this, theme);
        backdrop.transitionToSeed("白鲸之歌");
        root.addView(backdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int padX = LumaTheme.px(this, 96);
        int padY = LumaTheme.px(this, 54);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setClipChildren(false);
        page.setClipToPadding(false);
        page.setPadding(padX, padY, padX, padY);

        // Top Bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setClipChildren(false);

        ImageView ic = new ImageView(this);
        ic.setImageDrawable(LumaIcons.get(LumaIcons.CAST, theme.accent));
        int isz = LumaTheme.px(this, 40);
        top.addView(ic, new LinearLayout.LayoutParams(isz, isz));

        TextView head = new TextView(this);
        head.setText("  DLNA 无线投屏接收");
        LumaTheme.applyTextPx(head, this, 32);
        head.setTypeface(LumaTheme.TYPE_BOLD);
        head.setTextColor(theme.textPrimary);
        top.addView(head);

        top.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        TvFocusFrame btnBack = makeButton("返回", LumaIcons.BACK, false, null);
        btnBack.setOnClickListener(v -> finish());
        top.addView(btnBack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 58)));
        page.addView(top);

        // Main Split Columns
        LinearLayout cols = new LinearLayout(this);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        cols.setGravity(Gravity.CENTER_VERTICAL);
        cols.setClipChildren(false);
        cols.setClipToPadding(false);
        LinearLayout.LayoutParams colsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        colsLp.topMargin = LumaTheme.px(this, 36);

        // Left: Receiver Telemetry Card
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        int cPad = LumaTheme.px(this, 44);
        card.setPadding(cPad, cPad, cPad, cPad);
        card.setBackground(theme.makeGlassCard(
                this,
                theme.isMonolith() ? 0xFF151514 : 0x1AFFFFFF,
                theme.surfaceBorder,
                theme.panelRadiusPx));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.05f);
        cardLp.rightMargin = LumaTheme.px(this, 48);

        tvStatusBadge = new TextView(this);
        LumaTheme.applyTextPx(tvStatusBadge, this, 21);
        tvStatusBadge.setTypeface(LumaTheme.TYPE_MEDIUM);
        tvStatusBadge.setLetterSpacing(0.12f);
        tvStatusBadge.setTextColor(theme.accent);
        card.addView(tvStatusBadge);

        tvDeviceName = new TextView(this);
        LumaTheme.applyTextPx(tvDeviceName, this, 52);
        tvDeviceName.setTypeface(LumaTheme.TYPE_BOLD);
        tvDeviceName.setTextColor(theme.textPrimary);
        tvDeviceName.setPadding(0, LumaTheme.px(this, 14), 0, LumaTheme.px(this, 10));
        card.addView(tvDeviceName);

        tvEndpoint = new TextView(this);
        LumaTheme.applyTextPx(tvEndpoint, this, 26);
        tvEndpoint.setTypeface(LumaTheme.TYPE_MONO);
        tvEndpoint.setTextColor(theme.textSecondary);
        card.addView(tvEndpoint);

        tvSessionInfo = new TextView(this);
        LumaTheme.applyTextPx(tvSessionInfo, this, 24);
        tvSessionInfo.setTypeface(LumaTheme.TYPE_REGULAR);
        tvSessionInfo.setMaxLines(2);
        tvSessionInfo.setEllipsize(TextUtils.TruncateAt.END);
        tvSessionInfo.setTextColor(theme.textSecondary);
        tvSessionInfo.setPadding(0, LumaTheme.px(this, 24), 0, LumaTheme.px(this, 32));
        card.addView(tvSessionInfo);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setClipChildren(false);
        actions.setClipToPadding(false);

        TextView[] holder = new TextView[1];
        TvFocusFrame btnToggle = makeButton("投屏接收：开启", LumaIcons.CAST, true, holder);
        tvToggleLabel = holder[0];
        btnToggle.setOnClickListener(v -> {
            boolean next = !CastService.enabled(this);
            CastService.setEnabled(this, next);
            refreshSnapshot();
        });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 70));
        tlp.rightMargin = LumaTheme.px(this, 16);
        actions.addView(btnToggle, tlp);

        btnResumeCast = makeButton("回到当前投屏画面", LumaIcons.PLAY, false, null);
        btnResumeCast.setOnClickListener(v -> {
            CastSession.Media m = CastSession.get().media();
            if (m != null && !TextUtils.isEmpty(m.uri)) {
                Intent i = new Intent(this, PlaybackActivity.class);
                i.setData(Uri.parse(m.uri));
                i.putExtra("cast", true);
                i.putExtra("title", TextUtils.isEmpty(m.title) ? "手机投屏影片" : m.title);
                i.putExtra("driveId", CoreBridge.DRIVE_STREAM);
                CastSession session = CastSession.get();
                long position = session.position();
                if (position > 0 && (session.duration() <= 0 || position < session.duration())) {
                    i.putExtra("positionMs", position);
                }
                startActivity(i);
            }
        });
        actions.addView(btnResumeCast, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LumaTheme.px(this, 70)));

        card.addView(actions);
        cols.addView(card, cardLp);

        // Right: 3-step Phone Cast Guide
        LinearLayout guide = new LinearLayout(this);
        guide.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.95f);

        TextView gk = new TextView(this);
        gk.setText(theme.isMonolith() ? "HOW TO CAST / 手机投屏指南" : "手机一键投屏指南");
        LumaTheme.applyTextPx(gk, this, 22);
        gk.setTypeface(LumaTheme.TYPE_MEDIUM);
        gk.setLetterSpacing(0.12f);
        gk.setTextColor(theme.textTertiary);
        gk.setPadding(0, 0, 0, LumaTheme.px(this, 22));
        guide.addView(gk);

        String[][] steps = {
            {"01", "连接同一家庭局域网", "确保手机与电视连接在同一个路由器 Wi-Fi 或有线局域网下。"},
            {"02", "点击视频右上角「TV 投屏」", "支持哔哩哔哩、爱奇艺、腾讯视频、优酷、夸克、阿里云盘、Infuse 等所有标准 DLNA 应用。"},
            {"03", "选择本机设备名即可秒播", "无需在电视端打开任何额外页面，投屏指令到达后将自动唤醒 4K 播放器并支持手机端进度与音量同步。"}
        };
        for (String[] s : steps) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            int rp = LumaTheme.px(this, 24);
            row.setPadding(rp, LumaTheme.px(this, 20), rp, LumaTheme.px(this, 20));
            row.setBackground(theme.makeGlassCard(this, theme.surface, theme.surfaceBorder, theme.cardRadiusPx));

            TextView t1 = new TextView(this);
            t1.setText(s[0] + "  " + s[1]);
            LumaTheme.applyTextPx(t1, this, 26);
            t1.setTypeface(LumaTheme.TYPE_BOLD);
            t1.setTextColor(theme.textPrimary);
            row.addView(t1);

            TextView t2 = new TextView(this);
            t2.setText(s[2]);
            LumaTheme.applyTextPx(t2, this, 22);
            t2.setTextColor(theme.textSecondary);
            t2.setPadding(0, LumaTheme.px(this, 6), 0, 0);
            row.addView(t2);

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = LumaTheme.px(this, 16);
            guide.addView(row, rlp);
        }

        cols.addView(guide, gLp);
        page.addView(cols, colsLp);
        root.addView(page);
        setContentView(root);
        btnToggle.post(btnToggle::requestFocus);
    }

    private TvFocusFrame makeButton(String text, int iconId, boolean primary, TextView[] labelOut) {
        TvFocusFrame btn = new TvFocusFrame(this, theme, TvFocusFrame.Style.BUTTON, theme.buttonRadiusPx);
        btn.setPrimaryAction(primary);
        btn.setSurfaceColors(primary ? 0x26FFFFFF : theme.surface, theme.surfaceBorder);

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.HORIZONTAL);
        inner.setGravity(Gravity.CENTER_VERTICAL);
        inner.setPadding(LumaTheme.px(this, 26), 0, LumaTheme.px(this, 28), 0);

        ImageView iv = new ImageView(this);
        LumaIcons.IconDrawable ic = LumaIcons.get(iconId, theme.textPrimary);
        iv.setImageDrawable(ic);
        btn.bindIcon(iv, ic, theme.textPrimary);
        int sz = LumaTheme.px(this, 26);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(sz, sz);
        ilp.rightMargin = LumaTheme.px(this, 12);
        inner.addView(iv, ilp);

        TextView tv = new TextView(this);
        tv.setText(text);
        LumaTheme.applyTextPx(tv, this, 25);
        tv.setTypeface(LumaTheme.TYPE_BOLD);
        btn.bindText(tv, theme.textPrimary);
        inner.addView(tv);
        if (labelOut != null && labelOut.length > 0) labelOut[0] = tv;

        btn.addView(inner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        return btn;
    }

    private void refreshSnapshot() {
        boolean en = CastService.enabled(this);
        CastSession cs = CastSession.get();
        boolean running = cs.running();
        String name = cs.deviceName();
        String addr = cs.address();
        CastSession.Media media = cs.media();

        if (!en) {
            tvStatusBadge.setText("● RECEIVER OFF · 投屏服务已关闭");
            tvStatusBadge.setTextColor(theme.textTertiary);
        } else if (!TextUtils.isEmpty(addr)) {
            tvStatusBadge.setText("● ONLINE · SSDP & UPnP 正在监听");
            tvStatusBadge.setTextColor(theme.accent);
        } else {
            tvStatusBadge.setText("● STARTING · 正在等待局域网就绪");
            tvStatusBadge.setTextColor(theme.textSecondary);
        }

        tvDeviceName.setText(TextUtils.isEmpty(name) ? "流光影院" : name);
        tvEndpoint.setText(!en
                ? "投屏监听已停用"
                : (TextUtils.isEmpty(addr) ? "正在获取局域网 IP 地址…" : ("http://" + addr + "/description.xml")));

        if (en && media != null && !TextUtils.isEmpty(media.uri) && !CastSession.NO_MEDIA.equals(cs.state())) {
            String title = TextUtils.isEmpty(media.title) ? Uri.parse(media.uri).getLastPathSegment() : media.title;
            if (TextUtils.isEmpty(title)) title = "投屏视频";
            String state = cs.state();
            String label = CastSession.PLAYING.equals(state) ? "正在播放" : CastSession.PAUSED.equals(state)
                    ? "已暂停" : CastSession.STOPPED.equals(state) ? "已停止" : "正在连接";
            tvSessionInfo.setText(label + " · " + title);
            btnResumeCast.setVisibility(View.VISIBLE);
        } else {
            tvSessionInfo.setText(running
                    ? "当前空闲，随时接受同一局域网下的手机视频投屏。"
                    : (en ? "连接局域网后可接收手机投屏。" : "开启接收后，手机可在同一局域网内找到这台电视。"));
            btnResumeCast.setVisibility(View.GONE);
        }

        if (tvToggleLabel != null) {
            tvToggleLabel.setText(en ? "关闭投屏接收" : "开启投屏接收");
        }
    }
}

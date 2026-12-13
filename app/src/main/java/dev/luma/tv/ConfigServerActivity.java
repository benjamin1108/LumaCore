package dev.luma.tv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import dev.luma.tv.drive.QuarkDrive;
import dev.luma.tv.drive.XunleiAuth;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.ThemedQrView;
import dev.luma.tv.ui.TvDialogs;
import dev.luma.tv.ui.TvPreferenceRow;
import java.util.Arrays;
import org.json.JSONObject;

/** TV authorization screen. The QR code only links to the management site. */
public final class ConfigServerActivity extends Activity {
    private LinearLayout rows;
    private LumaTheme theme;
    private TextView notice;
    private ConfigServer pending;
    private long deadline;
    private String address = "";
    private boolean busy;
    private final Runnable check = this::poll;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LumaTheme.configureWindow(this);
        theme = LumaTheme.resolve(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(theme.bgPrimary);
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(px(130), px(68), px(130), px(80));
        scroll.addView(rows);
        setContentView(scroll);
        heading();
    }

    @Override protected void onResume() {
        super.onResume();
        if (!busy && pending == null) perform("正在读取配置…", ConfigSync::status);
    }

    private boolean closed() { return isFinishing() || isDestroyed(); }
    private int px(int size) { return LumaTheme.px(this, size); }
    private TextView label(LinearLayout parent, String text, int size, int color) {
        TextView view = new TextView(this);
        LumaTheme.applyTextPx(view, this, size);
        view.setTypeface(size >= 32 ? LumaTheme.TYPE_BOLD : LumaTheme.TYPE_REGULAR);
        view.setPadding(0, 0, 0, px(20));
        view.setTextColor(color);
        view.setText(text);
        parent.addView(view, new LinearLayout.LayoutParams(-1, -2));
        return view;
    }
    private void heading() {
        rows.removeAllViews();
        label(rows, "配置服务器", 48, theme.textPrimary);
        notice = label(rows, "", 25, theme.accent);
    }
    private View row(String title, String description, String action, Runnable click) {
        View view = TvPreferenceRow.value(this, theme, title, description, action, null,
                () -> { if (!busy) click.run(); });
        rows.addView(view);
        return view;
    }

    private void render(ConfigSync.Status state) {
        if (closed()) return;
        busy = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        heading();
        notice.setText(state.message);
        View focus;
        if (state.origin.isEmpty()) {
            label(rows, "在手机上管理密钥与账号，配对后自动同步到这台电视。", 29, theme.textSecondary);
            focus = row("服务器地址", "只连接你信任的 HTTPS 服务器", "填写地址   ›", () ->
                    TvDialogs.showServerInput(this, address, (input, ignored) -> start(input)));
            label(rows, "电视不会上传已有密码或登录状态。配对码有效期为 5 分钟。", 22, theme.textTertiary);
        } else {
            label(rows, state.origin, 28, theme.textSecondary);
            focus = row("同步配置", "流光回到前台时自动检查更新，未下发的设置保留原值",
                    "立即同步", () -> perform("正在同步并验证账号…", c -> ConfigSync.sync(c, true)));
            if (state.xunlei && !XunleiAuth.hasSession(this)) cloud("迅雷", CoreBridge.DRIVE_XUNLEI);
            if (state.quark && !QuarkDrive.hasSession(this)) cloud("夸克", CoreBridge.DRIVE_QUARK);
            row("解除配对", "停止从此服务器同步，保留本机已有的密钥与账号", "断开", () ->
                    TvDialogs.showOptions(this, null, "停止同步这台电视？", Arrays.asList("取消", "解除配对"), 0,
                            i -> { if (i == 1) perform("正在解除配对…", ConfigSync::leave); }));
        }
        focus.requestFocus();
    }

    private void cloud(String service, String id) {
        row(service + "网盘", "使用手机扫码授权这台电视", "扫码连接   ›", () ->
                startActivity(new Intent(this, AuthActivity.class).putExtra(AuthActivity.EXTRA_DRIVE, id)
                        .putExtra(AuthActivity.EXTRA_OPEN_ON_SUCCESS, false).putExtra(AuthActivity.EXTRA_REAUTHORIZE, true)));
    }

    private interface Task { ConfigSync.Status run(Context app); }
    private void perform(String message, Task task) {
        busy = true;
        notice.setText(message);
        Context app = getApplicationContext();
        LumaApp.runIo(() -> {
            ConfigSync.Status result = task.run(app);
            LumaApp.runMain(() -> render(result));
        });
    }

    private void start(String input) {
        if (busy || pending != null) return;
        ConfigServer server;
        try {
            server = ConfigServer.fresh(input);
            address = server.origin;
        } catch (IllegalArgumentException e) {
            notice.setText(R.string.config_server_invalid_address);
            return;
        }
        busy = true;
        pending = server;
        notice.setText("正在连接配置服务器…");
        LumaApp.runIo(() -> {
            try {
                String code = server.pair(Build.MODEL);
                LumaApp.runMain(() -> {
                    if (closed() || pending != server) { release(server); return; }
                    challenge(server, code);
                });
            } catch (Exception ignored) {
                LumaApp.runMain(() -> {
                    if (pending == server) cancel("连接失败，请检查地址、网络或 HTTPS 证书");
                });
            }
        });
    }

    private void challenge(ConfigServer server, String code) {
        busy = false;
        deadline = SystemClock.elapsedRealtime() + 300_000;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        heading();
        notice.setText("等待手机确认   ·   配对码 5 分钟内有效");
        LinearLayout panel = new LinearLayout(this);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        panel.setPadding(0, px(34), 0, px(52));
        LinearLayout copy = new LinearLayout(this);
        copy.setOrientation(LinearLayout.VERTICAL);
        label(copy, "用手机扫码打开配置中心", 34, theme.textPrimary);
        label(copy, server.origin, 24, theme.textSecondary);
        label(copy, "核对网址后，在手机上输入配对码", 26, theme.textSecondary);
        label(copy, code.substring(0, 4) + "  " + code.substring(4), 72, theme.accent);
        panel.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        ThemedQrView qr = new ThemedQrView(this, theme);
        qr.setQrContent(server.origin);
        panel.addView(qr, new LinearLayout.LayoutParams(px(304), px(304)));
        rows.addView(panel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, -2));
        row("取消配对", "确认后会自动同步密钥并验证站点账号", "取消", () -> cancel("已取消配对")).requestFocus();
        rows.postDelayed(check, 3000);
    }

    private void poll() {
        ConfigServer server = pending;
        if (server == null || closed()) return;
        if (SystemClock.elapsedRealtime() >= deadline) { cancel("配对码已过期，请重新获取"); return; }
        LumaApp.runIo(() -> {
            try {
                JSONObject profile = server.sync(null);
                LumaApp.runMain(() -> {
                    if (closed() || pending != server) return;
                    if (profile == null) { rows.postDelayed(check, 3000); return; }
                    pending = null;
                    heading();
                    perform("已配对，正在同步并验证账号…", c -> ConfigSync.connect(c, server, profile));
                });
            } catch (ConfigServer.Unauthorized e) {
                LumaApp.runMain(() -> { if (pending == server) cancel("配对已失效，请重新获取配对码"); });
            } catch (Exception e) {
                LumaApp.runMain(() -> {
                    if (pending != server || closed()) return;
                    notice.setText("暂时无法同步，正在重试…");
                    rows.postDelayed(check, 5000);
                });
            }
        });
    }

    private void release(ConfigServer server) {
        LumaApp.runIo(() -> { try { server.leave(); } catch (Exception ignored) {} });
    }
    private void cancel(String message) {
        rows.removeCallbacks(check);
        if (pending != null) release(pending);
        pending = null;
        if (!closed()) render(new ConfigSync.Status(new JSONObject(), message));
    }
    @Override protected void onDestroy() {
        rows.removeCallbacks(check);
        if (pending != null) release(pending);
        pending = null;
        super.onDestroy();
    }
}

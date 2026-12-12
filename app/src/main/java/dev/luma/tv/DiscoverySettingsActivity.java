package dev.luma.tv;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvDialogs;
import dev.luma.tv.ui.TvPreferenceRow;
import java.io.IOException;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.concurrent.Future;
import net.membercrawler.MemberSite.Source;
import net.membercrawler.SiteHttpClient;

/** Device-local discovery accounts. Only successful verification can replace an account. */
public final class DiscoverySettingsActivity extends Activity {
    private static final String ENABLE = "开启发现";
    private final EnumMap<Source, String> masks = new EnumMap<>(Source.class);
    private LumaTheme theme;
    private LinearLayout rows;
    private TextView status;
    private Future<?> pending;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LumaTheme.configureWindow(this);
        theme = LumaTheme.resolve(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(theme.bgPrimary);
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        int inset = LumaTheme.px(this, 96);
        rows.setPadding(inset, LumaTheme.px(this, 42), inset, LumaTheme.px(this, 64));
        scroll.addView(rows);
        setContentView(scroll);
        render(ENABLE, "");
        if (SiteAccounts.configured(this, Source.JYHUI) || SiteAccounts.configured(this, Source.BUGUTV)) {
            loadMasks();
        }
    }

    private void loadMasks() {
        LumaApp.runIo(() -> {
            for (Source site : Source.values()) {
                String scope = SiteAccounts.scope(this, site);
                if (scope.isEmpty()) continue;
                try {
                    String masked = SiteAccounts.maskedName(this, site);
                    LumaApp.runMain(() -> {
                        if (isFinishing() || isDestroyed() || !scope.equals(SiteAccounts.scope(this, site))) return;
                        masks.put(site, masked);
                        View old = rows.findViewWithTag("pref:" + name(site));
                        if (old == null) return;
                        boolean focused = old.hasFocus();
                        int index = rows.indexOfChild(old);
                        rows.removeView(old);
                        View row = siteRow(site);
                        rows.addView(row, index);
                        if (focused) row.requestFocus();
                    });
                } catch (IOException ignored) {
                    // Keep management available to allow replacement or removal.
                }
            }
        });
    }

    private void render(String focused, String message) {
        rows.removeAllViews();
        label("发现与账号", 44, theme.textPrimary);
        label("选择你常用的站点。配置一次，回到「发现」就能浏览影片。", 25, theme.textSecondary);
        rows.addView(TvPreferenceRow.toggle(this, theme, ENABLE,
                "自动更新已连接站点的影片。关闭后停止更新，保留账号和转存记录。",
                SiteAccounts.enabled(this), (button, checked) -> {
                    if (pending == null) SiteAccounts.setEnabled(this, checked);
                    render(ENABLE, pending == null ? "" : "正在处理账号，请稍候…");
                }));
        for (Source site : Source.values()) rows.addView(siteRow(site));
        status = label(message, 25, theme.accent);
        label("账号与密码仅在这台设备上加密保存，用于验证身份和更新登录状态。", 21, theme.textTertiary);
        View target = rows.findViewWithTag("pref:" + focused);
        if (target != null) target.requestFocus();
    }

    private TextView label(String text, int size, int color) {
        TextView label = new TextView(this);
        label.setText(text);
        LumaTheme.applyTextPx(label, this, size);
        label.setTypeface(size > 30 ? LumaTheme.TYPE_BOLD : LumaTheme.TYPE_REGULAR);
        label.setTextColor(color);
        label.setPadding(0, LumaTheme.px(this, 12), 0, LumaTheme.px(this, 22));
        rows.addView(label, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return label;
    }

    private static String name(Source site) {
        return site == Source.JYHUI ? "极影会" : "布谷 TV";
    }

    private View siteRow(Source site) {
        boolean saved = SiteAccounts.configured(this, site);
        String description = "未配置";
        if (saved) {
            description = SiteAccounts.needsVerification(this, site) ? "需要重新验证" : "已连接";
            if (masks.containsKey(site)) description += "  ·  " + masks.get(site);
        }
        String failure = SiteAccounts.lastFailure(this, site);
        if (!failure.isEmpty()) description += "  ·  上次" + failure;
        return TvPreferenceRow.value(this, theme, name(site), description,
                saved ? "管理  ›" : "配置  ›", null, () -> {
                    if (pending != null) return;
                    if (!saved) {
                        edit(site);
                        return;
                    }
                    TvDialogs.showOptions(this, null, name(site), Arrays.asList("重新验证", "更换账号", "移除账号"),
                            TvDialogs.NO_SELECTION, index -> {
                                if (index == 0) check(site, null, null);
                                if (index == 1) edit(site);
                                if (index == 2) confirmRemove(site);
                            });
                });
    }

    private boolean available() {
        if (SiteAccounts.enabled(this)) return true;
        status.setText("请先开启发现，再验证账号");
        rows.findViewWithTag("pref:" + ENABLE).requestFocus();
        return false;
    }

    private void edit(Source site) {
        if (!available()) return;
        TvDialogs.showDualInput(this, name(site), "配置账号", "用户名或邮箱", "",
                "密码", "", true, "验证并保存", (name, password) -> check(site, name, password));
    }

    private void check(Source site, String name, String password) {
        if (available()) update(site, name, password, false);
    }

    private void confirmRemove(Source site) {
        TvDialogs.showOptions(this, name(site), "从这台设备移除账号？", Arrays.asList("取消", "确认移除"), 0,
                i -> { if (i == 1) update(site, null, null, true); });
    }

    private void update(Source site, String name, String password, boolean remove) {
        if (pending != null) return;
        status.setText(remove ? "正在移除…" : "正在验证" + name(site) + "账号…");
        pending = LumaApp.IO.submit(() -> {
            String result;
            String masked = null;
            try {
                if (remove) {
                    SiteAccounts.remove(this, site);
                    result = "已移除" + name(site) + "账号";
                } else {
                    SiteAccounts.save(this, site, name, password);
                    masked = SiteAccounts.maskedName(this, site);
                    result = "已连接" + name(site) + "，返回发现即可浏览影片";
                }
            } catch (SiteAccounts.AccountException error) {
                result = error.getMessage();
            } catch (SiteHttpClient.HttpStatusException error) {
                result = error.status == 429 || error.status == 503 ? "站点繁忙，请稍后重试" : "站点暂时不可用";
            } catch (IOException | RuntimeException error) {
                result = remove ? "暂时无法移除账号" : "暂时无法验证，请检查网络后重试";
            }
            String text = result;
            String display = masked;
            LumaApp.runMain(() -> {
                if (isFinishing() || isDestroyed()) return;
                pending = null;
                if (display != null) masks.put(site, display);
                if (!SiteAccounts.configured(this, site)) masks.remove(site);
                render(name(site), text);
            });
        });
    }

    @Override protected void onDestroy() {
        if (pending != null) pending.cancel(true);
        super.onDestroy();
    }
}

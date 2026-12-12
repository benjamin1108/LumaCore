package dev.luma.tv;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvDialogs;
import dev.luma.tv.ui.TvFocusFrame;
import dev.luma.tv.ui.TvPreferenceRow;
import java.io.IOException;

/** Device-local metadata connections, shared by all indexed sources. */
public final class PosterSettingsActivity extends Activity {
    private enum Service {
        TMDB("TMDB", "Read Access Token 或 API Key", "中文片名、海报、背景图、演职员和系列合集"),
        FANART_PERSONAL("Fanart.tv 个人密钥", "Personal API Key", "可选 · 为你的影视库获取电影艺术字、纯净海报和碟片图"),
        FANART_PROJECT("Fanart.tv 项目密钥", "Project API Key", "可选 · 使用项目凭据访问 Fanart.tv"),
        OMDB("OMDb", "API Key", "可选 · IMDb、烂番茄和 Metacritic 评分");

        final String name, field, description;
        Service(String name, String field, String description) {
            this.name = name;
            this.field = field;
            this.description = description;
        }
    }

    private LumaTheme theme;
    private LinearLayout rows;
    private PosterMetadata.Config config;
    private boolean saving;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LumaTheme.configureWindow(this);
        theme = LumaTheme.resolve(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(theme.bgPrimary);
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        int inset = LumaTheme.px(this, 96);
        rows.setPadding(inset, LumaTheme.px(this, 40), inset, LumaTheme.px(this, 66));
        scroll.addView(rows);
        setContentView(scroll);
        label("海报与影片资料", 42, true);
        load();
    }

    private void load() {
        LumaApp.runIo(() -> {
            try {
                PosterMetadata.Config loaded = PosterMetadata.Config.load(this);
                LumaApp.runMain(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    config = loaded;
                    render(Service.TMDB.name);
                });
            } catch (IOException | IllegalArgumentException e) {
                LumaApp.runMain(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    rows.removeAllViews();
                    label("海报与影片资料", 42, true);
                    row("重试", "暂时无法读取设备上的资料服务设置", "", this::load).requestFocus();
                });
            }
        });
    }

    private void render(String focused) {
        rows.removeAllViews();
        label("海报与影片资料", 42, true);
        for (Service service : Service.values()) {
            String key = credential(service);
            row(service.name, service.description, key.isEmpty() ? "配置" : "已设置", () -> {
                if (saving) return;
                TvDialogs.showSecretInput(this, service.name + " · " + service.field, service.field, key,
                        (value, ignored) -> change(service, value));
            });
        }
        row("TMDB 镜像", "资料请求携带 TMDB 凭据，请填写你信任的 HTTPS 主机", config.apiOrigin, () -> {
            if (!saving) editOrigins(config.apiOrigin, config.imageOrigin);
        });
        label("资料来源", 25, true);
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.tmdb_short);
        mark.setContentDescription("The Movie Database");
        mark.setScaleType(ImageView.ScaleType.FIT_START);
        rows.addView(mark, new LinearLayout.LayoutParams(LumaTheme.px(this, 150), LumaTheme.px(this, 20)));
        label("This product uses the TMDB API but is not endorsed or certified by TMDB.", 19, false);
        View target = rows.findViewWithTag("pref:" + focused);
        if (target != null) target.post(target::requestFocus);
    }

    private void editOrigins(String api, String images) {
        TvDialogs.showDualInput(this, null, "TMDB 镜像 · 留空恢复官方地址",
                "API 主机（https://…）", api, "图片主机（https://…）", images, false, "保存",
                (newApi, newImages) -> {
                    try {
                        save(new PosterMetadata.Config(config.tmdbToken, config.fanartKey, config.fanartPersonalKey, config.omdbKey,
                                newApi, newImages.trim()), "TMDB 镜像");
                    } catch (IllegalArgumentException e) {
                        LumaTheme.toast(this, "请填写 HTTPS 主机，可包含端口");
                        editOrigins(newApi, newImages);
                    }
                });
    }

    private String credential(Service service) {
        switch (service) {
            case TMDB: return config.tmdbToken;
            case FANART_PERSONAL: return config.fanartPersonalKey;
            case FANART_PROJECT: return config.fanartKey;
            default: return config.omdbKey;
        }
    }

    private void change(Service service, String value) {
        try {
            save(new PosterMetadata.Config(service == Service.TMDB ? value : config.tmdbToken,
                    service == Service.FANART_PROJECT ? value : config.fanartKey,
                    service == Service.FANART_PERSONAL ? value : config.fanartPersonalKey,
                    service == Service.OMDB ? value : config.omdbKey,
                    config.apiOrigin, config.imageOrigin), service.name);
        } catch (IllegalArgumentException e) {
            LumaTheme.toast(this, "请检查输入的凭据");
        }
    }

    private void save(PosterMetadata.Config next, String focused) {
        if (saving) return;
        saving = true;
        LumaApp.runIo(() -> {
            try {
                next.save(this);
                LumaApp.runMain(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    config = next;
                    saving = false;
                    render(focused);
                    LumaTheme.toast(this, "已保存");
                });
            } catch (IOException e) {
                LumaApp.runMain(() -> {
                    saving = false;
                    if (!isDestroyed() && !isFinishing()) LumaTheme.toast(this, "保存失败，请重试");
                });
            }
        });
    }

    private TvFocusFrame row(String title, String desc, String value, Runnable action) {
        TvFocusFrame frame = TvPreferenceRow.value(this, theme, title, desc, value + "  ›", null, action);
        rows.addView(frame);
        return frame;
    }

    private void label(String text, int size, boolean heading) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextColor(heading ? theme.textPrimary : theme.textSecondary);
        label.setTypeface(heading ? LumaTheme.TYPE_BOLD : LumaTheme.TYPE_REGULAR);
        label.setGravity(Gravity.START);
        LumaTheme.applyTextPx(label, this, size);
        label.setPadding(0, LumaTheme.px(this, 12), 0, LumaTheme.px(this, 14));
        rows.addView(label, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }
}

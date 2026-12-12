package dev.luma.tv;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import dev.luma.tv.drive.DriveTransfer;
import dev.luma.tv.drive.DriveTransfer.Resource;
import dev.luma.tv.drive.DriveTransfer.State;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvDialogs;
import dev.luma.tv.ui.TvFocusFrame;
import dev.luma.tv.ui.TvPreferenceRow;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.Future;
import net.membercrawler.Crawler;
import net.membercrawler.MemberSite;
import net.membercrawler.MemberSite.Source;
import net.membercrawler.SiteHttpClient;

/** Foreground, on-demand discovery. Only the selected film's detail is loaded. */
public final class SiteDiscoveryActivity extends Activity {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final List<String> CATEGORIES = Arrays.asList("4K 电影", "4K UHD 原盘", "蓝光电影", "3D 蓝光");
    private final EnumMap<Source, SiteHttpClient> clients = new EnumMap<>(Source.class);
    private final List<String> pages = new ArrayList<>();
    private LumaTheme theme;
    private LinearLayout rows;
    private TextView heading, title, description, status;
    private ImageView cover;
    private ScrollView scroll;
    private View browserButton, refreshButton;
    private SiteTransfers transfers;
    private MemberPageDialog browser;
    private Source source;
    private String category;
    private Crawler.Page page;
    private Crawler.Item selected;
    private String lastFocus;
    private int generation;
    private Future<?> reading;
    private boolean transferring;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LumaTheme.configureWindow(this);
        theme = LumaTheme.resolve(this);
        transfers = new SiteTransfers(this);
        LinearLayout root = column();
        root.setBackgroundColor(theme.bgPrimary);
        root.setPadding(px(92), px(48), px(92), px(40));
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        heading = label(38, theme.textPrimary, 1);
        heading.setTypeface(LumaTheme.TYPE_BOLD);
        bar.addView(heading, new LinearLayout.LayoutParams(0, WRAP, 1));
        browserButton = button(bar, "登录 / 原页", this::openBrowser);
        refreshButton = button(bar, "刷新", () -> load(null));
        button(bar, "转存记录", this::history);
        root.addView(bar);
        status = label(23, theme.textSecondary, 2);
        status.setPadding(0, px(14), 0, px(22));
        root.addView(status);

        LinearLayout body = new LinearLayout(this);
        root.addView(body, new LinearLayout.LayoutParams(MATCH, 0, 1));
        LinearLayout preview = column();
        preview.setPadding(0, px(10), px(52), 0);
        body.addView(preview, new LinearLayout.LayoutParams(0, MATCH, 0.36f));
        title = label(36, theme.textPrimary, 3);
        title.setTypeface(LumaTheme.TYPE_BOLD);
        preview.addView(title);
        description = label(24, theme.textSecondary, 7);
        description.setPadding(0, px(16), 0, px(20));
        preview.addView(description);
        cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.FIT_START);
        preview.addView(cover, new LinearLayout.LayoutParams(MATCH, 0, 1));
        scroll = new ScrollView(this);
        scroll.setFocusable(false);
        scroll.setPadding(px(14), px(10), px(14), px(10));
        rows = column();
        scroll.addView(rows);
        body.addView(scroll, new LinearLayout.LayoutParams(0, MATCH, 0.64f));
        setContentView(root);
        home();
    }

    private void home() {
        cancelRead();
        pages.clear();
        page = null;
        selected = null;
        reset("站点找片", "选择电影站点，使用该站点的会员账号登录。");
        browserButton.setVisibility(View.GONE);
        refreshButton.setVisibility(View.GONE);
        preview("最近更新", "进入影片详情，按版本名称和大小选择资源。磁力链接可提交给迅雷，夸克分享可保存到夸克网盘。", "");
        View jy = row("极影会", Source.JYHUI.host, "电影", () -> enter(Source.JYHUI, "最近更新", Source.JYHUI.firstPage));
        View bg = row("布谷 TV", Source.BUGUTV.host, "选择分类", () ->
                TvDialogs.showOptions(this, null, "布谷 TV · 电影分类", CATEGORIES, TvDialogs.NO_SELECTION, index ->
                        enter(Source.BUGUTV, CATEGORIES.get(index), MemberSite.BuguFeed.values()[index].url)));
        (source == Source.BUGUTV ? bg : jy).requestFocus();
    }

    private void enter(Source site, String feed, String url) {
        source = site;
        category = feed;
        pages.add(url);
        lastFocus = null;
        browserButton.setVisibility(View.VISIBLE);
        refreshButton.setVisibility(View.VISIBLE);
        reset(siteName() + " · " + feed, site.host);
        preview(siteName(), "在站点内完成登录，回到目标页后选择「读取本页」。", "");
        try {
            if (TextUtils.isEmpty(CookieManager.getInstance().getCookie(url))) {
                promptLogin("首次使用请在站点内登录。");
            } else {
                load(null);
            }
        } catch (RuntimeException missing) {
            promptLogin("电视缺少可用的系统 WebView，请先安装或启用。");
        }
    }

    private void promptLogin(String message) {
        status.setText(message);
        row("打开" + siteName(), source.host, "登录 / 读取", this::openBrowser).requestFocus();
    }

    private String siteName() {
        return source == Source.JYHUI ? "极影会" : "布谷 TV";
    }

    private String target() {
        return selected == null ? pages.get(pages.size() - 1) : selected.url;
    }

    private void openBrowser() {
        if (reading != null) {
            cancelRead();
            reset(siteName(), "已停止读取，可重新刷新。");
            row("重新读取", "", "刷新", () -> load(null)).requestFocus();
            row("返回", "", "", this::goBack);
        }
        try {
            browser = new MemberPageDialog(this, source, target(), this::load);
            browser.setOnDismissListener(dialog -> browser = null);
            browser.show();
        } catch (RuntimeException missing) {
            status.setText(R.string.site_open_failed);
        }
    }

    private SiteHttpClient client() {
        SiteHttpClient existing = clients.get(source);
        if (existing != null) return existing;
        CookieManager jar = CookieManager.getInstance();
        SiteHttpClient http = new SiteHttpClient(source.host, new SiteHttpClient.CookieProvider() {
            @Override public String cookieFor(URI uri) { return jar.getCookie(uri.toString()); }
            @Override public void acceptCookie(URI uri, String value) { jar.setCookie(uri.toString(), value); }
        });
        clients.put(source, http);
        return http;
    }

    private void load(MemberSite.LoadedPage rendered) {
        cancelRead();
        int request = generation;
        String url = target();
        Crawler.Item item = selected;
        MemberSite adapter;
        try {
            adapter = rendered == null ? new MemberSite(source, pages.get(0), client())
                    : new MemberSite(source, pages.get(0), ignored -> rendered);
        } catch (RuntimeException missing) {
            status.setText(R.string.site_session_failed);
            return;
        }
        status.setText(item == null ? "正在读取电影列表…" : "正在读取影片版本…");
        reading = LumaApp.IO.submit(() -> {
            try {
                Crawler.Page result = item == null ? adapter.list(url) : null;
                Crawler.Movie movie = item == null ? null : adapter.detail(item);
                LumaApp.runMain(() -> {
                    if (request != generation || isFinishing()) return;
                    reading = null;
                    if (movie == null) {
                        page = result;
                        showPage();
                    } else {
                        showMovie(movie);
                    }
                });
            } catch (IOException | RuntimeException error) {
                LumaApp.runMain(() -> {
                    if (request != generation || isFinishing()) return;
                    reading = null;
                    String message = "请检查网络或登录状态，也可打开原页后选择「读取本页」。";
                    if (error instanceof SiteHttpClient.HttpStatusException) {
                        int code = ((SiteHttpClient.HttpStatusException) error).status;
                        if (code == 429 || code == 503) message = "站点繁忙或限制频率，请稍后刷新。";
                    }
                    reset(siteName() + " · " + (item == null ? category : "影片详情"), message);
                    row("登录 / 打开原页", source.host, "打开", this::openBrowser).requestFocus();
                    row("重新读取", "", "重试", () -> load(null));
                    row("返回", "", "", this::goBack);
                });
            }
        });
    }

    private void showPage() {
        selected = null;
        String restoreFocus = lastFocus;
        reset(siteName() + " · " + category, "第 " + pages.size() + " 页    ·    " + page.items.size() + " 部影片");
        View focus = null;
        for (Crawler.Item item : page.items) {
            String name = item.title.isEmpty() ? "影片 " + item.id : item.title;
            TvFocusFrame option = row(name, "", "查看版本", () -> {
                lastFocus = item.id;
                selected = item;
                load(null);
            });
            option.setFocusObserver((v, focused) -> {
                if (!focused) return;
                lastFocus = item.id;
                preview(name, siteName() + "  ·  " + category, item.cover);
            });
            if (focus == null || item.id.equals(restoreFocus)) focus = option;
        }
        if (page.nextPage != null && !pages.contains(page.nextPage)) {
            row("下一页", "", "›", () -> {
                pages.add(page.nextPage);
                lastFocus = null;
                load(null);
            });
        }
        if (pages.size() > 1) row("上一页", "", "‹", this::goBack);
        if (focus != null) focus.requestFocus();
    }

    private void showMovie(Crawler.Movie movie) {
        reset(siteName() + " · 影片详情", "选择一个版本提交到对应网盘的根目录。");
        preview(movie.title, movie.summary, movie.images.isEmpty() ? selected.cover : movie.images.get(0));
        int index = 0;
        for (Crawler.Magnet release : movie.releases) {
            Resource resource = Resource.parse(release.uri);
            if (resource == null) continue;
            index++;
            String name = release.label.isEmpty() ? "磁力资源 " + index : release.label;
            String spec = release.format + (release.size.isEmpty() ? "" : "  " + release.size);
            row(name, spec.trim(), "迅雷离线", () -> submit(resource, movie.title + " · " + name));
        }
        for (String url : movie.resourcePages) {
            Resource resource = Resource.parse(url);
            if (resource == null || resource.magnet) continue;
            index++;
            row("夸克分享 " + resource.id, "整份分享 · 根目录", "存入夸克", () -> submit(resource, movie.title));
        }
        if (movie.status == Crawler.ResourceStatus.ACCESS_REQUIRED) {
            status.setText("此影片需要额外的站点权限，请在原页确认。");
        } else if (index == 0) {
            status.setText("此页没有可直接转存的资源，可在原页查看。");
        } else {
            status.setText(getString(R.string.site_resource_count, index));
        }
        row("查看原始详情", source.host, "原页", this::openBrowser);
        row("返回影片列表", "", "返回", this::goBack);
        rows.getChildAt(0).requestFocus();
    }

    private void submit(Resource resource, String name) {
        String mode = resource.magnet ? CoreBridge.DRIVE_XUNLEI : CoreBridge.DRIVE_QUARK;
        String scope = PosterLibrary.account(this, mode);
        if (scope.isEmpty() || CloudLogin.needsLogin(mode)) {
            connect(mode);
            return;
        }
        SiteTransfers.Entry entry = new SiteTransfers.Entry(mode, scope, resource.id, name);
        transfer(entry, resource);
    }

    private void connect(String mode) {
        startActivity(new Intent(this, AuthActivity.class).putExtra(AuthActivity.EXTRA_DRIVE, mode)
                .putExtra(AuthActivity.EXTRA_OPEN_ON_SUCCESS, false).putExtra(AuthActivity.EXTRA_REAUTHORIZE, true));
    }

    private void transfer(SiteTransfers.Entry entry, Resource resource) {
        if (transferring) return;
        transferring = true;
        LumaTheme.toast(this, resource == null ? "正在查询任务…" : "正在提交到" + entry.driveName() + "…");
        SiteTransfers.WORKER.execute(() -> {
            try {
                SiteTransfers.Entry result = resource == null ? transfers.check(entry) : transfers.submit(entry, resource);
                deliver(() -> showTask(result));
            } catch (DriveTransfer.Rejected rejected) {
                deliver(() -> {
                    if (rejected.login) connect(entry.mode);
                    else if (rejected.needsCode && resource != null) {
                        TvDialogs.showSecretInput(this, "输入夸克提取码并重新转存", "请核对原分享是否有效",
                                "", (code, unused) -> submit(resource.withCode(code), entry.name));
                    } else LumaTheme.toast(this, rejected.getMessage());
                });
            } catch (IOException | RuntimeException error) {
                deliver(() -> LumaTheme.toast(this, "请核对转存记录与网盘目录，确认任务状态。"));
            }
        });
    }

    private void deliver(Runnable result) {
        LumaApp.runMain(() -> {
            transferring = false;
            if (!isFinishing() && !isDestroyed() && browser == null) result.run();
        });
    }

    private void history() {
        if (transferring) return;
        transferring = true;
        SiteTransfers.WORKER.execute(() -> {
            try {
                List<SiteTransfers.Entry> entries = transfers.current();
                deliver(() -> {
                    if (entries.isEmpty()) {
                        LumaTheme.toast(this, "当前网盘账号还没有转存记录");
                        return;
                    }
                    List<String> labels = new ArrayList<>();
                    for (SiteTransfers.Entry entry : entries)
                        labels.add(entry.driveName() + " · " + entry.status() + "\n" + entry.name);
                    TvDialogs.showOptions(this, null, "转存记录", labels, TvDialogs.NO_SELECTION,
                            i -> showTask(entries.get(i)));
                });
            } catch (IOException | RuntimeException error) {
                deliver(() -> LumaTheme.toast(this, "暂时无法读取转存记录"));
            }
        });
    }

    private void showTask(SiteTransfers.Entry entry) {
        List<String> actions = new ArrayList<>();
        List<Runnable> handlers = new ArrayList<>();
        if (entry.state == State.SUBMITTED || entry.state == State.UNKNOWN && !entry.taskId.isEmpty()) {
            actions.add("查询任务进度");
            handlers.add(() -> transfer(entry, null));
        }
        actions.add("查看" + entry.driveName() + "目录");
        handlers.add(() -> startActivity(new Intent(this, BrowserActivity.class)
                .putExtra(BrowserActivity.EXTRA_MODE, entry.mode)));
        if (entry.state == State.UNKNOWN && entry.taskId.isEmpty()) {
            actions.add("已核实未提交，解除重复提交保护");
            handlers.add(() -> SiteTransfers.WORKER.execute(() -> {
                try {
                    transfers.forgetUnconfirmed(entry);
                    LumaTheme.toast(this, "可重新选择此版本");
                } catch (IOException error) {
                    LumaTheme.toast(this, "请稍后重试");
                }
            }));
        }
        actions.add("继续浏览");
        TvDialogs.showOptions(this, entry.driveName() + " · " + entry.status(), entry.name, actions,
                TvDialogs.NO_SELECTION, i -> { if (i < handlers.size()) handlers.get(i).run(); });
    }

    private void cancelRead() {
        generation++;
        if (reading != null) reading.cancel(true);
        reading = null;
    }

    private void goBack() {
        cancelRead();
        if (selected != null) {
            showPage();
        } else if (pages.size() > 1) {
            pages.remove(pages.size() - 1);
            load(null);
        } else if (!pages.isEmpty()) {
            home();
        } else finish();
    }

    @Override public void onBackPressed() { goBack(); }

    @Override protected void onDestroy() {
        cancelRead();
        if (browser != null) browser.dismiss();
        super.onDestroy();
    }

    private void reset(String section, String info) {
        heading.setText(section);
        status.setText(info);
        rows.removeAllViews();
        scroll.scrollTo(0, 0);
    }

    private void preview(String name, String summary, String poster) {
        title.setText(name);
        description.setText(summary);
        PosterWallArtwork.get(this).load(cover, poster, px(700), null);
    }

    private TvFocusFrame row(String name, String detail, String action, Runnable click) {
        TvFocusFrame view = TvPreferenceRow.value(this, theme, name, detail, action, null, () -> {
            if (reading == null) click.run();
        });
        rows.addView(view);
        return view;
    }

    private View button(LinearLayout parent, String name, Runnable action) {
        TvFocusFrame frame = new TvFocusFrame(this, theme, TvFocusFrame.Style.BUTTON, theme.buttonRadiusPx);
        TextView label = label(24, theme.textPrimary, 1);
        label.setText(name);
        label.setPadding(px(26), px(15), px(26), px(15));
        frame.bindText(label, theme.textPrimary);
        frame.addView(label);
        frame.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(WRAP, WRAP);
        size.leftMargin = px(16);
        parent.addView(frame, size);
        return frame;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView label(int size, int color, int lines) {
        TextView view = new TextView(this);
        view.setTextColor(color);
        view.setMaxLines(lines);
        view.setEllipsize(TextUtils.TruncateAt.END);
        LumaTheme.applyTextPx(view, this, size);
        return view;
    }

    private int px(int size) { return LumaTheme.px(this, size); }
}

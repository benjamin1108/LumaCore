package dev.luma.tv;

import android.content.Intent;
import dev.luma.tv.drive.DriveTransfer;
import dev.luma.tv.drive.DriveTransfer.Resource;
import dev.luma.tv.drive.DriveTransfer.State;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvDialogs;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** A submitted write outlives tab navigation. Its dialog belongs only to the initiating screen. */
final class DiscoveryTransfers {
    private final MainActivity host;
    private final SiteTransfers transfers;
    private boolean active, transferring;
    private int generation;

    DiscoveryTransfers(MainActivity host) {
        this.host = host;
        transfers = new SiteTransfers(host);
    }

    void resume() { active = true; }

    void dismissPendingDialogs() { generation++; }

    void pause() {
        active = false;
        generation++;
    }

    void choose(Resource resource, String film, DiscoveryVersion choice) {
        if (transferring || !active) return;
        String info = PosterWallTitle.join("  ·  ", choice.quality,
                choice.edition.equals(film) || choice.edition.equals(choice.original) ? "" : choice.edition,
                choice.sound, choice.size);
        String name = PosterWallTitle.join(" · ", film, choice.original.isEmpty() ? info : choice.original);
        String thunder = CoreBridge.DRIVE_XUNLEI, quark = CoreBridge.DRIVE_QUARK;
        int ticket = generation;
        TvDialogs.chooseDrive(host, film, info, choice.original,
                resource.magnet ? action(thunder) : "", action(quark),
                resource.magnet ? () -> {
                    if (ticket == generation) submit(resource, name, thunder);
                } : null,
                () -> {
                    if (ticket == generation) submit(resource, name, quark);
                });
    }

    private String action(String mode) {
        if (CloudLogin.needsLogin(mode)) return "重新连接账号";
        return PosterLibrary.account(host, mode).isEmpty() ? "连接账号" : "保存到根目录";
    }

    private void submit(Resource resource, String name, String mode) {
        if (transferring || !active) return;
        String scope = PosterLibrary.account(host, mode);
        if (scope.isEmpty() || CloudLogin.needsLogin(mode)) {
            connect(mode);
            return;
        }
        SiteTransfers.Entry entry = new SiteTransfers.Entry(mode, scope, resource.id, name);
        transfer(entry, resource);
    }

    private void connect(String mode) {
        host.startActivity(new Intent(host, AuthActivity.class).putExtra(AuthActivity.EXTRA_DRIVE, mode)
                .putExtra(AuthActivity.EXTRA_OPEN_ON_SUCCESS, false).putExtra(AuthActivity.EXTRA_REAUTHORIZE, true));
    }

    private void transfer(SiteTransfers.Entry entry, Resource resource) {
        if (transferring || !active) return;
        transferring = true;
        int request = generation;
        LumaTheme.toast(host, resource == null ? "正在查询任务…" : "正在提交到" + entry.driveName() + "…");
        SiteTransfers.WORKER.execute(() -> {
            try {
                SiteTransfers.Entry result = resource == null ? transfers.check(entry) : transfers.submit(entry, resource);
                deliver(request, () -> showTask(result));
            } catch (DriveTransfer.Rejected rejected) {
                deliver(request, () -> {
                    if (rejected.login) connect(entry.mode);
                    else if (rejected.needsCode && resource != null) {
                        TvDialogs.showSecretInput(host, "输入夸克提取码并重新转存", "请核对原分享是否有效",
                                "", (code, unused) -> submit(resource.withCode(code), entry.name, entry.mode));
                    } else LumaTheme.toast(host, rejected.getMessage());
                });
            } catch (IOException | RuntimeException error) {
                deliver(request, () -> LumaTheme.toast(host, "请核对转存记录与网盘目录，确认任务状态。"));
            }
        });
    }

    private void deliver(int request, Runnable result) {
        LumaApp.runMain(() -> {
            transferring = false;
            if (active && request == generation && !host.isFinishing() && !host.isDestroyed()) result.run();
        });
    }

    void history() {
        if (!active) return;
        if (transferring) {
            LumaTheme.toast(host, "正在更新转存记录，请稍候…");
            return;
        }
        transferring = true;
        int request = generation;
        SiteTransfers.WORKER.execute(() -> {
            try {
                List<SiteTransfers.Entry> entries = transfers.current();
                deliver(request, () -> {
                    if (entries.isEmpty()) {
                        LumaTheme.toast(host, "当前网盘账号还没有转存记录");
                        return;
                    }
                    List<String> labels = new ArrayList<>();
                    for (SiteTransfers.Entry entry : entries)
                        labels.add(entry.driveName() + " · " + entry.status() + "\n" + entry.name);
                    TvDialogs.showOptions(host, null, "转存记录", labels, TvDialogs.NO_SELECTION,
                            i -> showTask(entries.get(i)));
                });
            } catch (IOException | RuntimeException error) {
                deliver(request, () -> LumaTheme.toast(host, "暂时无法读取转存记录"));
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
        handlers.add(() -> host.startActivity(new Intent(host, BrowserActivity.class)
                .putExtra(BrowserActivity.EXTRA_MODE, entry.mode)));
        if (entry.state == State.UNKNOWN && entry.taskId.isEmpty()) {
            actions.add("已核实未提交，解除重复提交保护");
            handlers.add(() -> SiteTransfers.WORKER.execute(() -> {
                try {
                    transfers.forgetUnconfirmed(entry);
                    LumaApp.runMain(() -> LumaTheme.toast(host, "可重新选择此版本"));
                } catch (IOException error) {
                    LumaApp.runMain(() -> LumaTheme.toast(host, "请稍后重试"));
                }
            }));
        }
        actions.add("继续浏览");
        TvDialogs.showOptions(host, entry.driveName() + " · " + entry.status(), entry.name, actions,
                TvDialogs.NO_SELECTION, i -> { if (i < handlers.size()) handlers.get(i).run(); });
    }
}

package dev.luma.tv;

import android.app.Activity;
import android.content.Intent;
import dev.luma.tv.drive.QuarkDrive;
import dev.luma.tv.drive.XunleiAuth;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvDialogs;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Choose a drive to import, or maintain a previously imported directory. */
final class PosterSources {
    private PosterSources() {}

    static void show(Activity activity, Runnable onChange) {
        LumaApp.runIo(() -> {
            try {
                List<PosterLibrary.Folder> folders = PosterLibrary.folders(activity);
                LumaApp.runMain(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    List<String> choices = new ArrayList<>(Arrays.asList("添加本地或 USB 文件夹", "添加迅雷云盘文件夹", "添加夸克网盘文件夹"));
                    if (!folders.isEmpty()) choices.add("管理已收录目录（" + folders.size() + "）");
                    TvDialogs.showOptions(activity, null, "海报墙片源", choices, TvDialogs.NO_SELECTION, index -> {
                        if (index == 3) manage(activity, folders, onChange);
                        else browse(activity, new String[]{CoreBridge.DRIVE_LOCAL, CoreBridge.DRIVE_XUNLEI, CoreBridge.DRIVE_QUARK}[index]);
                    });
                });
            } catch (Exception e) {
                report(activity, "无法读取收录目录");
            }
        });
    }

    private static void browse(Activity activity, String drive) {
        boolean login = (CoreBridge.DRIVE_QUARK.equals(drive) && !QuarkDrive.hasSession(activity))
                || (CoreBridge.DRIVE_XUNLEI.equals(drive) && !XunleiAuth.hasSession(activity));
        Intent intent = login
                ? new Intent(activity, AuthActivity.class).putExtra(AuthActivity.EXTRA_DRIVE, drive)
                : new Intent(activity, BrowserActivity.class).putExtra(BrowserActivity.EXTRA_MODE, drive);
        activity.startActivity(intent.putExtra(BrowserActivity.EXTRA_PICK_LIBRARY, true));
    }

    private static void manage(Activity activity, List<PosterLibrary.Folder> folders, Runnable onChange) {
        List<String> labels = new ArrayList<>();
        for (PosterLibrary.Folder folder : folders) {
            String drive = CoreBridge.DRIVE_LOCAL.equals(folder.mode) ? "本地 / USB"
                    : CoreBridge.DRIVE_XUNLEI.equals(folder.mode) ? "迅雷" : "夸克";
            labels.add(folder.name + "  ·  " + drive);
        }
        TvDialogs.showOptions(activity, null, "已收录目录", labels, TvDialogs.NO_SELECTION, index -> {
            PosterLibrary.Folder folder = folders.get(index);
            TvDialogs.showOptions(activity, null, labels.get(index), Arrays.asList("重新扫描", "从海报墙移除目录"),
                    TvDialogs.NO_SELECTION, action -> {
                        if (action == 0) activity.startActivity(PosterLibrary.rescanIntent(activity, folder));
                        else TvDialogs.showOptions(activity, null, "移除「" + folder.name + "」的收录记录？",
                                Arrays.asList("保留", "移除收录，保留原文件"), 0, confirm -> {
                                    if (confirm == 1) remove(activity, folder, onChange);
                                });
                    });
        });
    }

    private static void remove(Activity activity, PosterLibrary.Folder folder, Runnable onChange) {
        LumaApp.runIo(() -> {
            try {
                PosterLibrary.removeFolder(activity, folder);
                LumaApp.runMain(() -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) onChange.run();
                });
            } catch (Exception e) {
                report(activity, "移除收录失败");
            }
        });
    }

    private static void report(Activity activity, String text) {
        LumaApp.runMain(() -> {
            if (!activity.isFinishing() && !activity.isDestroyed()) LumaTheme.toast(activity, text);
        });
    }
}

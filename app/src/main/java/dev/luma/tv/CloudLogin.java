package dev.luma.tv;

import android.app.Activity;
import android.content.Intent;
import android.view.ViewTreeObserver;
import dev.luma.tv.drive.QuarkDrive;
import dev.luma.tv.drive.XunleiCatalog;
import dev.luma.tv.ui.TvDialogs;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

/** Delivers account failures without interrupting playback or stacking dialogs. */
final class CloudLogin {
    static final class State {
        private final Set<String> expired = new LinkedHashSet<>();
        boolean needsLogin(String mode) { return expired.contains(mode); }
        private final Set<String> pending = new LinkedHashSet<>();
        private final Set<String> prompted = new LinkedHashSet<>();
        private volatile int xunlei, quark;

        int generation(String mode) {
            return CoreBridge.DRIVE_XUNLEI.equals(mode) ? xunlei : quark;
        }
        void foreground() {
            xunlei++;
            quark++;
            pending.clear();
            prompted.clear();
        }
        void connected(String mode) {
            if (CoreBridge.DRIVE_XUNLEI.equals(mode)) xunlei++;
            else quark++;
            clear(mode);
        }
        void clear(String mode) {
            expired.remove(mode);
            pending.remove(mode);
            prompted.remove(mode);
        }
        void reject(String mode, int check, boolean userAction) {
            if (generation(mode) != check) return;
            expired.add(mode);
            if (userAction || !prompted.contains(mode)) pending.add(mode);
        }
        String take() {
            if (pending.isEmpty()) return null;
            String mode = pending.iterator().next();
            pending.remove(mode);
            prompted.add(mode);
            return mode;
        }
    }

    private static final State state = new State();
    private static WeakReference<Activity> host = new WeakReference<>(null);
    private static boolean showing;
    private static final ViewTreeObserver.OnWindowFocusChangeListener focus = focused -> {
        if (focused) LumaApp.MAIN.post(CloudLogin::present);
    };

    static boolean cloud(String mode) {
        return CoreBridge.DRIVE_XUNLEI.equals(mode) || CoreBridge.DRIVE_QUARK.equals(mode);
    }

    static boolean expired(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof QuarkDrive.AuthExpiredException
                    || cause instanceof PosterDirectories.XunleiUnauthedException) return true;
            if (cause instanceof XunleiCatalog.HttpFailure)
                return ((XunleiCatalog.HttpFailure) cause).status == 401;
        }
        return false;
    }

    static void foreground() { state.foreground(); }
    static int generation(String mode) { return state.generation(mode); }
    static boolean needsLogin(String mode) { return state.needsLogin(mode); }
    static void connected(String mode) { state.connected(mode); }

    // Only accept results from the same foreground check and login, even after
    // a new QR login for the same account (which can retain its library scope).
    static void checked(String mode, int check, boolean authenticated) {
        if (!cloud(mode)) return;
        LumaApp.runMain(() -> {
            if (check != generation(mode)) return;
            if (authenticated) state.clear(mode);
            else state.reject(mode, check, false);
            present();
        });
    }

    static void resumed(Activity activity) {
        if (!(activity instanceof MainActivity || activity instanceof BrowserActivity)) return;
        host = new WeakReference<>(activity);
        activity.getWindow().getDecorView().getViewTreeObserver().addOnWindowFocusChangeListener(focus);
        LumaApp.MAIN.post(CloudLogin::present);
    }

    static void paused(Activity activity) {
        if (host.get() != activity) return;
        ViewTreeObserver tree = activity.getWindow().getDecorView().getViewTreeObserver();
        if (tree.isAlive()) tree.removeOnWindowFocusChangeListener(focus);
        host.clear();
    }

    static boolean playbackFailed(Activity activity, String mode, Throwable failure) {
        if (!cloud(mode) || !expired(failure)) return false;
        state.reject(mode, generation(mode), true);
        if (activity instanceof PlaybackActivity && activity.hasWindowFocus()) show(activity);
        else present();
        return true;
    }

    private static void present() {
        Activity current = host.get();
        if (current != null && current.hasWindowFocus()) show(current);
    }

    private static void show(Activity activity) {
        if (showing || activity.isFinishing() || activity.isDestroyed()) return;
        String mode = state.take();
        if (mode == null) return;
        String drive = CoreBridge.DRIVE_XUNLEI.equals(mode) ? "迅雷云盘" : "夸克网盘";
        showing = true;
        TvDialogs.showOptions(activity, drive, "登录已失效，请重新扫码登录",
                Arrays.asList("重新登录" + drive, "稍后再说"), TvDialogs.NO_SELECTION,
                index -> {
                    if (index == 0) authorize(activity, mode);
                }, () -> {
                    showing = false;
                    LumaApp.MAIN.post(CloudLogin::present);
                });
    }

    static void authorize(Activity activity, String mode) {
        activity.startActivity(new Intent(activity, AuthActivity.class)
                .putExtra(AuthActivity.EXTRA_DRIVE, mode)
                .putExtra(AuthActivity.EXTRA_OPEN_ON_SUCCESS, false)
                .putExtra(AuthActivity.EXTRA_REAUTHORIZE, true));
    }
    private CloudLogin() {}
}

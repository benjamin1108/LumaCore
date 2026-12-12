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
        private final Set<String> requested = new LinkedHashSet<>();
        private final Set<String> prompted = new LinkedHashSet<>();
        private volatile int xunlei, quark;

        int generation(String mode) {
            return CoreBridge.DRIVE_XUNLEI.equals(mode) ? xunlei : quark;
        }
        void foreground() {
            xunlei++;
            quark++;
            pending.clear();
            requested.clear();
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
            requested.remove(mode);
            prompted.remove(mode);
        }
        void reject(String mode, int check, boolean userAction) {
            if (generation(mode) != check) return;
            expired.add(mode);
            if (userAction) requested.add(mode);
            else if (!prompted.contains(mode)) pending.add(mode);
        }
        String take() {
            return take(false);
        }
        String take(boolean playing) {
            if (requested.isEmpty() && (playing || pending.isEmpty())) return null;
            String mode = (requested.isEmpty() ? pending : requested).iterator().next();
            pending.remove(mode);
            requested.remove(mode);
            prompted.add(mode);
            return mode;
        }
    }

    private static final State state = new State();
    private static WeakReference<Activity> host = new WeakReference<>(null);
    private static String showing;
    private static boolean openingLogin;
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

    static String failureMessage(Throwable failure, String fallback) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof XunleiCatalog.HttpFailure) {
                XunleiCatalog.HttpFailure http = (XunleiCatalog.HttpFailure) cause;
                if (http.spaceTokenRequired || http.status == 403) return http.getMessage();
            }
        }
        return fallback;
    }

    static void foreground() {
        state.foreground();
        if (showing != null) state.prompted.add(showing);
    }
    static int generation(String mode) { return state.generation(mode); }
    static boolean needsLogin(String mode) { return state.needsLogin(mode); }
    private static int accountRevision;
    static int accountRevision() { return accountRevision; }
    static void connected(String mode) {
        accountRevision++;
        state.connected(mode);
    }

    // Only accept results from the same foreground check and login, even after
    // a new QR login for the same account (which can retain its library scope).
    static void checked(String mode, int check, boolean authenticated) {
        if (!cloud(mode)) return;
        LumaApp.runMain(() -> {
            if (check != generation(mode)) return;
            boolean before = needsLogin(mode);
            if (authenticated) state.clear(mode);
            else state.reject(mode, check, false);
            if (before != needsLogin(mode)) refreshSources();
            present();
        });
    }

    static void resumed(Activity activity) {
        if (!(activity instanceof MainActivity || activity instanceof BrowserActivity
                || activity instanceof PlaybackActivity)) return;
        openingLogin = false;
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

    private static void refreshSources() {
        Activity current = host.get();
        if (current instanceof MainActivity) ((MainActivity) current).refreshCloudSources();
    }

    // The generation must be captured when the user starts the request. An older
    // error may arrive after signing in again, even for the same library scope.
    static boolean requestFailed(String mode, int check, Throwable failure) {
        if (!cloud(mode) || !expired(failure)) return false;
        if (generation(mode) != check || mode.equals(showing)) return true;
        boolean before = needsLogin(mode);
        state.reject(mode, check, true);
        if (!before) refreshSources();
        present();
        return true;
    }

    private static void present() {
        Activity current = host.get();
        if (current != null && current.hasWindowFocus()) show(current);
    }

    private static void show(Activity activity) {
        if (showing != null || openingLogin || activity.isFinishing() || activity.isDestroyed()) return;
        String mode = state.take(activity instanceof PlaybackActivity);
        if (mode == null) return;
        String drive = CoreBridge.DRIVE_XUNLEI.equals(mode) ? "迅雷云盘" : "夸克网盘";
        showing = mode;
        TvDialogs.showOptions(activity, drive, "登录已失效，请重新扫码登录",
                Arrays.asList("重新登录" + drive, "稍后再说"), TvDialogs.NO_SELECTION,
                index -> {
                    if (index == 0) authorize(activity, mode);
                }, () -> {
                    showing = null;
                    LumaApp.MAIN.post(CloudLogin::present);
                });
    }

    static void authorize(Activity activity, String mode) {
        Intent intent = new Intent(activity, AuthActivity.class)
                .putExtra(AuthActivity.EXTRA_DRIVE, mode)
                .putExtra(AuthActivity.EXTRA_OPEN_ON_SUCCESS, false)
                .putExtra(AuthActivity.EXTRA_REAUTHORIZE, true);
        openingLogin = true;
        if (activity instanceof BrowserActivity) ((BrowserActivity) activity).authorizeDrive(mode, intent);
        else activity.startActivity(intent);
    }
    private CloudLogin() {}
}

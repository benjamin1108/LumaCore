package dev.luma.tv;

import android.app.Application;
import android.app.Activity;
import android.os.Bundle;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import dev.luma.tv.cast.CastService;
import dev.luma.tv.ui.TvNotice;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Process-wide coordinator for Luma TV:
 * wires DLNA CastService launcher callback and shared background worker pool.
 */
public final class LumaApp extends Application {
    public static final ExecutorService IO = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "luma-ui-io");
        t.setDaemon(true);
        return t;
    });
    public static final Handler MAIN = new Handler(Looper.getMainLooper());

    @Override
    public void onCreate() {
        super.onCreate();
        TvNotice.install(this);
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            private int visible;
            private boolean reconfiguring;
            @Override public void onActivityStarted(Activity activity) {
                if (visible++ == 0 && !reconfiguring) {
                    CloudLogin.foreground();
                    PosterAutoSync.sync(LumaApp.this, true);
                    ConfigSync.foreground(LumaApp.this);
                }
                reconfiguring = false;
            }
            @Override public void onActivityStopped(Activity activity) {
                if (--visible == 0) reconfiguring = activity.isChangingConfigurations();
            }
            @Override public void onActivityCreated(Activity activity, Bundle state) {}
            @Override public void onActivityResumed(Activity activity) { CloudLogin.resumed(activity); }
            @Override public void onActivityPaused(Activity activity) { CloudLogin.paused(activity); }
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
            @Override public void onActivityDestroyed(Activity activity) {}
        });
        CastService.setLauncher((context, media) -> {
            if (media == null || TextUtils.isEmpty(media.uri)) return;
            Intent i = new Intent(context, PlaybackActivity.class);
            i.setData(Uri.parse(media.uri));
            i.putExtra("cast", true);
            i.putExtra("title", TextUtils.isEmpty(media.title) ? "手机投屏影片" : media.title);
            i.putExtra("driveId", CoreBridge.DRIVE_STREAM);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            try {
                context.startActivity(i);
            } catch (Exception ignored) {
            }
        });
    }

    public static void runIo(Runnable task) {
        IO.execute(task);
    }

    public static void runMain(Runnable task) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            MAIN.post(task);
        }
    }
}

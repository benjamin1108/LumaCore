package dev.luma.tv.ui;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.lang.ref.WeakReference;

/** One transient message owned by the window where the action took place. */
public final class TvNotice implements Application.ActivityLifecycleCallbacks, ViewTreeObserver.OnWindowFocusChangeListener {
    public interface Host {
        FrameLayout noticeArea();
        int noticeBottomInset();
    }

    static int surfaceColor(LumaTheme theme) {
        return theme.isMonolith() ? 0xE61A1918 : theme.isAurora() ? 0xEA151B26 : 0xE91B1C1F;
    }

    public static android.graphics.drawable.Drawable surface(Context context, LumaTheme theme) {
        return theme.makeGlassCard(context, surfaceColor(theme), 0x28FFFFFF, theme.isMonolith() ? 9 : 18);
    }

    private static final TvNotice INSTANCE = new TvNotice();
    private final Handler main = new Handler(Looper.getMainLooper());
    private WeakReference<Activity> foreground = new WeakReference<>(null);
    private Activity owner;
    private String message;
    private TextView text;
    private Toast systemToast;
    private final Runnable expire = () -> {
        TextView showing = text;
        if (showing == null) {
            clear();
            return;
        }
        showing.animate().alpha(0f).setDuration(140).withEndAction(() -> {
            if (text == showing) clear();
        }).start();
    };

    private TvNotice() {}

    public static void install(Application app) {
        app.registerActivityLifecycleCallbacks(INSTANCE);
    }

    public static void show(Context context, String message) {
        if (context == null || TextUtils.isEmpty(message) || message.trim().isEmpty()) return;
        if (Looper.myLooper() == Looper.getMainLooper()) INSTANCE.showNow(context, message);
        else INSTANCE.main.post(() -> INSTANCE.showNow(context, message));
    }

    /** Called when navigation changes pages without replacing the Activity. */
    public static void dismiss(Activity activity) {
        if (INSTANCE.owner == activity) INSTANCE.clear();
    }

    private static Activity findActivity(Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            Context base = ((ContextWrapper) context).getBaseContext();
            if (base == context) break;
            context = base;
        }
        return null;
    }

    private void showNow(Context context, String next) {
        Activity resumed = foreground.get();
        Activity activity = findActivity(context);
        if (activity != null && activity != resumed) return;
        if (activity == null) activity = resumed;
        if (activity != null && (activity.isFinishing() || activity.isDestroyed())) return;
        if (owner == activity && next.equals(message)) return;
        clear();
        message = next;
        if (activity == null) {
            systemToast = Toast.makeText(context.getApplicationContext(), next, Toast.LENGTH_SHORT);
            systemToast.show();
            main.postDelayed(expire, 2500);
            return;
        }
        owner = activity;
        View decor = activity.getWindow().getDecorView();
        decor.getViewTreeObserver().addOnWindowFocusChangeListener(this);
        if (decor.hasWindowFocus()) display();
        // A native input dialog can still own focus as its action callback is delivered.
        // Wait for the parent window to regain focus, unless navigation cancels this message.
    }

    private void display() {
        FrameLayout area = owner instanceof Host ? ((Host) owner).noticeArea() : owner.findViewById(android.R.id.content);
        if (area == null || !area.isShown()) {
            clear();
            return;
        }
        LumaTheme theme = LumaTheme.resolve(owner);
        TextView label = new TextView(owner);
        text = label;
        label.setText(message);
        LumaTheme.applyTextPx(label, owner, 23);
        label.setTypeface(LumaTheme.TYPE_REGULAR);
        label.setTextColor(0xFFF0F0EE);
        label.setGravity(Gravity.CENTER);
        label.setMaxLines(3);
        label.setEllipsize(TextUtils.TruncateAt.END);
        int side = LumaTheme.px(owner, 26);
        int vertical = LumaTheme.px(owner, 13);
        label.setPadding(side, vertical, side, vertical);
        int maxWidth = LumaTheme.px(owner, 560);
        if (area.getWidth() > 0) maxWidth = Math.min(maxWidth, area.getWidth() - side * 2);
        label.setMaxWidth(Math.max(1, maxWidth));
        label.setBackground(surface(owner, theme));
        label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = owner instanceof Host ? ((Host) owner).noticeBottomInset() : LumaTheme.px(owner, 64);
        if (owner instanceof Host) area.addView(label, 0, lp);
        else area.addView(label, lp);
        label.setAlpha(0f);
        label.setTranslationY(LumaTheme.pxf(owner, 10));
        label.animate().alpha(1f).translationY(0).setDuration(140).start();
        int duration = message.length() > 26 ? 2900 : 1800;
        AccessibilityManager accessibility = (AccessibilityManager) owner.getSystemService(Context.ACCESSIBILITY_SERVICE);
        if (Build.VERSION.SDK_INT >= 29 && accessibility != null) {
            duration = accessibility.getRecommendedTimeoutMillis(duration, AccessibilityManager.FLAG_CONTENT_TEXT);
        }
        main.postDelayed(expire, duration);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        if (owner == null) return;
        if (hasFocus && text == null) display();
        else if (!hasFocus && text != null) clear();
    }

    private void clear() {
        main.removeCallbacks(expire);
        if (owner != null) {
            ViewTreeObserver observer = owner.getWindow().getDecorView().getViewTreeObserver();
            if (observer.isAlive()) observer.removeOnWindowFocusChangeListener(this);
        }
        if (text != null) {
            text.animate().cancel();
            if (text.getParent() instanceof ViewGroup) ((ViewGroup) text.getParent()).removeView(text);
        }
        if (systemToast != null) systemToast.cancel();
        systemToast = null;
        text = null;
        owner = null;
        message = null;
    }

    @Override public void onActivityResumed(Activity activity) {
        if (owner != activity) clear();
        foreground = new WeakReference<>(activity);
    }

    @Override public void onActivityPaused(Activity activity) {
        dismiss(activity);
        if (foreground.get() == activity) foreground.clear();
    }

    @Override public void onActivityCreated(Activity activity, Bundle state) {}
    @Override public void onActivityStarted(Activity activity) {}
    @Override public void onActivityStopped(Activity activity) { dismiss(activity); }
    @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
    @Override public void onActivityDestroyed(Activity activity) { dismiss(activity); }
}

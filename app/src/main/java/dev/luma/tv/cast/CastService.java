package dev.luma.tv.cast;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;

import java.io.IOException;
import java.util.UUID;

/** Keeps the DLNA renderer discoverable on the home network while it is enabled. */
public final class CastService extends Service {
    private static final String TAG = "LumaCast";
    private static final String PREFS = "cast", ENABLED = "enabled", UUID_KEY = "uuid";
    private static final String CHANNEL = "cast";
    private static final int NOTIFICATION = 7;
    private static final int HTTP_PORT = 49494;

    private HandlerThread thread;
    private Handler worker;
    private WifiManager.MulticastLock multicast;
    private MiniHttp http;
    private UpnpRenderer renderer;
    private Ssdp ssdp;
    private String name;

    public static boolean enabled(Context c) {
        return c.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(ENABLED, true);
    }

    public static void setEnabled(Context c, boolean on) {
        c.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(ENABLED, on).apply();
        if (on) start(c);
        else c.stopService(new Intent(c, CastService.class));
    }

    /** Call while one of the app's screens is in the foreground. */
    public static void start(Context c) {
        if (!enabled(c)) return;
        Intent intent = new Intent(c, CastService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(intent);
            else c.startService(intent);
        } catch (RuntimeException e) {
            Log.w(TAG, "Renderer could not start", e);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        name = friendlyName();
        startForeground();
        thread = new HandlerThread("luma-cast");
        thread.start();
        worker = new Handler(thread.getLooper());
        CastSession.get().setLauncher(this::launch);
        worker.post(this::bringUp);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "投屏接收", NotificationManager.IMPORTANCE_MIN));
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this).setPriority(Notification.PRIORITY_MIN);
        }
        Notification n = b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("流光影院投屏接收")
                .setContentText("手机可投屏到「" + name + "」")
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(NOTIFICATION, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(NOTIFICATION, n);
    }

    private String friendlyName() {
        String device = null;
        try {
            device = Settings.Global.getString(getContentResolver(), "device_name");
        } catch (RuntimeException ignored) {
        }
        if (TextUtils.isEmpty(device)) device = Build.MODEL;
        return "流光影院（" + device + "）";
    }

    private String uuid() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        String id = p.getString(UUID_KEY, null);
        if (id == null) {
            id = UUID.randomUUID().toString();
            p.edit().putString(UUID_KEY, id).apply();
        }
        return id;
    }

    /** Runs on the worker thread. Retries until a home network is available. */
    private void bringUp() {
        try {
            if (multicast == null) {
                WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                if (wifi != null) {
                    multicast = wifi.createMulticastLock("luma-dlna");
                    multicast.setReferenceCounted(false);
                    multicast.acquire();
                }
            }
            if (renderer == null) renderer = new UpnpRenderer(uuid(), name, new SystemVolume(this));
            if (http == null) http = new MiniHttp(HTTP_PORT, renderer::handle);
            Ssdp.Link link = Ssdp.pick();
            if (link == null) {
                CastSession.get().setRunning(true, name, "");
            } else if (ssdp == null || !ssdp.address().equals(link.address.getHostAddress())) {
                if (ssdp != null) ssdp.close();
                String where = link.address.getHostAddress() + ":" + http.port();
                ssdp = new Ssdp(link, renderer.uuid(), "http://" + where + "/description.xml");
                CastSession.get().setRunning(true, name, where);
                Log.i(TAG, "Renderer available at " + where);
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Renderer start failed; retrying", e);
            if (ssdp != null) {
                ssdp.close();
                ssdp = null;
            }
            CastSession.get().setRunning(true, name, "");
        }
        // Follow DHCP renewals and Wi-Fi/Ethernet switches.
        if (worker != null) worker.postDelayed(this::bringUp, ssdp == null ? 5_000 : 15_000);
    }

    public interface CastLauncher {
        void onCastMedia(Context context, CastSession.Media media);
    }

    private static volatile CastLauncher launcher;

    public static void setLauncher(CastLauncher next) {
        launcher = next;
    }

    private void launch(CastSession.Media media) {
        wakeScreen();
        CastLauncher handler = launcher;
        if (handler != null) {
            handler.onCastMedia(this, media);
        } else {
            Log.i(TAG, "Cast media received without registered UI launcher: " + media.title);
        }
    }

    /** Leaves the screensaver/ambient mode so the player is visible when the phone casts. */
    @SuppressWarnings("deprecation")
    private void wakeScreen() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            PowerManager.WakeLock lock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                    | PowerManager.ACQUIRE_CAUSES_WAKEUP | PowerManager.ON_AFTER_RELEASE, "luma:cast");
            lock.acquire(3_000);
        } catch (RuntimeException e) {
            Log.w(TAG, "Screen could not be woken", e);
        }
    }

    @Override
    public void onDestroy() {
        CastSession.get().setRunning(false, name, "");
        Handler w = worker;
        worker = null;
        if (w != null) w.removeCallbacksAndMessages(null);
        Ssdp s = ssdp;
        MiniHttp h = http;
        UpnpRenderer r = renderer;
        WifiManager.MulticastLock m = multicast;
        ssdp = null;
        http = null;
        renderer = null;
        multicast = null;
        HandlerThread t = thread;
        // Send byebye off the main thread, then stop the worker.
        new Thread(() -> {
            if (s != null) s.close();
            if (h != null) h.close();
            if (r != null) r.close();
            if (m != null && m.isHeld()) m.release();
            if (t != null) t.quitSafely();
        }, "luma-cast-stop").start();
        super.onDestroy();
    }

    private static final class SystemVolume implements UpnpRenderer.Volume {
        private final AudioManager audio;

        SystemVolume(Context c) {
            audio = (AudioManager) c.getSystemService(AUDIO_SERVICE);
        }

        @Override
        public int get() {
            int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            return max <= 0 ? 0 : Math.round(audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max);
        }

        @Override
        public void set(int percent) {
            int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            try {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(percent * max / 100f), 0);
            } catch (SecurityException ignored) {
                // Fixed-volume devices (HDMI CEC passthrough) may refuse.
            }
        }

        @Override
        public boolean muted() {
            return audio.isStreamMute(AudioManager.STREAM_MUSIC);
        }

        @Override
        public void mute(boolean on) {
            try {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                        on ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
            } catch (SecurityException ignored) {
            }
        }
    }
}

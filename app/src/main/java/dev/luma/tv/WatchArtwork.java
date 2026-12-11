package dev.luma.tv;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.SystemClock;
import android.system.Os;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.SurfaceView;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.VideoSize;
import androidx.media3.exoplayer.ExoPlayer;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Private home artwork taken only from the current video's decoded surface. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class WatchArtwork {
    private static final int WIDTH = 960, HEIGHT = 540, MAX_COUNT = 40;
    private static final long MAX_BYTES = 12L * 1024 * 1024;
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            task.run();
        }, "luma-watch-artwork");
        thread.setDaemon(true);
        return thread;
    });
    private static final WeakHashMap<String, WeakReference<Capture>> active = new WeakHashMap<>();

    private static File directory(Context context) { return new File(context.getCacheDir(), "watch-artwork"); }
    private static File jpeg(Context context, String key) {
        return new File(directory(context), SubtitleMemory.digest(key) + ".jpg");
    }

    /** Called by the home artwork loader on a worker thread. Missing or evicted entries return null. */
    static Bitmap load(Context context, JSONObject row) {
        return load(context, row, WIDTH);
    }

    static Bitmap load(Context context, JSONObject row, int maxWidth) {
        if (row == null) return null;
        String key = WatchHistory.stableKey(row);
        if (key.isEmpty()) return null;
        File file = jpeg(context, key);
        if (!file.isFile() || file.length() > 2L * 1024 * 1024) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outWidth > WIDTH || bounds.outHeight <= 0 || bounds.outHeight > HEIGHT) return null;
        bounds.inJustDecodeBounds = false;
        bounds.inSampleSize = 1;
        while ((bounds.outWidth + bounds.inSampleSize - 1) / bounds.inSampleSize > Math.max(1, maxWidth)) {
            bounds.inSampleSize *= 2;
        }
        try {
            return BitmapFactory.decodeFile(file.getPath(), bounds);
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    static synchronized Capture begin(Context context, Intent media) {
        if (Build.VERSION.SDK_INT < 24 || media == null || media.getData() == null) return null;
        String drive = media.getStringExtra("driveId");
        if ("quark".equals(drive)) drive = MediaHttp.QUARK_NATIVE;
        String key = WatchHistory.stableKey(drive, media.getStringExtra("fileId"), media.getDataString());
        if (key.isEmpty()) return null;
        cancel(key);
        Capture capture = new Capture(context.getApplicationContext(), key);
        active.put(key, new WeakReference<>(capture));
        return capture;
    }

    private static void cancel(String key) {
        WeakReference<Capture> ref = active.remove(key);
        Capture capture = ref == null ? null : ref.get();
        if (capture != null) capture.cancel();
    }

    static synchronized void remove(Context context, String key) {
        cancel(key);
        Context app = context.getApplicationContext();
        WORK.execute(() -> jpeg(app, key).delete());
    }

    static synchronized void clear(Context context) {
        for (WeakReference<Capture> ref : active.values()) {
            Capture capture = ref.get();
            if (capture != null) capture.cancel();
        }
        active.clear();
        Context app = context.getApplicationContext();
        WORK.execute(() -> {
            File[] files = directory(app).listFiles();
            if (files != null) for (File file : files) file.delete();
        });
    }

    static final class Capture {
        private final Context context;
        private final String key;
        private volatile boolean cancelled, busy, sourceInvalid;
        private volatile long nextAttemptAt, savedPosition = -1;
        private long lastAttemptAt;
        private int failures;

        private Capture(Context context, String key) {
            this.context = context;
            this.key = key;
            nextAttemptAt = SystemClock.uptimeMillis() + 350;
        }

        void cancel() { cancelled = true; }

        void renderedFirstFrame() {
            sourceInvalid = false;
        }

        void sample(ExoPlayer player, SurfaceView view, boolean force) {
            if (Build.VERSION.SDK_INT < 24 || cancelled || busy || sourceInvalid || player.getPlaybackState() != ExoPlayer.STATE_READY) return;
            long now = SystemClock.uptimeMillis();
            if ((!force && now < nextAttemptAt) || now - lastAttemptAt < 650) return;
            if (!force && !player.isPlaying() && savedPosition >= 0) return;
            long position = player.getCurrentPosition();
            if (savedPosition >= 0 && Math.abs(position - savedPosition) < 2000) return;
            Format video = player.getVideoFormat();
            MediaItem media = player.getCurrentMediaItem();
            if (video == null) return;
            if (protectedFormat(video) || protectedFormat(player.getAudioFormat()) ||
                    (media != null && media.localConfiguration != null && media.localConfiguration.drmConfiguration != null)) {
                cancel();
                return;
            }
            VideoSize size = player.getVideoSize();
            Surface surface = view.getHolder().getSurface();
            if (size.width <= 0 || size.height <= 0 || surface == null || !surface.isValid()) return;
            double aspect = size.width * (double)size.pixelWidthHeightRatio / size.height;
            if (!(aspect > 0)) return;
            int w = Math.max(1, (int)Math.min(WIDTH, Math.round(HEIGHT * aspect)));
            int h = Math.max(1, (int)Math.min(HEIGHT, Math.round(WIDTH / aspect)));
            lastAttemptAt = now;
            busy = true;
            WORK.execute(() -> copy(surface, w, h, position));
        }

        private static boolean protectedFormat(Format format) {
            return format != null && (format.drmInitData != null || format.cryptoType != C.CRYPTO_TYPE_NONE);
        }

        @androidx.annotation.RequiresApi(24)
        private void copy(Surface surface, int w, int h, long position) {
            if (cancelled) return;
            Bitmap frame;
            try {
                frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            } catch (OutOfMemoryError e) {
                finishAttempt(false, position);
                return;
            }
            try {
                PixelCopy.request(surface, frame, result -> WORK.execute(() -> {
                    boolean saved = false;
                    try {
                        if (result == PixelCopy.ERROR_SOURCE_INVALID) sourceInvalid = true;
                        if (!cancelled && result == PixelCopy.SUCCESS && usable(frame)) saved = save(frame);
                    } finally {
                        frame.recycle();
                        finishAttempt(saved, position);
                    }
                }), LumaApp.MAIN);
            } catch (RuntimeException e) {
                frame.recycle();
                finishAttempt(false, position);
            }
        }

        private void finishAttempt(boolean saved, long position) {
            if (saved) {
                savedPosition = position;
                failures = 0;
            } else {
                failures = Math.min(5, failures + 1);
            }
            nextAttemptAt = SystemClock.uptimeMillis() + (saved ? 60_000 : (800L << failures));
            busy = false;
        }

        private boolean save(Bitmap frame) {
            File target = jpeg(context, key);
            File dir = target.getParentFile();
            if (!dir.isDirectory() && !dir.mkdirs()) return false;
            File temporary = new File(dir, "capture.tmp");
            try {
                try (FileOutputStream out = new FileOutputStream(temporary)) {
                    if (!frame.compress(Bitmap.CompressFormat.JPEG, 83, out)) return false;
                }
                if (cancelled) return false;
                Os.rename(temporary.getPath(), target.getPath());
                trim(dir);
                return true;
            } catch (Exception e) {
                return false;
            } finally {
                temporary.delete();
            }
        }
    }

    static boolean usable(Bitmap bitmap) {
        long sum = 0, sumSquared = 0;
        int lit = 0, samples = 0;
        // Sample the interior so letterbox bars do not reject a correctly exposed widescreen shot.
        for (int row = 0; row < 16; row++) {
            int y = (2 * row + 5) * bitmap.getHeight() / 40;
            for (int col = 0; col < 28; col++) {
                int x = (2 * col + 3) * bitmap.getWidth() / 60;
                int rgb = bitmap.getPixel(x, y);
                int luma = (54 * ((rgb >>> 16) & 255) + 183 * ((rgb >>> 8) & 255) + 19 * (rgb & 255)) >>> 8;
                sum += luma;
                sumSquared += luma * luma;
                if (luma >= 38) lit++;
                samples++;
            }
        }
        return lit * 10 >= samples && sumSquared * samples - sum * sum >= 100L * samples * samples;
    }

    static void trim(File directory) {
        trim(directory, MAX_COUNT, MAX_BYTES);
    }

    static void trim(File directory, int maxCount, long maxBytes) {
        File[] files = directory.listFiles((dir, name) -> name.endsWith(".jpg"));
        if (files == null) return;
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        long bytes = 0;
        for (int i = 0; i < files.length; i++) {
            bytes += files[i].length();
            if (i >= maxCount || bytes > maxBytes) files[i].delete();
        }
    }
}

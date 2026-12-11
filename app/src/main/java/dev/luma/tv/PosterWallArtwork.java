package dev.luma.tv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import okhttp3.Cache;
import okhttp3.CacheControl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Public artwork only. Never attach drive cookies or metadata service credentials to image requests. */
final class PosterWallArtwork {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static PosterWallArtwork instance;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService downloads = Executors.newFixedThreadPool(3);
    private final Map<String, RequestGroup> pending = new HashMap<>();
    private final LruCache<String, Long> failures = new LruCache<>(150);
    private final LruCache<String, Bitmap> memory;
    private final OkHttpClient http;
    private final File scratch;

    static synchronized PosterWallArtwork get(Context context) {
        if (instance == null) instance = new PosterWallArtwork(context.getApplicationContext());
        return instance;
    }

    private PosterWallArtwork(Context context) {
        scratch = context.getCacheDir();
        int bytes = (int) Math.min(24L << 20, Runtime.getRuntime().maxMemory() / 10);
        memory = new LruCache<String, Bitmap>(bytes) {
            @Override protected int sizeOf(String key, Bitmap bitmap) {
                return bitmap.getAllocationByteCount();
            }
        };
        http = new OkHttpClient.Builder()
                .cache(new Cache(new File(context.getCacheDir(), "wall-artwork"), 128L << 20))
                .connectTimeout(6, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS)
                .followSslRedirects(false).build();
    }

    private static final class RequestGroup {
        final List<Target> targets = new ArrayList<>();
        volatile boolean canceled;
    }

    private final class Target implements View.OnAttachStateChangeListener {
        final WeakReference<ImageView> image;
        final String key;
        final Runnable loaded;
        Target(ImageView image, String key, Runnable loaded) {
            this.image = new WeakReference<>(image);
            this.key = key;
            this.loaded = loaded;
        }
        @Override public void onViewAttachedToWindow(View v) {}
        @Override public void onViewDetachedFromWindow(View v) { detach((ImageView) v, key); }
    }

    private void detach(ImageView image, Object key) {
        RequestGroup group = pending.get(key);
        if (group == null) return;
        for (int i = group.targets.size() - 1; i >= 0; i--) {
            Target target = group.targets.get(i);
            if (target.image.get() == image) {
                image.removeOnAttachStateChangeListener(target);
                group.targets.remove(i);
            }
        }
        if (group.targets.isEmpty()) {
            group.canceled = true;
            pending.remove(key);
        }
    }

    void load(ImageView image, String url, int maxEdge, Runnable loaded) {
        if (!url.startsWith("https://")) {
            detach(image, image.getTag());
            image.setTag(null);
            image.setImageDrawable(null);
            return;
        }
        String key = maxEdge + "/" + url;
        loadBitmap(image, key, () -> fetch(url, maxEdge), loaded);
    }

    interface BitmapSource { Bitmap read(); }

    void loadBitmap(ImageView image, String key, BitmapSource source, Runnable loaded) {
        if (key.equals(image.getTag()) && image.getDrawable() != null) {
            if (loaded != null) loaded.run();
            return;
        }
        if (!key.equals(image.getTag())) detach(image, image.getTag());
        image.setImageDrawable(null);
        image.setTag(key);
        image.animate().cancel();
        image.setAlpha(1f);
        Bitmap hit = memory.get(key);
        if (hit != null) {
            image.setImageBitmap(hit);
            if (loaded != null) loaded.run();
            return;
        }
        Long retryAt = failures.get(key);
        if (retryAt != null && retryAt > SystemClock.uptimeMillis()) return;
        Target target = new Target(image, key, loaded);
        RequestGroup requests = pending.get(key);
        if (requests != null) {
            for (Target other : requests.targets) if (other.image.get() == image) return;
            image.addOnAttachStateChangeListener(target);
            requests.targets.add(target);
            return;
        }
        final RequestGroup group = new RequestGroup();
        image.addOnAttachStateChangeListener(target);
        group.targets.add(target);
        pending.put(key, group);
        downloads.execute(() -> {
            if (group.canceled) return;
            Bitmap result = source.read();
            main.post(() -> {
                if (pending.get(key) != group) return;
                pending.remove(key);
                if (result == null) failures.put(key, SystemClock.uptimeMillis() + 30000);
                else memory.put(key, result);
                for (Target entry : group.targets) {
                    ImageView view = entry.image.get();
                    if (view == null) continue;
                    view.removeOnAttachStateChangeListener(entry);
                    if (result == null || !key.equals(view.getTag())) continue;
                    view.setImageBitmap(result);
                    view.setAlpha(0f);
                    view.animate().alpha(1f).setDuration(170).start();
                    if (entry.loaded != null) entry.loaded.run();
                }
            });
        });
    }

    private Bitmap fetch(String url, int maxEdge) {
        try {
            Request request = new Request.Builder().url(url).build();
            try (Response cached = http.newCall(request.newBuilder()
                    .cacheControl(CacheControl.FORCE_CACHE).build()).execute()) {
                if (cached.isSuccessful()) return decode(cached.body(), maxEdge);
            }
            try (Response response = http.newCall(request).execute()) {
                return response.isSuccessful() ? decode(response.body(), maxEdge) : null;
            }
        } catch (IOException | IllegalArgumentException ignored) {
            return null;
        }
    }

    Bitmap decode(ResponseBody body, int maxEdge) throws IOException {
        if (body == null || body.contentLength() > MAX_BYTES) return null;
        File encoded = File.createTempFile("wall-decode-", ".tmp", scratch);
        try {
            try (InputStream input = body.byteStream(); FileOutputStream out = new FileOutputStream(encoded)) {
                byte[] chunk = new byte[16384];
                int total = 0, count;
                while ((count = input.read(chunk)) != -1) {
                    total += count;
                    if (total > MAX_BYTES) return null;
                    out.write(chunk, 0, count);
                }
            }
            return decodeFile(encoded, maxEdge);
        } finally {
            if (!encoded.delete()) encoded.deleteOnExit();
        }
    }

    static Bitmap decodeFile(File encoded, int maxEdge) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(encoded.getAbsolutePath(), options);
        if (options.outWidth <= 0 || options.outHeight <= 0) return null;
        int longest = Math.max(options.outWidth, options.outHeight);
        long decodedBytes = (long) options.outWidth * options.outHeight * 4;
        long budget = Math.min(32L << 20, Runtime.getRuntime().maxMemory() / 12);
        options.inSampleSize = 1;
        while (longest / options.inSampleSize > maxEdge * 1.5f
                || decodedBytes / options.inSampleSize / options.inSampleSize > budget) {
            options.inSampleSize *= 2;
        }
        options.inJustDecodeBounds = false;
        return BitmapFactory.decodeFile(encoded.getAbsolutePath(), options);
    }
}

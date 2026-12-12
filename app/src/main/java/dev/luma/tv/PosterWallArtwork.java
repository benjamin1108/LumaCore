package dev.luma.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;
import java.io.File;
import java.io.IOException;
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
import okhttp3.HttpUrl;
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
    private final ExecutorService disk = Executors.newFixedThreadPool(2);
    private final Map<String, RequestGroup> pending = new HashMap<>();
    private final LruCache<String, Long> failures = new LruCache<>(150);
    private final LruCache<String, Bitmap> memory;
    private final OkHttpClient http;
    private final SharedPreferences home;
    private int ahead;

    static synchronized PosterWallArtwork get(Context context) {
        if (instance == null) instance = new PosterWallArtwork(context.getApplicationContext());
        return instance;
    }

    private PosterWallArtwork(Context context) {
        home = context.getSharedPreferences("wall-artwork", Context.MODE_PRIVATE);
        int bytes = (int) Math.min(32L << 20, Runtime.getRuntime().maxMemory() / 8);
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
        int ahead;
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
            clear(image);
            return;
        }
        String key = maxEdge + "/" + url;
        RequestGroup group = bind(image, key, loaded);
        if (group != null) readArtwork(key, group, url, maxEdge);
    }

    void clear(ImageView image) {
        detach(image, image.getTag());
        image.setTag(null);
        image.setImageDrawable(null);
    }

    boolean loading(ImageView image) {
        RequestGroup group = pending.get(image.getTag());
        if (group == null) return false;
        for (Target target : group.targets) if (target.image.get() == image) return true;
        return false;
    }

    // Only remember public artwork. No source URI, file ID, private thumbnail or token.
    void rememberHome(List<String> urls) {
        List<String> safe = new ArrayList<>();
        for (String url : urls) {
            if (!url.startsWith("https://") || url.length() > 2048) continue;
            HttpUrl parsed = HttpUrl.parse(url);
            if (parsed != null && parsed.query() == null && parsed.fragment() == null
                    && parsed.username().isEmpty() && parsed.password().isEmpty()) safe.add(url);
        }
        String value = android.text.TextUtils.join("\n", safe);
        if (!value.equals(home.getString("covers", ""))) home.edit().putString("covers", value).apply();
    }

    void warmHome(int edge) {
        // Start disk decoding alongside the library query. Never use a saved URL
        // for a network request until a live row actually asks for it.
        disk.execute(() -> {
            String[] urls = home.getString("covers", "").split("\n");
            main.post(() -> {
                for (String url : urls) preload(url, edge, 0);
            });
        });
    }

    void nextRow(List<String> urls, int edge) {
        ahead++;
        for (String url : urls) preload(url, edge, ahead);
    }

    private void preload(String url, int edge, int row) {
        if (!url.startsWith("https://")) return;
        String key = edge + "/" + url;
        if (memory.get(key) != null || coolingDown(key)) return;
        RequestGroup group = pending.get(key);
        if (group != null) {
            if (row != 0) group.ahead = row;
            return;
        }
        group = new RequestGroup();
        group.ahead = row;
        pending.put(key, group);
        readArtwork(key, group, url, edge);
    }

    interface BitmapSource { Bitmap read(); }

    void loadBitmap(ImageView image, String key, BitmapSource source, Runnable loaded) {
        RequestGroup group = bind(image, key, loaded);
        if (group != null) decodeAsync(downloads, key, group, source);
    }

    /** Directory browsing may read existing pictures, but scrolling must not start a download. */
    Bitmap cachedPicture(String url, int edge) {
        if (!url.startsWith("https://")) return null;
        Bitmap hit = memory.get(edge + "/" + url);
        // The gallery and the history hero may still hold a decode of a disk-evicted image.
        if (hit == null) hit = memory.get("360/" + url);
        if (hit == null && edge >= 720) hit = memory.get("1680/" + url);
        return hit != null ? hit : fetch(url, edge, true);
    }

    void loadLocal(ImageView image, String key, BitmapSource source, Runnable loaded) {
        RequestGroup group = bind(image, key, loaded);
        if (group != null) decodeAsync(disk, key, group, source);
    }

    private boolean coolingDown(String key) {
        Long retryAt = failures.get(key);
        return retryAt != null && retryAt > SystemClock.uptimeMillis();
    }

    private RequestGroup bind(ImageView image, String key, Runnable loaded) {
        if (key.equals(image.getTag()) && image.getDrawable() != null) {
            if (loaded != null) loaded.run();
            return null;
        }
        if (!key.equals(image.getTag())) detach(image, image.getTag());
        else if (loading(image)) return null;
        image.setTag(key);
        image.animate().cancel();
        image.setAlpha(1f);
        Bitmap hit = memory.get(key);
        if (hit != null) {
            image.setImageBitmap(hit);
            if (loaded != null) loaded.run();
            return null;
        }
        image.setImageDrawable(null);
        if (coolingDown(key)) return null;
        Target target = new Target(image, key, loaded);
        image.addOnAttachStateChangeListener(target);
        RequestGroup requests = pending.get(key);
        if (requests != null) {
            requests.targets.add(target);
            return null;
        }
        final RequestGroup group = new RequestGroup();
        group.targets.add(target);
        pending.put(key, group);
        return group;
    }

    private void readArtwork(String key, RequestGroup group, String url, int edge) {
        disk.execute(() -> {
            if (group.canceled) return;
            Bitmap result = fetch(url, edge, true);
            if (!group.canceled && result != null) result.prepareToDraw();
            main.post(() -> {
                if (pending.get(key) != group) return;
                if (result != null) {
                    finish(key, group, result, false);
                } else if (!group.targets.isEmpty() || group.ahead != 0 && group.ahead == ahead) {
                    decodeAsync(downloads, key, group, () -> fetch(url, edge, false));
                } else {
                    pending.remove(key);
                }
            });
        });
    }

    // Read on the history worker, independently of the queue decoding the first
    // 18 posters. Never store a private capture under a public artwork URL.
    Bitmap prepareResume(Context context, RecentPlay play) {
        warmLocal(play.value("logo"), 780);
        if (warmLocal(play.value("backdrop"), 1680)) return null;
        int width = context.getResources().getDisplayMetrics().widthPixels;
        if (width >= 1920 && warmLocal(play.value("backdropOriginal"), Math.min(3840, width))) return null;
        Bitmap capture = WatchArtwork.load(context, play.row);
        if (capture != null) capture.prepareToDraw();
        return capture;
    }

    private boolean warmLocal(String url, int edge) {
        if (!url.startsWith("https://")) return false;
        String key = edge + "/" + url;
        if (memory.get(key) != null) return true;
        Bitmap image = fetch(url, edge, true);
        if (image == null) return false;
        image.prepareToDraw();
        memory.put(key, image);
        return true;
    }

    private void decodeAsync(ExecutorService workers, String key, RequestGroup group, BitmapSource source) {
        workers.execute(() -> {
            if (group.canceled) return;
            Bitmap result = source.read();
            if (!group.canceled && result != null) result.prepareToDraw();
            main.post(() -> finish(key, group, result, workers == downloads));
        });
    }

    private void finish(String key, RequestGroup group, Bitmap result, boolean rememberFailure) {
        if (pending.get(key) != group) return;
        pending.remove(key);
        if (result != null) memory.put(key, result);
        else if (rememberFailure) failures.put(key, SystemClock.uptimeMillis() + 30000);
        for (Target entry : group.targets) {
            ImageView view = entry.image.get();
            if (view == null) continue;
            view.removeOnAttachStateChangeListener(entry);
            if (result == null || !key.equals(view.getTag())) continue;
            view.setImageBitmap(result);
            if (entry.loaded != null) entry.loaded.run();
        }
    }

    private Bitmap fetch(String url, int maxEdge, boolean cachedOnly) {
        try {
            Request.Builder request = new Request.Builder().url(url);
            if (cachedOnly) request.cacheControl(CacheControl.FORCE_CACHE);
            try (Response response = http.newCall(request.build()).execute()) {
                return response.isSuccessful() ? decode(response.body(), maxEdge) : null;
            }
        } catch (IOException | IllegalArgumentException | OutOfMemoryError ignored) {
            return null;
        }
    }

    Bitmap decode(ResponseBody body, int maxEdge) throws IOException {
        if (body == null || body.contentLength() > MAX_BYTES) return null;
        // Bound unknown-length responses too. Peek reads the bounds without
        // consuming the original buffer or writing a second copy to disk.
        okio.BufferedSource source = body.source();
        if (source.request(MAX_BYTES + 1L)) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeStream(source.peek().inputStream(), null, options);
        if (!sample(options, maxEdge)) return null;
        return BitmapFactory.decodeStream(source.inputStream(), null, options);
    }

    static Bitmap decodeFile(File encoded, int maxEdge) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(encoded.getAbsolutePath(), options);
        if (!sample(options, maxEdge)) return null;
        return BitmapFactory.decodeFile(encoded.getAbsolutePath(), options);
    }

    private static boolean sample(BitmapFactory.Options options, int maxEdge) {
        if (options.outWidth <= 0 || options.outHeight <= 0 || maxEdge < 1) return false;
        int longest = Math.max(options.outWidth, options.outHeight);
        long decodedBytes = (long) options.outWidth * options.outHeight * 4;
        long budget = Math.min(32L << 20, Runtime.getRuntime().maxMemory() / 12);
        options.inSampleSize = 1;
        while (longest / options.inSampleSize > maxEdge * 1.5f
                || decodedBytes / options.inSampleSize / options.inSampleSize > budget) {
            options.inSampleSize *= 2;
        }
        options.inJustDecodeBounds = false;
        return true;
    }
}

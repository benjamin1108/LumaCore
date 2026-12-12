package dev.luma.tv;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.widget.ImageView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONObject;

/** Actual source artwork for library items that don't yet have a metadata poster. */
final class PosterPreview {
    // Drive thumbnail URLs can be signed. Keep the URL in RAM and cache only the decoded pixels.
    private static final LruCache<String, String> links = new LruCache<>(16384);
    private static final LruCache<String, Long> refreshedFolders = new LruCache<>(512);
    private static final Object[] folderReads = {new Object(), new Object(), new Object(), new Object()};
    private static final OkHttpClient images = new OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS)
            .followSslRedirects(false).build();
    private static int sinceTrim;

    private PosterPreview() {}

    static void remember(PosterLibrary.Item item, String link) {
        remember(item.key, link);
    }

    private static void remember(String key, String link) {
        links.put(key, safeLink(link));
    }

    private static String safeLink(String link) {
        HttpUrl parsed = link != null && link.startsWith("https://") && link.length() <= 8192 ? HttpUrl.parse(link) : null;
        return parsed != null && parsed.username().isEmpty() && parsed.password().isEmpty() ? link : "";
    }

    static void load(Context context, PosterLibrary.Item file, JSONObject historyRow, ImageView target, int maxEdge) {
        load(context, file, historyRow, target, maxEdge, null);
    }

    static void load(Context context, PosterLibrary.Item file, JSONObject historyRow, ImageView target, int maxEdge, Runnable loaded) {
        Context app = context.getApplicationContext();
        String link = links.get(file.key);
        long watched = historyRow == null ? 0 : historyRow.optLong("updatedAt");
        String key = "preview/" + file.key + "/" + file.size + "/" + watched + "/" + maxEdge + "/" + (link != null);
        PosterWallArtwork.get(app).loadBitmap(target, key, () -> {
            try {
                Bitmap captured = WatchArtwork.load(app, historyRow, maxEdge);
                if (captured != null) return captured;
                if (CoreBridge.DRIVE_LOCAL.equals(file.mode)) return local(app, file, Math.min(960, maxEdge));
                return cloud(app, file, link, maxEdge);
            } catch (IOException | RuntimeException | OutOfMemoryError unavailable) {
                return null;
            }
        }, loaded);
    }

    @SuppressWarnings("deprecation")
    private static Bitmap local(Context app, PosterLibrary.Item file, int edge) throws IOException {
        Uri uri = Uri.parse(file.directUri);
        if ("content".equals(uri.getScheme()) && Build.VERSION.SDK_INT >= 29) {
            return app.getContentResolver().loadThumbnail(uri, new Size(edge, edge), null);
        }
        if (!"file".equals(uri.getScheme()) || uri.getPath() == null) return null;
        File media = new File(uri.getPath());
        String base = FolderMediaHelper.stripExtension(media.getName());
        for (String name : new String[]{base + "-poster.jpg", base + ".jpg"}) {
            File poster = new File(media.getParentFile(), name);
            if (poster.isFile()) {
                Bitmap cover = PosterWallArtwork.decodeFile(poster, edge);
                if (cover != null) return cover;
            }
        }
        if (Build.VERSION.SDK_INT >= 29) return ThumbnailUtils.createVideoThumbnail(media, new Size(edge, edge), null);
        return ThumbnailUtils.createVideoThumbnail(media.getAbsolutePath(), MediaStore.Video.Thumbnails.MINI_KIND);
    }

    private static File previewFile(Context app, String key, long size) {
        return new File(new File(app.getCacheDir(), "drive-previews"),
                SubtitleMemory.digest(key + "/" + size) + ".jpg");
    }

    static Bitmap cached(Context app, String key, long size, int edge) {
        File jpeg = previewFile(app, key, size);
        return jpeg.isFile() ? PosterWallArtwork.decodeFile(jpeg, edge) : null;
    }

    private static Bitmap cloud(Context app, PosterLibrary.Item file, String link, int edge) throws IOException {
        Bitmap cached = cached(app, file.key, file.size, edge);
        if (cached != null) return cached;
        if (link == null && !PosterAutoSync.running()) link = refreshPreviewLinks(app, file);
        if (link == null || link.isEmpty()) return null;
        return download(app, file.key, file.size, link);
    }

    /** Only use a thumbnail supplied in the open directory. Never fetch another folder here. */
    static void loadListed(Context context, String key, long size, String thumbnail, ImageView target, Runnable loaded) {
        String link = safeLink(thumbnail);
        if (link.isEmpty()) return;
        Context app = context.getApplicationContext();
        PosterWallArtwork.get(app).loadBitmap(target, "listing/" + key + "/" + size, () -> {
            try {
                Bitmap cached = cached(app, key, size, 720);
                return cached != null ? cached : download(app, key, size, link);
            } catch (IOException | RuntimeException | OutOfMemoryError unavailable) {
                return null;
            }
        }, loaded);
    }

    private static Bitmap download(Context app, String key, long size, String link) throws IOException {
        File jpeg = previewFile(app, key, size);
        File dir = jpeg.getParentFile();
        Bitmap preview;
        try (Response response = images.newCall(new Request.Builder().url(link).build()).execute()) {
            preview = response.isSuccessful() ? PosterWallArtwork.get(app).decode(response.body(), 720) : null;
        }
        if (preview == null || (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory())) return preview;
        File tmp = File.createTempFile("preview-", ".tmp", dir);
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                if (!preview.compress(Bitmap.CompressFormat.JPEG, 85, out)) return preview;
            }
            if (tmp.renameTo(jpeg)) trimPeriodically(dir);
        } finally {
            tmp.delete();
        }
        return preview;
    }

    private static synchronized void trimPeriodically(File dir) {
        if (sinceTrim++ % 16 == 0) WatchArtwork.trim(dir, 1024, 64L << 20);
    }

    // On a cold start the library can still be fresh while the transient thumbnail links are gone.
    // A single visible folder listing supplies fresh links for all its siblings.
    private static String refreshPreviewLinks(Context app, PosterLibrary.Item file) {
        if (!CoreBridge.DRIVE_XUNLEI.equals(file.mode) && !CoreBridge.DRIVE_QUARK.equals(file.mode)) return null;
        String folder = PosterLibrary.keyOf(file.mode, file.scope, file.folderId);
        synchronized (folderReads[folder.hashCode() & (folderReads.length - 1)]) {
            String known = links.get(file.key);
            if (known != null) return known;
            return readPreviewFolder(app, file, folder);
        }
    }

    private static String readPreviewFolder(Context app, PosterLibrary.Item file, String folder) {
        long now = SystemClock.uptimeMillis();
        Long previous = refreshedFolders.get(folder);
        if (previous != null && now - previous < TimeUnit.MINUTES.toMillis(5)) return null;
        refreshedFolders.put(folder, now);
        try {
            PosterDirectories directory = new PosterDirectories(app, file.mode);
            String cursor = "";
            // Bound background requests for a large root. A full source sync visits every page.
            for (int pageNumber = 1; pageNumber <= 3; pageNumber++) {
                if (!file.scope.equals(PosterLibrary.account(app, file.mode))) return null;
                PosterLibraryScanner.Page page = directory.read(file.folderId, cursor, pageNumber, new CancellationSignal());
                if (!file.scope.equals(PosterLibrary.account(app, file.mode))) return null;
                for (FolderMediaHelper.SiblingItem sibling : page.entries) {
                    if (!sibling.directory && FolderMediaHelper.isVideoFilename(sibling.name)) {
                        remember(PosterLibrary.keyOf(file.mode, file.scope, sibling.space, sibling.id), sibling.thumbnail);
                    }
                }
                if (!page.hasMore || links.get(file.key) != null) break;
                cursor = page.nextCursor;
            }
        } catch (Exception unavailable) {
            return null;
        }
        return links.get(file.key);
    }
}

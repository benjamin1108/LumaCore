package dev.luma.tv;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import androidx.media3.common.text.Cue;
import dev.luma.tv.drive.QuarkDrive;
import dev.luma.tv.drive.XunleiAuth;
import dev.luma.tv.drive.XunleiCatalog;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;

/**
 * Public facade over package-private LumaCore playback, history, subtitle & HTTP engines,
 * plus unified cloud stream & cloud sidecar subtitle resolution.
 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class CoreBridge {
    public static final String DRIVE_XUNLEI = WatchHistory.DRIVE_XUNLEI;
    public static final String DRIVE_QUARK = MediaHttp.QUARK_NATIVE;
    public static final String DRIVE_LOCAL = WatchHistory.DRIVE_LOCAL;
    public static final String DRIVE_STREAM = WatchHistory.DRIVE_STREAM;

    public static final String EXTRA_CLOUD_SUB_IDS = "cloudSubIds";
    public static final String EXTRA_CLOUD_SUB_SPACES = "cloudSubSpaces";
    public static final String EXTRA_CLOUD_SUB_NAMES = "cloudSubNames";

    private CoreBridge() {}

    // ---- WatchHistory facade ----

    public static List<JSONObject> historyAll(Context c) {
        return new WatchHistory(c).all();
    }

    public static JSONObject historyFindMatch(Context c, String drive, String fileId, String uri, String filename) {
        return new WatchHistory(c).findMatch(drive, fileId, uri, filename);
    }

    public static void historyRecord(Context c, Intent media, long position, long duration) {
        try {
            new WatchHistory(c).record(media, position, duration);
        } catch (Exception ignored) {
        }
    }

    public static void historyRemoveKey(Context c, String key) {
        try {
            new WatchHistory(c).removeKey(key);
        } catch (IOException ignored) {
        }
    }

    public static void historyRemoveDrive(Context c, String driveId) {
        try {
            new WatchHistory(c).removeDrive(driveId);
        } catch (Exception ignored) {
        }
    }

    public static void historyClear(Context c) {
        try {
            new WatchHistory(c).clear();
        } catch (IOException ignored) {
        }
    }

    public static Intent historyRestoreIntent(Context c, JSONObject row, boolean fromBeginning) {
        return new WatchHistory(c).restore(c, PlaybackActivity.class, row, fromBeginning);
    }

    public static String historyStableKey(JSONObject row) {
        return WatchHistory.stableKey(row);
    }

    public static String historySourceLabel(JSONObject row) {
        return WatchHistory.sourceLabel(row);
    }

    public static float historyProgressRatio(JSONObject row) {
        return WatchHistory.progressRatio(row);
    }

    public static boolean historyIsCompleted(JSONObject row) {
        return WatchHistory.isCompleted(row);
    }

    public static String formatTime(long ms) {
        return WatchHistory.time(ms);
    }

    public static String formatSize(long bytes) {
        if (bytes <= 0) return "";
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0));
        }
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.US, "%.0f KB", Math.max(1.0, bytes / 1024.0));
    }

    public static String formatSpeed(long bytesPerSec) {
        if (bytesPerSec <= 0) return "0 KB/s";
        if (bytesPerSec >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB/s", bytesPerSec / (1024.0 * 1024.0));
        }
        return String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1024.0);
    }

    // ---- Cloud Playable Stream Resolution ----

    public static final class ResolvedMedia {
        public final String url;
        public final String userAgent;
        public final String subtitleGcid;
        public final String variantLabel;
        public final List<XunleiCatalog.Variant> variants;

        ResolvedMedia(
                String url,
                String userAgent,
                String subtitleGcid,
                String variantLabel,
                List<XunleiCatalog.Variant> variants) {
            this.url = url;
            this.userAgent = userAgent;
            this.subtitleGcid = subtitleGcid == null ? "" : subtitleGcid;
            this.variantLabel = variantLabel == null ? "" : variantLabel;
            this.variants = variants == null ? Collections.emptyList() : variants;
        }
    }

    public static ResolvedMedia resolveCloudMedia(
            Context context, String driveId, String fileId, String space, String preferredLabel)
            throws IOException {
        if (DRIVE_XUNLEI.equals(driveId)) {
            XunleiCatalog catalog = XunleiAuth.restoreCatalog(context);
            if (catalog == null) throw new PosterDirectories.XunleiUnauthedException("迅雷云盘未登录或会话已失效，请重新扫码。");
            List<XunleiCatalog.Variant> list = catalog.variants(fileId, space == null ? "" : space);
            if (list.isEmpty()) throw new IOException("该迅雷文件暂无可用播放地址。");
            XunleiCatalog.Variant chosen = null;
            if (!TextUtils.isEmpty(preferredLabel)) {
                for (XunleiCatalog.Variant v : list) {
                    if (preferredLabel.equals(v.label)) {
                        chosen = v;
                        break;
                    }
                }
            }
            if (chosen == null) {
                for (XunleiCatalog.Variant v : list) {
                    if (v.original) {
                        chosen = v;
                        break;
                    }
                }
            }
            if (chosen == null) {
                for (XunleiCatalog.Variant v : list) {
                    if (v.isDefault) {
                        chosen = v;
                        break;
                    }
                }
            }
            if (chosen == null) chosen = list.get(0);
            return new ResolvedMedia(
                    chosen.url,
                    XunleiAuth.DOWNLOAD_USER_AGENT,
                    chosen.subtitleGcid,
                    chosen.label,
                    list);
        } else if (DRIVE_QUARK.equals(driveId) || "quark".equals(driveId)) {
            String direct = QuarkDrive.resolveOriginalUrl(context, fileId);
            return new ResolvedMedia(
                    direct,
                    QuarkDrive.USER_AGENT,
                    "",
                    "原画直链",
                    Collections.emptyList());
        }
        throw new IOException("未知的云盘类型：" + driveId);
    }

    // ---- Zero-reload Subtitle Deck (file://, content://, and cloud sidecar subtitles) ----

    public static final class SubtitleDeck {
        private final SidecarSubtitle delegate;
        public final String label;

        private SubtitleDeck(SidecarSubtitle delegate, String label) {
            this.delegate = delegate;
            this.label = label == null ? "" : label;
        }

        public boolean isEmpty() {
            return delegate == null || delegate.isEmpty();
        }

        public List<Cue> cuesAt(long positionMs, long offsetMs) {
            return delegate == null ? Collections.emptyList() : delegate.cuesAt(positionMs, offsetMs);
        }

        SubtitleTimeline.Match compareTiming(List<SubtitleTimeline.Point> anchors) {
            if (delegate == null || anchors.size() < 3) return SubtitleTimeline.Match.NONE;
            return SubtitleTimeline.match(anchors, delegate.timeline());
        }

        public long nearestCueStartMs(long positionMs) {
            if (delegate == null || delegate.isEmpty()) return -1L;
            List<Cue> active = delegate.cuesAt(positionMs, 0L);
            return active.isEmpty() ? -1L : positionMs;
        }
    }

    public static SubtitleDeck loadLocalOrContentSubtitle(Context context, String uriString, String label)
            throws IOException {
        if (TextUtils.isEmpty(uriString)) throw new IOException("字幕路径为空。");
        Uri uri = Uri.parse(uriString);
        String scheme = uri.getScheme();
        if ("file".equalsIgnoreCase(scheme)) {
            return new SubtitleDeck(SidecarSubtitle.loadFromFileUri(uriString), label);
        }
        if ("content".equalsIgnoreCase(scheme)) {
            try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("无法读取本地外挂字幕。");
                byte[] bytes = readBounded(in, 8 * 1024 * 1024);
                return new SubtitleDeck(SidecarSubtitle.parse(decodeSmart(bytes)), label);
            }
        }
        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
            return loadHttpSubtitle(context, null, uriString, null, label);
        }
        throw new IOException("不支持的字幕协议：" + scheme);
    }

    public static SubtitleDeck loadCloudSidecarSubtitle(
            Context context, String driveId, String fileId, String space, String label)
            throws IOException {
        ResolvedMedia resolved = resolveCloudMedia(context, driveId, fileId, space, null);
        return loadHttpSubtitle(context, driveId, resolved.url, resolved.userAgent, label);
    }

    public static SubtitleDeck loadHttpSubtitle(
            Context context, String driveId, String url, String userAgent, String label)
            throws IOException {
        OkHttpClient http = MediaHttp.create(context, driveId == null ? "" : driveId);
        Request.Builder rb = new Request.Builder().url(url);
        if (!TextUtils.isEmpty(userAgent)) rb.header("User-Agent", userAgent);
        try (Response res = http.newCall(rb.build()).execute()) {
            if (!res.isSuccessful()) throw new IOException("下载外挂字幕失败（HTTP " + res.code() + "）。");
            ResponseBody body = res.body();
            if (body == null) throw new IOException("外挂字幕内容为空。");
            byte[] bytes = readBounded(body.byteStream(), 8 * 1024 * 1024);
            return new SubtitleDeck(SidecarSubtitle.parse(decodeSmart(bytes)), label);
        }
    }

    private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(32768);
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            total += n;
            if (total > maxBytes) throw new IOException("字幕文件体积超过 8MB 限制。");
            out.write(buf, 0, n);
        }
        if (total == 0) throw new IOException("字幕文件为空。");
        return out.toByteArray();
    }

    private static String decodeSmart(byte[] b) {
        if (b.length >= 2
                && ((b[0] == (byte) 0xff && b[1] == (byte) 0xfe)
                        || (b[0] == (byte) 0xfe && b[1] == (byte) 0xff))) {
            return new String(b, StandardCharsets.UTF_16);
        }
        int start = (b.length >= 3 && b[0] == (byte) 0xef && b[1] == (byte) 0xbb && b[2] == (byte) 0xbf) ? 3 : 0;
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .decode(ByteBuffer.wrap(b, start, b.length - start))
                    .toString();
        } catch (CharacterCodingException e) {
            try {
                return new String(b, Charset.forName("GB18030"));
            } catch (Exception ignored) {
                return new String(b, StandardCharsets.UTF_8);
            }
        }
    }

    public static long clearRuntimeCaches(Context c) {
        long freed = 0L;
        freed += deleteRecursive(new File(c.getCacheDir(), "stream-ring"));
        freed += deleteRecursive(new File(c.getCacheDir(), "matched-subtitles"));
        return freed;
    }

    private static long deleteRecursive(File f) {
        if (f == null || !f.exists()) return 0L;
        if (!f.isDirectory()) {
            long size = f.length();
            return f.delete() ? size : 0L;
        }
        long bytes = 0L;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) bytes += deleteRecursive(k);
        }
        f.delete();
        return bytes;
    }
}

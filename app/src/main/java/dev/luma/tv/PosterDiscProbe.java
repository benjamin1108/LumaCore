package dev.luma.tv;

import android.content.Context;
import android.os.CancellationSignal;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.json.JSONArray;
import org.json.JSONObject;

/** Resolve one HDMV feature and keep only stable identifiers, extents and cut times. */
final class PosterDiscProbe implements PosterLibraryScanner.DiscProbe {
    private static final ExecutorService playlistReads = Executors.newFixedThreadPool(3);
    private final Context context;
    private final String mode;
    private final CancellationSignal cancel;
    private final PosterDirectories directories;

    PosterDiscProbe(Context context, String mode, CancellationSignal cancel) {
        this.context = context.getApplicationContext();
        this.mode = mode;
        this.cancel = cancel;
        directories = new PosterDirectories(context, mode);
    }
    private void check() { if (cancel != null) cancel.throwIfCanceled(); }

    private Map<String, FolderMediaHelper.SiblingItem> list(String folder) throws Exception {
        Map<String, FolderMediaHelper.SiblingItem> result = new HashMap<>();
        String cursor = "";
        Set<String> seen = new HashSet<>();
        for (int page = 1; page <= 1000; page++) {
            check();
            PosterLibraryScanner.Page p = directories.read(folder, cursor, page, cancel);
            int before = result.size();
            for (FolderMediaHelper.SiblingItem f : p.entries) {
                result.put(f.name.toLowerCase(Locale.ROOT), f);
            }
            if (!p.hasMore) return result;
            cursor = p.nextCursor;
            if ((!cursor.isEmpty() && !seen.add(cursor)) || result.size() == before)
                throw new IOException("原盘目录分页未完成");
        }
        throw new IOException("原盘目录超出读取上限");
    }
    private byte[] readFile(FolderMediaHelper.SiblingItem file, int count) throws IOException {
        check();
        try (DiscResource source = new DiscResource(context, mode, file, cancel, false)) {
            return source.read(0, (int) Math.min(source.size(), count));
        }
    }
    private static BluRayPlaylist parse(String name, byte[] bytes) {
        try { return BluRayPlaylist.parse(name, bytes); }
        catch (IOException invalid) { return null; }
    }

    @Override public String folder(String bdmvId) throws Exception {
        Map<String, FolderMediaHelper.SiblingItem> root = list(bdmvId);
        Set<String> wrappers = new HashSet<>();
        wrappers.add(bdmvId);
        while (!root.containsKey("playlist") && !root.containsKey("stream") && wrappers.size() < 5) {
            FolderMediaHelper.SiblingItem nested = root.get("bdmv");
            if (nested == null || !nested.directory || !wrappers.add(nested.id)) break;
            root = list(nested.id);
        }
        FolderMediaHelper.SiblingItem playlist = root.get("playlist"), stream = root.get("stream"), clpi = root.get("clipinf");
        if (playlist == null || stream == null || !playlist.directory || !stream.directory) return "";
        Map<String, FolderMediaHelper.SiblingItem> streams = list(stream.id);
        Map<String, FolderMediaHelper.SiblingItem> clocks = clpi != null && clpi.directory
                ? list(clpi.id) : java.util.Collections.emptyMap();
        List<Callable<BluRayPlaylist>> jobs = new ArrayList<>();
        for (FolderMediaHelper.SiblingItem f : list(playlist.id).values()) {
            if (!f.directory && isPlaylist(f.name, f.size)) {
                jobs.add(() -> parse(f.name, readFile(f, DiscImage.MAX_READ)));
            }
        }
        List<BluRayPlaylist> candidates = new ArrayList<>();
        // Keep the shared executor's queue bounded and cancellation responsive even on heavily authored discs.
        for (int i = 0; i < jobs.size(); i += 3) {
            check();
            List<Future<BluRayPlaylist>> group = playlistReads.invokeAll(jobs.subList(i, Math.min(i + 3, jobs.size())));
            for (Future<BluRayPlaylist> f : group) {
                BluRayPlaylist p;
                try { p = f.get(); }
                catch (ExecutionException e) {
                    if (e.getCause() instanceof Exception) throw (Exception) e.getCause();
                    throw e;
                }
                if (p == null) continue;
                boolean complete = true;
                for (BluRayPlaylist.Clip clip : p.clips) {
                    if (findStream(streams, clip.id) == null) { complete = false; break; }
                }
                if (complete) candidates.add(p);
            }
        }
        BluRayPlaylist main = BluRayPlaylist.selectMain(candidates);
        if (main == null) return "";
        return manifest(main, (clip) -> {
            FolderMediaHelper.SiblingItem f = findStream(streams, clip.id);
            FolderMediaHelper.SiblingItem clock = clocks.get(clip.id + ".clpi");
            try (DiscResource source = new DiscResource(context, mode, f, cancel, false)) {
                return track(f, source.size(), new JSONArray(), source.size(),
                        source.read(0, (int) Math.min(source.size(), 6144)),
                        clock == null ? null : readFile(clock, DiscImage.MAX_READ), clip);
            }
        });
    }
    private static FolderMediaHelper.SiblingItem findStream(Map<String, FolderMediaHelper.SiblingItem> files, String id) {
        FolderMediaHelper.SiblingItem file = files.get(id + ".m2ts");
        return file != null ? file : files.get(id + ".mts");
    }
    private static boolean isPlaylist(String name, long size) {
        return name.toLowerCase(Locale.ROOT).endsWith(".mpls")
                && (size <= 0 || size >= 40 && size <= DiscImage.MAX_READ);
    }

    @Override public String iso(FolderMediaHelper.SiblingItem iso) throws Exception {
        try (DiscResource source = new DiscResource(context, mode, iso, cancel, false)) {
            DiscImage image = DiscImage.inspect(source);
            if (image.kind != DiscImage.Kind.BLURAY) return "";
            List<BluRayPlaylist> candidates = new ArrayList<>();
            for (String name : image.list("BDMV/PLAYLIST")) {
                check();
                DiscImage.File file = image.file("BDMV/PLAYLIST/" + name);
                if (file == null || !isPlaylist(name, file.size)) continue;
                BluRayPlaylist p = parse(name, image.read(file, 0, (int) file.size));
                if (p == null) continue;
                boolean complete = true;
                for (BluRayPlaylist.Clip clip : p.clips) {
                    if (image.file("BDMV/STREAM/" + clip.id + ".m2ts") == null) { complete = false; break; }
                }
                if (complete) candidates.add(p);
            }
            BluRayPlaylist main = BluRayPlaylist.selectMain(candidates);
            if (main == null) return "";
            return manifest(main, clip -> {
                DiscImage.File media = image.file("BDMV/STREAM/" + clip.id + ".m2ts");
                DiscImage.File clock = image.file("BDMV/CLIPINF/" + clip.id + ".clpi");
                JSONArray ranges = new JSONArray();
                for (DiscImage.Extent extent : media.extents) ranges.put(extent.offset).put(extent.length);
                return track(iso, source.size(), ranges, media.size, image.read(media, 0, (int) Math.min(media.size, 6144)),
                        clock == null ? null : image.read(clock, 0, (int) Math.min(clock.size, 1024 * 1024)), clip);
            });
        }
    }
    private interface ReadTrack { JSONObject read(BluRayPlaylist.Clip clip) throws Exception; }
    private String manifest(BluRayPlaylist main, ReadTrack reader) throws Exception {
        JSONObject tracks = new JSONObject();
        JSONArray cuts = new JSONArray();
        for (BluRayPlaylist.Clip clip : main.clips) {
            check();
            String key = clip.id + "-" + clip.stcId;
            JSONObject track = tracks.optJSONObject(key);
            if (track == null) {
                track = reader.read(clip);
                if (track == null) return "";
                tracks.put(key, track);
            }
            long origin = track.getLong("origin");
            if (clip.in45k < origin || clip.out45k <= clip.in45k) return "";
            cuts.put(new JSONArray().put(key).put(clip.in45k - origin).put(clip.out45k - origin));
        }
        return new JSONObject().put("playlist", main.filename).put("tracks", tracks).put("cuts", cuts).toString();
    }
    private static JSONObject track(FolderMediaHelper.SiblingItem resource, long resourceSize, JSONArray ranges, long size,
                                     byte[] header, byte[] clpi, BluRayPlaylist.Clip clip) throws Exception {
        int packet = packetSize(header);
        if (packet == 0 || size < packet) return null;
        long origin;
        if (clpi != null) {
            BluRayPlaylist.Clock clock;
            try { clock = BluRayPlaylist.clock(clpi, clip.stcId); }
            catch (IOException malformed) { return null; }
            if (!clock.first) return null;
            origin = clock.start45k;
        } else {
            origin = firstPts45k(header, packet);
            if (origin < 0) return null;
        }
        return new JSONObject().put("id", resource.id).put("space", resource.space).put("uri", resource.directUri)
                .put("resourceSize", resourceSize).put("size", size).put("ranges", ranges)
                .put("packet", packet).put("origin", origin);
    }
    static int packetSize(byte[] bytes) {
        for (int stride : new int[]{192, 188}) {
            int prefix = stride - 188;
            if (bytes.length > prefix + 4 * stride && bytes[prefix] == 0x47 && bytes[prefix + stride] == 0x47
                    && bytes[prefix + 2 * stride] == 0x47 && bytes[prefix + 3 * stride] == 0x47
                    && bytes[prefix + 4 * stride] == 0x47) return stride;
        }
        return 0;
    }
    private static long firstPts45k(byte[] bytes, int packet) {
        for (int i = packet - 188; i + 188 <= bytes.length; i += packet) {
            if ((bytes[i+1] & 64) == 0 || (bytes[i+3] & 16) == 0) continue;
            int p = i + 4;
            if ((bytes[i+3] & 32) != 0) p += 1 + (bytes[p] & 255);
            if (p + 14 > i + 188 || bytes[p] != 0 || bytes[p+1] != 0 || bytes[p+2] != 1
                    || (bytes[p+3] & 240) != 224 || (bytes[p+7] & 128) == 0) continue;
            p += 9;
            long pts = ((long)(bytes[p] & 14) << 29) | ((long)(bytes[p+1] & 255) << 22)
                    | ((long)(bytes[p+2] & 254) << 14) | ((bytes[p+3] & 255) << 7) | ((bytes[p+4] & 254) >> 1);
            return pts / 2;
        }
        return -1;
    }
}

package dev.luma.tv;

import android.content.Context;
import java.util.List;
import org.json.JSONObject;

/** A history record belongs to one specific edition or episode, even on a grouped poster. */
final class RecentPlay {
    // A short accidental open is still available in history, but has no useful resume point.
    private static final long MIN_RESUME_MS = 10_000;
    final JSONObject row;
    final PosterWallTitle title;
    final PosterLibrary.Item file;
    final String name, episode;
    final long position, duration;

    RecentPlay(JSONObject row, PosterWallTitle title, PosterLibrary.Item file) {
        this.row = row;
        this.title = title;
        this.file = file;
        MediaTitleParser.Info parsed = file != null ? file.parsed : MediaTitleParser.parse(row.optString("title"));
        name = title != null ? title.name() : !parsed.cleanTitle.isEmpty()
                ? parsed.cleanTitle : row.optString("title", "未命名影片");
        episode = parsed.episodeBadge;
        position = Math.max(0, row.optLong("position"));
        duration = Math.max(0, row.optLong("duration"));
    }

    // WatchHistory writes newest first. Completing an episode must not resurface
    // an older unfinished episode, another edition, or an unrelated abandoned film.
    static JSONObject atLaunch(List<JSONObject> history) {
        if (history.isEmpty()) return null;
        JSONObject last = history.get(0);
        if (last.optLong("position") < MIN_RESUME_MS || last.optLong("duration") <= 0
                || WatchHistory.isCompleted(last) || last.optString("uri").isEmpty()) return null;
        return last;
    }

    // Resolve just this file and its local metadata alongside the library scan.
    // No network calls and no dependency on the size of the rest of the wall.
    static RecentPlay indexed(Context context, JSONObject row) {
        String drive = row.optString("drive");
        if ("quark".equals(drive)) drive = CoreBridge.DRIVE_QUARK;
        String id = row.optString("fileId"), space = row.optString("fileSpace"), uri = row.optString("uri");
        try {
            PosterWallTitle title = PosterLibrary.playbackAlias(context, drive, id, space, uri, null);
            if (title == null) return null;
            for (PosterLibrary.Item file : title.files) {
                if (!file.mode.equals(drive) || !matches(file, id, space, uri)) continue;
                title.meta = new PosterMetadata(context, PosterMetadata.Config.load(context)).cached(title);
                title.progress.put(file.key, row);
                return new RecentPlay(row, title, file);
            }
        } catch (java.io.IOException | RuntimeException unavailable) {
            // The normal library snapshot and the local watch image remain usable.
        }
        return null;
    }

    static boolean matches(PosterLibrary.Item file, String id, String space, String uri) {
        return !uri.isEmpty() && file.historyUri().equals(uri)
                || !id.isEmpty() && id.equals(file.id) && space.equals(file.space);
    }

    String value(String key) { return title == null ? "" : title.value(key); }

    String facts() {
        return PosterWallTitle.join("   ·   ", episode, title == null ? "" : title.release(),
                title == null ? "" : title.genres(), WatchHistory.sourceLabel(row));
    }

    String remaining() {
        if (WatchHistory.isCompleted(row)) return "已看完";
        if (duration <= 0) return position > 0 ? "已播 " + WatchHistory.time(position) : "尚未开始";
        long mins = (Math.max(0, duration - position) + 59_999) / 60_000;
        if (mins >= 60 && mins % 60 == 0) return "剩余 " + mins / 60 + " 小时";
        return "剩余 " + (mins >= 60 ? mins / 60 + " 小时 " : "") + mins % 60 + " 分钟";
    }

    float fraction() {
        return duration <= 0 ? 0f : WatchHistory.isCompleted(row) ? 1f : (float) position / duration;
    }
}

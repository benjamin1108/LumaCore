package dev.luma.tv;

import android.content.Intent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Smart folder analyzer for home-theater browsing:
 * 1) Automatically pairs sibling sidecar subtitle files (.srt, .ass, .ssa, .vtt) in the same directory.
 * 2) Builds a sorted episode playlist of all video files in the directory so PlaybackActivity
 *    supports Next/Prev Episode, Episode Drawer, and Auto-Play Next across Local, Xunlei, and Quark.
 */
public final class FolderMediaHelper {
    public static final String EXTRA_PLAYLIST_TITLES = "playlistTitles";
    public static final String EXTRA_PLAYLIST_URIS = "playlistUris";
    public static final String EXTRA_PLAYLIST_FILE_IDS = "playlistFileIds";
    public static final String EXTRA_PLAYLIST_SPACES = "playlistSpaces";
    public static final String EXTRA_PLAYLIST_SUB_URIS = "playlistSubUris";
    public static final String EXTRA_PLAYLIST_SUB_NAMES = "playlistSubNames";
    public static final String EXTRA_PLAYLIST_INDEX = "playlistIndex";

    public static final class SiblingItem {
        public final String id;
        public final String name;
        public final String space;
        public final String directUri;
        public final boolean directory;
        public final long size;

        public SiblingItem(String id, String name, String space, String directUri, boolean directory, long size) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.space = space == null ? "" : space;
            this.directUri = directUri == null ? "" : directUri;
            this.directory = directory;
            this.size = size;
        }
    }

    private FolderMediaHelper() {}

    public static boolean isSubtitleFilename(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".srt")
                || lower.endsWith(".ass")
                || lower.endsWith(".ssa")
                || lower.endsWith(".vtt")
                || lower.endsWith(".ttml");
    }

    public static String stripExtension(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** Finds all sidecar subtitle items in {@code siblings} matching {@code videoName}. */
    public static List<SiblingItem> findMatchingSubtitles(String videoName, List<SiblingItem> siblings) {
        List<SiblingItem> exact = new ArrayList<>();
        List<SiblingItem> loose = new ArrayList<>();
        if (videoName == null || siblings == null) return exact;

        String base = stripExtension(videoName).toLowerCase(Locale.ROOT);
        MediaTitleParser.Info vInfo = MediaTitleParser.parse(videoName);

        for (SiblingItem item : siblings) {
            if (item.directory || !isSubtitleFilename(item.name)) continue;
            String subLower = item.name.toLowerCase(Locale.ROOT);
            String subBase = stripExtension(item.name).toLowerCase(Locale.ROOT);
            if (subBase.equals(base) || subLower.startsWith(base + ".")) {
                exact.add(item);
            } else if (!vInfo.episodeBadge.isEmpty()
                    && subLower.contains(vInfo.episodeBadge.toLowerCase(Locale.ROOT))) {
                exact.add(item);
            } else if (vInfo.cleanTitle.length() >= 2
                    && subLower.contains(vInfo.cleanTitle.toLowerCase(Locale.ROOT))) {
                loose.add(item);
            }
        }
        if (!exact.isEmpty()) return exact;
        return loose;
    }

    /** Counts how many video files exist in the folder for series/episode context. */
    public static boolean isVideoFilename(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".mkv") || lower.endsWith(".mp4") || lower.endsWith(".mov")
                || lower.endsWith(".ts") || lower.endsWith(".m2ts") || lower.endsWith(".avi")
                || lower.endsWith(".webm") || lower.endsWith(".m4v") || lower.endsWith(".iso");
    }

    public static int countVideos(List<SiblingItem> siblings) {
        if (siblings == null) return 0;
        int n = 0;
        for (SiblingItem s : siblings) {
            if (!s.directory && isVideoFilename(s.name)) n++;
        }
        return n;
    }

    /** Attaches sibling episode queue + matched local/direct sidecar subtitles onto a PlaybackActivity Intent. */
    public static void attachFolderPlaylist(
            Intent intent,
            String activeId,
            String activeName,
            List<SiblingItem> siblings) {
        if (intent == null || siblings == null || siblings.isEmpty()) return;

        // 1. Attach direct sidecar subtitles for the active video if directUri is available (e.g. Local/USB)
        List<SiblingItem> matchedSubs = findMatchingSubtitles(activeName, siblings);
        ArrayList<String> subUris = new ArrayList<>();
        ArrayList<String> subNames = new ArrayList<>();
        for (SiblingItem sub : matchedSubs) {
            if (!sub.directUri.isEmpty()) {
                subUris.add(sub.directUri);
                subNames.add(sub.name);
            }
        }
        if (!subUris.isEmpty()) {
            intent.putStringArrayListExtra("subtitleUris", subUris);
            intent.putStringArrayListExtra("subtitleNames", subNames);
        }

        // 2. Collect and naturally sort all videos in this directory into an episode playlist
        List<SiblingItem> videos = new ArrayList<>();
        for (SiblingItem s : siblings) {
            if (!s.directory && isVideoFilename(s.name)) {
                videos.add(s);
            }
        }
        if (videos.size() <= 1) return;

        Collections.sort(videos, (a, b) -> compareEpisodeOrder(a.name, b.name));

        ArrayList<String> titles = new ArrayList<>(videos.size());
        ArrayList<String> uris = new ArrayList<>(videos.size());
        ArrayList<String> fileIds = new ArrayList<>(videos.size());
        ArrayList<String> spaces = new ArrayList<>(videos.size());
        ArrayList<String> firstSubUri = new ArrayList<>(videos.size());
        ArrayList<String> firstSubName = new ArrayList<>(videos.size());

        int activeIdx = -1;
        for (int i = 0; i < videos.size(); i++) {
            SiblingItem v = videos.get(i);
            titles.add(v.name);
            uris.add(v.directUri);
            fileIds.add(v.id);
            spaces.add(v.space);

            List<SiblingItem> epSubs = findMatchingSubtitles(v.name, siblings);
            if (!epSubs.isEmpty() && !epSubs.get(0).directUri.isEmpty()) {
                firstSubUri.add(epSubs.get(0).directUri);
                firstSubName.add(epSubs.get(0).name);
            } else {
                firstSubUri.add("");
                firstSubName.add("");
            }

            if ((!activeId.isEmpty() && activeId.equals(v.id))
                    || (activeIdx < 0 && v.name.equals(activeName))) {
                activeIdx = i;
            }
        }

        if (activeIdx >= 0) {
            intent.putStringArrayListExtra(EXTRA_PLAYLIST_TITLES, titles);
            intent.putStringArrayListExtra(EXTRA_PLAYLIST_URIS, uris);
            intent.putStringArrayListExtra(EXTRA_PLAYLIST_FILE_IDS, fileIds);
            intent.putStringArrayListExtra(EXTRA_PLAYLIST_SPACES, spaces);
            intent.putStringArrayListExtra(EXTRA_PLAYLIST_SUB_URIS, firstSubUri);
            intent.putStringArrayListExtra(EXTRA_PLAYLIST_SUB_NAMES, firstSubName);
            intent.putExtra(EXTRA_PLAYLIST_INDEX, activeIdx);
        }
    }

    public static int compareEpisodeOrder(String a, String b) {
        MediaTitleParser.Info ia = MediaTitleParser.parse(a);
        MediaTitleParser.Info ib = MediaTitleParser.parse(b);
        if (ia.episodeNumber > 0 && ib.episodeNumber > 0) {
            int sCmp = Integer.compare(ia.seasonNumber, ib.seasonNumber);
            if (sCmp != 0) return sCmp;
            int eCmp = Integer.compare(ia.episodeNumber, ib.episodeNumber);
            if (eCmp != 0) return eCmp;
        }
        return a.compareToIgnoreCase(b);
    }
}

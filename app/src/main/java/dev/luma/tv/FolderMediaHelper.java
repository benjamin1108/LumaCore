package dev.luma.tv;

import android.content.Intent;
import android.os.Bundle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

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
    private static final String EPISODE_SUBTITLES = "episodeSubtitles";
    static final String[] SUBTITLE_EXTRAS = {"subtitleUris", "subtitleNames",
            CoreBridge.EXTRA_CLOUD_SUB_IDS, CoreBridge.EXTRA_CLOUD_SUB_NAMES, CoreBridge.EXTRA_CLOUD_SUB_SPACES};

    public static final class SiblingItem {
        public final String id;
        public final String name;
        public final String space;
        public final String directUri;
        public final String thumbnail;
        final String scanParent;
        public final boolean directory;
        public final long size, addedAt;

        public SiblingItem(String id, String name, String space, String directUri, boolean directory, long size) {
            this(id, name, space, directUri, directory, size, "");
        }

        public SiblingItem(String id, String name, String space, String directUri, boolean directory, long size, String thumbnail) {
            this(id, name, space, directUri, directory, size, thumbnail, "");
        }
        SiblingItem(String id, String name, String space, String directUri, boolean directory, long size,
                    String thumbnail, String scanParent) {
            this(id, name, space, directUri, directory, size, thumbnail, scanParent, 0);
        }
        SiblingItem(String id, String name, String space, String directUri, boolean directory, long size,
                    String thumbnail, String scanParent, long addedAt) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.space = space == null ? "" : space;
            this.directUri = directUri == null ? "" : directUri;
            this.thumbnail = thumbnail == null ? "" : thumbnail;
            this.scanParent = scanParent;
            this.directory = directory;
            this.size = size;
            this.addedAt = Math.max(0, addedAt);
        }
    }

    private FolderMediaHelper() {}

    private static final Pattern SUBTITLE_SUFFIX = Pattern.compile(
            "(?i)(?:[. _+&（(【\\[-]+(?:zh(?:[-_](?:cn|tw|hk|sg|hans|hant))*|chs(?:eng)?|cht(?:eng)?|chi|zho|"
                    + "en(?:[-_](?:us|gb))?|eng|english|ja|jp|jpn|ko|kor|fr|fra|fre|de|deu|ger|es|spa|"
                    + "pt(?:[-_]br)?|por|it|ita|ru|rus|ar|ara|th|tha|vi|vie|id|ind|"
                    + "simplified|traditional|简体中文|繁体中文|简体|繁体|[简繁中]英(?:双语)?|双语|forced|sdh|cc|default)[)）】\\]]*)+$");

    public static boolean isSubtitleFilename(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".srt")
                || lower.endsWith(".ass")
                || lower.endsWith(".ssa")
                || lower.endsWith(".vtt");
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
        if (videoName == null || videoName.isEmpty() || siblings == null) return exact;

        String base = stripExtension(videoName).toLowerCase(Locale.ROOT);
        MediaTitleParser.Info vInfo = MediaTitleParser.parse(videoName);

        for (SiblingItem item : siblings) {
            if (item.directory || !isSubtitleFilename(item.name)) continue;
            String subBase = stripExtension(item.name).toLowerCase(Locale.ROOT);
            if (subBase.equals(base) || (subBase.startsWith(base)
                    && SUBTITLE_SUFFIX.matcher(subBase.substring(base.length())).matches())) {
                exact.add(item);
                continue;
            }
            String subTitle = SUBTITLE_SUFFIX.matcher(subBase).replaceFirst("");
            MediaTitleParser.Info sub = MediaTitleParser.parse(subTitle);
            if (vInfo.cleanTitle.equalsIgnoreCase(sub.cleanTitle)
                    && vInfo.seasonNumber == sub.seasonNumber
                    && vInfo.episodeNumber == sub.episodeNumber
                    && (vInfo.year.isEmpty() || sub.year.isEmpty() || vInfo.year.equals(sub.year))) {
                loose.add(item);
            }
        }
        List<SiblingItem> matches = exact.isEmpty() ? loose : exact;
        if (matches.size() > 1) Collections.sort(matches, (a, b) -> Integer.compare(
                subtitleOrder(a.name), subtitleOrder(b.name)));
        return matches;
    }

    private static int subtitleOrder(String name) {
        int rank = SubtitleLanguages.preferenceRank(name, "", "");
        return rank < 0 ? Integer.MAX_VALUE : rank;
    }

    /** Counts how many video files exist in the folder for series/episode context. */
    public static boolean isVideoFilename(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".mkv") || lower.endsWith(".mp4") || lower.endsWith(".mov")
                || lower.endsWith(".ts") || lower.endsWith(".m2ts") || lower.endsWith(".mts") || lower.endsWith(".avi")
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

        Bundle activeSubs = subtitleExtras(findMatchingSubtitles(activeName, siblings));
        if (!activeSubs.isEmpty()) intent.putExtras(activeSubs);

        // 2. Collect and naturally sort all videos in this directory into an episode playlist
        List<SiblingItem> videos = new ArrayList<>();
        for (SiblingItem s : siblings) {
            // A raw ISO URI cannot be played by the ordinary file queue.
            if (!s.directory && isVideoFilename(s.name) && !PosterLibraryPath.iso(s.name)) {
                videos.add(s);
            }
        }
        if (videos.size() <= 1) return;

        Collections.sort(videos, (a, b) -> compareEpisodeOrder(a.name, b.name));

        ArrayList<String> titles = new ArrayList<>(videos.size());
        ArrayList<String> uris = new ArrayList<>(videos.size());
        ArrayList<String> fileIds = new ArrayList<>(videos.size());
        ArrayList<String> spaces = new ArrayList<>(videos.size());
        Bundle episodeSubs = new Bundle();

        int activeIdx = -1;
        for (int i = 0; i < videos.size(); i++) {
            SiblingItem v = videos.get(i);
            titles.add(v.name);
            uris.add(v.directUri);
            fileIds.add(v.id);
            spaces.add(v.space);

            Bundle subs = v.name.equals(activeName) ? activeSubs : subtitleExtras(findMatchingSubtitles(v.name, siblings));
            if (!subs.isEmpty()) episodeSubs.putBundle(Integer.toString(i), subs);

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
            if (!episodeSubs.isEmpty()) intent.putExtra(EPISODE_SUBTITLES, episodeSubs);
            intent.putExtra(EXTRA_PLAYLIST_INDEX, activeIdx);
        }
    }

    private static Bundle subtitleExtras(List<SiblingItem> matches) {
        Bundle extras = new Bundle();
        ArrayList<String> uris = new ArrayList<>(), localNames = new ArrayList<>();
        ArrayList<String> ids = new ArrayList<>(), spaces = new ArrayList<>(), cloudNames = new ArrayList<>();
        for (SiblingItem sub : matches) {
            if (!sub.directUri.isEmpty()) {
                uris.add(sub.directUri);
                localNames.add(sub.name);
            } else if (!sub.id.isEmpty()) {
                ids.add(sub.id);
                spaces.add(sub.space);
                cloudNames.add(sub.name);
            }
        }
        if (!uris.isEmpty()) {
            extras.putStringArrayList("subtitleUris", uris);
            extras.putStringArrayList("subtitleNames", localNames);
        }
        if (!ids.isEmpty()) {
            extras.putStringArrayList(CoreBridge.EXTRA_CLOUD_SUB_IDS, ids);
            extras.putStringArrayList(CoreBridge.EXTRA_CLOUD_SUB_SPACES, spaces);
            extras.putStringArrayList(CoreBridge.EXTRA_CLOUD_SUB_NAMES, cloudNames);
        }
        return extras;
    }

    static void applyEpisodeSubtitles(Intent media, int index) {
        for (String name : SUBTITLE_EXTRAS) media.removeExtra(name);
        Bundle queue = media.getBundleExtra(EPISODE_SUBTITLES);
        if (queue != null) {
            Bundle subs = queue.getBundle(Integer.toString(index));
            if (subs != null) media.putExtras(subs);
            return;
        }
        // Playlists passed by an earlier release carry at most one local subtitle per episode.
        ArrayList<String> uris = media.getStringArrayListExtra(EXTRA_PLAYLIST_SUB_URIS);
        ArrayList<String> names = media.getStringArrayListExtra(EXTRA_PLAYLIST_SUB_NAMES);
        if (uris == null || index < 0 || index >= uris.size() || uris.get(index).isEmpty()) return;
        String name = names != null && index < names.size() ? names.get(index) : "外挂字幕";
        media.putStringArrayListExtra("subtitleUris", new ArrayList<>(Collections.singletonList(uris.get(index))));
        media.putStringArrayListExtra("subtitleNames", new ArrayList<>(Collections.singletonList(name)));
    }

    public static int compareEpisodeOrder(String a, String b) {
        int left = numericBasename(a), right = numericBasename(b);
        if (left >= 0 && right >= 0 && left != right) return Integer.compare(left, right);
        return compareEpisodeOrder(MediaTitleParser.parse(a), MediaTitleParser.parse(b));
    }

    static int numericBasename(String name) {
        String stem = stripExtension(name);
        if (stem.isEmpty() || stem.length() > 3) return -1;
        int number = 0;
        for (int i = 0; i < stem.length(); i++) {
            char c = stem.charAt(i);
            if (c < '0' || c > '9') return -1;
            number = number * 10 + c - '0';
        }
        return number;
    }

    static int compareEpisodeOrder(MediaTitleParser.Info ia, MediaTitleParser.Info ib) {
        boolean episodeA = ia.episodeNumber > 0;
        boolean episodeB = ib.episodeNumber > 0;
        if (episodeA != episodeB) return episodeA ? -1 : 1;
        if (episodeA) {
            int sCmp = Integer.compare(ia.seasonNumber, ib.seasonNumber);
            if (sCmp != 0) return sCmp;
            int eCmp = Integer.compare(ia.episodeNumber, ib.episodeNumber);
            if (eCmp != 0) return eCmp;
        }
        return ia.rawName.compareToIgnoreCase(ib.rawName);
    }
}

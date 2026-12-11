package dev.luma.tv;

import android.content.Intent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/** Android regression checks for directory matching, queued episodes and media labels. */
public final class FolderMediaChecks {
    private static void matches(String video, List<String> expected, String... subtitles) {
        List<FolderMediaHelper.SiblingItem> siblings = new ArrayList<>();
        for (String name : subtitles) {
            siblings.add(new FolderMediaHelper.SiblingItem(name, name, "", "", false, 1));
        }
        List<String> actual = FolderMediaHelper.findMatchingSubtitles(video, siblings).stream()
                .map(item -> item.name).collect(Collectors.toList());
        if (!expected.equals(actual)) {
            throw new AssertionError(video + " expected " + expected + " but found " + actual);
        }
    }

    private static void checkTags(String filename, boolean atmos, boolean remux) {
        List<String> tags = MediaTitleParser.parse(filename).specs;
        if (tags.contains("Atmos") != atmos || tags.contains("REMUX") != remux) {
            throw new AssertionError(filename + " unexpected audio or source tag in " + tags);
        }
    }

    public static void main(String[] args) {
        matches("Show.S01E01.mkv", Collections.emptyList(),
                "Show.S01E010.srt", "Show.S02E01.srt", "Other.S01E01.srt", "Show.srt");
        matches("Show.E01.mkv", Collections.emptyList(), "Show.E010.srt", "Other.E01.ass");
        matches("Show.S01E01.1080p.mkv", Collections.singletonList("Show.S1E1.en.srt"), "Show.S1E1.en.srt");
        matches("Show.S01E01.1080p.mkv", Collections.singletonList("Show.S01E01.1080p.zh-Hans.srt"),
                "Show.S01E01.srt", "Show.S01E01.1080p.zh-Hans.srt");
        matches("风起第2集.mkv", Collections.singletonList("风起第02集.zh-CN.srt"), "风起第10集.srt", "风起第02集.zh-CN.srt");
        matches("Movie.2020.1080p.mkv", Collections.singletonList("Movie.en.srt"),
                "Movie.en.srt", "Movie.1984.srt", "Movie.Sequel.srt");
        matches("Alien.mkv", Arrays.asList("Alien.zh-CN.srt", "Alien.en.forced.ass"),
                "Alien Resurrection.srt", "Alien.zh-CN.srt", "Alien.en.forced.ass");
        matches("Series.S01E01.mkv", Collections.emptyList(), "Series.S01E010.zh-CN.srt", "Other.S01E01.en.srt");
        matches("Keep.It.EN.mkv", Collections.singletonList("Keep.It.EN.zh.srt"), "Keep.It.EN.zh.srt");
        matches("Coast.mkv", Arrays.asList("Coast.Chs.Eng.ass", "Coast.Chs.Eng.srt", "Coast.zh-CN.ass", "Coast.en.srt"),
                "Coast.en.srt", "Coast.zh-CN.ass", "Coast.Chs.Eng.srt", "Coast.Chs.Eng.ass", "Coast.zh-CN.ttml");
        matches("Coast.mkv", Collections.singletonList("Coast【简英双语】.ass"), "Coast【简英双语】.ass", "Coaster.srt");
        checkEpisodeSubtitles();

        List<String> mixed = Arrays.asList("Alpha.S01E10.mkv", "Movie.mp4", "Zebra.S01E02.mkv");
        mixed.sort(FolderMediaHelper::compareEpisodeOrder);
        if (!mixed.equals(Arrays.asList("Zebra.S01E02.mkv", "Alpha.S01E10.mkv", "Movie.mp4"))) {
            throw new AssertionError("Mixed series and movie sort " + mixed);
        }
        for (int i = 0; i < mixed.size(); i++) {
            for (int j = i + 1; j < mixed.size(); j++) {
                if (FolderMediaHelper.compareEpisodeOrder(mixed.get(i), mixed.get(j)) >= 0) {
                    throw new AssertionError("Non-transitive order " + mixed);
                }
            }
        }
        checkTags("Movie.DDP5.1.mkv", false, false);
        checkTags("Movie.TrueHD.mkv", false, false);
        checkTags("Movie.BluRay.mkv", false, false);
        checkTags("Movie.Blu-Ray.DTS-HD.mkv", false, false);
        checkTags("Movie.TrueHD.Atmos.mkv", true, false);
        checkTags("Movie.BluRay.REMUX.mkv", false, true);
        checkTags("Movie.AtMoS.ReMuX.mkv", true, true);
        checkTags("Atmosphere.The.Remuxer.mkv", false, false);
        System.out.println("PASS subtitle pairing, mixed episode sorting and audio/source tags");
    }

    private static void checkEpisodeSubtitles() {
        List<FolderMediaHelper.SiblingItem> files = new ArrayList<>();
        String[] names = {"Coast.S01E01.mkv", "Coast.S01E02.mkv", "Coast.S01E03.mkv",
                "Coast.S01E01.en.srt", "Coast.S01E02.en.srt", "Coast.S01E02.chs.eng.ass"};
        for (int i = 0; i < names.length; i++) {
            files.add(new FolderMediaHelper.SiblingItem("id" + i, names[i], "space", "", false, 1));
        }
        Intent media = new Intent();
        FolderMediaHelper.attachFolderPlaylist(media, "id0", names[0], files);
        if (!Arrays.asList("id3").equals(media.getStringArrayListExtra(CoreBridge.EXTRA_CLOUD_SUB_IDS))) {
            throw new AssertionError("Initial episode cloud subtitles");
        }
        FolderMediaHelper.applyEpisodeSubtitles(media, 1);
        if (!Arrays.asList("id5", "id4").equals(media.getStringArrayListExtra(CoreBridge.EXTRA_CLOUD_SUB_IDS))
                || !Arrays.asList(names[5], names[4]).equals(media.getStringArrayListExtra(CoreBridge.EXTRA_CLOUD_SUB_NAMES))
                || !Arrays.asList("space", "space").equals(media.getStringArrayListExtra(CoreBridge.EXTRA_CLOUD_SUB_SPACES))) {
            throw new AssertionError("Preferred and alternate subtitles after switching episodes");
        }
        FolderMediaHelper.applyEpisodeSubtitles(media, 2);
        if (media.hasExtra(CoreBridge.EXTRA_CLOUD_SUB_IDS)) throw new AssertionError("Stale preceding episode subtitles");
        Intent legacy = new Intent();
        legacy.putStringArrayListExtra(FolderMediaHelper.EXTRA_PLAYLIST_SUB_URIS, new ArrayList<>(Arrays.asList("", "file:///b.srt")));
        FolderMediaHelper.applyEpisodeSubtitles(legacy, 1);
        if (!Arrays.asList("file:///b.srt").equals(legacy.getStringArrayListExtra("subtitleUris"))) {
            throw new AssertionError("Legacy episode subtitle restore");
        }
    }
}

package dev.luma.tv;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import java.util.Arrays;
import org.json.JSONObject;

final class AudioTrackChecks {
    private static Tracks.Group track(String id, String language, String label, boolean selected, boolean supported) {
        Format f = new Format.Builder().setId(id).setLanguage(language).setLabel(label)
                .setChannelCount(6).setSampleMimeType("audio/ac3").build();
        return new Tracks.Group(new TrackGroup(id, f), false,
                new int[]{supported ? C.FORMAT_HANDLED : C.FORMAT_UNSUPPORTED_TYPE}, new boolean[]{selected});
    }

    private static void expect(Tracks.Group expected, String language, JSONObject choice, Tracks.Group... groups) {
        TrackSelectionOverride actual = AudioTracks.choose(new Tracks(Arrays.asList(groups)), choice, language);
        if (actual == null || !expected.getMediaTrackGroup().equals(actual.mediaTrackGroup))
            throw new AssertionError("Unexpected audio track for " + language);
    }

    static void run() {
        Tracks.Group zh = track("1", "zho", "国语", true, true);
        Tracks.Group en = track("2", "eng", "English", false, true);
        Tracks.Group it = track("3", "ita", "Italiano", false, true);
        Tracks.Group commentary = track("4", "eng", "Director Commentary", false, true);
        expect(en, "en", null, zh, commentary, en, it);
        expect(zh, "zh", null, it, zh, en);
        expect(it, "it", null, en, zh, it);
        expect(zh, "", null, it, zh, en);
        Tracks.Group original = track("5", "und", "Original", false, true);
        expect(original, "", null, zh, en, original);
        JSONObject saved = AudioTracks.remember(en.getMediaTrackGroup(), 0);
        expect(en, "it", saved, it, zh, en);
        Tracks.Group renumbered = track("7", "eng", "English", false, true);
        expect(renumbered, "it", saved, it, commentary, renumbered);
        expect(it, "it", saved, track("2","eng","English",false,false), it, commentary);
        expect(commentary, "it", AudioTracks.remember(commentary.getMediaTrackGroup(),0), en, it, commentary);
        System.out.println("PASS per-file audio restoration, original languages, commentary and unavailable tracks");
    }
}

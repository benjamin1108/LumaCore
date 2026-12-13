package dev.luma.tv;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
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
        for (String mime : new String[]{MimeTypes.AUDIO_TRUEHD, MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3,
                MimeTypes.AUDIO_E_AC3_JOC, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_RAW}) {
            if (AudioTracks.requireDecoder(mime, false, false)
                    || AudioTracks.requireDecoder(mime, false, true) != MimeTypes.AUDIO_TRUEHD.equals(mime)
                    || AudioTracks.requireDecoder(mime, true, false) == MimeTypes.AUDIO_RAW.equals(mime))
                throw new AssertionError("wrong audio path for " + mime);
        }
        Format lossless = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_TRUEHD)
                .setLanguage("en").setChannelCount(8).build();
        TrackGroup film = new TrackGroup("original", lossless);
        Tracks.Group selected = new Tracks.Group(film, false, new int[]{C.FORMAT_HANDLED}, new boolean[]{true});
        Tracks.Group unavailable = new Tracks.Group(film, false, new int[]{C.FORMAT_UNSUPPORTED_TYPE}, new boolean[]{false});
        Tracks originalMix = new Tracks(Arrays.asList(selected, track("2", "eng", "Other", false, true)));
        Tracks failed = new Tracks(Arrays.asList(unavailable, track("2", "eng", "Other", true, true)));
        Tracks unsupported = new Tracks(Arrays.asList(unavailable));
        Format video = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build();
        Tracks videoOnly = new Tracks(Arrays.asList(new Tracks.Group(new TrackGroup("video", video), false,
                new int[]{C.FORMAT_HANDLED}, new boolean[]{true})));
        if (!AudioTracks.status(Tracks.EMPTY).equals("正在读取音轨…")
                || !AudioTracks.status(videoOnly).equals("当前媒体未检测到音轨")
                || !AudioTracks.status(unsupported).equals("当前设备不支持这些音轨")
                || AudioTracks.choose(unsupported, null, "en") != null
                || !AudioTracks.status(failed).isEmpty()) throw new AssertionError("Audio track availability");
        System.out.println("PASS distinguish pending, video-only, unsupported and selected audio");
        if (!new TrackSelectionOverride(film, 0).equals(AudioTracks.selectedTrueHd(originalMix))
                || AudioTracks.missingTrueHdDecoder(originalMix)
                || AudioTracks.selectedTrueHd(failed) != null || !AudioTracks.missingTrueHdDecoder(failed)
                || AudioTracks.missingTrueHdDecoder(Tracks.EMPTY)) throw new AssertionError("TrueHD fallback");
        System.out.println("PASS opt-in TrueHD PCM, native DD+ / DTS, speed decoding and missing decoder fallback");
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

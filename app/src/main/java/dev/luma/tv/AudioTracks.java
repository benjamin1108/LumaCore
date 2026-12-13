package dev.luma.tv;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.Util;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** Remembers the sound mix independently of stream ordering and freshly signed playback URLs. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class AudioTracks {
    // Speed changes need PCM for all codecs. A user-requested TrueHD workaround
    // applies only to that codec, including on files with a DD+ alternative.
    static boolean requireDecoder(String mime, boolean forSpeed, boolean trueHdPcm) {
        if (MimeTypes.AUDIO_RAW.equals(mime)) return false;
        return forSpeed || trueHdPcm && MimeTypes.AUDIO_TRUEHD.equals(mime);
    }

    /** Display unsupported audio without offering it as a playback choice. */
    static String status(Tracks tracks) {
        if (tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) return "";
        if (tracks.isEmpty()) return "正在读取音轨…";
        if (!tracks.containsType(C.TRACK_TYPE_AUDIO)) return "当前媒体未检测到音轨";
        return tracks.isTypeSupported(C.TRACK_TYPE_AUDIO) ? "尚未选择音轨" : "当前设备不支持这些音轨";
    }

    static TrackSelectionOverride selectedTrueHd(Tracks tracks) {
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() != C.TRACK_TYPE_AUDIO) continue;
            for (int i = 0; i < group.length; i++) {
                if (group.isTrackSelected(i) && MimeTypes.AUDIO_TRUEHD.equals(group.getTrackFormat(i).sampleMimeType))
                    return new TrackSelectionOverride(group.getMediaTrackGroup(), i);
            }
        }
        return null;
    }

    static boolean missingTrueHdDecoder(Tracks tracks) {
        boolean found = false;
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() != C.TRACK_TYPE_AUDIO) continue;
            for (int i = 0; i < group.length; i++) {
                if (!MimeTypes.AUDIO_TRUEHD.equals(group.getTrackFormat(i).sampleMimeType)) continue;
                if (group.isTrackSupported(i)) return false;
                found = true;
            }
        }
        return found;
    }

    private static final Pattern COMMENTARY = Pattern.compile("(?iu)commentary|director.s comments|评论|評論|讲评|講評");
    private static final Pattern DESCRIPTION = Pattern.compile("(?iu)audio desc|descriptive audio|口述影像|无障碍|無障礙|视障|視障");
    private static final Pattern ORIGINAL = Pattern.compile("(?iu)\\boriginal\\b|原声|原聲|原音|原版");
    private static final Pattern DUB = Pattern.compile("(?iu)\\bdub(?:bed)?\\b|配音|[中港台国國]配");

    static JSONObject remember(TrackGroup group, int index) {
        Format f = group.getFormat(index);
        String mix = fingerprint(f);
        JSONObject choice = new JSONObject();
        SubtitleMemory.put(choice, "language", language(f));
        SubtitleMemory.put(choice, "role", role(f));
        SubtitleMemory.put(choice, "mix", mix);
        return SubtitleMemory.put(choice, "track", trackId(mix, group, index));
    }

    private static String fingerprint(Format f) {
        return SubtitleMemory.digest(language(f) + "\n" + f.label + "\n" + f.sampleMimeType + "\n" + f.codecs
                + "\n" + f.channelCount + "\n" + f.sampleRate + "\n" + f.roleFlags);
    }

    private static String trackId(String mix, TrackGroup group, int index) {
        return SubtitleMemory.digest(mix + "\n" + group.id + "\n" + group.getFormat(index).id + "\n" + index);
    }

    private static String role(Format f) {
        String label = f.label == null ? "" : f.label;
        if ((f.roleFlags & C.ROLE_FLAG_COMMENTARY) != 0 || COMMENTARY.matcher(label).find()) return "commentary";
        if ((f.roleFlags & C.ROLE_FLAG_DESCRIBES_VIDEO) != 0 || DESCRIPTION.matcher(label).find()) return "description";
        return "dialogue";
    }

    static String baseLanguage(String tag) {
        if (tag == null || tag.isEmpty()) return "";
        String normalized = Util.normalizeLanguageCode(tag);
        if (normalized == null) return "";
        String base = normalized.split("-", 2)[0].toLowerCase(Locale.ROOT);
        if ("und".equals(base) || "zxx".equals(base) || "mul".equals(base)) return "";
        if ("cmn".equals(base)) return "zh";
        return "cn".equals(base) ? "yue" : base;
    }

    private static String language(Format f) {
        String code = baseLanguage(f.language);
        String text = f.label == null ? "" : f.label.toLowerCase(Locale.ROOT);
        if ((code.isEmpty() || "zh".equals(code)) && (text.contains("粤") || text.contains("粵") || text.contains("cantonese"))) return "yue";
        if (!code.isEmpty()) return code;
        if (text.contains("english") || text.contains("英语") || text.contains("英語")) return "en";
        if (text.contains("italian") || text.contains("意大利") || text.contains("義大利")) return "it";
        if (text.contains("中文") || text.contains("国语") || text.contains("國語") || text.contains("普通话")
                || text.contains("普通話") || text.contains("mandarin") || text.contains("chinese")) return "zh";
        return "";
    }

    private static int rememberedRank(JSONObject choice, TrackGroup group, int index) {
        if (choice == null) return 0;
        Format f = group.getFormat(index);
        String mix = fingerprint(f);
        if (mix.equals(choice.optString("mix"))) return trackId(mix, group, index).equals(choice.optString("track")) ? 3 : 2;
        String language = language(f);
        return !language.isEmpty() && language.equals(choice.optString("language")) && role(f).equals(choice.optString("role")) ? 1 : 0;
    }

    private static int originalRank(Format f, String original, boolean selected) {
        String language = language(f), label = f.label == null ? "" : f.label;
        int rank = "dialogue".equals(role(f)) ? 10000 : 0;
        if (!original.isEmpty() && original.equals(language)) rank += 4000;
        else if (("zh".equals(original) && "yue".equals(language)) || ("yue".equals(original) && "zh".equals(language))) rank += 2000;
        if (ORIGINAL.matcher(label).find()) rank += 1000;
        if ((f.roleFlags & C.ROLE_FLAG_DUB) != 0 || DUB.matcher(label).find()) rank -= 500;
        if ((f.roleFlags & C.ROLE_FLAG_MAIN) != 0) rank += 200;
        if ((f.selectionFlags & C.SELECTION_FLAG_DEFAULT) != 0) rank += 100;
        return rank + (selected ? 1 : 0);
    }

    static TrackSelectionOverride choose(Tracks tracks, JSONObject saved, String originalLanguage) {
        String original = baseLanguage(originalLanguage);
        int best = Integer.MIN_VALUE, index = 0;
        TrackGroup target = null;
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != C.TRACK_TYPE_AUDIO) continue;
            for (int i = 0; i < g.length; i++) {
                if (!g.isTrackSupported(i)) continue;
                int rank = 100000 * rememberedRank(saved, g.getMediaTrackGroup(), i)
                        + originalRank(g.getTrackFormat(i), original, g.isTrackSelected(i));
                if (rank > best) {
                    best = rank;
                    target = g.getMediaTrackGroup();
                    index = i;
                }
            }
        }
        return target == null ? null : new TrackSelectionOverride(target, index);
    }

    static boolean needsOriginalLanguage(Tracks tracks, JSONObject saved) {
        int choices = 0;
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() != C.TRACK_TYPE_AUDIO) continue;
            for (int i = 0; i < group.length; i++) {
                if (!group.isTrackSupported(i)) continue;
                if (rememberedRank(saved, group.getMediaTrackGroup(), i) > 0) return false;
                choices++;
            }
        }
        return choices > 1;
    }

    private AudioTracks() {}
}

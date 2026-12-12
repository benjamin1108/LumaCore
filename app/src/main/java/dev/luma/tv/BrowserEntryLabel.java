package dev.luma.tv;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The two lines shown for a catalog entry. Folder IDs and playback always use the original item. */
final class BrowserEntryLabel {
    final String title;
    final String version;

    private static Pattern tokens(String expression) {
        return Pattern.compile("(?i)(?<![a-z0-9])(?:" + expression + ")(?![a-z0-9])");
    }

    private static final Pattern EDITION = tokens(
            "Hybrid|REPACK|PROPER|Extended|IMAX|REMUX|WEB[ ._-]?DL|WEB[ ._-]?Rip|WEB|Blu[ ._-]?ray|HDTV");
    private static final Pattern FORMAT = tokens(
            "2160p|4K|UHD|1080p|FHD|720p|480p|Dolby[ ._-]?Vision|DoVi|DV|HDR10(?:\\+|[ ._-]?plus)?|HDR|HLG|SDR");
    private static final String CHANNEL = "[1257]\\.[01](?:\\.[2468])?";
    private static final Pattern AUDIO = tokens(
            "(DDP?|E[ ._-]?AC[ ._-]?3|TrueHD|DTS(?:[ ._-]?HD)?(?:[ ._-]?MA)?|AAC|Atmos)"
                    + "(?:[ ._-]?(" + CHANNEL + "))?(?:[ ._-]+(Atmos)(?:[ ._-]?(" + CHANNEL + "))?)?");
    private static final Pattern CODEC = tokens("HEVC|[HX][ ._-]?26[45]|AV1|AVC");
    private static final Pattern SEPARATOR = Pattern.compile("[ ._-]");

    private BrowserEntryLabel(String title, String version) {
        this.title = title;
        this.version = version;
    }

    /** The directory and discovery use the same spelling and token boundaries. */
    static final class Specs {
        final Set<String> editions = new LinkedHashSet<>();
        final Set<String> picture = new LinkedHashSet<>();
        final Set<String> audio = new LinkedHashSet<>();
        final Set<String> codecs = new LinkedHashSet<>();

        Specs(String suffix) {
            addTokens(editions, EDITION, suffix);
            addTokens(picture, FORMAT, suffix);
            addAudio(audio, suffix);
            addTokens(codecs, CODEC, suffix);
        }
    }

    static BrowserEntryLabel from(MediaTitleParser.Info info, boolean video, boolean directory) {
        if (!video && !directory) return new BrowserEntryLabel(info.rawName, "");
        Specs specs = new Specs(info.releaseSuffix);
        Set<String> tags = new LinkedHashSet<>();
        // Keep distinguishing picture and sound information ahead of secondary source and codec tags.
        if (!specs.editions.isEmpty()) tags.add(specs.editions.iterator().next());
        tags.addAll(specs.picture);
        tags.addAll(specs.audio);
        tags.addAll(specs.editions);
        tags.addAll(specs.codecs);
        if (!video && tags.isEmpty() && info.episodeBadge.isEmpty()) {
            return new BrowserEntryLabel(info.rawName, "");
        }
        String title = info.cleanTitle.isEmpty() ? info.rawName : info.cleanTitle;
        if (!info.episodeBadge.isEmpty() && !title.equalsIgnoreCase(info.episodeBadge)) {
            title += " · " + info.episodeBadge;
        }
        StringBuilder version = new StringBuilder(info.year);
        for (String tag : tags) {
            if (version.length() > 0) version.append(" · ");
            version.append(tag);
        }
        return new BrowserEntryLabel(title, version.toString());
    }

    private static void addTokens(Set<String> tags, Pattern pattern, String suffix) {
        Matcher match = pattern.matcher(suffix);
        while (match.find()) {
            String token = match.group().toUpperCase(Locale.ROOT);
            switch (SEPARATOR.matcher(token).replaceAll("")) {
                case "HYBRID": token = "Hybrid"; break;
                case "WEBRIP": token = "WEBRip"; break;
                case "WEBDL": token = "WEB-DL"; break;
                case "BLURAY": token = "Blu-ray"; break;
                case "2160P": case "UHD": token = "4K"; break;
                case "FHD": token = "1080P"; break;
                case "DOLBYVISION": case "DOVI": case "DV": token = "Dolby Vision"; break;
                case "HDR10PLUS": token = "HDR10+"; break;
                default: break;
            }
            tags.add(token);
        }
    }

    private static void addAudio(Set<String> tags, String suffix) {
        Matcher match = AUDIO.matcher(suffix);
        while (match.find()) {
            String codec = match.group(1).toUpperCase(Locale.ROOT);
            if (codec.equals("TRUEHD")) codec = "TrueHD";
            if (codec.equals("ATMOS")) codec = "Atmos";
            String codecChannels = match.group(2);
            String atmosChannels = match.group(4);
            String channels = codecChannels != null ? codecChannels : atmosChannels;
            String spacer = codec.equals("DDP") || codec.equals("DD") ? "" : " ";
            tags.add(channels == null ? codec : codec + spacer + channels);
            if (match.group(3) != null) {
                tags.add(atmosChannels != null && !atmosChannels.equals(channels) ? "Atmos " + atmosChannels : "Atmos");
            }
        }
    }
}

package dev.luma.tv;

import dev.luma.tv.drive.DriveTransfer.Resource;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.membercrawler.Crawler;

/** Short display fields. Transfer IDs and original filenames never depend on parsing. */
final class DiscoveryVersion {
    private static final Pattern GROUP = Pattern.compile(
            "(?i)-(?!dl\\b|rip\\b|ray\\b|hd\\b|ma\\b|[xh][.]?26[45]\\b)([a-z0-9][a-z0-9.]{1,25})$");
    private static final Pattern CODEC = Pattern.compile("([HX])[ ._-]?(26[45])");
    private static final Pattern EPISODE = Pattern.compile(
            "(?i)(?<![a-z0-9])S\\d{1,3}(?:[ ._-]?E\\d{1,4}(?:-E?\\d{1,4})?)?(?![a-z0-9])|(?:全|第)\\d{1,4}[季集]");
    private static final Pattern EXTENSION = Pattern.compile("(?i)\\.(mkv|mp4|m2ts|ts|avi|iso|mov)$");
    private static final String JOIN = "  ·  ";
    final String quality, edition, sound, size, original;

    private DiscoveryVersion(String quality, String edition, String sound, String size, String original) {
        this.quality = quality;
        this.edition = edition;
        this.sound = sound;
        this.size = size;
        this.original = original;
    }

    static DiscoveryVersion share(int number) {
        return new DiscoveryVersion("夸克", "分享 " + number, "整份转存  ·  最多 100 项", "", "");
    }

    static Iterable<Crawler.Magnet> distinct(Iterable<Crawler.Magnet> releases) {
        Map<String, Crawler.Magnet> torrents = new LinkedHashMap<>();
        for (Crawler.Magnet release : releases) {
            Resource resource = Resource.parse(release.uri);
            if (resource == null || !resource.magnet) continue;
            torrents.merge(resource.id, release, Crawler.Magnet::withDetailsFrom);
        }
        return torrents.values();
    }

    static DiscoveryVersion from(Crawler.Magnet release, String title) {
        String name = release.label.trim();
        String format = release.format.trim();
        String source = name + " " + format;
        BrowserEntryLabel.Specs specs = new BrowserEntryLabel.Specs(source);
        String quality = "";
        for (String picture : specs.picture) {
            if (picture.equals("4K") || picture.endsWith("P")) {
                quality = picture;
                break;
            }
        }
        specs.picture.remove(quality);
        if (specs.editions.contains("WEB-DL") || specs.editions.contains("WEBRip")) specs.editions.remove("WEB");
        if (source.contains("原盘")) {
            specs.editions.remove("Blu-ray");
            specs.editions.add(source.contains("蓝光") ? "蓝光原盘" : "原盘");
        } else if (source.contains("蓝光")) specs.editions.add("Blu-ray");
        Set<String> video = new LinkedHashSet<>();
        Matcher episode = EPISODE.matcher(source);
        while (episode.find()) video.add(episode.group().toUpperCase(Locale.ROOT));
        video.addAll(specs.editions);
        video.addAll(specs.picture);
        if (source.contains("国英双语")) video.add("国英双语");
        else if (source.contains("国语")) video.add("国语");
        if (source.contains("中字")) video.add("中字");
        Set<String> details = new LinkedHashSet<>(specs.audio);
        for (String codec : specs.codecs) {
            Matcher match = CODEC.matcher(codec);
            details.add(match.matches() ? (match.group(1).equals("H") ? "H." : "x") + match.group(2) : codec);
        }
        Matcher group = GROUP.matcher(EXTENSION.matcher(name).replaceFirst(""));
        if (group.find() && !video.isEmpty() && !specs.codecs.contains(group.group(1).toUpperCase(Locale.ROOT)))
            details.add(group.group(1));
        if (video.isEmpty() && !format.isEmpty() && !format.equalsIgnoreCase(quality)
                && !new BrowserEntryLabel.Specs(format).picture.contains(quality)) video.add(format);
        if (video.isEmpty()) video.add(name.isEmpty() ? title : name);
        if (name.isEmpty() && format.isEmpty() && details.isEmpty()) {
            details.add(release.size.isEmpty() ? "站点未提供文件名、画质和大小" : "站点未标注画质");
        }
        return new DiscoveryVersion(quality.isEmpty() ? "磁力" : quality, String.join(JOIN, video),
                String.join(JOIN, details), release.size.trim(), name);
    }

    static String filmName(String raw) {
        // The site uses " / " between aliases. Keep a slash inside the actual title (e.g. 1/2).
        return raw.split("\\s+/\\s+", 2)[0].trim();
    }
}

package dev.luma.tv;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Classifies decoded file/folder basenames. The directory browser does not use this filter. */
final class PosterExtras {
    private static final Pattern EXTENSION = Pattern.compile(
            "\\.(?:mkv|mp4|mov|m4v|avi|m2ts|mts|ts|webm|wmv|mpg|mpeg|vob|iso|flv|srt|ass|ssa|vtt)$");
    private static final Pattern SEPARATORS = Pattern.compile("[\\s\\p{Z}\\p{Pd}._+:#,;!|·・~()\\[\\]{}【】「」《》、]+");
    private static final Pattern RELEASE_GROUP = Pattern.compile("[-–—]([a-z0-9][a-z0-9]{1,23})$");
    private static final Pattern YEAR = Pattern.compile("(?:^| )(?:(?:19|20)\\d{2})(?: |$)");
    private static final String FORMAT = "(?:2160p|1080[pi]|720p|480p|4k|8k|uhd|hd|fhd|bluray|blu ray|bdrip|brrip|"
            + "web dl|webdl|webrip|web rip|hdtv|remux|hevc|avc|av1|[hx] ?26[45]|xvid|dts|truehd|hdr10?|hdr10 plus|dv)";
    private static final Pattern TECH = Pattern.compile("(?:^| )" + FORMAT + "(?= |$)");
    private static final Pattern EPISODE = Pattern.compile(
            "(?:^| )(?:s\\d{1,2}(?: ?e\\d{1,3})?|\\d{1,2}x\\d{1,3}|season ?\\d{1,2}|ep? ?\\d{1,3})(?= |$)|第\\s*[\\d一二三四五六七八九十零〇两]+\\s*[季集話话]");
    private static final String DOMAIN = "(?:[a-z0-9](?:[-a-z0-9]{0,61}[a-z0-9])?\\.)+[a-z]{2,24}";
    private static final Pattern STAMP = Pattern.compile("^(?:【(" + DOMAIN + ")】|\\[(" + DOMAIN
            + ")\\])\\s*\\(\\s*(\\d{1,3})\\s*\\)\\.(?:mp4|mkv|mov|m4v|avi|webm)$");
    private static final Pattern VISIT = Pattern.compile("(?:更多|获取更多|獲取更多)[\\u3400-\\u9fff]{0,12}"
            + "(?:电影|電影|[剧劇]集|[電电][视視][剧劇]|[藍蓝]光原[盘盤]|[影片]源)"
            + "[\\u3400-\\u9fff]{0,12}(?:[访訪][问問]|登[录錄]|前往)\\s*(?:https?://)?" + DOMAIN + "/?");
    private static final Pattern MEMBERSHIP = Pattern.compile("(?:注册会员|註冊會員).{0,24}(?:下[载載]|[資资]源).{0,12}");
    private static final Pattern RELEASE_AD = Pattern.compile("(?:https?://)?" + DOMAIN
            + "[_ .-]*[发發]布.{0,6}最快[、,， .]*[资資]源最[全多]");
    private static final Pattern COPY_AD = Pattern.compile("本店(?:有|提供)?(?:海量|大量)(?:高清|[藍蓝]光)?"
            + "(?:片[库庫]|影[视視][资資]源)(?:可供|提供|支持)?代[拷錄录]");
    // Words to the right of a label must describe that clip, rather than continue a movie title.
    private static final Pattern CLIP_TAGS = Pattern.compile("(?:(?:" + FORMAT
            + "|v?\\d{1,2}|no|part|final|official|eng|chs|cht|中字|中英双字|中英雙字|中文字幕|繁中|简中|簡中)(?: |$))++");
    private static final Pattern PREFIX_SAMPLE = Pattern.compile("^(?:\\[sample\\]|【sample】|sample[._–—-]+) *");
    private static final Pattern DISC = Pattern.compile("(?:(?:bd|blu ?ray|dvd|uhd|disc ?\\d+) )?"
            + "(?:bonus (?:disc|disk|material|features?)|special features?|deleted scenes?|behind the scenes|"
            + "featurettes?|outtakes?|bloopers?|bd ?extras?|bonus content)(?: (?:disc )?\\d{1,2})?");
    private static final Pattern DISC_EXTRAS = Pattern.compile("(?:bd|blu ?ray|dvd|uhd|disc ?\\d+) "
            + "(?:extras?|特典|花絮|附加内容|附加內容)(?: (?:disc )?\\d{1,2})?");
    private static final Pattern ENGLISH_LABEL = Pattern.compile("(?<!\\S)(?:"
            + "(?:(?:official|final|international|theatrical|teaser|red band|green band) )?trailers?|teasers?|samples?|"
            + "featurettes?\\d{0,2}|extras|behind ?the ?scenes|deleted ?scenes?|outtakes?|bloopers?|"
            + "bonus (?:disc|features?|materials?)|special features?)(?= |$)");
    private static final Pattern CHINESE_LABEL = Pattern.compile(
            "(?:(?:先[导導]|[终終][极極]|正式|官方|影院|[剧劇][场場]版?|定[档檔]|中文|国[际際]|國際|台[湾灣]|香港))?"
            + "(?:[预預]告片?|[预預][览覽]片|[样樣]片)|(?:幕[后後]|拍[摄攝]|[制製]作|片[场場]|精彩)?花絮|"
            + "(?:幕[后後]|拍[摄攝]|[制製]作)特[辑輯]|[删刪][减減剪]片段|[蓝藍]光特典|"
            + "附加[内內]容|特[别別]收[录錄]|演[员員][访訪][谈談]|[导導]演[访訪][谈談]");

    static boolean directory(String name) {
        return extra(name, true);
    }

    static boolean directory(String name, String parentName) {
        if (directory(name)) return true;
        if (!ambiguousDirectory(name)) return false;
        String parent = words(normalize(parentName));
        return YEAR.matcher(parent).find() && TECH.matcher(parent).find() && !EPISODE.matcher(parent).find();
    }

    static boolean ambiguousDirectory(String name) {
        String text = words(normalize(name));
        return text.equals("extras") || text.equals("bonus") || text.equals("素材");
    }

    static boolean filename(String name) {
        return promotion(name) || extra(name, false);
    }

    private static boolean promotion(String name) {
        if (name == null || !(name.contains("更多") || name.contains("本店") || name.contains("最快"))) return false;
        String stem = normalize(name);
        // Some distributors append two container extensions to their house ads.
        stem = EXTENSION.matcher(EXTENSION.matcher(stem).replaceFirst("")).replaceFirst("");
        if (RELEASE_AD.matcher(stem).matches() || COPY_AD.matcher(stem).matches()) return true;
        boolean visit = false;
        for (String part : stem.split("[【】\\[\\]]+")) {
            String block = part.trim();
            if (block.isEmpty()) continue;
            if (VISIT.matcher(block).matches()) visit = true;
            else if (!MEMBERSHIP.matcher(block).matches()) return false;
        }
        return visit;
    }

    static Matcher stamp(String name) {
        if (name == null || name.isEmpty() || "【[［".indexOf(name.charAt(0)) < 0) return null;
        Matcher m = STAMP.matcher(normalize(name));
        return m.matches() ? m : null;
    }

    static String numberedStamp(String name) {
        Matcher m = stamp(name);
        return m == null ? "" : m.group(1) == null ? m.group(2) : m.group(1);
    }

    static boolean seriesFolder(String path) {
        String normalized = words(normalize(path).replace('/', ' ').replace('\\', ' '));
        return EPISODE.matcher(normalized).find() || normalized.matches(".*全\\s*\\d{1,3}\\s*集.*");
    }

    private static boolean extra(String name, boolean folder) {
        String stem = normalize(name);
        if (!folder) stem = EXTENSION.matcher(stem).replaceFirst("");
        if (stem.isEmpty()) return false;
        if (!folder) {
            Matcher prefix = PREFIX_SAMPLE.matcher(stem);
            if (prefix.find()) {
                String release = words(stem.substring(prefix.end()));
                if (TECH.matcher(release).find() || YEAR.matcher(release).find()) return true;
            }
        }
        if (labeled(words(stem), folder)) return true;
        // A label can be immediately followed by the scene group's signature: It.Extras-Grym.
        Matcher group = RELEASE_GROUP.matcher(stem);
        if (!group.find()) return false;
        String beforeGroup = words(stem.substring(0, group.start()));
        return labeled(beforeGroup, folder);
    }

    private static boolean labeled(String text, boolean folder) {
        if (text.isEmpty() || text.equals("extras") || text.equals("specials")) return false;
        if (DISC.matcher(text).matches() || DISC_EXTRAS.matcher(text).matches()) return true;
        if (folder && (text.equals("特典") || text.equals("花絮集"))) return true;
        Matcher english = ENGLISH_LABEL.matcher(text);
        while (english.find()) {
            String before = text.substring(0, english.start()).trim();
            String after = text.substring(english.end()).trim();
            if (before.equals("the") || before.equals("a") || before.equals("an")) continue;
            if (clipTail(after) && !episodeTitle(before)) return true;
        }
        Matcher chinese = CHINESE_LABEL.matcher(text);
        while (chinese.find()) {
            String before = text.substring(0, chinese.start()).trim();
            if (clipTail(text.substring(chinese.end()).trim()) && !episodeTitle(before)) return true;
        }
        return false;
    }

    // An official special can itself be titled "Behind the Scenes". A post-encode label
    // after S00E01.1080p, on the other hand, identifies an extra file for that episode.
    private static boolean episodeTitle(String before) {
        Matcher episode = EPISODE.matcher(before);
        return episode.find() && !TECH.matcher(before.substring(episode.end())).find();
    }

    private static boolean clipTail(String tail) {
        return tail.isEmpty() || CLIP_TAGS.matcher(tail).matches();
    }

    private static String normalize(String name) {
        return name == null ? "" : Normalizer.normalize(name, Normalizer.Form.NFKC).trim().toLowerCase(Locale.ROOT);
    }

    private static String words(String text) {
        return SEPARATORS.matcher(text).replaceAll(" ").trim();
    }

    private PosterExtras() {}
}

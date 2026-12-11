package dev.luma.tv;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Derives search evidence from subtitle filenames returned specifically for the source file's hash. */
final class PosterSubtitleMatcher {
    static final class Candidate {
        final String title, year;
        final boolean series;
        final int votes, season, episode;
        Candidate(String title, String year, boolean series, int votes, int season, int episode) {
            this.title = title;
            this.year = year;
            this.series = series;
            this.votes = votes;
            this.season = season;
            this.episode = episode;
        }
    }

    private static final Pattern EXTENSION = Pattern.compile("(?i)(?:\\.(?:srt|ssa|ass|vtt|sub|sup))+$");
    private static final Pattern ENCODED_BYTE = Pattern.compile("%[\\da-fA-F]{2}");
    private static final Pattern COPY_SUFFIX = Pattern.compile("[\\s._-]+\\([1-9]\\d?\\)$");
    private static final Pattern CATALOG_PREFIX = Pattern.compile("(?iu)^(?:\\s*(?:\\[(?:www\\.)?[a-z\\d.-]+\\."
            + "(?:com|net|org|pw|cn|cc)\\]|【\\d{1,2}[:：]\\d{2}[:：]\\d{2}】|[A-Za-z0-9-]{20,45}_))+\\s*");
    private static final Pattern AD = Pattern.compile("(?iu)https?://|www\\.|公众号|公眾號|[微薇]信|QQ群|"
            + "扫码|掃碼|加群|下载地址|下載地址|[广廣]告|(?:^|[\\s.])telegram(?:[\\s.:/]|$)|t\\.me/");
    private static final Pattern GROUP = Pattern.compile("(?iu)(?:[\\p{L}\\d._-]{0,25}字幕[组組社站库庫])|"
            + "(?:yyets|人人影[视視]|zimuku|subhd|字幕侠|字幕俠|伊甸园|伊甸園|破烂熊|破爛熊|tlf|cmct|frds)");
    private static final String LANG = "(?:zh(?:[._-]?(?:cn|tw|hk|hans|hant))?|zhs|zht|chs(?:eng)?|cht(?:eng)?|"
            + "eng(?:chs|cht)?|en|chi|zho|english|chinese|simplified|traditional|jpn|kor|korean|japanese|"
            + "forced|sdh|cc|bilingual|dual audio|dual sub|subtitles?|subs?|"
            + "[简簡繁][体體](?:中文)?|[简簡繁][中英]|中[英日双雙]|[中英日][文语語]|"
            + "[简簡繁英]字|[双雙][语語]|字幕|中英[双雙][语語]|[简簡]繁|特效字幕)";
    private static final Pattern LANG_SUFFIX = Pattern.compile("(?iu)(?:^|[\\s._+&/-]+)" + LANG + "$");
    private static final Pattern LANG_FORMAT = Pattern.compile("(?iu)(?:chi|zho|chs|cht|eng|en|zh)?[\\s._-]*"
            + "(?:[简簡繁][体體](?:中文)?|中文字幕|中文|英文|中英[双雙][语語])[\\s._-]*(?:srt|ass|ssa|vtt)?");
    private static final Pattern HAN_TECH_SUFFIX = Pattern.compile("(?iu)(?<=[\\u3400-\\u9fff])"
            + "(?:bd(?:rip)?|blu[.-]?ray|dvd(?:rip)?|web[.-]?dl|2160p|1080p|720p)$");
    private static final Pattern CN_SUFFIX = Pattern.compile("(?u)(?:中英[双雙][语語]|[简簡繁][体體]中文|中文字幕|"
            + "[简簡]英[双雙][语語]|[双雙][语語]字幕|[简簡繁]中字幕|特效字幕)$");
    private static final Pattern BRACKETS = Pattern.compile("[\\[({【《「]([^\\](){}【】《》「」]{1,160})[\\])}】》」]");
    private static final Pattern GENERIC_TOKEN = Pattern.compile("(?iu)(?:"
            + LANG + "|\\d+|original|default|unknown|untitled|movie|film|video|subtitle|track|episode|season|"
            + "s\\d{1,2}e\\d{1,3}|e\\d+|ep\\d+|4k|1080p|2160p|720p|bluray|web|dl|hdr|hevc|x26[45]|"
            + "电影|電影|影片|视频|視頻|未知|无标题|無標題|第\\d+[集季]|正片|机翻|機翻|官方|中字|字幕文件|dual|audio)");
    private static final Pattern HASH = Pattern.compile("(?i)(?:[a-f\\d]{16,}|[a-f\\d]{8}(?:-[a-f\\d]{4}){3}-[a-f\\d]{12})");
    private static final Pattern HAN = Pattern.compile("[\\u3400-\\u9fff]");
    private static final String CN_TITLE = "([\\u3400-\\u9fff][\\u3400-\\u9fff0-9 ·：:]*[\\u3400-\\u9fff0-9])";
    // The explicit Unicode script property is supported by both Android 8 ICU and java.util.regex.
    private static final String LATIN_TITLE = "([\\p{sc=Latin}0-9][\\p{sc=Latin}0-9 :&'’!,–—.-]*)";
    private static final Pattern BILINGUAL_CN_FIRST = Pattern.compile("^" + CN_TITLE + "\\s+" + LATIN_TITLE + "$");
    private static final Pattern BILINGUAL_EN_FIRST = Pattern.compile("^" + LATIN_TITLE + "\\s+" + CN_TITLE + "$");
    private static final Pattern X_EPISODE = Pattern.compile("(?i)(?<![\\p{L}\\d])(\\d{1,2})x(\\d{1,3})(?![\\p{L}\\d])");
    private static final Pattern MULTIPLE_EPISODES = Pattern.compile("(?i)(?:s\\d{1,2}[._ -]?)?ep?\\d{1,3}"
            + "(?:[._ -]*(?:s\\d{1,2}[._ -]?)?ep?\\d{1,3}|[-~至到]\\d{1,3}(?![\\p{L}\\d]))");
    private static final Pattern CN_EPISODE = Pattern.compile("第\\s*([零〇一二两三四五六七八九十百\\d]{1,4})\\s*[集话話期]");
    private static final Pattern CN_SEASON = Pattern.compile("第\\s*([零〇一二两三四五六七八九十\\d]{1,3})\\s*季");

    private static final class Evidence {
        final String title;
        int votes;
        Evidence(String title) { this.title = title; }
    }

    /**
     * Pass -1 for an unknown season and zero for a known specials season. The caller resolves each
     * returned alias using the indicated media type. All verified hits must identify the same TMDB ID.
     */
    static List<Candidate> candidates(List<String> hashHitNames, String expectedYear, boolean expectedSeries,
                                      int expectedSeason, int expectedEpisode) {
        if (hashHitNames == null || hashHitNames.isEmpty()) return Collections.emptyList();
        String year = expectedYear == null ? "" : expectedYear.trim();
        Set<String> names = new HashSet<>();
        Map<String, Evidence> titles = new LinkedHashMap<>();
        boolean strong = false;
        boolean confirmedByAnotherName = false;
        int season = expectedSeason, episode = expectedEpisode;
        for (String name : hashHitNames) {
            if (name == null || name.length() > 512) continue;
            String stem = subtitleStem(name);
            if (stem.isEmpty() || AD.matcher(stem).find() || stem.contains("\\") || stem.contains("/")) continue;
            if (!names.add(stem.toLowerCase(Locale.ROOT))) continue;
            String cleaned = cleanBrackets(stem);
            cleaned = X_EPISODE.matcher(cleaned).replaceAll(" S$1E$2 ");
            Matcher cnEpisode = CN_EPISODE.matcher(cleaned);
            if (cnEpisode.find()) cleaned = cnEpisode.replaceFirst(" E" + number(cnEpisode.group(1)) + " ");
            Matcher cnSeason = CN_SEASON.matcher(cleaned);
            int explicitSeason = -1;
            if (cnSeason.find()) {
                explicitSeason = number(cnSeason.group(1));
                cleaned = cnSeason.replaceFirst(" ");
            }
            if (MULTIPLE_EPISODES.matcher(cleaned).find()) return Collections.emptyList();
            MediaTitleParser.Info parsed = MediaTitleParser.parse(cleaned);
            boolean titleBoundary = !parsed.year.isEmpty() || !parsed.episodeBadge.isEmpty();
            List<String> aliases = aliases(trimLabels(parsed.cleanTitle, titleBoundary));
            if (aliases.isEmpty()) continue;
            boolean hasEpisode = !parsed.episodeBadge.isEmpty();
            if (hasEpisode && parsed.episodeBadge.startsWith("S")) {
                if (explicitSeason >= 0 && explicitSeason != parsed.seasonNumber) return Collections.emptyList();
                explicitSeason = parsed.seasonNumber;
            }
            if (!expectedSeries && (hasEpisode || explicitSeason >= 0)) return Collections.emptyList();
            if (hasEpisode) {
                if (episode > 0 && episode != parsed.episodeNumber) return Collections.emptyList();
                episode = parsed.episodeNumber;
            }
            if (explicitSeason >= 0) {
                if (season >= 0 && season != explicitSeason) return Collections.emptyList();
                season = explicitSeason;
            }
            if (!parsed.year.isEmpty()) {
                if (!year.isEmpty() && !year.equals(parsed.year)) return Collections.emptyList();
                year = parsed.year;
            }
            strong |= !parsed.year.isEmpty() || (hasEpisode && (explicitSeason >= 0 || expectedEpisode > 0));
            for (String title : aliases) {
                String key = title.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
                Evidence evidence = titles.get(key);
                if (evidence == null) {
                    // Different titles in the same writing system are conflicting hash evidence.
                    boolean chinese = HAN.matcher(title).find();
                    for (Evidence previous : titles.values()) {
                        if (HAN.matcher(previous.title).find() == chinese) return Collections.emptyList();
                    }
                    evidence = new Evidence(title);
                    titles.put(key, evidence);
                }
                evidence.votes++;
                if (evidence.votes >= 2) confirmedByAnotherName = true;
            }
        }
        if (!strong && !confirmedByAnotherName) return Collections.emptyList();
        List<Candidate> result = new ArrayList<>(titles.size());
        for (Evidence evidence : titles.values()) {
            if (evidence.title.matches("\\d+") && year.isEmpty()) return Collections.emptyList();
            result.add(new Candidate(evidence.title, year, expectedSeries, evidence.votes, season, Math.max(0, episode)));
        }
        return result;
    }

    private static String subtitleStem(String name) {
        if (ENCODED_BYTE.matcher(name).find()) {
            try {
                name = URLDecoder.decode(name.replace("+", "%2B"), "UTF-8");
            } catch (IllegalArgumentException | UnsupportedEncodingException invalid) {
                return "";
            }
            if (ENCODED_BYTE.matcher(name).find() || name.indexOf('\ufffd') >= 0) return "";
        }
        String normalized = Normalizer.normalize(name, Normalizer.Form.NFKC).trim();
        String stem = EXTENSION.matcher(normalized).replaceFirst("");
        stem = CATALOG_PREFIX.matcher(COPY_SUFFIX.matcher(stem).replaceFirst("")).replaceFirst("");
        stem = HAN_TECH_SUFFIX.matcher(stem).replaceFirst("");
        return stem.replaceAll("(?<=[\\u3400-\\u9fff])(?=[\\p{sc=Latin}])", " ");
    }

    /** A noisy hash result may still explicitly pair a known source title with its translation. */
    static List<Candidate> corroborated(List<String> names, List<String> sourceTitles, String year, boolean series,
                                         int season, int episode) {
        if (names.isEmpty() || sourceTitles.isEmpty()) return Collections.emptyList();
        Set<String> anchors = new LinkedHashSet<>();
        for (String title : sourceTitles) anchors.add(normal(title));
        List<List<Candidate>> pairs = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String name : names) {
            if (name == null || name.length() > 512 || !seen.add(name.toLowerCase(Locale.ROOT))) continue;
            List<Candidate> line = candidates(Collections.singletonList(name),year,series,season,episode);
            if (line.size() == 2) pairs.add(line);
        }
        Map<String,Candidate> result = new LinkedHashMap<>();
        // One translation can connect an international name and a transliteration across two subtitle releases.
        for (int pass = 0; pass < 2; pass++) {
            for (List<Candidate> pair : pairs) {
                if (!anchors.contains(normal(pair.get(0).title)) && !anchors.contains(normal(pair.get(1).title))) continue;
                for (Candidate part : pair) {
                    String key = normal(part.title);
                    anchors.add(key);
                    result.put(key,part);
                }
            }
        }
        return new ArrayList<>(result.values());
    }

    private static String normal(String title) {
        return title.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]","");
    }

    private static String cleanBrackets(String input) {
        Matcher match = BRACKETS.matcher(input);
        StringBuffer out = new StringBuffer();
        while (match.find()) {
            String text = match.group(1).trim();
            boolean tag = GROUP.matcher(text).find() || trimLabels(text, false).isEmpty();
            match.appendReplacement(out, Matcher.quoteReplacement(tag ? " " : " " + text + " "));
        }
        match.appendTail(out);
        return out.toString().replaceFirst("(?iu)^\\s*(?:" + GROUP.pattern() + ")[\\s._-]+", "");
    }

    private static String trimLabels(String input, boolean titleBoundary) {
        String title = input.replaceAll("[【】\\[\\](){}《》「」]", " ").trim();
        while (!title.isEmpty()) {
            // A full language name ahead of the release year may be part of the title (Johnny English).
            Matcher suffix = LANG_SUFFIX.matcher(title);
            String next = title;
            if (suffix.find() && (!titleBoundary || !suffix.group().trim().matches("(?i)english|chinese|korean|japanese"))) {
                next = title.substring(0, suffix.start()).trim();
            }
            next = CN_SUFFIX.matcher(next).replaceFirst("").trim();
            next = HAN_TECH_SUFFIX.matcher(next).replaceFirst("").trim();
            Matcher group = GROUP.matcher(next);
            while (group.find()) {
                if (group.end() == next.length() && (group.start() == 0
                        || " ._-".indexOf(next.charAt(group.start() - 1)) >= 0)) {
                    next = next.substring(0, group.start()).trim();
                    break;
                }
            }
            next = next.replaceAll("[\\s._+-]+$", "");
            if (next.equals(title)) return next.replaceAll("\\s+", " ");
            title = next;
        }
        return "";
    }

    private static List<String> aliases(String title) {
        if (title.matches("\\d{3,4}")) return Collections.singletonList(title);
        if (!validTitle(title)) return Collections.emptyList();
        Matcher pair = BILINGUAL_CN_FIRST.matcher(title);
        if (!pair.matches()) pair = BILINGUAL_EN_FIRST.matcher(title);
        if (!pair.matches()) return Collections.singletonList(title);
        String left = pair.group(1).trim(), right = pair.group(2).trim();
        if (!validTitle(left) || !validTitle(right)) return Collections.singletonList(title);
        List<String> result = new ArrayList<>(2);
        result.add(left);
        result.add(right);
        return result;
    }

    static boolean validTitle(String title) {
        if (title == null || title.length() < 2 || title.length() > 150 || HASH.matcher(title).matches()
                || LANG_FORMAT.matcher(title).matches() || AD.matcher(title).find()) return false;
        if (!title.matches(".*\\p{L}.*")) return false;
        for (String token : title.split("[\\s._-]+")) {
            if (!token.isEmpty() && !GENERIC_TOKEN.matcher(token).matches()) return true;
        }
        return false;
    }

    private static int number(String text) {
        if (text.matches("\\d+")) return Integer.parseInt(text);
        int value = 0, digit = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '十' || ch == '百') { value += Math.max(1,digit) * (ch == '十' ? 10 : 100); digit = 0; }
            else digit = ch == '两' ? 2 : Math.max(0,"零一二三四五六七八九".indexOf(ch));
        }
        return value + digit;
    }

    private PosterSubtitleMatcher() {}
}

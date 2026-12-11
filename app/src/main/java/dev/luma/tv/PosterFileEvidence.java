package dev.luma.tv;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Searchable names and playback facts belonging to one physical file. No URLs or folder paths leave this class. */
final class PosterFileEvidence {
    final List<String> titles, subtitleTitles, directoryTitles;
    final String year, originalLanguage, episodeTitle;
    final boolean series, special, standaloneSeason;
    final int season, episode;
    final long durationSeconds;
    final Map<Integer,Integer> seasonEpisodes;

    private static final Pattern TECH = Pattern.compile("(?iu)(?<![\\p{L}\\d])(?:2160p|1080[pi]|720p|4k|"
            + "blu[ ._-]?ray|dvd(?:rip)?|remux|web[ ._-]?(?:dl|rip)|hdtv|x26[45]|hevc)(?![\\p{L}\\d])");
    private static final Pattern SOURCE_TAG = Pattern.compile("(?iu)[\\[【(（][^\\]】)）]{0,120}(?:"
            + "https?://|www\\.|\\b[\\w-]+\\.(?:com|net|org|pw|cn)\\b|[简簡繁]?[中英日双雙][文语語字](?:字幕)?|"
            + "字幕|杜比|[国國][语語]配音|[0-9]+[帧幀]|高[码碼]版|全[0-9]+[集季]|HDR|[0-9]+Audio)"
            + "[^\\]】)）]{0,120}[\\]】)）]");
    private static final Pattern RELEASE_PREFIX = Pattern.compile("^([a-z][a-z0-9]{1,9})-([\\p{L}\\d].*)$");
    private static final Pattern RELEASE_CREDIT = Pattern.compile(
            "(?i)-[a-z0-9_-]{1,32}@(?:[a-z0-9-]{1,63}\\.)+[a-z]{2,24}(?=\\.(?:mkv|mp4|m4v|avi|ts|m2ts)$)");
    private static final Pattern UNSAFE = Pattern.compile("(?iu)www\\.|https?[:/]|://|[/\\\\?]|[\\p{Cntrl}]|"
            + "(?:^|[^\\p{L}\\d])[\\w-]+\\.(?:com|net|org|cn|cc|pw|xyz|top|club)(?:\\b|$)|"
            + "https|公[众眾][号號]|[注註][册冊][会會][员員]|[访訪][问問].{0,5}[网網]站|加群|[扫掃][码碼]|"
            + "粉[丝絲][专專][属屬]|[独獨]家[泄洩]露");
    private static final Pattern PRIVATE_COLLECTION = Pattern.compile("[网網][红紅].{0,8}(?:合集|模特)|"
            + "(?:私拍|自拍|露出|爆料|写真|寫真).{0,8}(?:合集|套[图圖]|散[录錄])");
    private static final Pattern SPECIAL = Pattern.compile("(?iu)(?:^|[ ._-])S\\d{1,2}[ ._-]+Special(?:$|[ ._-])|第.{1,4}季特[辑輯]");
    private static final Pattern SEASON = Pattern.compile("(?i)(?:^|[ ._-])S(\\d{1,2})(?=[ ._-]|$)");
    private static final Pattern LOCAL_SEASON = Pattern.compile("第\\s*[一二三四五六七八九十\\d]+\\s*季(?:特[辑輯])?");
    private static final String[] ROMAN = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};
    private static final Pattern COPY = Pattern.compile("\\([1-9]\\d?\\)(?=\\.|$)");
    private static final Pattern RELEASE_TAG = Pattern.compile("(?i)(?<=[\\p{L}\\d])\\[[a-z][a-z\\d.-]{1,15}\\]"
            + "(?=$|\\.(?:mkv|mp4|avi|m2ts|mov|iso)$)");
    private static final Pattern LANGUAGE = Pattern.compile("(?i)(?:19\\d{2}|20\\d{2})[ ._-]+"
            + "(KOREAN|JAPANESE|FRENCH|GERMAN|SPANISH|ITALIAN|RUSSIAN)(?=[ ._-]+(?:2160p|1080[pi]|720p|Blu[.-]?Ray|WEB))");
    private static final Pattern EPISODE = Pattern.compile("(?i)(?:^|[ ._-])S(\\d{1,2})[ ._-]?E(\\d{1,3})[ ._-]+");

    PosterFileEvidence(List<String> titles, List<String> subtitleTitles, String year, boolean series,
                       int season, int episode, long durationSeconds, boolean special) {
        this(titles, subtitleTitles, Collections.emptyList(), year, series, season, episode, durationSeconds, special,
                "",false,Collections.emptyMap(),"");
    }

    private PosterFileEvidence(List<String> titles, List<String> subtitleTitles, List<String> directoryTitles,
                               String year, boolean series, int season, int episode, long durationSeconds, boolean special,
                               String originalLanguage, boolean standaloneSeason, Map<Integer,Integer> seasonEpisodes,
                               String episodeTitle) {
        this.titles = Collections.unmodifiableList(new ArrayList<>(titles));
        this.subtitleTitles = Collections.unmodifiableList(new ArrayList<>(subtitleTitles));
        this.directoryTitles = Collections.unmodifiableList(new ArrayList<>(directoryTitles));
        this.year = year;
        this.series = series;
        this.season = season;
        this.episode = episode;
        this.durationSeconds = durationSeconds;
        this.special = special;
        this.originalLanguage = originalLanguage;
        this.standaloneSeason = standaloneSeason;
        this.seasonEpisodes = Collections.unmodifiableMap(seasonEpisodes);
        this.episodeTitle = episodeTitle;
    }

    static boolean allowed(PosterLibrary.Item file) {
        String name = file.name;
        if (name == null || name.isEmpty() || name.length() > 512 || PosterExtras.filename(name)
                || !PosterExtras.numberedStamp(name).isEmpty()) return false;
        if (UNSAFE.matcher(clean(name)).find()) return false;
        return !PRIVATE_COLLECTION.matcher(file.folderPath).find() || TECH.matcher(name).find() && !file.year.isEmpty();
    }

    static boolean safeTitle(String text) {
        return text != null && !UNSAFE.matcher(text).find() && (PosterSubtitleMatcher.validTitle(text)
                || text.matches("[0-9]{3,4}"));
    }

    static boolean primaryTitle(PosterWallTitle alias) {
        if (safeTitle(alias.query)) return true;
        // A common word can itself be a released film, whereas as a subtitle label alone it is weak evidence.
        return alias.year.matches("\\d{4}") && alias.query.matches("[\\p{L}][\\p{L} '-]{0,64}")
                && !UNSAFE.matcher(alias.query).find();
    }

    static PosterFileEvidence from(PosterWallTitle alias, PosterLibrary.Item file, List<PosterSubtitleMatcher.Candidate> subs,
                                   long durationSeconds) {
        return from(alias,file,subs,durationSeconds,Collections.emptyList());
    }

    static PosterFileEvidence from(PosterWallTitle alias, PosterLibrary.Item file, List<PosterSubtitleMatcher.Candidate> subs,
                                   long durationSeconds, List<String> subtitleNames) {
        Set<String> titles = new LinkedHashSet<>(), directory = new LinkedHashSet<>(), subtitle = new LinkedHashSet<>();
        String filename = clean(file.name);
        MediaTitleParser.Info parsed = MediaTitleParser.parse(filename);
        boolean special = SPECIAL.matcher(filename).find();
        String name = special ? LOCAL_SEASON.matcher(parsed.cleanTitle).replaceFirst(" ").trim() : parsed.cleanTitle;
        if (!alias.key.startsWith("file/")) {
            if (!special) add(titles, alias.query);
            add(titles, name);
        }
        String year = alias.year;
        String parent = clean(file.folderName);
        MediaTitleParser.Info folder = MediaTitleParser.parse(parent);
        boolean folderRelease = !folder.year.isEmpty() && TECH.matcher(parent).find()
                && (year.isEmpty() || year.equals(folder.year));
        if (folderRelease && related(filename, parsed.cleanTitle, folder.cleanTitle)) {
            add(directory, folder.cleanTitle);
            if (year.isEmpty()) year = folder.year;
        }
        Matcher prefix = RELEASE_PREFIX.matcher(filename);
        if (prefix.matches() && !year.isEmpty()) {
            String expanded = MediaTitleParser.parse(prefix.group(2)).cleanTitle;
            if (safeTitle(expanded)) {
                for (String sub : subtitleNames) {
                    List<PosterSubtitleMatcher.Candidate> line = PosterSubtitleMatcher.candidates(
                            Collections.singletonList(sub),year,alias.series,-1,0);
                    boolean spelled = false;
                    for (PosterSubtitleMatcher.Candidate hint : line)
                        if (compact(hint.title).equals(compact(expanded))) spelled = true;
                    if (spelled) { add(titles,expanded); break; }
                }
            }
        }
        // Bilingual releases retain two independently searchable names.
        for (String t : new ArrayList<>(directory)) splitScripts(directory, t);
        for (String t : new ArrayList<>(titles)) splitScripts(titles, t);
        titles.addAll(directory);
        int season = file.parsed.episodeBadge.startsWith("S") ? file.parsed.seasonNumber : -1;
        int episode = file.parsed.episodeNumber;
        if (season < 0 && special) {
            Matcher s = SEASON.matcher(filename);
            if (s.find()) season = Integer.parseInt(s.group(1));
        }
        boolean standalone = season > 1 && season < ROMAN.length && !year.isEmpty() && LOCAL_SEASON.matcher(filename).find();
        if (standalone) {
            for (String title : new ArrayList<>(titles)) {
                if (title.matches("[\\p{sc=Latin}][\\p{sc=Latin} 0-9'’-]{2,80}")) add(titles, title + " " + ROMAN[season]);
            }
        }
        for (PosterSubtitleMatcher.Candidate c : subs) {
            add(subtitle, c.title);
            if (year.isEmpty()) year = c.year;
            if (season < 0) season = c.season;
            if (episode <= 0) episode = c.episode;
        }
        titles.addAll(subtitle);
        if (durationSeconds <= 0) {
            JSONObject history = alias.progress.get(file.key);
            if (history != null) durationSeconds = history.optLong("duration") / 1000;
            if (durationSeconds <= 0 && !file.disc.isEmpty()) durationSeconds = discDuration(file.disc);
        }
        Map<Integer,Integer> episodes = new HashMap<>();
        if (alias.series) for (PosterLibrary.Item part : alias.files) {
            MediaTitleParser.Info info = part.parsed;
            if (!info.episodeBadge.startsWith("S") || info.episodeNumber <= 0) continue;
            Integer prior = episodes.get(info.seasonNumber);
            if (prior == null || prior < info.episodeNumber) episodes.put(info.seasonNumber,info.episodeNumber);
        }
        return new PosterFileEvidence(new ArrayList<>(titles),new ArrayList<>(subtitle),new ArrayList<>(directory),
                year, alias.series || special, season, episode, durationSeconds, special,language(filename),standalone,episodes,
                alias.series ? episodeTitle(filename,subtitleNames,alias.query,season,episode) : "");
    }

    private static String episodeTitle(String filename, List<String> subs, String show, int season, int episode) {
        String own = episodeLabel(filename,show,season,episode);
        Map<String,Integer> votes = new HashMap<>();
        Set<String> stems = new LinkedHashSet<>();
        for (String input : subs) {
            if (input == null || input.length() > 512) continue;
            String stem = input.toLowerCase(Locale.ROOT).replaceFirst("(?i)\\.(srt|ass|ssa|vtt|sup)$","");
            if (!stems.add(stem)) continue;
            String label = episodeLabel(input,show,season,episode);
            if (!label.isEmpty()) votes.put(label, votes.containsKey(label) ? votes.get(label) + 1 : 1);
        }
        if (!own.isEmpty() && votes.isEmpty()) return own;
        String agreed = "";
        for (Map.Entry<String,Integer> entry : votes.entrySet()) {
            String label = entry.getKey();
            if (!own.isEmpty() && !own.equals(label)) return "";
            if (entry.getValue() < 2 && !own.equals(label)) continue;
            if (!agreed.isEmpty()) return "";
            agreed = label;
        }
        return agreed;
    }

    private static String episodeLabel(String input, String show, int season, int episode) {
        String name = clean(input);
        Matcher ep = EPISODE.matcher(name);
        if (!ep.find() || Integer.parseInt(ep.group(1)) != season || Integer.parseInt(ep.group(2)) != episode
                || !compact(name.substring(0,ep.start())).equals(compact(show))) return "";
        String tail = name.substring(ep.end());
        Matcher cutoff = TECH.matcher(tail);
        if (!cutoff.find() || cutoff.start() <= 0) return "";
        String label = tail.substring(0,cutoff.start()).replaceAll("[._-]+"," ").trim()
                .replaceFirst("(?i)(?:\\s+(?:ITA|ENG|SPA|FRE|CHS|CHT))+$","").trim();
        if (label.length() > 80 || !label.matches("[\\p{L}][\\p{L}\\d '’]{1,79}")
                || label.matches("(?iu).*(?:\\bHDR\\b|\\bDV\\b|\\bENG\\b|\\bdual\\b|\\bSUBS?\\b|字幕).*")) return "";
        return safeTitle(label) ? label.toLowerCase(Locale.ROOT) : "";
    }

    private static String language(String name) {
        Matcher lang = LANGUAGE.matcher(name);
        if (!lang.find()) return "";
        switch (lang.group(1).toUpperCase(Locale.ROOT)) {
            case "KOREAN": return "ko";
            case "JAPANESE": return "ja";
            case "FRENCH": return "fr";
            case "GERMAN": return "de";
            case "SPANISH": return "es";
            case "ITALIAN": return "it";
            case "RUSSIAN": return "ru";
            default: return "";
        }
    }
    private static String clean(String name) {
        if (name.indexOf('@') >= 0 && TECH.matcher(name).find()) {
            name = RELEASE_CREDIT.matcher(name).replaceFirst("");
        }
        return COPY.matcher(RELEASE_TAG.matcher(SOURCE_TAG.matcher(name).replaceAll(" ")).replaceAll("")).replaceAll("").trim();
    }

    private static String compact(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    static boolean standaloneSeason(PosterLibrary.Item file, JSONObject data) {
        int n = file.parsed.seasonNumber;
        if (n <= 1 || n >= ROMAN.length || file.year.isEmpty() || !file.year.equals(data.optString("year"))) return false;
        String original = data.optString("originalTitle").trim();
        String suffix = " " + ROMAN[n];
        if (!original.toUpperCase(Locale.ROOT).endsWith(suffix)) return false;
        String base = compact(original.substring(0,original.length()-suffix.length()));
        if (base.isEmpty() || !compact(file.name).contains(base)) return false;
        JSONArray seasons = data.optJSONArray("seasonCounts");
        int firstEpisodes = 0;
        for (int i=0; seasons != null && i<seasons.length(); i++) {
            JSONObject s = seasons.optJSONObject(i);
            if (s == null || s.optInt("season") > 1) return false;
            if (s.optInt("season") == 1) firstEpisodes = s.optInt("episodes");
        }
        return firstEpisodes >= file.parsed.episodeNumber;
    }

    private static boolean related(String filename, String parsed, String folder) {
        String title = compact(parsed), parent = compact(folder);
        if (parent.isEmpty() || title.isEmpty()) return false;
        if (parent.equals(title) || title.length() >= 4 && parent.contains(title)) return true;
        Matcher group = RELEASE_PREFIX.matcher(filename);
        if (!group.matches()) return false;
        String suffix = MediaTitleParser.parse(group.group(2)).cleanTitle.replaceFirst(
                "(?i)(?:[._ -]?(?:19\\d{2}|20\\d{2}|1080[pi]?|720p?|2160p?))+$", "");
        String abbreviation = compact(suffix);
        StringBuilder initials = new StringBuilder();
        for (String word : folder.split("[^\\p{L}\\d]+")) if (!word.isEmpty()) initials.append(word.charAt(0));
        return abbreviation.length() >= 3 && (parent.startsWith(abbreviation) || abbreviation.equals(compact(initials.toString())));
    }

    private static void add(Set<String> dest, String title) {
        title = title.trim();
        if (safeTitle(title)) dest.add(title);
    }

    private static void splitScripts(Set<String> dest, String title) {
        for (String part : title.split("(?<=[\\u3400-\\u9fff])[ ._-]+(?=[\\p{sc=Latin}])|"
                + "(?<=[\\p{sc=Latin}])[ ._-]+(?=[\\u3400-\\u9fff])")) {
            if (!part.equals(title)) add(dest,part);
        }
    }

    private static long discDuration(String json) {
        try {
            JSONArray cuts = new JSONObject(json).getJSONArray("cuts");
            long ticks = 0;
            for (int i = 0; i < cuts.length(); i++) {
                JSONArray cut = cuts.getJSONArray(i);
                ticks += cut.getLong(2) - cut.getLong(1);
            }
            return ticks / 45000;
        } catch (JSONException invalid) { return 0; }
    }
}

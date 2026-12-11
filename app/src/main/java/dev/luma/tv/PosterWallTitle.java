package dev.luma.tv;

import android.text.TextUtils;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** A title groups playable files; a TMDB match supplies presentation, never playback identity. */
final class PosterWallTitle {
    private static final Pattern YEAR = Pattern.compile("[0-9]{4}");
    private static final Pattern NUMBER_ONLY = Pattern.compile("(?:[0-9]{1,3}|[(（]\\s*[0-9]{1,3}\\s*[)）])");
    private static final Pattern SEPARATORS = Pattern.compile("[\\s\\p{Z}\\p{Pd}._:·・]+");
    private static final Pattern PLACEHOLDER = Pattern.compile(
            "(?iu)(?:video|untitled|unknown|未命名|无标题|未知影片|视频)(?:[ ._-]*[0-9]+)?|[a-f0-9]{32,64}");
    final String key, query, year;
    final boolean series;
    private final String fallbackKey;
    final List<PosterLibrary.Item> files = new ArrayList<>();
    JSONObject meta;
    PosterLibrary.Item preferred;
    final Map<String, JSONObject> progress = new LinkedHashMap<>();
    private List<PosterWallTitle> aliases = Collections.emptyList();
    private PosterWallTitle singleDisplay;

    private PosterWallTitle(String key, String query, String year, boolean series) {
        this.key = key;
        this.query = query;
        this.year = year;
        this.series = series;
        String normalized = Normalizer.normalize(query, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replace("'", "").replace("’", "").replace("‘", "").replace("ʼ", "");
        normalized = SEPARATORS.matcher(normalized).replaceAll(" ").trim();
        fallbackKey = !normalized.isEmpty() && YEAR.matcher(year).matches()
                ? (series ? "name/tv/" : "name/movie/") + year + "/" + normalized : "";
    }

    static List<PosterWallTitle> group(List<PosterLibrary.Item> items, List<JSONObject> history) {
        Map<String, PosterWallTitle> groups = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (PosterLibrary.Item item : items) {
            if (!seen.add(item.key)) continue;
            MediaTitleParser.Info parsed = item.parsed;
            boolean series = !parsed.episodeBadge.isEmpty();
            String title = item.title;
            String year = item.year;
            if (title.isEmpty()) title = item.name;
            String key = (series ? "tv/" : "movie/") + title.toLowerCase(Locale.ROOT) + "/" + year;
            if (!series && year.isEmpty() && (NUMBER_ONLY.matcher(title).matches() || PLACEHOLDER.matcher(title).matches()
                    || (!item.disc.isEmpty() && "蓝光原盘".equals(title))
                    || (CoreBridge.DRIVE_STREAM.equals(item.mode) && "网络串流".equals(title)))) {
                key = "file/" + SubtitleMemory.digest(item.key);
            }
            PosterWallTitle group = groups.get(key);
            if (group == null) {
                group = new PosterWallTitle(key, title, year, series);
                groups.put(key, group);
            }
            group.files.add(item);
            JSONObject watched = item.disc.isEmpty() ? WatchHistory.findMatch(history, item.mode, item.id, item.directUri, item.name)
                    : PosterLibrary.discHistory(history, item.mode, item.playId, item.id, item.name);
            if (watched != null) group.progress.put(item.key, watched);
        }
        List<PosterWallTitle> titles = new ArrayList<>(groups.values());
        Collections.sort(titles, (a, b) -> {
            int unidentified = Boolean.compare(a.key.startsWith("file/"), b.key.startsWith("file/"));
            return unidentified != 0 ? unidentified : a.key.compareToIgnoreCase(b.key);
        });
        for (PosterWallTitle title : titles) title.orderFiles();
        return titles;
    }

    private void orderFiles() {
        Collections.sort(files, (a, b) -> {
            int season = Integer.compare(a.parsed.seasonNumber, b.parsed.seasonNumber);
            if (season != 0) return season;
            int episode = Integer.compare(a.parsed.episodeNumber, b.parsed.episodeNumber);
            if (episode != 0) return episode;
            int quality = Integer.compare(quality(b.parsed.specs), quality(a.parsed.specs));
            if (quality != 0) return quality;
            int natural = a.name.compareToIgnoreCase(b.name);
            return natural != 0 ? natural : a.key.compareTo(b.key);
        });
        preferred = files.get(0);
        long newest = Long.MIN_VALUE;
        for (PosterLibrary.Item item : files) {
            JSONObject row = progress.get(item.key);
            if (row != null && row.optLong("updatedAt") > newest) {
                preferred = item;
                newest = row.optLong("updatedAt");
            }
        }
    }

    /** Rank known filename tags by resolution, remux, dynamic range, then Atmos. */
    private static int quality(List<String> specs) {
        int resolution = specs.contains("4K") ? 2 : specs.contains("1080P") ? 1 : 0;
        int range = specs.contains("Dolby Vision") ? 2 : specs.contains("HDR") ? 1 : 0;
        return resolution * 100 + (specs.contains("REMUX") ? 10 : 0) + range * 2 + (specs.contains("Atmos") ? 1 : 0);
    }

    /** Keep lookup aliases intact. Only punctuation variants with a known year can join before a TMDB match. */
    static List<PosterWallTitle> canonical(List<PosterWallTitle> queries) {
        Map<String, Integer> known = new LinkedHashMap<>();
        for (PosterWallTitle query : queries) {
            int id = query.meta == null ? 0 : query.meta.optInt("tmdbId");
            if (id <= 0 || query.fallbackKey.isEmpty()) continue;
            Integer previous = known.get(query.fallbackKey);
            // A filename inferred to be a movie may resolve to a TV miniseries. Its numeric ID
            // has no meaning in the movie namespace and cannot identify another unverified alias.
            known.put(query.fallbackKey, query.matchedSeries() == query.series
                    && (previous == null || previous == id) ? id : -1);
        }
        Map<String, PosterWallTitle> display = new LinkedHashMap<>();
        for (PosterWallTitle query : queries) {
            int id = query.meta == null ? 0 : query.meta.optInt("tmdbId");
            if (id <= 0 && known.containsKey(query.fallbackKey)) id = known.get(query.fallbackKey);
            if (id < 0 || (id == 0 && query.fallbackKey.isEmpty())) {
                display.put(query.key, query);
                continue;
            }
            boolean series = query.matchedSeries();
            String key = id > 0 ? (series ? "tmdb/tv/" : "tmdb/movie/") + id : query.fallbackKey;
            PosterWallTitle title = display.get(key);
            if (title == null) {
                // The overwhelmingly common singleton can be reused across incremental scraping updates.
                if (query.singleDisplay == null || !query.singleDisplay.key.equals(key)) {
                    PosterWallTitle single = new PosterWallTitle(key, query.query, query.year, series);
                    single.aliases = Collections.singletonList(query);
                    single.files.addAll(query.files);
                    single.progress.putAll(query.progress);
                    single.preferred = query.preferred;
                    query.singleDisplay = single;
                }
                query.singleDisplay.meta = query.meta;
                display.put(key, query.singleDisplay);
            } else {
                if (title.aliases.size() == 1) {
                    PosterWallTitle merged = new PosterWallTitle(key, title.query, title.year, title.series);
                    merged.aliases = new ArrayList<>();
                    merged.addAlias(title.aliases.get(0));
                    display.put(key, merged);
                    title = merged;
                }
                title.addAlias(query);
            }
        }
        for (PosterWallTitle title : display.values()) {
            if (title.aliases.size() > 1) title.orderFiles();
        }
        return new ArrayList<>(display.values());
    }

    private void addAlias(PosterWallTitle query) {
        aliases.add(query);
        files.addAll(query.files);
        progress.putAll(query.progress);
        if (meta == null || (value("poster").isEmpty() && !query.value("poster").isEmpty())) meta = query.meta;
    }

    PosterWallTitle aliasFor(String fileKey) {
        if (fileKey == null) return null;
        if (aliases.isEmpty()) {
            for (PosterLibrary.Item file : files) if (file.key.equals(fileKey)) return this;
        } else {
            for (PosterWallTitle alias : aliases) {
                for (PosterLibrary.Item file : alias.files) if (file.key.equals(fileKey)) return alias;
            }
        }
        return null;
    }

    boolean ownsQuery(String aliasKey) {
        if (aliases.isEmpty()) return key.equals(aliasKey);
        for (PosterWallTitle alias : aliases) if (alias.key.equals(aliasKey)) return true;
        return false;
    }

    boolean ownsAny(Set<String> aliasKeys) {
        if (aliases.isEmpty()) return aliasKeys.contains(key);
        for (PosterWallTitle alias : aliases) if (aliasKeys.contains(alias.key)) return true;
        return false;
    }

    List<String> queryNames() {
        if (aliases.isEmpty()) return Collections.singletonList(query);
        List<String> names = new ArrayList<>(aliases.size());
        for (PosterWallTitle alias : aliases) names.add(alias.query);
        return names;
    }

    String value(String key) { return meta == null ? "" : meta.optString(key); }
    boolean matchedSeries() {
        String type = value("mediaType");
        return "tv".equals(type) || (series && !"movie".equals(type));
    }
    String name() { return meta == null ? query : meta.optString("title", query); }
    int collectionId() { return meta == null ? 0 : meta.optInt("collectionId"); }
    String release() { return meta == null ? year : meta.optString("year", year); }
    String genres() {
        JSONArray genres = meta == null ? null : meta.optJSONArray("genres");
        List<String> labels = new ArrayList<>();
        for (int i = 0; genres != null && i < genres.length(); i++) labels.add(genres.optString(i));
        return TextUtils.join(" / ", labels);
    }

    String facts() {
        int minutes = meta == null ? 0 : meta.optInt("runtime");
        return join("   ·   ", release(), genres(), minutes > 0 ? minutes + " 分钟" : "", value("certification"));
    }

    String editions() {
        if (!series) return files.size() > 1 ? files.size() + " 个版本" : "电影";
        Set<Integer> episodes = new HashSet<>();
        int unnumbered = 0;
        for (PosterLibrary.Item item : files) {
            if (item.parsed.episodeNumber > 0) episodes.add(item.parsed.seasonNumber * 10000 + item.parsed.episodeNumber);
            else unnumbered++;
        }
        if (episodes.isEmpty()) return files.size() == 1 ? "剧集" : files.size() + " 个文件";
        return episodes.size() + " 集" + (unnumbered == 0 ? "" : " · " + unnumbered + " 个未编号文件");
    }

    static String source(PosterLibrary.Item item) {
        if (CoreBridge.DRIVE_QUARK.equals(item.mode)) return "夸克网盘";
        if (CoreBridge.DRIVE_XUNLEI.equals(item.mode)) return "迅雷云盘";
        if (CoreBridge.DRIVE_STREAM.equals(item.mode)) return "网络流";
        return "本地 / USB";
    }

    String sources() {
        Set<String> names = new LinkedHashSet<>();
        for (PosterLibrary.Item item : files) names.add(source(item));
        return TextUtils.join(" / ", names);
    }

    static String fileFacts(PosterLibrary.Item item) {
        String version = BrowserEntryLabel.from(item.parsed, true, false).version;
        String prefix = item.parsed.year;
        if (!prefix.isEmpty() && version.startsWith(prefix)) version = version.substring(prefix.length()).replaceFirst("^ · ", "");
        String disc = item.disc.isEmpty() ? "" : PosterLibraryPath.iso(item.name) ? "蓝光 ISO" : "蓝光原盘";
        return join("   ·   ", disc, version,
                item.size > 0 ? CoreBridge.formatSize(item.size) : "", source(item));
    }

    static String join(String separator, String... parts) {
        List<String> present = new ArrayList<>();
        for (String part : parts) if (part != null && !part.isEmpty()) present.add(part);
        return TextUtils.join(separator, present);
    }
}

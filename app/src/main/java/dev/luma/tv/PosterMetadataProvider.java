package dev.luma.tv;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Metadata HTTP traffic is isolated from cloud-drive authentication and playback headers. */
final class PosterMetadataProvider {
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS).followRedirects(false).build();
    private static final int MAX_JSON_BYTES = 4 * 1024 * 1024;
    private final PosterMetadata.Config config;
    private final Call.Factory calls;
    private final Service tmdb = new Service("TMDB");
    // A failed optional request has its own transport backoff. Both paths honor a TMDB rate limit.
    private final Service subtitleTmdb = new Service("TMDB");
    private final Service fanart = new Service("Fanart.tv");
    private final Service omdb = new Service("OMDb");

    PosterMetadataProvider(PosterMetadata.Config config) { this(config, HTTP); }

    PosterMetadataProvider(PosterMetadata.Config config, Call.Factory calls) {
        this.config = config;
        this.calls = calls;
    }

    int search(String title, String year, boolean tv) throws IOException, JSONException {
        return search(title, year, tv, new HashMap<>());
    }

    int search(String title, String year, boolean tv, Map<HttpUrl, JSONObject> pages) throws IOException, JSONException {
        if (title == null || title.trim().isEmpty()) return 0;
        HttpUrl.Builder query = tmdbUrl("search/" + type(tv)).addQueryParameter("query", title.trim());
        if (year != null && year.matches("[0-9]{4}")) query.addQueryParameter(tv ? "first_air_date_year" : "year", year);
        JSONObject results = searchResults(query, year, tmdb, pages);
        int id = primaryMatch(results, title, year, tv);
        if (id < 0 && completePage(results)) return 0;
        // Many NAS releases include both names (e.g. "沙丘 Dune"). Search one name but verify both.
        String chinese = chinesePart(title);
        if (id == 0 && !chinese.isEmpty()) {
            query.setQueryParameter("query", chinese);
            results = searchResults(query, year, tmdb, pages);
            id = primaryMatch(results, title, year, tv);
            if (id < 0 && completePage(results)) return 0;
        }
        // A foreign production can have a distinct English release title and a Chinese localized title.
        if (id == 0 && title.matches(".*[A-Za-z].*") && results.getJSONArray("results").length() > 0) {
            query.setQueryParameter("language", "en-US");
            id = choose(searchResults(query, year, tmdb, pages), title, year, tv);
        }
        return Math.max(0, id);
    }

    static int choose(JSONObject response, String title, String year, boolean tv) throws JSONException {
        return Math.max(0, primaryMatch(response, title, year, tv));
    }

    private static int primaryMatch(JSONObject response, String title, String year, boolean tv) throws JSONException {
        if (!completePage(response)) return 0;
        int selected = 0;
        JSONArray rows = response.getJSONArray("results");
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            if (year != null && !year.isEmpty() && !year.equals(year(row, tv))) continue;
            if (!PosterTitleMatch.matches(title, PosterTitleMatch.names(row, tv))) continue;
            int id = row.optInt("id");
            if (id <= 0) continue;
            if (selected > 0 && selected != id) return -1;
            selected = id;
        }
        return selected;
    }

    private JSONObject searchResults(HttpUrl.Builder query, String year, Service service, Map<HttpUrl, JSONObject> pages)
            throws IOException, JSONException {
        return searchResults(query,year,service,pages,3);
    }

    private JSONObject searchResults(HttpUrl.Builder query, String year, Service service, Map<HttpUrl, JSONObject> pages,
                                     int pageLimit) throws IOException, JSONException {
        JSONObject first = searchPage(query, service, pages);
        int count = first.optInt("total_pages", 1);
        if (count < 2 || count > pageLimit || year == null || year.isEmpty() || first.optInt("page", 1) != 1) return first;
        int total = first.optInt("total_results", -1);
        if (total < 1 || total > count * 20) return first;
        JSONArray all = new JSONArray();
        Set<Integer> seen = new LinkedHashSet<>();
        for (int p = 1; p <= count; p++) {
            JSONObject page = p == 1 ? first : searchPage(query.build().newBuilder()
                    .setQueryParameter("page", String.valueOf(p)), service, pages);
            if (page.optInt("page", 1) != p || page.optInt("total_pages") != count
                    || page.optInt("total_results") != total) return first;
            JSONArray rows = page.getJSONArray("results");
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                if (row.optInt("id") <= 0 || !seen.add(row.getInt("id"))) return first;
                all.put(row);
            }
        }
        return all.length() == total ? new JSONObject().put("results", all) : first;
    }

    private JSONObject searchPage(HttpUrl.Builder query, Service service, Map<HttpUrl, JSONObject> pages)
            throws IOException, JSONException {
        return page(query,service,pages,false);
    }

    private JSONObject page(HttpUrl.Builder query, Service service, Map<HttpUrl, JSONObject> pages, boolean optional)
            throws IOException, JSONException {
        HttpUrl url = query.build();
        JSONObject result = pages.get(url);
        if (result == null) {
            result = tmdbGet(url.newBuilder(),service,optional);
            if (result == null) result = new JSONObject();
            pages.put(url, result);
        }
        return result;
    }

    static final class SubtitleMatch {
        final int id;
        final PosterSubtitleMatcher.Candidate evidence;
        SubtitleMatch(int id, PosterSubtitleMatcher.Candidate evidence) { this.id = id; this.evidence = evidence; }
    }

    SubtitleMatch searchSubtitles(List<PosterSubtitleMatcher.Candidate> aliases, String year, boolean tv,
                                  Map<HttpUrl, JSONObject> pages) throws IOException, JSONException {
        // The matcher emits one name per writing system from this one file hash.
        if (aliases.isEmpty() || aliases.size() > 2) return null;
        boolean cross = aliases.size() == 2 && year.matches("[0-9]{4}")
                && hasHan(aliases.get(0).title) != hasHan(aliases.get(1).title);
        int selected = 0;
        PosterSubtitleMatcher.Candidate evidence = null;
        boolean incomplete = false, corroborated = false;
        for (int i = 0; i < aliases.size(); i++) {
            PosterSubtitleMatcher.Candidate alias = aliases.get(i);
            HttpUrl.Builder query = tmdbUrl("search/" + type(tv)).addQueryParameter("query", alias.title);
            if (!year.isEmpty()) query.addQueryParameter(tv ? "first_air_date_year" : "year", year);
            JSONObject result = searchPage(query, subtitleTmdb, pages);
            if (!completePage(result)) {
                incomplete = true;
                continue;
            }
            List<JSONObject> complete = new ArrayList<>(2);
            complete.add(result);
            if (exactMatch(result, alias.title, year, tv) == 0 && alias.title.matches(".*[A-Za-z].*")
                    && result.getJSONArray("results").length() > 0) {
                JSONObject english = searchPage(query.setQueryParameter("language", "en-US"), subtitleTmdb, pages);
                if (completePage(english)) complete.add(english);
            }
            for (JSONObject page : complete) {
                int exact = exactMatch(page, alias.title, year, tv);
                if (exact < 0 || (exact > 0 && selected > 0 && exact != selected)) return null;
                if (exact > 0) {
                    selected = exact;
                    evidence = alias;
                }
                if (!cross) continue;
                PosterSubtitleMatcher.Candidate other = aliases.get(1 - i);
                // The narrow query itself supplies the transliteration. Its row must name the
                // independent alias exactly, with the same release year, regardless of rank.
                int mapped = crossMatch(page.getJSONArray("results"), other.title, year, tv);
                if (mapped < 0 || (mapped > 0 && selected > 0 && mapped != selected)) return null;
                if (mapped > 0) {
                    selected = mapped;
                    evidence = other;
                    corroborated = true;
                }
            }
        }
        return selected > 0 && (!incomplete || corroborated) ? new SubtitleMatch(selected, evidence) : null;
    }

    private static boolean hasHan(String title) {
        return title.matches(".*[\\u3400-\\u9fff].*");
    }

    private static boolean completePage(JSONObject page) throws JSONException {
        int count = page.getJSONArray("results").length();
        int pages = page.optInt("total_pages", 1);
        return page.optInt("page", 1) == 1 && (pages == 1 || (pages == 0 && count == 0))
                && page.optInt("total_results", count) == count;
    }

    private static int crossMatch(JSONArray rows, String title, String year, boolean tv) throws JSONException {
        String wanted = literalTitle(title);
        int id = 0;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            if (!year.equals(year(row, tv))) continue;
            if (!wanted.equals(literalTitle(string(row, tv ? "name" : "title")))
                    && !wanted.equals(literalTitle(string(row, tv ? "original_name" : "original_title")))) continue;
            int found = row.optInt("id");
            if (found <= 0) continue;
            if (id > 0 && found != id) return -1;
            id = found;
        }
        return id;
    }

    private static String literalTitle(String title) {
        return Normalizer.normalize(title, Normalizer.Form.NFKC).trim().toLowerCase(Locale.ROOT);
    }

    private static int exactMatch(JSONObject response, String title, String year, boolean tv) throws JSONException {
        String wanted = normalized(title);
        JSONArray rows = response.getJSONArray("results");
        if (wanted.isEmpty() || response.optInt("total_pages", 1) > 1) return -1;
        int selected = 0;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String name = string(row, tv ? "name" : "title");
            String original = string(row, tv ? "original_name" : "original_title");
            String localized = normalized(name), nativeTitle = normalized(original);
            boolean bilingual = !localized.isEmpty() && !nativeTitle.isEmpty() && !localized.equals(nativeTitle)
                    && ((localized + nativeTitle).equals(wanted) || (nativeTitle + localized).equals(wanted));
            if (!localized.equals(wanted) && !nativeTitle.equals(wanted) && !bilingual) continue;
            if (year != null && !year.isEmpty() && !year.equals(year(row, tv))) continue;
            int id = row.optInt("id");
            if (id <= 0) continue;
            if (selected > 0 && selected != id) return -1;
            selected = id;
        }
        return selected;
    }

    private static String chinesePart(String title) {
        int latin = -1, han = -1;
        for (int i = 0; i < title.length(); i++) {
            char c = title.charAt(i);
            if (latin < 0 && ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z'))) latin = i;
            if (han < 0 && c >= '\u3400' && c <= '\u9fff') han = i;
        }
        if (latin < 0 || han < 0) return "";
        String part = latin < han ? title.substring(han) : title.substring(0, latin);
        return part.replaceAll("^[\\p{P}\\s]+|[\\p{P}\\s]+$", "");
    }

    private static String normalized(String value) {
        return Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    /** Rechecks the evidence of one concrete file. The caller scopes and caches the outcome. */
    JSONObject matchEvidence(PosterFileEvidence evidence, Map<HttpUrl, JSONObject> pages) throws IOException, JSONException {
        if (evidence.titles.isEmpty()) return null;
        EvidencePool pool = evidenceSearch(evidence, evidence.series, pages);
        JSONObject result = verifyPool(pool, evidence, evidence.series, false, pages);
        if (result == null && pool.deepQuery != null && !evidence.series && evidence.durationSeconds >= 1800) {
            // Once, after trying the source's narrower names, exhaust a bounded primary-year
            // search. A translated feature can appear well below the shorts on the first page.
            String seed = pool.deepQuery.queryParameter("query");
            JSONObject expanded = searchResults(pool.deepQuery.newBuilder(),evidence.year,subtitleTmdb,pages,20);
            if (completePage(expanded)) {
                collectEvidence(pool,expanded,seed,false,evidence.year);
                result = verifyPool(pool,evidence,false,false,pages);
            }
        }
        if (result != null || evidence.series || pool.plausibleFilm || evidence.year.isEmpty() || evidence.durationSeconds < 5400)
            return result;
        // A film-shaped file can contain a complete miniseries. Confirm the complete set of
        // episodes and its measured duration, without reclassifying ordinary films by title alone.
        return verifyPool(evidenceSearch(evidence, true, pages), evidence, true, true, pages);
    }

    private static final class EvidenceHit {
        final int id;
        final Set<String> names = new LinkedHashSet<>();
        final Set<String> completeQueries = new LinkedHashSet<>();
        JSONObject raw;
        int runtimeMinutes;
        boolean episodeTitleMatches;
        EvidenceHit(int id) { this.id = id; }
    }

    private static final class EvidencePool {
        final Map<Integer, EvidenceHit> hits = new LinkedHashMap<>();
        boolean plausibleFilm;
        HttpUrl deepQuery;
        int deepPages = Integer.MAX_VALUE;
    }

    private EvidencePool evidenceSearch(PosterFileEvidence evidence, boolean tv, Map<HttpUrl, JSONObject> pages)
            throws IOException, JSONException {
        Set<String> seeds = new LinkedHashSet<>();
        seeds.add(evidence.titles.get(0));
        seeds.addAll(evidence.subtitleTitles);
        seeds.addAll(evidence.titles);
        for (String title : evidence.titles) seeds.addAll(PosterTitleMatch.parts(title));
        String chinese = "", latin = "";
        for (String title : seeds) {
            if (!PosterTitleMatch.parts(title).isEmpty()) continue;
            if (chinese.isEmpty() && hasHan(title)) chinese = title;
            if (latin.isEmpty() && !hasHan(title) && title.matches(".*[A-Za-z].*")) latin = title;
        }
        if (!chinese.isEmpty() && !latin.isEmpty()) seeds.add(chinese + " " + latin);
        EvidencePool pool = new EvidencePool();
        int queries = 0;
        for (String seed : seeds) {
            if (queries++ >= 6) break;
            HttpUrl.Builder query = tmdbUrl("search/" + type(tv)).addQueryParameter("query", seed);
            if (!evidence.year.isEmpty()) query.addQueryParameter(tv ? "first_air_date_year" : "year", evidence.year);
            JSONObject result = searchResults(query, evidence.year, subtitleTmdb, pages);
            boolean credited = collectEvidence(pool, result, seed, tv, evidence.year);
            boolean broad = !completePage(result);
            if ((!credited || broad) && result.getJSONArray("results").length() > 0 && seed.matches(".*[A-Za-z].*")) {
                collectEvidence(pool, searchResults(query.build().newBuilder().setQueryParameter("language", "en-US"),
                        evidence.year, subtitleTmdb, pages), seed, tv, evidence.year);
            }
            if (broad && !tv && !evidence.year.isEmpty()) {
                HttpUrl.Builder precise = query.build().newBuilder().removeAllQueryParameters("year")
                        .setQueryParameter("primary_release_year", evidence.year);
                if (seed.matches(".*[A-Za-z].*") && !hasHan(seed)) precise.setQueryParameter("language", "en-US");
                JSONObject filtered = searchResults(precise,evidence.year,subtitleTmdb,pages);
                collectEvidence(pool,filtered,seed,tv,evidence.year);
                int depth = filtered.optInt("total_pages",0);
                if (!completePage(filtered) && depth >= 2 && depth <= 20 && depth < pool.deepPages) {
                    pool.deepQuery = precise.build();
                    pool.deepPages = depth;
                }
            }
            if (result.getJSONArray("results").length() == 0 && !evidence.year.isEmpty()
                    && (evidence.durationSeconds > 0 || evidence.subtitleTitles.contains(seed))) {
                // The initial year filter can exclude the very record whose regional release date we need.
                query.removeAllQueryParameters(tv ? "first_air_date_year" : "year");
                collectEvidence(pool, searchResults(query, "", subtitleTmdb, pages), seed, tv, evidence.year);
            }
        }
        return pool;
    }

    private static boolean collectEvidence(EvidencePool pool, JSONObject page, String seed, boolean tv, String expectedYear)
            throws JSONException {
        boolean complete = completePage(page), anyName = false;
        JSONArray rows = page.getJSONArray("results");
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            int id = row.optInt("id");
            String year = year(row, tv);
            if (id <= 0 || (!expectedYear.isEmpty() && !expectedYear.equals(year)
                    && !PosterTitleMatch.adjacent(expectedYear, year))) continue;
            Set<String> names = PosterTitleMatch.names(row, tv);
            boolean credited = PosterTitleMatch.matches(seed, names);
            anyName |= credited;
            // A tightly bounded localized search can reveal a regional alias in details.
            // Never treat the first few results of a broad query as the complete contender set.
            if (!credited && !(complete && rows.length() <= 4)) continue;
            EvidenceHit hit = pool.hits.get(id);
            if (hit == null) pool.hits.put(id, hit = new EvidenceHit(id));
            hit.names.addAll(names);
            if (complete) hit.completeQueries.add(seed);
        }
        return anyName;
    }

    private JSONObject verifyPool(EvidencePool pool, PosterFileEvidence evidence, boolean tv, boolean miniseries,
                                  Map<HttpUrl, JSONObject> pages) throws IOException, JSONException {
        if (pool.hits.isEmpty()) return null;
        List<EvidenceHit> shortlist = new ArrayList<>(pool.hits.values());
        Set<String> creditedClaims = new LinkedHashSet<>();
        for (EvidenceHit hit : shortlist) {
            for (String claim : evidence.titles) if (PosterTitleMatch.matches(claim,hit.names)) creditedClaims.add(claim);
        }
        if (shortlist.size() > 6) {
            // A translated or bilingual query supplied by the source can narrow a large
            // set of namesakes. Keep every ID from that complete, source-backed query.
            Set<Integer> narrow = null;
            for (String seed : evidence.titles) {
                Set<Integer> ids = new LinkedHashSet<>();
                for (EvidenceHit hit : shortlist) if (hit.completeQueries.contains(seed)) ids.add(hit.id);
                if (!ids.isEmpty() && (narrow == null || ids.size() < narrow.size())) narrow = ids;
            }
            if (narrow != null && narrow.size() <= 6 && evidence.titles.size() > 1) {
                for (int i = shortlist.size() - 1; i >= 0; i--)
                    if (!narrow.contains(shortlist.get(i).id)) shortlist.remove(i);
            }
            if (!tv && shortlist.size() > 6 && shortlist.size() <= 16 && evidence.durationSeconds >= 1800) {
                // Limit the expensive credits/translations requests. An unrelated short cannot be
                // a source with a measured feature length. Unknown durations remain contenders.
                for (int i = shortlist.size() - 1; i >= 0; i--) {
                    EvidenceHit hit = shortlist.get(i);
                    JSONObject basic = page(tmdbUrl("movie/" + hit.id),subtitleTmdb,pages,true);
                    if (basic.length() == 0) { shortlist.remove(i); continue; }
                    validateDetails(basic,hit.id,false);
                    int runtime = basic.optInt("runtime");
                    if (runtime > 0 && Math.abs(runtime * 60L - evidence.durationSeconds)
                            > Math.max(30 * 60,evidence.durationSeconds / 2)) shortlist.remove(i);
                }
            }
            if (shortlist.size() > 6) return null;
        }
        List<EvidenceHit> found = new ArrayList<>();
        for (EvidenceHit hit : shortlist) {
            hit.raw = evidenceDetails(hit.id, tv, pages);
            if (hit.raw.length() == 0) continue;
            hit.names.addAll(PosterTitleMatch.names(hit.raw, tv));
            hit.runtimeMinutes = tv ? 0 : hit.raw.optInt("runtime");
            for (String claim : evidence.titles) {
                if (PosterTitleMatch.matches(claim, hit.names)) {
                    creditedClaims.add(claim);
                }
            }
        }
        if (creditedClaims.isEmpty()) return null;
        for (EvidenceHit hit : shortlist) {
            if (hit.raw.length() == 0) continue;
            // When file, directory or fingerprint claims genuinely identify competing records,
            // their intersection is empty. Untranslatable or abbreviated labels supply no vote.
            boolean consistent = true;
            for (String claim : creditedClaims) consistent &= PosterTitleMatch.matches(claim, hit.names);
            if (!consistent) continue;
            String year = year(hit.raw, tv);
            boolean exactYear = evidence.year.equals(year);
            if (!evidence.year.isEmpty() && !exactYear) {
                if (tv || !PosterTitleMatch.adjacent(evidence.year, year)) continue;
                if (!PosterTitleMatch.regionalYear(hit.raw, evidence.year) && runtimeError(hit, evidence) > 120) continue;
            }
            if (!evidence.originalLanguage.isEmpty() && !hit.raw.isNull("original_language")
                    && !evidence.originalLanguage.equals(hit.raw.optString("original_language"))) continue;
            if (tv && evidence.episode > 0 && !hasEpisode(hit.raw.optJSONArray("seasons"), evidence.season, evidence.episode)
                    && !standaloneEpisode(evidence,hit.raw)) continue;
            if (tv && !coversCollectedEpisodes(evidence,hit.raw)) continue;
            if (miniseries && (!exactYear || !limitedRun(hit.raw))) continue;
            if (miniseries && !completeMiniseries(hit.raw, evidence.durationSeconds, pages)) continue;
            if (!tv && (runtimeError(hit,evidence) <= 240 || hit.runtimeMinutes <= 0 && !hit.completeQueries.isEmpty()))
                pool.plausibleFilm = true;
            found.add(hit);
        }
        if (found.isEmpty()) return null;
        EvidenceHit selected = found.size() == 1 ? found.get(0) : null;
        if (found.size() > 1 && tv && (evidence.durationSeconds > 0 || !evidence.episodeTitle.isEmpty())
                && evidence.season >= 0 && evidence.episode > 0) {
            List<EvidenceHit> episodeNames = new ArrayList<>();
            List<EvidenceHit> compatible = new ArrayList<>();
            for (EvidenceHit hit : found) {
                int season = standaloneEpisode(evidence,hit.raw) ? 1 : evidence.season;
                HttpUrl.Builder query = tmdbUrl("tv/" + hit.id + "/season/" + season + "/episode/" + evidence.episode);
                if (evidence.episodeTitle.matches(".*[A-Za-z].*")) query.setQueryParameter("language","en-US");
                JSONObject episode = page(query,subtitleTmdb,pages,true);
                if (episode.length() == 0 && listedEpisodeMissing(hit,season,evidence.episode,pages)) continue;
                compatible.add(hit);
                if (season == episode.optInt("season_number",-1) && evidence.episode == episode.optInt("episode_number",-1)) {
                    hit.runtimeMinutes = episode.optInt("runtime");
                    hit.episodeTitleMatches = PosterTitleMatch.same(evidence.episodeTitle,string(episode,"name"));
                    if (hit.episodeTitleMatches) episodeNames.add(hit);
                }
            }
            found = episodeNames.isEmpty() ? compatible : episodeNames;
            if (found.size() == 1) selected = found.get(0);
        }
        if (found.size() > 1) {
            for (EvidenceHit hit : found) {
                long error = runtimeError(hit, evidence);
                if (error > 120) continue;
                boolean separated = true;
                for (EvidenceHit other : found) {
                    if (other == hit) continue;
                    long otherError = runtimeError(other, evidence);
                    if (otherError == Long.MAX_VALUE || otherError < error + 240) separated = false;
                }
                if (separated) selected = hit;
            }
        }
        if (selected == null) return null;
        boolean covered = false;
        for (String seed : selected.completeQueries) covered |= PosterTitleMatch.matches(seed, selected.names);
        // Huge sets (e.g. a two-letter title) cannot be exhausted on TV. Two separately
        // credited names from different scripts, release year AND the actual file runtime
        // can corroborate the same film even when neither localized search is exhaustive.
        if (!covered && !miniseries && (tv || !evidence.year.equals(year(selected.raw, false))
                || evidence.year.isEmpty() || runtimeError(selected, evidence) > 120
                || !crossScriptEvidence(selected.names, evidence))) return null;
        if (!tv && evidence.durationSeconds >= 900 && selected.raw.optInt("runtime") > 0
                && runtimeError(selected, evidence) > Math.max(15 * 60, evidence.durationSeconds / 4)) return null;
        return details(selected.raw, tv, config.imageOrigin);
    }

    // Some TV records only list, for example, episode five of a season. "episode_count: 1"
    // then cannot confirm episode one. Check the complete season inventory after an episode 404.
    private boolean listedEpisodeMissing(EvidenceHit hit, int season, int wanted, Map<HttpUrl, JSONObject> pages)
            throws IOException, JSONException {
        JSONArray seasons = hit.raw.optJSONArray("seasons");
        int count = 0;
        for (int i = 0; seasons != null && i < seasons.length(); i++) {
            JSONObject s = seasons.optJSONObject(i);
            if (s != null && s.optInt("season_number",-1) == season) count = s.optInt("episode_count");
        }
        if (count <= 0 || count > 100) return false;
        JSONObject response = page(tmdbUrl("tv/" + hit.id + "/season/" + season),subtitleTmdb,pages,true);
        JSONArray episodes = response.optJSONArray("episodes");
        if (response.optInt("season_number",-1) != season || episodes == null || episodes.length() != count) return false;
        Set<Integer> numbers = new LinkedHashSet<>();
        for (int i = 0; i < episodes.length(); i++) {
            JSONObject e = episodes.optJSONObject(i);
            if (e == null || e.optInt("season_number",-1) != season || e.optInt("episode_number",0) <= 0) return false;
            numbers.add(e.optInt("episode_number"));
        }
        return numbers.size() == count && !numbers.contains(wanted);
    }

    private static boolean standaloneEpisode(PosterFileEvidence file, JSONObject raw) {
        return standaloneEpisode(file,raw,file.season,file.episode);
    }

    private static boolean coversCollectedEpisodes(PosterFileEvidence file, JSONObject raw) {
        JSONArray seasons = raw.optJSONArray("seasons");
        for (Map.Entry<Integer,Integer> season : file.seasonEpisodes.entrySet()) {
            if (!hasEpisode(seasons,season.getKey(),season.getValue())
                    && !standaloneEpisode(file,raw,season.getKey(),season.getValue())) return false;
        }
        return true;
    }

    private static boolean standaloneEpisode(PosterFileEvidence file, JSONObject raw, int season, int episode) {
        if (!file.standaloneSeason || season != file.season || season < 2 || season > 10 || file.year.isEmpty()
                || !file.year.equals(year(raw,true)) || raw.optInt("number_of_seasons") != 1) return false;
        String[] numerals = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};
        String original = string(raw,"original_name");
        return original.endsWith(" " + numerals[season]) && hasEpisode(raw.optJSONArray("seasons"),1,episode);
    }

    private static boolean crossScriptEvidence(Set<String> names, PosterFileEvidence evidence) {
        boolean chinese = false, latin = false, independent = false;
        for (String title : evidence.titles) {
            if (!PosterTitleMatch.parts(title).isEmpty() || !PosterTitleMatch.matches(title, names)) continue;
            independent |= evidence.subtitleTitles.contains(title) || evidence.directoryTitles.contains(title);
            if (hasHan(title)) chinese = true;
            else if (title.matches(".*[A-Za-z].*")) latin = true;
        }
        return chinese && latin && independent;
    }

    private static long runtimeError(EvidenceHit hit, PosterFileEvidence evidence) {
        int minutes = hit.runtimeMinutes;
        return minutes <= 0 || evidence.durationSeconds < 15 * 60 ? Long.MAX_VALUE
                : Math.abs(minutes * 60L - evidence.durationSeconds);
    }

    private boolean completeMiniseries(JSONObject raw, long duration, Map<HttpUrl, JSONObject> pages)
            throws IOException, JSONException {
        int count = raw.optInt("number_of_episodes");
        if (count < 2 || count > 12 || raw.optInt("number_of_seasons") != 1) return false;
        HttpUrl.Builder query = tmdbUrl("tv/" + raw.getInt("id") + "/season/1");
        JSONArray episodes = page(query,subtitleTmdb,pages,true).optJSONArray("episodes");
        if (episodes == null || episodes.length() != count) return false;
        long total = 0;
        for (int i = 0; i < count; i++) {
            JSONObject episode = episodes.optJSONObject(i);
            if (episode == null || episode.optInt("episode_number") != i + 1 || episode.optInt("runtime") <= 0)
                return false;
            total += episode.optInt("runtime") * 60L;
        }
        return Math.abs(total - duration) <= 120;
    }

    private static boolean limitedRun(JSONObject raw) {
        if ("Miniseries".equalsIgnoreCase(raw.optString("type"))) return true;
        if (!"Video".equalsIgnoreCase(raw.optString("type")) || !"Ended".equalsIgnoreCase(raw.optString("status")))
            return false;
        String first = string(raw,"first_air_date"), last = string(raw,"last_air_date");
        if (!first.matches("\\d{4}-\\d{2}-\\d{2}") || !last.matches("\\d{4}-\\d{2}-\\d{2}")) return false;
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US);
        fmt.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        fmt.setLenient(false);
        try {
            long elapsed = fmt.parse(last).getTime() - fmt.parse(first).getTime();
            return elapsed >= 0 && elapsed <= TimeUnit.DAYS.toMillis(90);
        } catch (java.text.ParseException invalid) { return false; }
    }

    private JSONObject evidenceDetails(int id, boolean tv, Map<HttpUrl, JSONObject> pages) throws IOException, JSONException {
        JSONObject raw = page(detailQuery(id, tv, true),subtitleTmdb,pages,true);
        if (raw.length() != 0) validateDetails(raw, id, tv);
        return raw;
    }

    JSONObject details(int id, boolean tv) throws IOException, JSONException {
        return details(rawDetails(id, tv, tmdb), tv, config.imageOrigin);
    }

    String originalLanguage(int id, boolean tv) throws IOException, JSONException {
        JSONObject raw = tmdbGet(tmdbUrl(type(tv) + "/" + id), tmdb);
        validateDetails(raw, id, tv);
        return string(raw, "original_language");
    }

    JSONObject subtitleDetails(int id, PosterWallTitle alias, String expectedYear,
                               List<PosterSubtitleMatcher.Candidate> claims) throws IOException, JSONException {
        JSONObject raw = rawDetails(id, alias.series, subtitleTmdb);
        if (!expectedYear.isEmpty() && !expectedYear.equals(year(raw, alias.series))) return null;
        if (alias.series) {
            JSONArray seasons = raw.optJSONArray("seasons");
            for (PosterLibrary.Item file : alias.files) {
                MediaTitleParser.Info info = file.parsed;
                int season = info.episodeBadge.startsWith("S") ? info.seasonNumber : -1;
                if (!hasEpisode(seasons, season, info.episodeNumber)) return null;
            }
            for (PosterSubtitleMatcher.Candidate claim : claims) {
                if (!hasEpisode(seasons, claim.season, claim.episode)) return null;
            }
        }
        return details(raw, alias.series, config.imageOrigin);
    }

    private static boolean hasEpisode(JSONArray seasons, int season, int episode) {
        if (episode <= 0) return false;
        for (int i = 0; seasons != null && i < seasons.length(); i++) {
            JSONObject row = seasons.optJSONObject(i);
            if (row != null && (season < 0 || row.optInt("season_number", -1) == season)
                    && row.optInt("episode_count") >= episode) return true;
        }
        return false;
    }

    private JSONObject rawDetails(int id, boolean tv, Service service) throws IOException, JSONException {
        JSONObject raw = tmdbGet(detailQuery(id, tv, false), service);
        validateDetails(raw, id, tv);
        return raw;
    }

    private HttpUrl.Builder detailQuery(int id, boolean tv, boolean aliases) {
        String extra = tv ? "credits,external_ids,content_ratings,images" : "credits,external_ids,release_dates,images";
        if (aliases) extra += ",alternative_titles,translations";
        return tmdbUrl(type(tv) + "/" + id).addQueryParameter("append_to_response", extra)
                .addQueryParameter("include_image_language", "zh,en,null");
    }

    private static void validateDetails(JSONObject raw, int id, boolean tv) throws IOException {
        if (raw.optInt("id") != id || string(raw, tv ? "name" : "title").isEmpty()) {
            throw new IOException("TMDB 返回的影片与所选 ID 不符");
        }
    }

    static JSONObject details(JSONObject raw, boolean tv, String imageOrigin) throws JSONException {
        JSONObject data = new JSONObject();
        data.put("tmdbId", raw.getInt("id"));
        data.put("mediaType", type(tv));
        if (tv) {
            JSONArray counts = new JSONArray(), seasons = raw.optJSONArray("seasons");
            for (int i = 0; seasons != null && i < seasons.length(); i++) {
                JSONObject season = seasons.optJSONObject(i);
                if (season != null && season.optInt("season_number", -1) >= 0 && season.optInt("episode_count") > 0)
                    counts.put(new JSONObject().put("season", season.getInt("season_number"))
                            .put("episodes", season.getInt("episode_count")));
            }
            data.put("seasonCounts", counts);
        }
        data.put("title", string(raw, tv ? "name" : "title"));
        data.put("originalTitle", string(raw, tv ? "original_name" : "original_title"));
        data.put("originalLanguage", string(raw, "original_language"));
        data.put("year", year(raw, tv));
        data.put("overview", string(raw, "overview"));
        data.put("poster", image(imageOrigin, "w500", string(raw, "poster_path")));
        data.put("backdrop", image(imageOrigin, "w1280", string(raw, "backdrop_path")));
        data.put("backdropOriginal", image(imageOrigin, "original", string(raw, "backdrop_path")));
        JSONObject images = raw.optJSONObject("images");
        if (images != null) {
            String logo = localizedImage(images.optJSONArray("logos"), "zh", "en", "");
            data.put("logo", image(imageOrigin, "w500", logo));
            String clean = localizedImage(images.optJSONArray("posters"), "");
            data.put("textlessPoster", image(imageOrigin, "w500", clean));
        }
        data.put("certification", certification(raw, tv));
        data.put("imdbId", string(raw.optJSONObject("external_ids"), "imdb_id"));
        if (!tv && data.optString("imdbId").isEmpty()) data.put("imdbId", string(raw, "imdb_id"));
        JSONObject collection = raw.optJSONObject("belongs_to_collection");
        if (collection != null) {
            data.put("collectionId", collection.optInt("id"));
            data.put("collection", string(collection, "name"));
        }
        int runtime = raw.optInt("runtime");
        JSONArray episodeLengths = raw.optJSONArray("episode_run_time");
        if (tv && episodeLengths != null) runtime = episodeLengths.optInt(0);
        data.put("runtime", runtime);
        if (raw.optInt("vote_count") > 0 && raw.optDouble("vote_average", 0) > 0) {
            data.put("tmdbRating", String.format(Locale.ROOT, "%.1f", raw.optDouble("vote_average")));
        }
        data.put("genres", names(raw.optJSONArray("genres"), ""));
        JSONObject credits = raw.optJSONObject("credits");
        JSONArray crew = credits == null ? null : credits.optJSONArray("crew");
        JSONArray directors = tv ? names(raw.optJSONArray("created_by"), "") : names(crew, "Director");
        StringBuilder director = new StringBuilder();
        for (int i = 0; i < directors.length(); i++) {
            if (i > 0) director.append(" / ");
            director.append(directors.getString(i));
        }
        data.put("director", director.toString());
        JSONArray cast = new JSONArray();
        JSONArray actors = credits == null ? null : credits.optJSONArray("cast");
        for (int i = 0; actors != null && i < actors.length() && cast.length() < 20; i++) {
            JSONObject actor = actors.optJSONObject(i);
            if (string(actor, "name").isEmpty()) continue;
            cast.put(new JSONObject().put("name", string(actor, "name")).put("role", string(actor, "character"))
                    .put("photo", image(imageOrigin, "w185", string(actor, "profile_path"))));
        }
        return data.put("cast", cast);
    }

    private static String certification(JSONObject raw, boolean tv) {
        JSONObject container = raw.optJSONObject(tv ? "content_ratings" : "release_dates");
        JSONArray regions = container == null ? null : container.optJSONArray("results");
        for (String region : new String[]{"CN", "HK", "TW", "US", "GB"}) {
            for (int i = 0; regions != null && i < regions.length(); i++) {
                JSONObject row = regions.optJSONObject(i);
                if (!region.equals(string(row, "iso_3166_1"))) continue;
                String value = string(row, "rating");
                JSONArray releases = row.optJSONArray("release_dates");
                for (int j = 0; value.isEmpty() && releases != null && j < releases.length(); j++) {
                    value = string(releases.optJSONObject(j), "certification");
                }
                if (!value.isEmpty()) return region + " " + value;
            }
        }
        return "";
    }

    private static JSONArray names(JSONArray rows, String job) {
        JSONArray result = new JSONArray();
        for (int i = 0; rows != null && i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            String name = string(row, "name");
            if (!name.isEmpty() && (job.isEmpty() || job.equals(string(row, "job")))) result.put(name);
        }
        return result;
    }

    /** Optional services can fail independently. Reuse only artwork/ratings from this same TMDB title. */
    boolean enrich(JSONObject data, boolean tv, JSONObject previous) throws JSONException {
        boolean complete = true;
        if (previous != null && previous.optInt("tmdbId") != data.optInt("tmdbId")) previous = null;
        if (!config.fanartKey.isEmpty() || !config.fanartPersonalKey.isEmpty()) {
            HttpUrl.Builder url = HttpUrl.parse("https://webservice.fanart.tv/v3.2/").newBuilder()
                    .addPathSegment(tv ? "tv" : "movies").addPathSegment(String.valueOf(data.getInt("tmdbId")))
                    .addQueryParameter("source", "tmdb");
            try {
                Request.Builder request = new Request.Builder().url(url.build());
                if (!config.fanartKey.isEmpty()) request.header("api-key", config.fanartKey);
                if (!config.fanartPersonalKey.isEmpty()) request.header("client-key", config.fanartPersonalKey);
                JSONObject art = fanart.get(request, true);
                if (art != null) artwork(data, art, tv);
            } catch (IOException | JSONException e) {
                copy(previous, data, "logo", "disc", "textlessPoster");
                complete = false;
            }
        }
        String imdbId = data.optString("imdbId");
        if (!config.omdbKey.isEmpty() && imdbId.matches("tt[0-9]+")) {
            HttpUrl url = HttpUrl.parse("https://www.omdbapi.com/").newBuilder()
                    .addQueryParameter("i", imdbId).addQueryParameter("apikey", config.omdbKey).build();
            try {
                JSONObject ratings = omdb.get(new Request.Builder().url(url), false);
                if ("False".equalsIgnoreCase(string(ratings, "Response"))) {
                    if (!string(ratings, "Error").toLowerCase(Locale.ROOT).contains("not found")) {
                        omdb.pause(60);
                        throw new IOException("OMDb 暂时无法提供评分");
                    }
                } else if (imdbId.equals(string(ratings, "imdbID"))) {
                    ratings(data, ratings);
                }
            } catch (IOException | JSONException e) {
                copy(previous, data, "imdbRating", "rottenTomatoes", "metacritic");
                complete = false;
            }
        }
        return complete;
    }

    private static void copy(JSONObject old, JSONObject target, String... keys) throws JSONException {
        for (String key : keys) {
            if (!string(old, key).isEmpty()) target.put(key, old.getString(key));
        }
    }

    static void artwork(JSONObject data, JSONObject art, boolean tv) throws JSONException {
        String logo = art(art.optJSONArray(tv ? "hdtvlogo" : "hdmovielogo"), false);
        if (logo.isEmpty()) logo = art(art.optJSONArray(tv ? "clearlogo" : "movielogo"), false);
        if (!logo.isEmpty()) data.put("logo", logo);
        String clean = art(art.optJSONArray(tv ? "tvposter" : "movieposter"), true);
        if (!clean.isEmpty()) data.put("textlessPoster", clean);
        if (!tv) data.put("disc", art(art.optJSONArray("moviedisc"), false));
    }

    private static String art(JSONArray rows, boolean textless) {
        String selected = "";
        int bestRank = -1;
        int bestLikes = -1;
        for (int i = 0; rows != null && i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            String language = string(row, "lang");
            boolean neutral = "00".equals(language);
            if (textless && !neutral) continue;
            String url = string(row, "url");
            HttpUrl parsed = HttpUrl.parse(url);
            if (parsed == null) continue;
            String host = parsed.host();
            if (!(host.endsWith(".fanart.tv") || host.equals("fanart.tv"))) continue;
            int rank = language.equals("zh") ? 3 : language.equals("en") ? 2 : neutral ? 1 : 0;
            int likes = row.optInt("likes", 0);
            if (rank > bestRank || (rank == bestRank && likes > bestLikes)) {
                selected = parsed.newBuilder().scheme("https").build().toString();
                bestRank = rank;
                bestLikes = likes;
            }
        }
        return selected;
    }

    static void ratings(JSONObject data, JSONObject response) throws JSONException {
        String imdb = string(response, "imdbRating");
        if (imdb.matches("[0-9]{1,2}(\\.[0-9]+)?")) data.put("imdbRating", imdb + "/10");
        JSONArray ratings = response.optJSONArray("Ratings");
        for (int i = 0; ratings != null && i < ratings.length(); i++) {
            JSONObject row = ratings.optJSONObject(i);
            String value = string(row, "Value");
            if (value.isEmpty() || value.equals("N/A")) continue;
            switch (string(row, "Source")) {
                case "Internet Movie Database": data.put("imdbRating", value); break;
                case "Rotten Tomatoes": data.put("rottenTomatoes", value); break;
                case "Metacritic": data.put("metacritic", value); break;
                default: break;
            }
        }
        String meta = string(response, "Metascore");
        if (!data.has("metacritic") && meta.matches("[0-9]{1,3}")) data.put("metacritic", meta + "/100");
    }

    private HttpUrl.Builder tmdbUrl(String path) {
        return HttpUrl.parse(config.apiOrigin).newBuilder().addPathSegment("3").addPathSegments(path)
                .addQueryParameter("language", "zh-CN");
    }

    private JSONObject tmdbGet(HttpUrl.Builder url, Service service) throws IOException, JSONException {
        return tmdbGet(url,service,false);
    }

    private JSONObject tmdbGet(HttpUrl.Builder url, Service service, boolean optional) throws IOException, JSONException {
        Request.Builder request = new Request.Builder();
        if (config.tmdbToken.matches("[0-9a-fA-F]{32}")) url.addQueryParameter("api_key", config.tmdbToken);
        else request.header("Authorization", "Bearer " + config.tmdbToken);
        return service.get(request.url(url.build()), optional);
    }

    private static String type(boolean tv) { return tv ? "tv" : "movie"; }

    private static String year(JSONObject row, boolean tv) {
        String date = string(row, tv ? "first_air_date" : "release_date");
        return date.length() >= 4 ? date.substring(0, 4) : "";
    }

    private static String image(String origin, String size, String path) {
        return path.matches("/[A-Za-z0-9_.-]+") ? origin + "/t/p/" + size + path : "";
    }

    private static String localizedImage(JSONArray rows, String... languages) {
        for (String language : languages) {
            for (int i = 0; rows != null && i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (!language.equals(string(row, "iso_639_1"))) continue;
                String path = string(row, "file_path");
                if (path.matches("/[A-Za-z0-9_-]+\\.(jpg|png|webp)")) return path;
            }
        }
        return "";
    }

    private static String string(JSONObject obj, String key) {
        return obj == null || obj.isNull(key) ? "" : obj.optString(key).trim();
    }

    private final class Service {
        private final String name;
        private volatile long resumeAt;

        Service(String name) { this.name = name; }

        void pause(long seconds) {
            long now = TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
            resumeAt = now + TimeUnit.SECONDS.toMillis(Math.min(3600, Math.max(1, seconds)));
        }

        JSONObject get(Request.Builder request, boolean allowMissing) throws IOException, JSONException {
            if (TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) < resumeAt) {
                throw new IOException(name + " 暂时无法访问，请稍后重试");
            }
            Response response;
            try {
                response = calls.newCall(request.header("Accept", "application/json").build()).execute();
            } catch (IOException e) {
                pause(15);
                throw new IOException(name + " 连接失败");
            }
            try (Response closeable = response) {
                if (response.code() == 404 && allowMissing) return null;
                if (!response.isSuccessful()) {
                    if (response.code() == 429) {
                        long seconds = 60;
                        try { seconds = Long.parseLong(response.header("Retry-After", "60")); }
                        catch (NumberFormatException ignored) {}
                        pause(seconds);
                        if (this == subtitleTmdb) tmdb.pause(seconds);
                        if (this == tmdb) subtitleTmdb.pause(seconds);
                    } else if (response.code() == 401 || response.code() == 403 || response.code() >= 500) {
                        pause(30);
                    }
                    throw new IOException(name + " 请求失败（HTTP " + response.code() + "）");
                }
                ResponseBody body = response.body();
                if (body == null || body.contentLength() > MAX_JSON_BYTES
                        || body.source().request(MAX_JSON_BYTES + 1L)) throw new IOException(name + " 响应大小异常");
                return new JSONObject(body.string());
            }
        }
    }
}

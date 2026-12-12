package dev.luma.tv;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import android.content.Context;
import android.content.ContextWrapper;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteDatabase;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONObject;

/** Offline provider fixtures for same-name films, alternate titles, and sparse provider responses. */
public final class PosterMetadataChecks {
    private static void check(boolean condition, String scenario) {
        if (!condition) throw new AssertionError(scenario);
    }

    private static JSONObject movie(int id, String title, String original, String date) throws Exception {
        return new JSONObject().put("id", id).put("title", title).put("original_title", original)
                .put("release_date", date);
    }

    private static PosterWallTitle alias(String id, String filename) {
        return alias("local", "local", id, filename);
    }

    private static PosterWallTitle alias(String mode, String scope, String id, String filename) {
        MediaTitleParser.Info info = MediaTitleParser.parse(filename);
        PosterLibrary.Item item = new PosterLibrary.Item(new PosterLibrary.Folder(mode, scope, "fixture", "test"),
                new FolderMediaHelper.SiblingItem(id, filename, "", "", false, 100), info, info.cleanTitle, info.year);
        return PosterWallTitle.group(java.util.Collections.singletonList(item), java.util.Collections.emptyList()).get(0);
    }

    public static void main(String[] args) throws Exception {
        PosterWallTitle stamped = alias("credit", "Example.Film.2013.1080p.BluRay.x265.DTS-10017@release.example.com.mkv");
        check(PosterFileEvidence.allowed(stamped.files.get(0)) && PosterFileEvidence.primaryTitle(stamped),
                "a release credit following technical tags does not disqualify a film");
        PosterFileEvidence creditedFile = PosterFileEvidence.from(stamped, stamped.files.get(0), Collections.emptyList(), 0);
        for (String title : creditedFile.titles) check(!title.contains("@") && !title.contains("example.com"),
                "metadata search excludes the release credit");
        check(!PosterFileEvidence.allowed(alias("address", "contact-10017@release.example.com.mkv").files.get(0)),
                "a bare contact address has no release evidence");
        JSONObject film = movie(438631, "沙丘", "Dune", "2021-09-15");
        JSONArray films = new JSONArray().put(film).put(movie(841, "沙丘", "Dune", "1984-12-14"));
        JSONObject results = new JSONObject().put("results", films);
        check(PosterMetadataProvider.choose(results, "Dune", "2021", false) == 438631, "remake year");
        check(PosterMetadataProvider.choose(results, "Dune 沙丘", "2021", false) == 438631, "bilingual release name");
        check(PosterMetadataProvider.choose(results, "沙丘 Dune Messiah", "2021", false) == 0, "mixed titles remain unmatched");
        check(PosterMetadataProvider.choose(results, "沙丘", "", false) == 0, "ambiguous with missing year");
        check(PosterMetadataProvider.choose(results, "Dune", "2020", false) == 0, "contradictory year");
        check(PosterMetadataProvider.choose(results, "沙丘之子", "2021", false) == 0, "similar sequel title");
        JSONObject series = new JSONObject().put("id", 1).put("name", "真探").put("original_name", "True Detective")
                .put("first_air_date", "2014-01-12");
        JSONObject tv = new JSONObject().put("results", new JSONArray().put(series));
        check(PosterMetadataProvider.choose(tv, "True.Detective", "2014", true) == 1, "TV name/original/date");
        check(PosterMetadataProvider.choose(tv, "真探", "2014", false) == 0, "different media type");
        check(PosterMetadataProvider.choose(tv.put("total_pages", 3), "真探", "", true) == 0, "paged ambiguity");

        String imageOrigin = "https://image.example";
        film.put("backdrop_path", "/background.jpg").put("poster_path", JSONObject.NULL)
                .put("release_dates", new JSONObject().put("results", new JSONArray()
                        .put(new JSONObject().put("iso_3166_1", "US").put("release_dates", new JSONArray()
                                .put(new JSONObject().put("certification", "PG-13"))))))
                .put("belongs_to_collection", new JSONObject().put("id", 7).put("name", "沙丘系列"))
                .put("credits", new JSONObject().put("cast", new JSONArray().put(new JSONObject()
                        .put("name", "演员").put("profile_path", "/portrait.jpg"))))
                .put("images", new JSONObject().put("logos", new JSONArray()
                        .put(new JSONObject().put("iso_639_1", "en").put("file_path", "/title.png"))
                        .put(new JSONObject().put("iso_639_1", "zh").put("file_path", "/zh-title.png"))));
        JSONObject detail = PosterMetadataProvider.details(film, false, imageOrigin);
        check(detail.getString("backdrop").equals(imageOrigin + "/t/p/w1280/background.jpg"), "image mirror");
        check(detail.getString("backdropOriginal").equals(imageOrigin + "/t/p/original/background.jpg"), "full screen backdrop");
        check(detail.getString("logo").endsWith("/zh-title.png"), "localized TMDB logo fallback");
        check(detail.getString("poster").isEmpty() && !detail.has("tmdbRating"), "missing data");
        check(detail.getString("certification").equals("US PG-13"), "certification region");
        check(detail.getInt("collectionId") == 7, "collection stable id");
        check(detail.getJSONArray("cast").getJSONObject(0).getString("photo")
                .equals(imageOrigin + "/t/p/w185/portrait.jpg"), "cast photo");

        JSONObject art = new JSONObject().put("hdmovielogo", new JSONArray()
                .put(new JSONObject().put("lang", "en").put("likes", "20").put("url", "https://assets.fanart.tv/en.png"))
                .put(new JSONObject().put("lang", "zh").put("likes", "3").put("url", "https://assets.fanart.tv/zh.png")))
                .put("movieposter", new JSONArray()
                        .put(new JSONObject().put("lang", "en").put("url", "https://assets.fanart.tv/lettered.jpg"))
                        .put(new JSONObject().put("lang", "00").put("url", "https://assets.fanart.tv/clean.jpg")));
        PosterMetadataProvider.artwork(detail, art, false);
        check(detail.getString("logo").endsWith("/zh.png") && detail.getString("textlessPoster").endsWith("/clean.jpg"),
                "Fanart logo language and textless art");
        PosterMetadataProvider.ratings(detail, new JSONObject().put("imdbRating", "8.0").put("Ratings",
                new JSONArray().put(new JSONObject().put("Source", "Rotten Tomatoes").put("Value", "84%"))
                        .put(new JSONObject().put("Source", "Metacritic").put("Value", "N/A"))));
        check(detail.getString("imdbRating").equals("8.0/10") && detail.getString("rottenTomatoes").equals("84%")
                && !detail.has("metacritic"), "independent rating scales");
        for (String bad : new String[]{"http://plain.example", "https://user:pass@host.test",
                "https://host.test/path", "https://host.test?apikey=oops"}) {
            try {
                new PosterMetadata.Config("", "", "", bad, "");
                throw new AssertionError("accepted mirror " + bad);
            } catch (IllegalArgumentException expected) {}
        }
        check(new PosterMetadata.Config("", "", "", "https://mirror.test:9443/", "").apiOrigin
                .equals("https://mirror.test:9443"), "custom origin with port");
        requests();
        crossScriptSearch();
        evidenceMatching();
        if (args.length > 0) cache(args[0]);
        System.out.println("PASS poster title matching, metadata, artwork, ratings, mirrors and provider requests");
    }

    private static JSONObject result(JSONObject... rows) throws Exception {
        JSONArray results = new JSONArray();
        for (JSONObject row : rows) results.put(row);
        return new JSONObject().put("results", results);
    }

    private static final class EvidenceFixture {
        final java.util.Map<String, JSONObject> responses = new java.util.HashMap<>();
        final java.util.Set<String> missing = new java.util.HashSet<>();
        final PosterMetadataProvider provider = new PosterMetadataProvider(new PosterMetadata.Config("test", "", "", "", ""),
                new OkHttpClient.Builder().addInterceptor(chain -> {
                    Request req = chain.request();
                    String path = req.url().encodedPath().substring(3);
                    if (path.startsWith("search/")) {
                        path += "/" + req.url().queryParameter("query");
                        String page = req.url().queryParameter("page");
                        if (page != null) path += "/" + page;
                    }
                    JSONObject row = responses.get(path);
                    if (row == null && !missing.contains(path) && !path.startsWith("search/"))
                        throw new AssertionError("Unexpected fixture request " + path);
                    return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(missing.contains(path) ? 404 : 200).message("Fixture")
                            .body(ResponseBody.create(row == null ? "{\"results\":[]}" : row.toString(),
                                    MediaType.get("application/json"))).build();
                }).build());

        JSONObject file(String name, String alias, String year, long seconds) throws Exception {
            java.util.List<String> titles = alias.isEmpty() ? Collections.singletonList(name) : Arrays.asList(name, alias);
            return provider.matchEvidence(new PosterFileEvidence(titles, alias.isEmpty() ? Collections.emptyList()
                    : Collections.singletonList(alias), year, false, -1, 0, seconds, false), new java.util.HashMap<>());
        }
    }

    private static void evidenceMatching() throws Exception {
        check(PosterTitleMatch.same("Deadpool and Wolverine", "Deadpool & Wolverine")
                && PosterTitleMatch.same("Sirat", "Sirāt") && PosterTitleMatch.same("Don’t Die", "Dont.Die")
                && PosterTitleMatch.same("The Hobbit Desolation of Smaug", "The Hobbit: The Desolation of Smaug"),
                "conjunction, accents, release punctuation and internal article");
        check(!PosterTitleMatch.same("Candy", "C & Y") && !PosterTitleMatch.same("Thing", "The Thing")
                && !PosterTitleMatch.same("Now Here", "Nowhere") && !PosterTitleMatch.same("Part II", "Part III")
                && !PosterTitleMatch.same("カ", "ガ"), "preserve word boundaries, short work names, sequel numbers and kana");
        EvidenceFixture f = new EvidenceFixture();
        JSONObject a = movie(10, "奥德赛", "The Odyssey", "2026-07-17").put("runtime", 173).put("vote_count", 0);
        JSONObject b = movie(11, "奥德赛", "The Odyssey", "2026-01-11").put("runtime", 86).put("vote_count", 99123);
        f.responses.put("search/movie/The Odyssey", result(b, a));
        f.responses.put("movie/10", a); f.responses.put("movie/11", b);
        check(f.file("The Odyssey", "", "2026", 10355).getInt("tmdbId") == 10, "runtime separates same-year films irrespective of votes");
        b.put("runtime", 171);
        check(f.file("The Odyssey", "", "2026", 10355) == null, "rival within runtime margin");
        b.put("runtime", 0);
        check(f.file("The Odyssey", "", "2026", 10355) == null, "unknown rival duration is not negative evidence");
        f.responses.put("search/movie/The Odyssey", result(a));
        check(f.file("The Odyssey", "", "2025", 0) == null, "adjacent year alone does not identify a film");
        a.put("release_dates", new JSONObject().put("results", new JSONArray().put(new JSONObject().put("release_dates",
                new JSONArray().put(new JSONObject().put("release_date", "2025-11-09"))))));
        check(f.file("The Odyssey", "", "2025", 0).getInt("tmdbId") == 10, "adjacent year documented in regional release dates");
        check(f.file("The Odyssey", "", "2024", 10355) == null, "runtime does not override a two-year conflict");
        JSONObject alternative = new JSONObject().put("title", "A Long Way Home");
        a.put("alternative_titles", new JSONObject().put("titles", new JSONArray().put(alternative)));
        f.responses.put("search/movie/A Long Way Home", result(movie(10, "奥德赛", "The Odyssey", "2026-07-17")));
        check(f.file("A Long Way Home", "", "2026", 0).getInt("tmdbId") == 10, "credited regional release title");
        f.responses.put("search/movie/Other", result(movie(12, "其他", "Other", "2026-01-01")));
        f.responses.put("movie/12", movie(12, "其他", "Other", "2026-01-01"));
        check(f.file("The Odyssey", "Other", "2026", 10355) == null, "conflicting fingerprint and filename");
        JSONObject wide = result(a).put("total_results", 99).put("total_pages", 5);
        f.responses.put("search/movie/The Odyssey", wide); f.responses.put("search/movie/奥德赛", wide);
        check(f.file("The Odyssey", "", "2026", 10355) == null, "a popular partial-page hit and runtime alone cannot decide");
        check(f.file("The Odyssey", "奥德赛", "2026", 10355).getInt("tmdbId") == 10,
                "bilingual source evidence and measured movie length corroborate a broad query");
        JSONObject page1 = result(b).put("page", 1).put("total_results", 2).put("total_pages", 2);
        JSONObject page2 = result(a).put("page", 2).put("total_results", 2).put("total_pages", 2);
        f.responses.put("search/movie/The Odyssey", page1);
        f.responses.put("search/movie/The Odyssey/2", page2);
        check(f.provider.search("The Odyssey", "2026", false) == 0, "same-year duplicate on page two");
        b.put("release_date", "1997-01-01");
        check(f.provider.search("The Odyssey", "2026", false) == 10, "unique matching film on page two");
        JSONObject show = new JSONObject().put("id", 20).put("name", "特别作品").put("original_name", "Limited Story")
                .put("first_air_date", "1990-01-01").put("type", "Miniseries").put("number_of_episodes", 2)
                .put("number_of_seasons", 1).put("seasons", new JSONArray().put(new JSONObject()
                        .put("season_number", 1).put("episode_count", 2)));
        f.responses.put("search/tv/Limited Story", result(show)); f.responses.put("tv/20", show);
        f.responses.put("tv/20/season/1", new JSONObject().put("episodes", new JSONArray()
                .put(new JSONObject().put("episode_number", 1).put("runtime", 90))
                .put(new JSONObject().put("episode_number", 2).put("runtime", 96))));
        JSONObject mini = f.file("Limited Story", "", "1990", 186 * 60);
        check("tv".equals(mini.getString("mediaType")) && mini.getJSONArray("seasonCounts").length() == 1,
                "combined file runtime verifies complete same-year miniseries");
        check(f.file("Limited Story", "", "1990", 94 * 60) == null, "one episode cannot verify a miniseries omnibus");
        show.put("type","Video").put("status","Ended").put("last_air_date","1990-01-03");
        check(f.file("Limited Story", "", "1990", 186 * 60).getInt("tmdbId") == 20,
                "finite two-part TV video with both dated episodes and their exact combined length");
        show.put("last_air_date","1992-01-03");
        check(f.file("Limited Story", "", "1990", 186 * 60) == null, "spread-out ordinary videos do not verify a miniseries");
        check(f.provider.matchEvidence(new PosterFileEvidence(Collections.singletonList("Limited Story"), Collections.emptyList(),
                "1990", true, 1, 3, 0, false), new java.util.HashMap<>()) == null, "episode exceeds the named season");

        JSONObject pilot = new JSONObject().put("id", 31).put("name", "演员").put("original_name", "Actor")
                .put("seasons", new JSONArray().put(new JSONObject().put("season_number",1).put("episode_count",8)));
        JSONObject rival = new JSONObject().put("id", 32).put("name","Actor").put("original_name","Actor")
                .put("seasons", new JSONArray().put(new JSONObject().put("season_number",1).put("episode_count",1)));
        f.responses.put("tv/31",pilot); f.responses.put("tv/32",rival);
        f.responses.put("search/tv/Actor", result(pilot,rival));
        f.responses.put("tv/31/season/1/episode/1", new JSONObject().put("season_number",1).put("episode_number",1)
                .put("name","Pilot").put("runtime",57));
        f.missing.add("tv/32/season/1/episode/1");
        f.missing.add("tv/32/season/1");
        PosterFileEvidence episode = new PosterFileEvidence(Collections.singletonList("Actor"), Collections.emptyList(),
                "",true,1,1,3388,false);
        check(f.provider.matchEvidence(episode,new java.util.HashMap<>()) == null,
                "absent episode and season information cannot rule out a same-name series");
        f.missing.remove("tv/32/season/1");
        f.responses.put("tv/32/season/1",new JSONObject().put("season_number",1).put("episodes",new JSONArray()
                .put(new JSONObject().put("season_number",1).put("episode_number",8))));
        check(f.provider.matchEvidence(episode,new java.util.HashMap<>()).getInt("tmdbId")==31,
                "first episode verified while rival's only listed episode is actually episode eight");
    }

    // The narrow search has two 2023 films. The desired film is deliberately second.
    private static String kaibutsuResults(boolean english) {
        String first = english ? "Lumberjack the Monster" : "怪物樵夫";
        String second = english ? "Monster" : "怪物";
        return "{\"total_pages\":1,\"total_results\":2,\"results\":["
                + "{\"id\":1137142,\"title\":\"" + first + "\",\"original_title\":\"怪物の木こり\",\"release_date\":\"2023-12-01\"},"
                + "{\"id\":1050035,\"title\":\"" + second + "\",\"original_title\":\"怪物\",\"release_date\":\"2023-06-02\"}]}";
    }

    private static void crossScriptSearch() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        AtomicBoolean extra = new AtomicBoolean(), bothPaged = new AtomicBoolean();
        OkHttpClient transport = new OkHttpClient.Builder().addInterceptor(chain -> {
            calls.incrementAndGet();
            Request req = chain.request();
            String json;
            if ("Kaibutsu".equals(req.url().queryParameter("query"))) {
                json = kaibutsuResults("en-US".equals(req.url().queryParameter("language")));
                if (extra.get()) json = json.replace("怪物の木こり", "怪物");
                if (bothPaged.get()) json = json.replace("\"total_pages\":1", "\"total_pages\":2");
            } else {
                json = "{\"total_pages\":5,\"results\":[{\"id\":99,\"title\":\"怪物樵夫\",\"release_date\":\"2023-01-01\"}]}";
            }
            return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                    .body(ResponseBody.create(json, MediaType.get("application/json"))).build();
        }).build();
        PosterMetadataProvider provider = new PosterMetadataProvider(new PosterMetadata.Config("test", "", "", "", ""), transport);
        java.util.Map<HttpUrl, JSONObject> pages = new java.util.HashMap<>();
        java.util.List<PosterSubtitleMatcher.Candidate> aliases = PosterSubtitleMatcher.candidates(
                Arrays.asList("%E6%80%AA%E7%89%A9BD.srt.srt", "Kaibutsu.2023.srt"), "2023", false, -1, 0);
        check(provider.search("Kaibutsu", "2023", false, pages) == 0 && calls.get() == 2,
                "ordinary romanized title alone cannot choose from two results");
        PosterMetadataProvider.SubtitleMatch match = provider.searchSubtitles(aliases, "2023", false, pages);
        check(match != null && match.id == 1050035 && match.evidence.title.equals("怪物") && calls.get() == 3,
                "broad Chinese query and complete romanized query corroborate exact Japanese film, reuse both locales");
        check(provider.searchSubtitles(aliases, "2022", false, new java.util.HashMap<>()) == null,
                "an exact title in another release year cannot corroborate");
        check(provider.searchSubtitles(aliases, "", false, new java.util.HashMap<>()) == null,
                "requires known year for cross-script recovery");
        extra.set(true);
        check(provider.searchSubtitles(aliases, "2023", false, new java.util.HashMap<>()) == null,
                "two unique IDs with the same exact title in the narrow result are ambiguous");
        bothPaged.set(true);
        check(provider.searchSubtitles(aliases, "2023", false, new java.util.HashMap<>()) == null,
                "two incomplete results cannot corroborate");
    }

    private static void cache(String cachePath) throws Exception {
        File root = new File(cachePath, "poster-metadata-" + System.nanoTime());
        check(root.mkdirs(), "isolated metadata database");
        Context context = new ContextWrapper(null) {
            @Override public File getDatabasePath(String name) { return new File(root, name); }
            @Override public SQLiteDatabase openOrCreateDatabase(String name, int mode,
                    SQLiteDatabase.CursorFactory factory, DatabaseErrorHandler errors) {
                return SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).getPath(), factory, errors);
            }
        };
        AtomicInteger calls = new AtomicInteger(), searches = new AtomicInteger();
        AtomicBoolean offline = new AtomicBoolean(), omdbDown = new AtomicBoolean();
        OkHttpClient transport = new OkHttpClient.Builder().addInterceptor(chain -> {
            calls.incrementAndGet();
            Request req = chain.request();
            if (offline.get()) throw new IOException("fixture offline");
            String json;
            int status = 200;
            String path = req.url().encodedPath();
            if (path.equals("/3/search/movie")) {
                searches.incrementAndGet();
                json = req.url().queryParameter("query").equals("Missing") ? "{\"results\":[]}"
                        : "{\"results\":[{\"id\":1,\"title\":\"Film\",\"release_date\":\"2020-05-01\"}]}";
            } else if (path.equals("/3/movie/1") || path.equals("/3/movie/2")) {
                String id = path.substring(path.length() - 1);
                json = "{\"id\":" + id + ",\"title\":\"Title " + id + "\",\"imdb_id\":\"tt" + id + "\"}";
            } else if (path.equals("/3/movie/999")) {
                status = 404;
                json = "{}";
            } else if (req.url().host().equals("www.omdbapi.com")) {
                status = omdbDown.get() ? 503 : 200;
                json = "{\"imdbID\":\"" + req.url().queryParameter("i") + "\",\"imdbRating\":\"8.9\"}";
            } else {
                throw new AssertionError("unexpected fixture URL " + req.url().encodedPath());
            }
            return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(status).message("Fixture")
                    .body(ResponseBody.create(json, MediaType.get("application/json"))).build();
        }).build();
        PosterMetadata.Config config = new PosterMetadata.Config("test", "", "test", "", "");
        PosterWallTitle film = alias("film", "Film.2020.mkv");
        PosterWallTitle missing = alias("missing", "Missing.mkv");
        try {
            try (PosterMetadata.Cache db = new PosterMetadata.Cache(context)) {
                PosterMetadata repo = new PosterMetadata(db, config, new PosterMetadataProvider(config, transport));
                JSONObject first = repo.lookup(film);
                check(first.getInt("tmdbId") == 1 && first.getString("imdbRating").equals("8.9/10"), "lookup/enrichment");
                check(calls.get() == 3 && searches.get() == 1, "first lookup requests");
                check(repo.lookup(film).getInt("tmdbId") == 1 && calls.get() == 3, "cache hit");
                check(repo.lookup(missing) == null && repo.lookup(missing) == null
                        && calls.get() == 4, "negative cache");
                check(repo.matchById(film, 2).getInt("tmdbId") == 2, "manual replacement");
                try {
                    repo.matchById(film, 999);
                    throw new AssertionError("invalid ID accepted");
                } catch (IOException expected) {
                    check(repo.cached(film).getInt("tmdbId") == 2, "invalid ID preserves previous match");
                }
            }
            try (PosterMetadata.Cache db = new PosterMetadata.Cache(context)) {
                PosterMetadata repo = new PosterMetadata(db, config, new PosterMetadataProvider(config, transport));
                int previous = calls.get();
                check(repo.lookup(film).getInt("tmdbId") == 2 && calls.get() == previous, "reopen warm cache");
                omdbDown.set(true);
                JSONObject fresh = repo.refresh(film);
                check(fresh.getInt("tmdbId") == 2 && fresh.getString("imdbRating").equals("8.9/10")
                        && searches.get() == 2, "refresh pinned ID and preserve failed optional data");
                db.getWritableDatabase().execSQL("UPDATE metadata SET expires=0");
                offline.set(true);
                check(repo.lookup(film).getInt("tmdbId") == 2, "stale cache fallback");
                repo.clearMatch(film);
                check(repo.cached(film) == null, "clear match");
                offline.set(false);
                repo = new PosterMetadata(db, config, new PosterMetadataProvider(config, transport));
                check(repo.lookup(film).getInt("tmdbId") == 1, "auto matching after clear");
                PosterWallTitle alternate = alias("independently-verified", "Film.2020.mkv");
                JSONObject verified = new JSONObject().put("tmdbId",2).put("title","Title 2").put("mediaType","movie");
                check(repo.rememberVerified(alternate,verified).getInt("tmdbId") == 2
                        && repo.cached(alternate).getInt("tmdbId") == 2 && repo.cached(film).getInt("tmdbId") == 1,
                        "physical file evidence precedes ordinary metadata without changing another edition");
                repo.matchById(alternate,1);
                check(repo.rememberVerified(alternate,verified).getInt("tmdbId") == 1, "verified import respects manual pin");
                db.store("movie//missing","previous-algorithm",0,null,86400000);
                int retry = searches.get();
                check(repo.lookup(missing) == null && repo.lookup(missing) == null && searches.get() == retry + 1,
                        "legacy primary negative retries only once");
                PosterWallTitle unknown = alias("first", "01.mkv");
                PosterWallTitle another = alias("second", "01.mkv");
                previous = calls.get();
                check(repo.lookup(unknown) == null && calls.get() == previous, "bare numbers do not trigger a search");
                check(repo.matchById(unknown, 2).getInt("tmdbId") == 2 && repo.cached(another) == null,
                        "correction for a bare title belongs only to that file");
                subtitleCache(db);
                subtitleOutageWithRuntime(db);
            }
        } finally {
            SQLiteDatabase.deleteDatabase(context.getDatabasePath("poster-metadata.db"));
            root.delete();
        }
        System.out.println("PASS SQLite poster cache, persisted corrections, optional outage and offline fallback");
    }

    private static void subtitleOutageWithRuntime(PosterMetadata.Cache db) throws Exception {
        AtomicBoolean available = new AtomicBoolean();
        OkHttpClient transport = new OkHttpClient.Builder().addInterceptor(chain -> {
            Request req = chain.request();
            String path = req.url().encodedPath();
            String one = "{\"id\":41,\"title\":\"Twins\",\"original_title\":\"Twins\",\"release_date\":\"2020-02-02\",\"runtime\":74}";
            String two = one.replace("\"id\":41","\"id\":42").replace("\"runtime\":74","\"runtime\":141");
            String json;
            if (path.equals("/3/search/movie")) json = "{\"total_pages\":1,\"results\":["
                    +(available.get() ? one+","+two : "")+"]}";
            else if (path.equals("/3/movie/41")) json = one;
            else if (path.equals("/3/movie/42")) json = two;
            else throw new AssertionError("Unexpected runtime fixture request " + path);
            return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                    .body(ResponseBody.create(json,MediaType.get("application/json"))).build();
        }).build();
        PosterMetadata.Config config = new PosterMetadata.Config("test","","","","");
        PosterMetadata repo = new PosterMetadata(db,config,file -> new XunleiSubtitleLookup.Evidence(
                Collections.emptyList(),4440,new IOException("subtitle service unavailable")),
                new PosterMetadataProvider(config,transport));
        PosterWallTitle release = alias(CoreBridge.DRIVE_XUNLEI,"account","edition-41","Twins.2020.1080p.mkv");
        check(repo.lookup(release)==null,"absent metadata while subtitles are unavailable");
        long now = System.currentTimeMillis();
        try (android.database.Cursor rows = db.getReadableDatabase().rawQuery("SELECT 1 FROM metadata WHERE identity "
                +"LIKE 'subtitle/v1/%' AND data IS NULL AND expires BETWEEN ? AND ?",new String[]{
                String.valueOf(now+29*60000),String.valueOf(now+31*60000)})) {
            check(rows.moveToFirst(),"a temporary subtitle outage receives a short retry window");
        }
        available.set(true);
        JSONObject matched=repo.refresh(release);
        check(matched!=null && matched.getInt("tmdbId")==41,"preserve cloud runtime when hash subtitles are offline");
    }

    private static void subtitleCache(PosterMetadata.Cache db) throws Exception {
        AtomicInteger ordinary = new AtomicInteger(), searches = new AtomicInteger(), fingerprints = new AtomicInteger();
        AtomicBoolean subtitleOffline = new AtomicBoolean();
        OkHttpClient transport = new OkHttpClient.Builder().addInterceptor(chain -> {
            Request request = chain.request();
            HttpUrl url = request.url();
            String path = url.encodedPath();
            String json;
            if (path.startsWith("/3/search/")) {
                String query = url.queryParameter("query");
                searches.incrementAndGet();
                if (query.equals("Solaris") || query.equals("索拉里斯")) {
                    check("1972".equals(url.queryParameter("year")), "subtitle year provided to TMDB");
                    int id = query.equals("Solaris") ? 70 : 71;
                    json = "{\"results\":[{\"id\":" + id + ",\"title\":\"" + query + "\",\"release_date\":\"1972-01-01\"}]}";
                } else if (query.equals("Stalker")) {
                    throw new IOException("fixture secondary TMDB network error");
                } else if (query.equals("Mirror")) {
                    json = "{\"results\":[{\"id\":80,\"title\":\"Mirror\",\"release_date\":\"1975-01-01\"}]}";
                } else if (query.equals("怪物")) {
                    check("2023".equals(url.queryParameter("year")), "localized release retains corroborated year");
                    json = "{\"total_pages\":4,\"results\":[{\"id\":1050035,\"title\":\"怪物\",\"release_date\":\"2023-06-02\"}]}";
                } else if (query.equals("Kaibutsu")) {
                    json = kaibutsuResults("en-US".equals(url.queryParameter("language")));
                } else if (query.equals("Monster")) {
                    json = "{\"results\":[{\"id\":95,\"title\":\"Monster\",\"release_date\":\"2023-01-01\"},"
                            + "{\"id\":96,\"title\":\"Monster\",\"release_date\":\"2023-10-01\"}]}";
                } else if (query.equals("Severance")) {
                    check(path.endsWith("/tv"), "episode search retains TV type");
                    json = "{\"results\":[{\"id\":90,\"name\":\"Severance\",\"first_air_date\":\"2022-01-01\"}]}";
                } else {
                    ordinary.incrementAndGet();
                    json = "{\"results\":[]}";
                }
            } else if (path.equals("/3/movie/70")) {
                json = "{\"id\":70,\"title\":\"Solaris\",\"release_date\":\"1972-01-01\"}";
            } else if (path.equals("/3/movie/80")) {
                json = "{\"id\":80,\"title\":\"Mirror\",\"release_date\":\"1975-01-01\"}";
            } else if (path.equals("/3/movie/1050035")) {
                json = "{\"id\":1050035,\"title\":\"怪物\",\"release_date\":\"2023-06-02\"}";
            } else if (path.equals("/3/tv/90")) {
                json = "{\"id\":90,\"name\":\"Severance\",\"first_air_date\":\"2022-01-01\","
                        + "\"seasons\":[{\"season_number\":1,\"episode_count\":9}]}";
            } else {
                throw new AssertionError("Unexpected subtitle fixture detail: " + path);
            }
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                    .body(ResponseBody.create(json, MediaType.get("application/json"))).build();
        }).build();
        PosterMetadata.Config config = new PosterMetadata.Config("test", "", "", "", "");
        PosterMetadata repo = new PosterMetadata(db, config, new PosterMetadataProvider(config, transport), file -> {
            fingerprints.incrementAndGet();
            check(CoreBridge.DRIVE_XUNLEI.equals(file.mode), "only fingerprint Xunlei files");
            if ("broken".equals(file.id) && subtitleOffline.get()) throw new IOException("fixture subtitle service unavailable");
            if ("other-account".equals(file.scope) || "mirror".equals(file.id)) {
                return Collections.singletonList("Mirror.1975.eng.srt");
            }
            if ("conflict".equals(file.id)) return Arrays.asList("Solaris.1972.srt", "索拉里斯.1972.srt");
            if ("romanized".equals(file.id)) return Arrays.asList("%E6%80%AA%E7%89%A9BD.srt.srt",
                    "Kaibutsu.2023.srt", "简体中文.srt", "English.srt");
            if ("ambiguous".equals(file.id)) return Arrays.asList("怪物.2023.srt", "Monster.2023.srt");
            if ("no-names".equals(file.id)) return Collections.singletonList("zh-cn.srt");
            if ("bad-season".equals(file.id)) return Collections.singletonList("Severance.S99E02.srt");
            if ("secondary-outage".equals(file.id)) return Collections.singletonList("Stalker.1979.eng.srt");
            if (file.id.startsWith("tv")) return Collections.singletonList("Severance.S01E" + file.id.substring(2) + ".srt");
            return Arrays.asList("Solaris.1972.zh-CN.srt", "Solaris.1972.en.ass");
        });
        String xunlei = CoreBridge.DRIVE_XUNLEI;
        PosterWallTitle local = alias("seed", "Opaque.mkv");
        PosterWallTitle first = alias(xunlei, "account", "first", "Opaque.mkv");
        PosterWallTitle other = alias(xunlei, "other-account", "first", "Opaque.mkv");
        check(repo.lookup(local) == null && ordinary.get() == 1 && fingerprints.get() == 0, "seed pre-fingerprint miss");
        JSONObject found = repo.lookup(first);
        check(found != null && found.getInt("tmdbId") == 70 && "xunlei_subtitle".equals(found.getString("matchSource"))
                && found.getString("matchedTitle").equals("Solaris") && found.getInt("subtitleVotes") == 2,
                "scoped subtitle recovery on a fresh legacy negative");
        check(ordinary.get() == 1 && fingerprints.get() == 1 && repo.cached(first).getInt("tmdbId") == 70,
                "legacy miss bypasses redundant primary search and warms offline lookup");
        int reads = searches.get();
        java.util.List<PosterWallTitle> batch = new java.util.ArrayList<>(Collections.nCopies(201, first));
        batch.add(other);
        batch.add(local);
        check(repo.cachedForWall(batch).contains(first.key) && first.meta.getInt("tmdbId") == 70
                && other.meta == null && local.meta == null && searches.get() == reads,
                "batched wall cache preserves scoped matches across pages without network");
        check(repo.lookup(first).getInt("tmdbId") == 70 && fingerprints.get() == 1 && searches.get() == reads,
                "warm fingerprint and detail avoid all retries");
        check(repo.cached(other) == null && repo.cached(local) == null && repo.lookup(other).getInt("tmdbId") == 80,
                "one filename and same cloud file id in different accounts resolve independently");
        PosterWallTitle aliasConflict = alias(xunlei, "account", "conflict", "01.mkv");
        check(repo.lookup(aliasConflict) == null, "different localized and English TMDB IDs never auto-adopt");
        int attempts = fingerprints.get();
        check(repo.lookup(aliasConflict) == null && fingerprints.get() == attempts, "ambiguous result gets a scoped negative");
        db.getWritableDatabase().execSQL("UPDATE metadata SET revision=replace(revision, '/subtitle-v2', '') "
                + "WHERE identity LIKE 'subtitle/v1/%' AND data IS NULL");
        check(repo.lookup(aliasConflict) == null && repo.lookup(aliasConflict) == null && fingerprints.get() == attempts + 1,
                "previous subtitle matching revision retries each old negative once");
        check(repo.lookup(alias(xunlei, "account", "romanized", "Kaibutsu.2023.mkv")).getInt("tmdbId") == 1050035,
                "a localized hash alias identifies the exact work in the romanized search despite broad localized results");
        check(repo.lookup(alias(xunlei, "account", "ambiguous", "Unclear.2023.mkv")) == null,
                "an ambiguous second alias cannot be discarded as a miss");
        PosterWallTitle mirror = alias(xunlei, "account", "mirror", "Opaque.mkv");
        PosterWallTitle versions = PosterWallTitle.group(Arrays.asList(first.preferred, mirror.preferred),
                Collections.emptyList()).get(0);
        check(repo.cached(versions) == null && repo.lookup(versions) == null, "conflicting editions cannot share a fingerprint");
        java.util.List<PosterLibrary.Item> collection = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) collection.add(alias(xunlei, "account", "ed-" + i, "Opaque.1972.mkv").preferred);
        collection.add(alias(CoreBridge.DRIVE_QUARK, "quark-account", "ed-1", "Opaque.1972.mkv").preferred);
        versions = PosterWallTitle.group(collection, Collections.emptyList()).get(0);
        attempts = fingerprints.get();
        check(repo.lookup(versions) == null && fingerprints.get() == attempts + 6,
                "movie evidence cannot be transferred onto an unverified edition from another drive");
        collection.remove(collection.size()-1);
        versions = PosterWallTitle.group(collection, Collections.emptyList()).get(0);
        check(repo.lookup(versions).getInt("tmdbId") == 70, "independently agreeing movie editions match");
        Collections.reverse(collection);
        versions = PosterWallTitle.group(collection, Collections.emptyList()).get(0);
        check(repo.cached(versions).getInt("tmdbId") == 70, "edition cache identity is order-independent");
        collection.remove(0);
        versions = PosterWallTitle.group(collection, Collections.emptyList()).get(0);
        check(repo.cached(versions) == null, "membership change invalidates scoped edition cache");
        collection.add(alias(xunlei, "other-account", "another", "Opaque.1972.mkv").preferred);
        versions = PosterWallTitle.group(collection, Collections.emptyList()).get(0);
        check(repo.lookup(versions) == null, "an independently conflicting later movie edition prevents group adoption");
        check(repo.lookup(alias(xunlei, "account", "mismatch", "Opaque.1984.mkv")) == null, "reject conflicting release years");
        check(repo.lookup(alias(xunlei, "account", "tv02", "Opaque.S01E03.mkv")) == null, "reject incompatible subtitle episode");
        check(repo.lookup(alias(xunlei, "account", "tv99", "Opaque.S01E99.mkv")) == null, "TMDB season lacks claimed episode");
        check(repo.lookup(alias(xunlei, "account", "bad-season", "Opaque.E02.mkv")) == null,
                "TMDB lacks the season claimed by the subtitle for an episode-only filename");
        check(repo.lookup(alias(xunlei, "account", "tv09", "Opaque.S01E09.mkv")).getInt("tmdbId") == 90, "TV season validated");
        check(repo.lookup(alias(xunlei, "account", "no-names", "02.mkv")) == null, "language-only subtitle cannot identify a movie");
        PosterWallTitle broken = alias(xunlei, "account", "broken", "03.mkv");
        subtitleOffline.set(true);
        check(repo.lookup(broken) == null, "temporary subtitle failure doesn't stop the wall");
        check(repo.lookup(alias(xunlei, "account", "next", "04.mkv")).getInt("tmdbId") == 70, "next title still processes");
        subtitleOffline.set(false);
        check(repo.refresh(broken).getInt("tmdbId") == 70, "manual retry bypasses per-file network backoff");
        JSONObject pinned = repo.matchById(broken, 80);
        check(repo.cachedForWall(Arrays.asList(first, broken)).contains(broken.key)
                && broken.meta.getInt("tmdbId") == 80, "batched wall read prefers manual match over scoped metadata");
        attempts = fingerprints.get();
        check(!pinned.has("matchSource") && repo.refresh(broken).getInt("tmdbId") == 80 && fingerprints.get() == attempts,
                "manual ID always wins, including forced refresh");
        repo.clearMatch(broken);
        check(repo.cached(broken) == null && repo.lookup(broken).getInt("tmdbId") == 70, "clear and reacquire scoped match");
        check(repo.lookup(alias(xunlei, "account", "secondary-outage", "05.mkv")) == null
                && repo.lookup(alias("normal", "Mirror.1975.mkv")).getInt("tmdbId") == 80,
                "optional search transport failure leaves the next ordinary lookup available");
    }

    private static void requests() throws Exception {
        AtomicInteger ratingsCalls = new AtomicInteger();
        AtomicReference<PosterMetadata.Config> expected = new AtomicReference<>();
        String searchResponse = "{\"results\":[{\"id\":7,\"name\":\"真探\",\"first_air_date\":\"2014-01-01\"}]}";
        String detailsResponse = "{\"id\":7,\"name\":\"真探\",\"external_ids\":{\"imdb_id\":\"tt123\"}}";
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            Request req = chain.request();
            HttpUrl url = req.url();
            int status = 200;
            String json;
            check(url.isHttps(), "HTTPS transport for provider credentials");
            if ("mirror.example".equals(url.host())) {
                check("Bearer tmdb-test".equals(req.header("Authorization")), "TMDB bearer");
                check(req.header("api-key") == null && req.header("client-key") == null
                        && url.queryParameter("apikey") == null, "TMDB credential isolation");
                check("zh-CN".equals(url.queryParameter("language")), "TMDB Chinese response");
                if (url.encodedPath().equals("/3/search/tv")) {
                    check("2014".equals(url.queryParameter("first_air_date_year")), "series year filter");
                    check("真探".equals(url.queryParameter("query")), "UTF-8 query");
                    json = searchResponse;
                } else {
                    check("/3/tv/7".equals(url.encodedPath()), "details path");
                    check(url.queryParameter("append_to_response").contains("external_ids"), "IMDb ID requested");
                    json = detailsResponse;
                }
            } else if ("webservice.fanart.tv".equals(url.host())) {
                check(req.header("Authorization") == null && url.queryParameter("apikey") == null, "Fanart credential isolation");
                PosterMetadata.Config keys = expected.get();
                check(keys.fanartKey.isEmpty() ? req.header("api-key") == null : keys.fanartKey.equals(req.header("api-key")),
                        "Fanart project key");
                check(keys.fanartPersonalKey.isEmpty() ? req.header("client-key") == null
                        : keys.fanartPersonalKey.equals(req.header("client-key")), "Fanart personal key");
                check(url.queryParameter("api_key") == null && url.queryParameter("client_key") == null,
                        "Fanart credentials stay out of the URL");
                check("/v3.2/tv/7".equals(url.encodedPath()) && "tmdb".equals(url.queryParameter("source")), "TV id namespace");
                json = "{\"hdtvlogo\":[{\"url\":\"https://assets.fanart.tv/title.png\",\"lang\":\"zh\"}]}";
            } else {
                check("www.omdbapi.com".equals(url.host()) && req.header("Authorization") == null
                        && req.header("api-key") == null && req.header("client-key") == null, "OMDb credential isolation");
                check("tt123".equals(url.queryParameter("i")) && "omdb-test".equals(url.queryParameter("apikey")),
                        "OMDb lookup by IMDb id");
                ratingsCalls.incrementAndGet();
                status = 429;
                json = "{}";
            }
            return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(status).message("Fixture")
                    .header("Retry-After", "120").body(ResponseBody.create(json, MediaType.get("application/json"))).build();
        }).build();
        PosterMetadata.Config config = new PosterMetadata.Config("tmdb-test", "fanart-test", "omdb-test",
                "https://mirror.example", "");
        expected.set(config);
        PosterMetadataProvider provider = new PosterMetadataProvider(config, client);
        int id = provider.search("真探", "2014", true);
        check(id == 7, "series search response");
        JSONObject detail = provider.details(id, true);
        JSONObject old = new JSONObject().put("tmdbId", id).put("imdbRating", "8.1/10");
        check(!provider.enrich(detail, true, old) && detail.getString("logo").endsWith("/title.png")
                && detail.getString("imdbRating").equals("8.1/10"), "independent enrichments and offline rating");
        detail = provider.details(id, true);
        old.put("tmdbId", 8);
        check(!provider.enrich(detail, true, old) && ratingsCalls.get() == 1 && !detail.has("imdbRating"),
                "rate-limit backoff and isolation after manual rematch");
        for (String project : new String[]{"", "fanart-test"}) {
            PosterMetadata.Config personal = new PosterMetadata.Config("tmdb-test", project, "personal-test", "", "", "");
            expected.set(personal);
            JSONObject art = new JSONObject().put("tmdbId", 7);
            check(new PosterMetadataProvider(personal, client).enrich(art, true, null)
                    && art.getString("logo").endsWith("/title.png"), "personal key with and without project credentials");
        }
    }
}

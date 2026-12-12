package dev.luma.tv;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import dev.luma.tv.drive.DeviceVault;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONArray;

/** Worker-thread repository for title metadata and separately scoped cloud fingerprint matches. */
final class PosterMetadata {
    static final class Config {
        static final String DEFAULT_API = "https://api.themoviedb.org";
        static final String DEFAULT_IMAGE = "https://image.tmdb.org";
        private static final String VAULT_KEY = "poster.providers.v1";
        final String tmdbToken, fanartKey, fanartPersonalKey, omdbKey, apiOrigin, imageOrigin;
        private final String revision;

        Config(String tmdbToken, String fanartKey, String omdbKey, String apiOrigin, String imageOrigin) {
            this(tmdbToken, fanartKey, "", omdbKey, apiOrigin, imageOrigin);
        }

        Config(String tmdb, String fanart, String personal, String omdb, String api, String image) {
            this(tmdb, fanart, personal, omdb, api, image, UUID.randomUUID().toString());
        }

        private Config(String tmdb, String fanart, String personal, String omdb, String api, String image, String revision) {
            tmdbToken = credential(tmdb);
            fanartKey = credential(fanart);
            fanartPersonalKey = credential(personal);
            omdbKey = credential(omdb);
            apiOrigin = origin(api, DEFAULT_API);
            imageOrigin = origin(image, DEFAULT_IMAGE);
            this.revision = revision;
        }

        private static String credential(String value) {
            String key = value == null ? "" : value.trim();
            if (!key.matches("[!-~]*")) throw new IllegalArgumentException("密钥包含无效字符");
            return key;
        }

        private static String origin(String value, String fallback) {
            if (value == null || value.trim().isEmpty()) return fallback;
            HttpUrl url = HttpUrl.parse(value.trim());
            if (url == null || !url.isHttps() || !url.username().isEmpty() || !url.password().isEmpty()
                    || url.query() != null || url.fragment() != null || !"/".equals(url.encodedPath())) {
                throw new IllegalArgumentException("请输入完整的 HTTPS 域名，可带端口");
            }
            String normalized = url.toString();
            return normalized.substring(0, normalized.length() - 1);
        }

        static Config load(Context context) throws IOException {
            String raw = DeviceVault.read(context, VAULT_KEY);
            try {
                JSONObject data = raw == null ? new JSONObject() : new JSONObject(raw);
                return new Config(data.optString("tmdb"), data.optString("fanart"), data.optString("fanartPersonal"), data.optString("omdb"),
                        data.optString("api"), data.optString("image"), data.optString("revision"));
            } catch (JSONException | IllegalArgumentException e) {
                throw new IOException("无法读取海报墙数据源设置", e);
            }
        }

        void save(Context context) throws IOException {
            try {
                JSONObject value = new JSONObject().put("tmdb", tmdbToken).put("fanart", fanartKey)
                        .put("fanartPersonal", fanartPersonalKey)
                        .put("omdb", omdbKey).put("api", apiOrigin).put("image", imageOrigin)
                        .put("revision", revision);
                DeviceVault.write(context, VAULT_KEY, value.toString());
            } catch (JSONException e) {
                throw new IOException("无法保存海报墙数据源设置", e);
            }
        }
    }

    private static final long MATCH_AGE = TimeUnit.DAYS.toMillis(30);
    private static final long MISS_AGE = TimeUnit.DAYS.toMillis(1);
    private static final long PARTIAL_AGE = TimeUnit.MINUTES.toMillis(30);
    private static final String MISS_REVISION = "/title-v3";
    private static final String SUBTITLE_MISS_REVISION = "/subtitle-v2/files-v3";
    private static final Object[] LOCKS = new Object[32];
    static {
        for (int i = 0; i < LOCKS.length; i++) LOCKS[i] = new Object();
    }
    private static Cache sharedCache;
    private final Cache cache;
    private final Config config;
    private final PosterMetadataProvider provider;
    interface SubtitleNames {
        List<String> find(PosterLibrary.Item file) throws IOException;
    }
    interface SourceLookup { XunleiSubtitleLookup.Evidence read(PosterLibrary.Item file) throws IOException; }
    private final SourceLookup sourceLookup;

    PosterMetadata(Context context, Config config) {
        this(cache(context), config, file -> XunleiSubtitleLookup.evidence(context.getApplicationContext(), file),
                new PosterMetadataProvider(config));
    }

    private static synchronized Cache cache(Context context) {
        if (sharedCache == null) sharedCache = new Cache(context.getApplicationContext());
        return sharedCache;
    }

    PosterMetadata(Cache cache, Config config, PosterMetadataProvider provider) {
        this(cache, config, provider, file -> Collections.emptyList());
    }

    PosterMetadata(Cache cache, Config config, PosterMetadataProvider provider, SubtitleNames subtitleNames) {
        this(cache, config, file -> new XunleiSubtitleLookup.Evidence(subtitleNames.find(file),0), provider);
    }

    PosterMetadata(Cache cache, Config config, SourceLookup sourceLookup, PosterMetadataProvider provider) {
        this.cache = cache;
        this.config = config;
        this.provider = provider;
        this.sourceLookup = sourceLookup;
    }

    JSONObject cached(PosterWallTitle alias) {
        Entry primary = cache.read(key(alias));
        if (primary.manualId > 0) return primary.data;
        JSONObject scoped = cachedSubtitle(alias);
        return scoped == null ? primary.data : scoped;
    }

    /** Load visible metadata from SQLite in batches, including stale matches for offline use.
     * Only fresh positive hits can skip the background lookup. A miss can still match by file.
     */
    Set<String> cachedForWall(List<PosterWallTitle> aliases) {
        Set<String> ready = new HashSet<>();
        for (int start = 0; start < aliases.size(); start += 200) {
            if (Thread.currentThread().isInterrupted()) break;
            int end = Math.min(aliases.size(), start + 200);
            List<String> keys = new ArrayList<>((end - start) * 2);
            for (int i = start; i < end; i++) {
                PosterWallTitle alias = aliases.get(i);
                keys.add(key(alias));
                keys.add(alias.files.isEmpty() ? "" : subtitleKey(alias));
            }
            Map<String, Entry> entries = cache.readMany(keys);
            for (int i = start; i < end; i++) {
                PosterWallTitle alias = aliases.get(i);
                int offset = (i - start) * 2;
                Entry primary = entries.get(keys.get(offset));
                Entry scoped = entries.get(keys.get(offset + 1));
                Entry hit = primary != null && primary.manualId > 0 || scoped == null || scoped.data == null
                        ? primary : scoped;
                alias.meta = hit == null ? null : hit.data;
                if (alias.meta != null && fresh(hit)) ready.add(alias.key);
            }
        }
        return ready;
    }

    private JSONObject cachedSubtitle(PosterWallTitle alias) {
        SubtitlePlan plan = subtitlePlan(alias);
        return plan == null ? null : cache.read(plan.key).data;
    }

    JSONObject lookup(PosterWallTitle alias) throws IOException {
        return resolve(alias, 0, null, false);
    }

    /** Playback may originate in a directory, history, a playlist, or a pre-language metadata cache. */
    static String playbackLanguage(Context c, int id, boolean tv, String drive, String fileId,
                                   String space, String uri, String title) throws IOException, JSONException {
        Config config = Config.load(c);
        PosterMetadata repo = new PosterMetadata(c, config);
        if (id <= 0) {
            PosterWallTitle alias = PosterLibrary.playbackAlias(c, drive, fileId, space, uri, title);
            if (alias == null) return "";
            JSONObject data = repo.cached(alias);
            if (data == null) data = repo.lookup(alias);
            if (data == null) return "";
            if (data.has("originalLanguage")) return data.optString("originalLanguage");
            id = data.optInt("tmdbId");
            tv = isTv(data, alias.series);
        }
        if (id <= 0) return "";
        android.content.SharedPreferences languages = c.getSharedPreferences("tmdb-original-languages", Context.MODE_PRIVATE);
        String key = (tv ? "tv/" : "movie/") + id;
        String known = languages.getString(key, null);
        if (known != null) return known;
        if (config.tmdbToken.isEmpty()) return "";
        String language = repo.provider.originalLanguage(id, tv);
        if (!language.isEmpty()) languages.edit().putString(key, language).apply();
        return language;
    }

    JSONObject refresh(PosterWallTitle alias) throws IOException {
        return resolve(alias, 0, null, true);
    }

    JSONObject matchById(PosterWallTitle alias, int tmdbId) throws IOException {
        if (tmdbId <= 0) throw new IOException("TMDB ID 必须为正整数");
        return resolve(alias, tmdbId, null, true);
    }

    JSONObject matchById(PosterWallTitle alias, int tmdbId, boolean tv) throws IOException {
        if (tmdbId <= 0) throw new IOException("TMDB ID 必须为正整数");
        return resolve(alias, tmdbId, tv, true);
    }

    void clearMatch(PosterWallTitle alias) {
        String key = key(alias);
        synchronized (lock(key)) {
            SubtitlePlan plan = subtitlePlan(alias);
            cache.getWritableDatabase().delete("metadata", "identity IN (?,?)", new String[]{key, plan == null ? "" : plan.key});
        }
    }

    private JSONObject resolve(PosterWallTitle alias, int requestedId, Boolean requestedType, boolean force) throws IOException {
        String key = key(alias);
        synchronized (lock(key)) {
            Entry old = cache.read(key);
            SubtitlePlan plan = subtitlePlan(alias);
            Entry scoped = plan == null ? new Entry() : cache.read(plan.key);
            boolean hasScoped = scoped.data != null && old.manualId == 0;
            Entry known = hasScoped ? scoped : old;
            if (config.tmdbToken.isEmpty()) {
                if (force) throw new IOException("请先设置 TMDB 凭据");
                return known.data;
            }
            int override = requestedId > 0 ? requestedId : old.manualId;
            Map<HttpUrl, JSONObject> pages = new HashMap<>();
            if (!force && fresh(known) && (known.data != null || known.manualId > 0)) return known.data;
            if (override == 0 && !eligible(alias)) return known.data;
            if (override == 0 && known.data == null && (alias.key.startsWith("file/") || !force && fresh(old)))
                return resolveSubtitle(alias, force, pages);
            try {
                int id = override > 0 ? override : known.data == null ? 0 : known.data.optInt("tmdbId");
                boolean tv = requestedType != null ? requestedType : known.data == null ? alias.series : isTv(known.data, alias.series);
                if (id <= 0 && PosterFileEvidence.primaryTitle(alias))
                    id = provider.search(alias.query, alias.year, alias.series, pages);
                JSONObject data = id > 0 ? provider.details(id, tv).put("mediaType", tv ? "tv" : "movie") : null;
                if (data != null && hasScoped && override == 0) {
                    for (String field : new String[]{"matchSource","matchedTitle","subtitleVotes"}) {
                        if (known.data.has(field)) data.put(field,known.data.get(field));
                    }
                }
                long ttl = data == null ? MISS_AGE : MATCH_AGE;
                if (data != null && !provider.enrich(data, tv, known.data)) ttl = PARTIAL_AGE;
                cache.store(hasScoped && override == 0 ? plan.key : key,
                        data == null ? config.revision + MISS_REVISION : config.revision, override, data, ttl);
                return data != null ? data : resolveSubtitle(alias, force, pages);
            } catch (IOException | JSONException e) {
                if (!force && known.data != null) return known.data;
                if (e instanceof IOException) throw (IOException) e;
                throw new IOException("影片资料格式异常", e);
            }
        }
    }

    private boolean fresh(Entry entry) {
        String revision = entry.data == null && entry.manualId == 0 ? config.revision + MISS_REVISION : config.revision;
        return entry.expires > System.currentTimeMillis() && revision.equals(entry.revision);
    }

    private static boolean eligible(PosterWallTitle alias) {
        for (PosterLibrary.Item file : alias.files) if (!PosterFileEvidence.allowed(file)) return false;
        return !alias.files.isEmpty();
    }

    private static boolean isTv(JSONObject data, boolean fallback) {
        return "tv".equals(data.optString("mediaType",fallback ? "tv" : "movie"));
    }

    JSONObject rememberVerified(PosterWallTitle alias, int id, boolean tv) throws IOException {
        if (id <= 0 || config.tmdbToken.isEmpty()) throw new IOException("无法读取已核实的 TMDB 作品");
        Entry primary = cache.read(key(alias));
        if (primary.manualId > 0) return primary.data;
        try {
            JSONObject data = provider.details(id,tv).put("mediaType",tv ? "tv" : "movie");
            provider.enrich(data,tv,null);
            return rememberVerified(alias,data);
        } catch (JSONException invalid) { throw new IOException("影片资料格式异常",invalid); }
    }

    /** A caller with independently verified file identities may restore metadata only for this exact membership. */
    JSONObject rememberVerified(PosterWallTitle alias, JSONObject verified) throws IOException {
        String primaryKey = key(alias);
        synchronized (lock(primaryKey)) {
            SubtitlePlan plan = subtitlePlan(alias);
            if (plan == null) throw new IOException("此作品没有可核实的片源");
            SQLiteDatabase db = cache.getWritableDatabase();
            db.beginTransaction();
            try {
                Entry primary = cache.read(primaryKey);
                if (primary.manualId > 0) return primary.data;
                if (!eligible(alias) || verified == null || verified.optInt("tmdbId") <= 0
                        || verified.optString("title").trim().isEmpty()) throw new IOException("已核实的影片资料不完整");
                JSONObject data = new JSONObject(verified.toString());
                String type = data.optString("mediaType", alias.series ? "tv" : "movie");
                if (!"tv".equals(type) && !"movie".equals(type) || alias.series && !"tv".equals(type))
                    throw new IOException("已核实的影视类型与片源不符");
                data.put("mediaType",type);
                if (!validSeasons(alias,data)) throw new IOException("此剧未收录片源标注的季集");
                data.put("matchSource","verified_file");
                cache.store(plan.key,config.revision,0,data,MATCH_AGE);
                db.setTransactionSuccessful();
                return data;
            } catch (JSONException invalid) { throw new IOException("影片资料格式异常",invalid); }
            finally { db.endTransaction(); }
        }
    }

    private static boolean validSeasons(PosterWallTitle alias, JSONObject data) {
        JSONArray seasons = data.optJSONArray("seasonCounts");
        if (!alias.series || seasons == null || seasons.length() == 0) return true;
        for (PosterLibrary.Item file : alias.files) {
            MediaTitleParser.Info info = file.parsed;
            if (info.episodeNumber <= 0) continue;
            int season = info.episodeBadge.startsWith("S") ? info.seasonNumber : -1;
            boolean found = false;
            for (int i=0; i<seasons.length(); i++) {
                JSONObject s = seasons.optJSONObject(i);
                if (s != null && (season < 0 || season == s.optInt("season",-1))
                        && info.episodeNumber <= s.optInt("episodes")) { found = true; break; }
            }
            if (!found && !PosterFileEvidence.standaloneSeason(file,data)) return false;
        }
        return true;
    }

    private static final class SubtitlePlan {
        final String key;
        final List<PosterLibrary.Item> samples;
        SubtitlePlan(String key, List<PosterLibrary.Item> samples) { this.key = key; this.samples = samples; }
    }

    private static SubtitlePlan subtitlePlan(PosterWallTitle alias) {
        if (alias.files.isEmpty()) return null;
        // Two theatrical releases can share a name and year. Every movie copy must agree
        // before a file-based fallback can be shown for the group, across all drives.
        List<PosterLibrary.Item> samples = new ArrayList<>(alias.files);
        Collections.sort(samples, (a, b) -> a.key.compareTo(b.key));
        if (alias.series && samples.size() > 2) {
            java.util.SortedMap<Integer,PosterLibrary.Item> seasons = new java.util.TreeMap<>();
            for (PosterLibrary.Item item : samples) {
                PosterLibrary.Item old = seasons.get(item.parsed.seasonNumber);
                if (old == null || !CoreBridge.DRIVE_XUNLEI.equals(old.mode) && CoreBridge.DRIVE_XUNLEI.equals(item.mode))
                    seasons.put(item.parsed.seasonNumber,item);
            }
            List<PosterLibrary.Item> distinct = new ArrayList<>(seasons.values());
            if (distinct.size() == 1) {
                for (PosterLibrary.Item f : samples) {
                    if (!f.parsed.episodeBadge.equals(distinct.get(0).parsed.episodeBadge)) { distinct.add(f); break; }
                }
            }
            samples.clear();
            int count = Math.min(4, distinct.size());
            for (int i=0; i<count; i++) samples.add(distinct.get(i * (distinct.size()-1) / Math.max(1,count-1)));
        }
        return new SubtitlePlan(subtitleKey(alias), samples);
    }

    private static String subtitleKey(PosterWallTitle alias) {
        List<String> identities = new ArrayList<>(alias.files.size() + 1);
        for (PosterLibrary.Item file : alias.files) {
            identities.add(PosterLibrary.keyOf(file.key, Long.toString(file.size), file.parsed.episodeBadge));
        }
        Collections.sort(identities);
        identities.add(key(alias));
        String identity = SubtitleMemory.digest(PosterLibrary.keyOf(identities.toArray(new String[0])));
        return "subtitle/v1/" + identity;
    }

    private JSONObject resolveSubtitle(PosterWallTitle alias, boolean force, Map<HttpUrl, JSONObject> pages) {
        SubtitlePlan plan = subtitlePlan(alias);
        if (plan == null) return null;
        Entry old = cache.read(plan.key);
        String missRevision = config.revision + SUBTITLE_MISS_REVISION;
        String expectedRevision = old.data == null ? missRevision : config.revision;
        if (!force && old.expires > System.currentTimeMillis() && expectedRevision.equals(old.revision)) return old.data;
        try {
            JSONObject data = identifyFromFiles(alias, plan.samples, pages);
            long ttl = data == null ? MISS_AGE : MATCH_AGE;
            if (data != null && !provider.enrich(data, isTv(data, alias.series), old.data)) ttl = PARTIAL_AGE;
            cache.store(plan.key, data == null ? missRevision : config.revision, 0, data, ttl);
            return data;
        } catch (IOException | JSONException e) {
            // An expired session or subtitle provider outage must not stop the wall's scrape queue.
            cache.store(plan.key, expectedRevision, 0, old.data, PARTIAL_AGE);
            return old.data;
        }
    }

    private JSONObject identifyFromFiles(PosterWallTitle alias, List<PosterLibrary.Item> samples,
                                         Map<HttpUrl, JSONObject> pages) throws IOException, JSONException {
        if (samples.isEmpty()) return null;
        List<List<PosterSubtitleMatcher.Candidate>> allCandidates = new ArrayList<>(samples.size());
        List<PosterFileEvidence> files = new ArrayList<>(samples.size());
        String expectedYear = alias.year;
        boolean allHaveSubtitles = true;
        IOException sourceUnavailable = null;
        for (PosterLibrary.Item file : samples) {
            MediaTitleParser.Info info = file.parsed;
            int season = info.episodeBadge.startsWith("S") ? info.seasonNumber : -1;
            XunleiSubtitleLookup.Evidence source = new XunleiSubtitleLookup.Evidence(Collections.emptyList(),0);
            if (CoreBridge.DRIVE_XUNLEI.equals(file.mode) && !file.id.isEmpty() && !file.scope.isEmpty()) {
                try {
                    source = sourceLookup.read(file);
                    if (source.subtitleError != null) sourceUnavailable = source.subtitleError;
                }
                catch (IOException e) { sourceUnavailable = e; }
            }
            List<PosterSubtitleMatcher.Candidate> candidates = PosterSubtitleMatcher.candidates(
                    source.names, alias.year, alias.series, season, info.episodeNumber);
            if (candidates.isEmpty()) allHaveSubtitles = false;
            for (PosterSubtitleMatcher.Candidate candidate : candidates) {
                if (candidate.series != alias.series) return null;
                if (!candidate.year.isEmpty()) {
                    if (!expectedYear.isEmpty() && !expectedYear.equals(candidate.year)) return null;
                    expectedYear = candidate.year;
                }
            }
            allCandidates.add(candidates);
            PosterFileEvidence fileEvidence = PosterFileEvidence.from(alias,file,candidates,source.seconds,source.names);
            if (candidates.isEmpty()) {
                List<PosterSubtitleMatcher.Candidate> paired = PosterSubtitleMatcher.corroborated(source.names,
                        fileEvidence.titles, fileEvidence.year, alias.series, season, info.episodeNumber);
                if (!paired.isEmpty()) fileEvidence = PosterFileEvidence.from(alias,file,paired,source.seconds,source.names);
            }
            files.add(fileEvidence);
        }
        if (allHaveSubtitles) {
            JSONObject exact = identifyFromSubtitles(alias, allCandidates, expectedYear, pages);
            if (exact != null) return exact.put("mediaType",alias.series ? "tv" : "movie");
            // An inconclusive hash search can be revisited with genuinely new facts, not the same titles.
            for (PosterFileEvidence file : files) {
                if (file.durationSeconds <= 0 && file.directoryTitles.isEmpty() && file.originalLanguage.isEmpty()) return null;
            }
        }
        for (PosterFileEvidence file : files) {
            boolean newClue = file.durationSeconds > 0 || file.special || !file.directoryTitles.isEmpty()
                    || file.titles.size() > 1 || file.series && file.season > 0;
            if (!newClue || file.titles.isEmpty()) {
                if (sourceUnavailable != null) throw sourceUnavailable;
                return null;
            }
        }
        JSONObject agreed = null;
        for (PosterFileEvidence file : files) {
            JSONObject candidate = provider.matchEvidence(file,pages);
            if (candidate == null || candidate.optInt("tmdbId") <= 0 || !validSeasons(alias,candidate)) {
                if (sourceUnavailable != null) throw sourceUnavailable;
                return null;
            }
            if (agreed != null && (agreed.optInt("tmdbId") != candidate.optInt("tmdbId")
                    || isTv(agreed,alias.series) != isTv(candidate,alias.series))) return null;
            agreed = candidate;
        }
        return agreed == null ? null : agreed.put("matchSource","file_evidence");
    }

    private JSONObject identifyFromSubtitles(PosterWallTitle alias, List<List<PosterSubtitleMatcher.Candidate>> allCandidates,
                                              String expectedYear, Map<HttpUrl, JSONObject> pages) throws IOException, JSONException {
        int id = 0;
        PosterSubtitleMatcher.Candidate evidence = null;
        List<PosterSubtitleMatcher.Candidate> claims = new ArrayList<>(allCandidates.size());
        for (List<PosterSubtitleMatcher.Candidate> candidates : allCandidates) {
            PosterMetadataProvider.SubtitleMatch match = provider.searchSubtitles(candidates, expectedYear, alias.series, pages);
            if (match == null || (id > 0 && id != match.id)) return null;
            id = match.id;
            if (evidence == null) evidence = match.evidence;
            claims.add(candidates.get(0));
        }
        if (evidence == null) return null;
        JSONObject data = provider.subtitleDetails(id, alias, expectedYear, claims);
        if (data == null) return null;
        return data.put("matchSource", "xunlei_subtitle").put("matchedTitle", evidence.title)
                .put("subtitleVotes", evidence.votes);
    }

    private static String key(PosterWallTitle alias) {
        if (alias.key.startsWith("file/")) return alias.key;
        return (alias.series ? "tv/" : "movie/") + alias.year.trim() + "/" + alias.query.trim().toLowerCase(Locale.ROOT);
    }

    private static Object lock(String key) {
        return LOCKS[key.hashCode() & (LOCKS.length - 1)];
    }

    private static final class Entry {
        String revision = "";
        long expires;
        int manualId;
        JSONObject data;
    }

    static final class Cache extends SQLiteOpenHelper {
        Cache(Context context) { super(context, "poster-metadata.db", null, 1); }

        @Override public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE metadata (identity TEXT PRIMARY KEY, revision TEXT NOT NULL, "
                    + "expires INTEGER NOT NULL, manual_id INTEGER NOT NULL, data TEXT)");
        }

        @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
            throw new IllegalStateException("Unknown poster metadata schema");
        }

        private static Entry entry(Cursor row) {
            Entry entry = new Entry();
            entry.revision = row.getString(0);
            entry.expires = row.getLong(1);
            entry.manualId = row.getInt(2);
            if (!row.isNull(3)) {
                try { entry.data = new JSONObject(row.getString(3)); }
                catch (JSONException e) { entry.expires = 0; }
            }
            return entry;
        }

        Map<String, Entry> readMany(List<String> keys) {
            Map<String, Entry> entries = new HashMap<>();
            String params = android.text.TextUtils.join(",", Collections.nCopies(keys.size(), "?"));
            try (Cursor row = getReadableDatabase().rawQuery(
                    "SELECT revision, expires, manual_id, data, identity FROM metadata WHERE identity IN (" + params + ")",
                    keys.toArray(new String[0]))) {
                while (row.moveToNext()) entries.put(row.getString(4), entry(row));
            }
            return entries;
        }

        Entry read(String key) {
            try (Cursor row = getReadableDatabase().rawQuery(
                    "SELECT revision, expires, manual_id, data FROM metadata WHERE identity=?", new String[]{key})) {
                return row.moveToFirst() ? entry(row) : new Entry();
            }
        }

        void store(String key, String revision, int manualId, JSONObject data, long ttl) {
            ContentValues values = new ContentValues();
            values.put("identity", key);
            values.put("revision", revision);
            values.put("expires", System.currentTimeMillis() + ttl);
            values.put("manual_id", manualId);
            values.put("data", data == null ? null : data.toString());
            getWritableDatabase().replaceOrThrow("metadata", null, values);
        }
    }
}

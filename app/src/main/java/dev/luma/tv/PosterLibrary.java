package dev.luma.tv;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import android.provider.DocumentsContract;
import dev.luma.tv.drive.QuarkDrive;
import dev.luma.tv.drive.XunleiAuth;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import org.json.JSONObject;

/** An on-device index of the user's selected folders. Signed cloud URLs are resolved only at play time. */
final class PosterLibrary extends SQLiteOpenHelper {
    static final class Folder {
        final String mode, scope, id, name, hint, path;
        final boolean automatic;
        Folder(String mode, String scope, String id, String name) {
            this(mode, scope, id, name, name);
        }
        Folder(String mode, String scope, String id, String name, String hint) {
            this(mode, scope, id, name, hint, false);
        }
        Folder(String mode, String scope, String id, String name, String hint, boolean automatic) {
            this(mode, scope, id, name, hint, automatic, "");
        }
        Folder(String mode, String scope, String id, String name, String hint, boolean automatic, String path) {
            this.mode = mode;
            this.scope = scope;
            this.id = id;
            this.name = name;
            this.hint = hint;
            this.path = path == null || path.isEmpty() ? PosterLibraryPath.folder(mode, id, name) : path;
            this.automatic = automatic;
        }
        String key() { return (automatic ? "auto/" : "") + keyOf(mode, scope, id); }
    }

    static final class Item {
        final String key, storageKey, playId, mode, scope, folderId, folderName, folderPath, id, name, space, directUri;
        final String title, year, disc;
        final long size, addedAt;
        final MediaTitleParser.Info parsed;
        Item(Folder folder, FolderMediaHelper.SiblingItem file, MediaTitleParser.Info parsed, String title, String year) {
            this(folder, file, parsed, title, year, "");
        }
        Item(Folder folder, FolderMediaHelper.SiblingItem file, MediaTitleParser.Info parsed, String title, String year,
             String disc) {
            this.mode = folder.mode;
            this.scope = folder.scope;
            this.folderId = folder.id;
            this.folderName = folder.name;
            this.folderPath = folder.path;
            this.id = file.id;
            this.name = file.name;
            this.space = file.space;
            this.directUri = file.directUri;
            this.size = file.size;
            this.addedAt = file.addedAt;
            this.parsed = parsed;
            this.title = title;
            this.year = year;
            this.disc = disc;
            String physical = !disc.isEmpty() && CoreBridge.DRIVE_LOCAL.equals(mode)
                    ? PosterLibraryPath.physicalDisc(id, directUri) : "";
            this.playId = physical.isEmpty() ? id : physical;
            String documentKey = PosterLibraryPath.externalDiscKey(mode, physical);
            if (!documentKey.isEmpty() && (id.startsWith(PosterDirectories.SAF_PREFIX)
                    || directUri.startsWith("content://com.android.externalstorage.documents/"))) {
                this.storageKey = documentKey;
            } else if (directUri.startsWith("content:") && folderId.startsWith("saf:")) {
                // The same document can be reached through several persisted tree grants.
                Uri uri = Uri.parse(directUri);
                this.storageKey = keyOf(mode, uri.getAuthority(), DocumentsContract.getDocumentId(uri));
            } else if (!disc.isEmpty() && id.startsWith(PosterDirectories.SAF_PREFIX)) {
                Uri uri = Uri.parse(id.substring(PosterDirectories.SAF_PREFIX.length()));
                String doc = uri.getPathSegments().contains("document") ? DocumentsContract.getDocumentId(uri)
                        : DocumentsContract.getTreeDocumentId(uri);
                this.storageKey = keyOf(mode, uri.getAuthority(), doc);
            } else {
                this.storageKey = keyOf(mode, scope, space, directUri.isEmpty() ? id : directUri);
            }
            this.key = physical.isEmpty() ? storageKey : keyOf(mode, scope, "disc", physical);
        }
        FolderMediaHelper.SiblingItem sibling() {
            return new FolderMediaHelper.SiblingItem(id, name, space, directUri, false, size);
        }
        boolean isVideo() { return !disc.isEmpty() || FolderMediaHelper.isVideoFilename(name); }
        String historyUri() { return disc.isEmpty() ? directUri : DiscPlayback.uri(mode, playId).toString(); }
    }

    static String keyOf(String... parts) {
        StringBuilder key = new StringBuilder();
        for (String part : parts) key.append(part.length()).append(':').append(part);
        return key.toString();
    }

    private static PosterLibrary instance;
    private static final Map<String, Object> scans = new HashMap<>();

    private PosterLibrary(Context context) {
        super(context.getApplicationContext(), "poster-library.db", null, 7);
    }

    private static synchronized PosterLibrary store(Context context) {
        if (instance == null) instance = new PosterLibrary(context);
        return instance;
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE roots (root TEXT PRIMARY KEY, mode TEXT, scope TEXT, id TEXT, name TEXT, hint TEXT)");
        db.execSQL("CREATE TABLE files (file TEXT PRIMARY KEY, mode TEXT, scope TEXT, folder TEXT, folder_name TEXT,"
                + " id TEXT, name TEXT, space TEXT, uri TEXT, size INTEGER, video INTEGER, title TEXT, year TEXT)");
        db.execSQL("CREATE INDEX siblings ON files(mode,scope,folder)");
        db.execSQL("CREATE TABLE membership (root TEXT, file TEXT, PRIMARY KEY(root,file))");
        db.execSQL("CREATE INDEX owners ON membership(file)");
        addSyncSchema(db);
        addEpisodeSchema(db);
        addPathSchema(db);
        addDiscSchema(db);
        addTimeSchema(db);
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion == 1) addSyncSchema(db);
        if (oldVersion < 3) addEpisodeSchema(db);
        if (oldVersion < 4) addPathSchema(db);
        if (oldVersion < 5) addDiscSchema(db);
        else if (oldVersion < 6) refreshRoots(db);
        if (oldVersion < 7) addTimeSchema(db);
    }
    private static void addTimeSchema(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE files ADD COLUMN added_at INTEGER NOT NULL DEFAULT 0");
        db.execSQL("CREATE INDEX source_file_id ON files(mode,scope,id,space)");
        db.execSQL("CREATE TABLE removed_cloud_files(mode TEXT,scope TEXT,space TEXT,id TEXT,PRIMARY KEY(mode,scope,space,id))");
    }
    private static void addDiscSchema(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE files ADD COLUMN disc TEXT NOT NULL DEFAULT ''");
        db.execSQL("CREATE INDEX disc_ids ON files(mode,scope,id) WHERE disc<>''");
        // Old flattened MediaStore rows had no physical parent; re-read its transport streams.
        db.execSQL("DELETE FROM files WHERE lower(name) LIKE '%.iso' OR folder=? AND "
                        + "(lower(name) LIKE '%.m2ts' OR lower(name) LIKE '%.mts' OR lower(name) LIKE '%.ts')",
                new Object[]{PosterDirectories.LOCAL_MEDIASTORE_ALL});
        db.execSQL("DELETE FROM membership WHERE file NOT IN (SELECT file FROM files)");
        refreshRoots(db);
    }
    private static void refreshRoots(SQLiteDatabase db) {
        db.execSQL("DELETE FROM sync_times");
        db.execSQL("INSERT INTO sync_times(root) SELECT root FROM roots WHERE automatic=0 AND mode=?",
                new Object[]{CoreBridge.DRIVE_LOCAL});
    }
    private static void addPathSchema(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE roots ADD COLUMN scan_path TEXT NOT NULL DEFAULT ''");
        db.execSQL("ALTER TABLE files ADD COLUMN folder_path TEXT NOT NULL DEFAULT ''");
        db.execSQL("DELETE FROM sync_times");
    }
    private static void addSyncSchema(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE roots ADD COLUMN automatic INTEGER NOT NULL DEFAULT 0");
        db.execSQL("ALTER TABLE membership ADD COLUMN generation TEXT NOT NULL DEFAULT ''");
        db.execSQL("CREATE TABLE sync_times(root TEXT PRIMARY KEY,success INTEGER DEFAULT 0,attempt INTEGER DEFAULT 0)");
    }
    private static void addEpisodeSchema(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE files ADD COLUMN season INTEGER NOT NULL DEFAULT 0");
        db.execSQL("ALTER TABLE files ADD COLUMN episode INTEGER NOT NULL DEFAULT 0");
        db.execSQL("DELETE FROM sync_times");
    }

    static String account(Context context, String mode) {
        if (CoreBridge.DRIVE_XUNLEI.equals(mode)) {
            XunleiAuth.Session s = XunleiAuth.loadSession(context);
            return s == null ? "" : s.libraryScope;
        }
        if (CoreBridge.DRIVE_QUARK.equals(mode)) {
            QuarkDrive.Session s = QuarkDrive.loadSession(context);
            return s == null ? "" : s.libraryScope;
        }
        return "local";
    }

    private static final String CURRENT_ACCOUNTS = "(mode=? AND scope=? OR mode=? AND scope=? OR mode=? AND scope=?)";
    private static String[] accounts(Context context) {
        return new String[] {CoreBridge.DRIVE_LOCAL, "local", CoreBridge.DRIVE_QUARK, account(context, CoreBridge.DRIVE_QUARK),
                CoreBridge.DRIVE_XUNLEI, account(context, CoreBridge.DRIVE_XUNLEI)};
    }

    static List<Folder> folders(Context context) {
        List<Folder> result = new ArrayList<>();
        try (Cursor c = store(context).getReadableDatabase().rawQuery(
                "SELECT mode,scope,id,name,hint,scan_path FROM roots WHERE automatic=0 AND " + CURRENT_ACCOUNTS + " ORDER BY name COLLATE NOCASE",
                accounts(context))) {
            while (c.moveToNext()) {
                result.add(new Folder(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), false, c.getString(5)));
            }
        }
        return result;
    }

    static List<Item> videos(Context context) {
        // Serialize only full wall snapshots. A playback lookup never rewrites the index.
        synchronized (PosterNameIndex.class) {
            PosterNameIndex names = new PosterNameIndex(context.getCacheDir());
            List<Item> items = videos(context, null, null, names);
            names.save();
            return items;
        }
    }

    /** Resolve the exact edition when playback starts outside the poster wall, including file-scoped matches. */
    static PosterWallTitle playbackAlias(Context c, String mode, String id, String space, String uri, String name) {
        String scope = account(c, mode);
        if (scope.isEmpty()) return null;
        boolean local = CoreBridge.DRIVE_LOCAL.equals(mode);
        String where = local ? "((uri<>'' AND uri=?) OR (id<>'' AND id=?))" : "id=? AND space=?";
        String[] args = local ? new String[]{mode, scope, uri, id} : new String[]{mode, scope, id, space};
        if (!CoreBridge.DRIVE_STREAM.equals(mode)) {
            try (Cursor row = store(c).getReadableDatabase().rawQuery(
                    "SELECT title,year FROM files WHERE video=1 AND mode=? AND scope=? AND " + where + " LIMIT 1", args)) {
                if (row.moveToFirst()) {
                    List<Item> editions = videos(c, row.getString(0), row.getString(1), null);
                    for (PosterWallTitle alias : PosterWallTitle.group(editions, java.util.Collections.emptyList())) {
                        for (Item f : alias.files) {
                            if (f.mode.equals(mode) && f.scope.equals(scope) && (local
                                    ? !uri.isEmpty() && f.directUri.equals(uri) || !id.isEmpty() && f.playId.equals(id)
                                    : f.id.equals(id) && f.space.equals(space))) return alias;
                        }
                    }
                }
            }
        }
        // A launch card asks for a real indexed edition only. Never synthesize
        // an item from its filename when it may be used to rebuild a playlist.
        if (name == null) return null;
        MediaTitleParser.Info parsed = MediaTitleParser.parse(name);
        if (parsed.year.isEmpty() && parsed.episodeBadge.isEmpty() || !FolderMediaHelper.isVideoFilename(name)) return null;
        Item file = new Item(new Folder(mode, scope, "", ""),
                new FolderMediaHelper.SiblingItem(id, name, space, "", false, 0), parsed, parsed.cleanTitle, parsed.year);
        return PosterWallTitle.group(java.util.Collections.singletonList(file), java.util.Collections.emptyList()).get(0);
    }

    private static List<Item> videos(Context context, String title, String year, PosterNameIndex names) {
        List<Item> result = new ArrayList<>();
        PosterClipFilter<Item> clips = new PosterClipFilter<>();
        Set<String> discs = new java.util.HashSet<>();
        Map<String, PosterLibraryPath> locations = new HashMap<>();
        String[] args = accounts(context);
        if (title != null) {
            args = java.util.Arrays.copyOf(args, args.length + 2);
            args[args.length - 2] = title;
            args[args.length - 1] = year;
        }
        try (Cursor c = store(context).getReadableDatabase().rawQuery(
                "SELECT mode,scope,folder,folder_name,id,name,space,uri,size,title,year,season,episode,folder_path,disc,added_at FROM files WHERE video=1 AND "
                        + CURRENT_ACCOUNTS + (title == null ? "" : " AND title=? COLLATE NOCASE AND year=?")
                        + " ORDER BY name COLLATE NOCASE,file", args)) {
            while (c.moveToNext()) {
                Folder f = new Folder(c.getString(0), c.getString(1), c.getString(2), c.getString(3), "", false, c.getString(13));
                PosterLibraryPath location = locations.get(f.path);
                if (location == null) { location = new PosterLibraryPath(f.path); locations.put(f.path, location); }
                String name = c.getString(5);
                if (PosterLibraryPath.iso(name) && c.getString(14).isEmpty()) continue;
                MediaTitleParser.Info info;
                if (names != null) {
                    info = names.accepted(name, location, c.getInt(12) > 0);
                    if (info == null) continue;
                } else {
                    if (!location.accepts(name, c.getInt(12) > 0)) continue;
                    info = MediaTitleParser.parse(name);
                }
                FolderMediaHelper.SiblingItem sibling = new FolderMediaHelper.SiblingItem(
                        c.getString(4), name, c.getString(6), c.getString(7), false, c.getLong(8), "", "", c.getLong(15));
                if (PosterLibraryPath.localArtifact(f.mode, sibling.name, sibling.size)) {
                    deferClip(context, clips, f, sibling, c.getInt(12) > 0, null);
                    continue;
                }
                if (c.getInt(12) > 0 && info.episodeBadge.isEmpty()) {
                    info = PosterLibraryScanner.episodeInfo(info, c.getString(9), c.getString(10),
                            c.getInt(11), c.getInt(12), MediaTitleParser.parse(f.name));
                }
                Item item = new Item(f, sibling, info, c.getString(9), c.getString(10), c.getString(14));
                if (item.disc.isEmpty() && deferClip(context, clips, f, sibling, c.getInt(12) > 0, item)) continue;
                if (item.disc.isEmpty() || discs.add(item.key)) result.add(item);
            }
        }
        result.addAll(clips.retained());
        Folder streams = new Folder(CoreBridge.DRIVE_STREAM, "local", "", "收藏串流");
        for (CinemaPrefs.SavedEntry saved : visibleStreams(context)) {
            Uri uri = Uri.parse(saved.uri);
            String name = saved.title;
            if (name.isEmpty() || name.equals(saved.uri)) {
                String file = uri.getLastPathSegment();
                name = FolderMediaHelper.isVideoFilename(file) ? file : "网络串流";
            }
            FolderMediaHelper.SiblingItem stream = new FolderMediaHelper.SiblingItem("", name, "", saved.uri, false, 0,
                    "", "", saved.addedAt);
            MediaTitleParser.Info info = MediaTitleParser.parse(name);
            if (title != null && (!title.equalsIgnoreCase(info.cleanTitle) || !year.equals(info.year))) continue;
            result.add(new Item(streams, stream, info, info.cleanTitle, info.year));
        }
        return result;
    }

    private static <T> boolean deferClip(Context context, PosterClipFilter<T> clips, Folder folder,
                                         FolderMediaHelper.SiblingItem file, boolean episode, T value) {
        if (episode || PosterExtras.numberedStamp(file.name).isEmpty()) return false;
        String parent = folder.path;
        if (PosterDirectories.LOCAL_MEDIASTORE_ALL.equals(folder.id) && parent.equals(folder.name)) {
            parent = PosterDirectories.legacyMediaParent(context, file.directUri);
        }
        String directory = parent.isEmpty() ? "" : keyOf(folder.mode, folder.scope, folder.id, parent);
        return clips.defer(directory, parent, false, file.name, value);
    }

    static List<CinemaPrefs.SavedEntry> visibleStreams(Context context) {
        List<CinemaPrefs.SavedEntry> kept = new ArrayList<>();
        PosterClipFilter<CinemaPrefs.SavedEntry> clips = new PosterClipFilter<>();
        for (CinemaPrefs.SavedEntry saved : CinemaPrefs.savedStreams(context)) {
            Uri uri = Uri.parse(saved.uri);
            if (!visibleStream(saved.title, uri)) continue;
            String name = uri.getLastPathSegment();
            boolean userTitle = !saved.title.isEmpty() && !saved.title.equals(saved.uri)
                    && !saved.title.equalsIgnoreCase(name);
            if (!userTitle && uri.getEncodedAuthority() != null && !PosterExtras.numberedStamp(name).isEmpty()) {
                String path = uri.getEncodedPath();
                String parent = path.substring(0, path.lastIndexOf('/') + 1);
                if (clips.defer(keyOf(uri.getScheme(), uri.getEncodedAuthority(), parent), Uri.decode(parent),
                        false, name, saved)) continue;
            }
            kept.add(saved);
        }
        kept.addAll(clips.retained());
        return kept;
    }

    static boolean visibleStream(String title, Uri uri) {
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) return false;
        String end = uri.getLastPathSegment();
        List<String> segments = uri.getPathSegments();
        String parent = segments.size() > 1 ? android.text.TextUtils.join("/", segments.subList(0, segments.size() - 1)) : "";
        PosterLibraryPath location = new PosterLibraryPath(parent);
        boolean labeled = title != null && !title.isEmpty() && !title.equals(uri.toString());
        if (location.excluded || PosterLibraryPath.iso(end) || labeled && PosterLibraryPath.iso(title)
                || end != null && PosterExtras.filename(end) || labeled && PosterExtras.filename(title)) return false;
        return location.accepts(labeled ? title : end == null ? "" : end, false)
                || end != null && location.accepts(end, false);
    }

    // A newer scan or removal wins even if an older network listing finishes first.
    static synchronized Object begin(Folder root) {
        Object ticket = java.util.UUID.randomUUID().toString();
        scans.put(root.key(), ticket);
        return ticket;
    }
    static synchronized void end(Folder root, Object ticket) {
        if (scans.get(root.key()) == ticket) scans.remove(root.key());
    }

    static synchronized void replace(Context context, Folder root, Object ticket, List<Item> items,
                                     android.os.CancellationSignal cancel) {
        publish(context, root, ticket, items, cancel, true);
    }

    static synchronized void publish(Context context, Folder root, Object ticket, List<Item> items,
                                     android.os.CancellationSignal cancel, boolean complete) {
        if (scans.get(root.key()) != ticket || !account(context, root.mode).equals(root.scope)) {
            throw new CancellationException();
        }
        SQLiteDatabase db = store(context).getWritableDatabase();
        db.beginTransaction();
        try {
            String rootKey = root.key();
            ContentValues values = new ContentValues();
            values.put("root", rootKey);
            values.put("mode", root.mode);
            values.put("scope", root.scope);
            values.put("id", root.id);
            values.put("name", root.name);
            values.put("hint", root.hint);
            values.put("scan_path", root.path);
            values.put("automatic", root.automatic ? 1 : 0);
            db.replaceOrThrow("roots", null, values);
            Map<String, PosterLibraryPath> directories = new HashMap<>();
            for (Item i : items) {
                cancel.throwIfCanceled();
                PosterLibraryPath location = directories.get(i.folderPath);
                if (location == null) {
                    location = new PosterLibraryPath(i.folderPath);
                    directories.put(i.folderPath, location);
                }
                if (PosterLibraryPath.localArtifact(i.mode, i.name, i.size)
                        || !location.accepts(i.name, !i.parsed.episodeBadge.isEmpty())
                        || PosterLibraryPath.iso(i.name) && i.disc.isEmpty()) continue;
                values.clear();
                values.put("file", i.storageKey);
                values.put("mode", i.mode);
                values.put("scope", i.scope);
                values.put("folder", i.folderId);
                values.put("folder_name", i.folderName);
                values.put("folder_path", i.folderPath);
                values.put("id", i.id);
                values.put("name", i.name);
                values.put("space", i.space);
                values.put("uri", i.directUri);
                values.put("size", i.size);
                values.put("video", i.isVideo() ? 1 : 0);
                values.put("disc", i.disc);
                values.put("title", i.title);
                values.put("year", i.year);
                values.put("season", i.parsed.seasonNumber);
                values.put("episode", i.parsed.episodeNumber);
                if (i.addedAt > 0) {
                    values.put("added_at", i.addedAt);
                    db.replaceOrThrow("files", null, values);
                } else if (db.update("files", values, "file=?", new String[]{i.storageKey}) == 0) {
                    // Providers without dates use discovery time once. Upgrades keep an unknown date on old rows.
                    values.put("added_at", System.currentTimeMillis());
                    db.insertOrThrow("files", null, values);
                }
                values.clear();
                values.put("file", i.storageKey);
                values.put("root", rootKey);
                values.put("generation", (String) ticket);
                db.replaceOrThrow("membership", null, values);
            }
            if (complete) {
                db.delete("membership", "root=? AND generation<>?", new String[]{rootKey, (String) ticket});
                if (root.automatic) reconcileCoveredImports(db, root);
                boolean cloud = root.automatic && (CoreBridge.DRIVE_XUNLEI.equals(root.mode) || CoreBridge.DRIVE_QUARK.equals(root.mode));
                if (cloud) {
                    db.execSQL("INSERT OR IGNORE INTO removed_cloud_files SELECT mode,scope,space,id FROM files f"
                                    + " WHERE mode=? AND scope=? AND video=1 AND NOT EXISTS (SELECT 1 FROM membership m WHERE m.file=f.file)",
                            new String[]{root.mode, root.scope});
                }
                prune(db);
                if (cloud) db.execSQL("DELETE FROM removed_cloud_files WHERE mode=? AND scope=? AND EXISTS"
                                + " (SELECT 1 FROM files f WHERE f.mode=removed_cloud_files.mode AND f.scope=removed_cloud_files.scope"
                                + " AND f.id=removed_cloud_files.id AND f.space=removed_cloud_files.space)",
                        new String[]{root.mode, root.scope});
                db.execSQL("UPDATE sync_times SET success=? WHERE root=?",
                        new Object[]{System.currentTimeMillis(), rootKey});
            }
            cancel.throwIfCanceled();
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    static synchronized void removeFolder(Context context, Folder root) {
        String rootKey = root.key();
        scans.remove(rootKey);
        SQLiteDatabase db = store(context).getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("roots", "root=?", new String[]{rootKey});
            db.delete("membership", "root=?", new String[]{rootKey});
            db.delete("sync_times", "root=?", new String[]{rootKey});
            prune(db);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    private static void prune(SQLiteDatabase db) {
        db.execSQL("DELETE FROM files WHERE NOT EXISTS (SELECT 1 FROM membership m WHERE m.file=files.file)");
    }

    private static void reconcileCoveredImports(SQLiteDatabase db, Folder root) {
        String covered = "mode=? AND scope=? AND automatic=0";
        List<Object> args = new ArrayList<>();
        args.add(root.mode);
        args.add(root.scope);
        if (CoreBridge.DRIVE_LOCAL.equals(root.mode)) {
            if (PosterDirectories.LOCAL_MEDIASTORE_ALL.equals(root.id)) {
                covered += " AND id=?";
                args.add(root.id);
            } else if (root.id.startsWith(PosterDirectories.SAF_PREFIX)) {
                // A complete SAF tree covers only imports reached through this exact grant.
                covered += " AND (id=? OR substr(id,1,?)=?)";
                String prefix = root.id + "/";
                args.add(root.id);
                args.add(prefix.length());
                args.add(prefix);
            } else return;
        }
        args.add(root.key());
        db.execSQL("DELETE FROM membership WHERE root IN (SELECT root FROM roots WHERE " + covered + ")"
                + " AND file NOT IN (SELECT file FROM membership WHERE root=?)", args.toArray());
    }

    static long[] syncTimes(Context c, Folder root) {
        try (Cursor row = store(c).getReadableDatabase().rawQuery(
                "SELECT success,attempt FROM sync_times WHERE root=?", new String[]{root.key()})) {
            return row.moveToFirst() ? new long[]{row.getLong(0), row.getLong(1)} : new long[]{0, 0};
        }
    }

    /** History can outlive a signed URL, and providers can still serve a file inside a trashed folder. */
    static boolean removedFromCloud(Context context, String mode, String id, String space) {
        try (Cursor row = store(context).getReadableDatabase().rawQuery(
                "SELECT 1 FROM removed_cloud_files WHERE mode=? AND scope=? AND id=? AND space=? LIMIT 1",
                new String[]{mode, account(context, mode), id, space})) {
            return row.moveToFirst();
        }
    }

    static FolderMediaHelper.SiblingItem legacyHistoryFile(Context context, String mode, String name, String space) {
        try (Cursor row = store(context).getReadableDatabase().rawQuery(
                "SELECT DISTINCT id,space FROM files WHERE mode=? AND scope=? AND video=1 AND name=?"
                        + " AND (?='' OR space=?) LIMIT 2", new String[]{mode, account(context, mode), name, space, space})) {
            if (!row.moveToFirst()) return null;
            FolderMediaHelper.SiblingItem file = new FolderMediaHelper.SiblingItem(row.getString(0), name, row.getString(1), "", false, 0);
            return row.moveToNext() ? null : file;
        }
    }
    static List<Folder> pendingLocalImports(Context context) {
        List<Folder> pending = new ArrayList<>();
        try (Cursor row = store(context).getReadableDatabase().rawQuery(
                "SELECT mode,scope,id,name,hint,scan_path FROM roots JOIN sync_times USING(root)"
                        + " WHERE mode=? AND automatic=0 AND (success=0 OR success<attempt)",
                new String[]{CoreBridge.DRIVE_LOCAL})) {
            while (row.moveToNext()) pending.add(new Folder(row.getString(0), row.getString(1), row.getString(2),
                    row.getString(3), row.getString(4), false, row.getString(5)));
        }
        return pending;
    }

    static String discManifest(Context context, String driveId, String fileId) {
        return discManifest(context, driveId, account(context, driveId), fileId, "", 0);
    }

    static final class UnindexedDisc extends IOException {
        UnindexedDisc() { super("尚未识别到可播放的蓝光正片"); }
    }

    static Intent indexedDiscIntent(Context context, String mode, String id, long position) throws UnindexedDisc {
        return indexedDiscIntent(context, mode, id, "", position);
    }

    private static Intent indexedDiscIntent(Context context, String mode, String id, String resource, long position)
            throws UnindexedDisc {
        String name, playId = id;
        try (Cursor row = discRow(context, mode, account(context, mode), id, resource, 0)) {
            if (!row.moveToFirst()) throw new UnindexedDisc();
            name = row.getString(0);
            if (CoreBridge.DRIVE_LOCAL.equals(mode)) {
                String physical = PosterLibraryPath.physicalDisc(row.getString(1), row.getString(2));
                if (!physical.isEmpty()) playId = physical;
            }
        }
        if (position < 0) {
            JSONObject history = discHistory(CoreBridge.historyAll(context), mode, playId, id, name);
            position = history == null || CoreBridge.historyIsCompleted(history) ? 0 : history.optLong("position");
        }
        return DiscPlayback.intent(context, mode, playId, name, position);
    }

    static JSONObject discHistory(List<JSONObject> history, String mode, String playId, String originalId, String name) {
        if (CoreBridge.DRIVE_LOCAL.equals(mode) && playId.startsWith("/")) {
            JSONObject newest = null;
            for (JSONObject row : history) {
                if (!mode.equals(row.optString("drive")) || !row.optString("uri").startsWith("luma-disc:")) continue;
                String id = row.optString("fileId");
                if (!id.equals(originalId) && !playId.equals(PosterLibraryPath.physicalDisc(id, ""))) continue;
                if (newest == null || row.optLong("updatedAt") > newest.optLong("updatedAt")) newest = row;
            }
            if (newest != null) return newest;
        }
        return WatchHistory.findMatch(history, mode, originalId, DiscPlayback.uri(mode, playId).toString(), name);
    }

    private static Cursor discRow(Context context, String mode, String scope, String id, String uri, long size) {
        String physical = CoreBridge.DRIVE_LOCAL.equals(mode) ? PosterLibraryPath.physicalDisc(id, uri) : "";
        return store(context).getReadableDatabase().rawQuery(
                "SELECT name,id,uri,disc FROM files WHERE mode=? AND scope=? AND (id=? OR id=? OR file=?)"
                        + " AND disc<>'' AND (?='0' OR size=?) ORDER BY (id=?) DESC,file LIMIT 1",
                new String[]{mode, scope, id, physical, PosterLibraryPath.externalDiscKey(mode, physical),
                        String.valueOf(size), String.valueOf(size), id});
    }

    private static String discManifest(Context context, String mode, String scope, String id, String uri, long size) {
        try (Cursor c = discRow(context, mode, scope, id, uri, size)) {
            return c.moveToFirst() ? c.getString(3) : "";
        }
    }

    static final class ScanDiscs implements PosterLibraryScanner.DiscProbe {
        final Context context;
        final Folder root;
        final android.os.CancellationSignal cancel;
        final PosterLibraryScanner.DiscProbe probe;
        boolean retry;

        ScanDiscs(Context context, Folder root, android.os.CancellationSignal cancel, PosterLibraryScanner.DiscProbe probe) {
            this.context = context;
            this.root = root;
            this.cancel = cancel;
            this.probe = probe;
        }

        @Override public String folder(String id) {
            try { return probe.folder(id); }
            catch (Exception e) { return previous(id, "", 0, e); }
        }

        @Override public String iso(FolderMediaHelper.SiblingItem image) {
            try { return probe.iso(image); }
            catch (Exception e) { return previous(image.id, image.directUri, image.size, e); }
        }

        private String previous(String id, String uri, long size, Exception error) {
            cancel.throwIfCanceled();
            if (error instanceof CancellationException) throw (CancellationException) error;
            if (error instanceof android.os.OperationCanceledException) throw (android.os.OperationCanceledException) error;
            if (error instanceof InterruptedException) { Thread.currentThread().interrupt(); throw new CancellationException(); }
            retry = true;
            return discManifest(context, root.mode, root.scope, id, uri, size);
        }

        void scheduleRetry() {
            if (!retry) return;
            Folder target = root;
            if (!root.automatic && !CoreBridge.DRIVE_LOCAL.equals(root.mode)) {
                // A cloud account's automatic root covers every manually imported subfolder.
                String id = CoreBridge.DRIVE_QUARK.equals(root.mode) ? "0" : "";
                target = new Folder(root.mode, root.scope, id, "", "", true);
            }
            markAttempt(context, target, Math.max(System.currentTimeMillis(), syncTimes(context, target)[0] + 1));
        }
    }
    static int countVideos(Context c, Folder root) {
        if (CoreBridge.DRIVE_LOCAL.equals(root.mode)) {
            int count = 0;
            try (Cursor row = store(c).getReadableDatabase().rawQuery(
                    "SELECT f.name,f.size FROM membership m JOIN files f ON f.file=m.file WHERE m.root=? AND f.video=1",
                    new String[]{root.key()})) {
                while (row.moveToNext()) {
                    if (!PosterLibraryPath.localArtifact(root.mode, row.getString(0), row.getLong(1))) count++;
                }
            }
            return count;
        }
        try (Cursor row = store(c).getReadableDatabase().rawQuery(
                "SELECT count(*) FROM membership m JOIN files f ON f.file=m.file WHERE m.root=? AND f.video=1",
                new String[]{root.key()})) {
            row.moveToFirst();
            return row.getInt(0);
        }
    }
    static void markAttempt(Context c, Folder root, long time) {
        SQLiteDatabase db = store(c).getWritableDatabase();
        db.execSQL("INSERT OR IGNORE INTO sync_times(root) VALUES(?)", new Object[]{root.key()});
        db.execSQL("UPDATE sync_times SET attempt=? WHERE root=?", new Object[]{time, root.key()});
    }
    static boolean dropDisconnectedLocalRoots(Context c, Set<String> active) {
        List<Folder> removed = new ArrayList<>();
        try (Cursor cursor = store(c).getReadableDatabase().rawQuery(
                "SELECT mode,scope,id,name,hint FROM roots WHERE automatic=1 AND mode=?", new String[]{CoreBridge.DRIVE_LOCAL})) {
            while (cursor.moveToNext()) {
                Folder root = new Folder(cursor.getString(0),cursor.getString(1),cursor.getString(2),
                        cursor.getString(3),cursor.getString(4),true);
                if (!active.contains(root.key())) removed.add(root);
            }
        }
        for (Folder root : removed) removeFolder(c,root);
        return !removed.isEmpty();
    }

    static Intent rescanIntent(Context context, Folder root) {
        return new Intent(context, BrowserActivity.class)
                .putExtra(BrowserActivity.EXTRA_MODE, root.mode)
                .putExtra(BrowserActivity.EXTRA_INITIAL_ID, root.id)
                .putExtra(BrowserActivity.EXTRA_INITIAL_TITLE, root.name)
                .putExtra(BrowserActivity.EXTRA_RESCAN_SCOPE, root.scope)
                .putExtra(BrowserActivity.EXTRA_RESCAN_HINT, root.hint)
                .putExtra(BrowserActivity.EXTRA_RESCAN_PATH, root.path)
                .putExtra(BrowserActivity.EXTRA_PICK_LIBRARY, true);
    }

    static Intent playIntent(Context context, Item item, boolean fromBeginning) throws Exception {
        if (!item.scope.equals(account(context, item.mode))) throw new IOException("请先连接收录影片时的网盘账号");
        if (!item.disc.isEmpty()) {
            return indexedDiscIntent(context, item.mode, item.id, item.directUri, fromBeginning ? 0 : -1);
        }
        if (PosterLibraryPath.iso(item.name)) throw new IOException("此镜像没有可播放的蓝光正片");
        if (CoreBridge.DRIVE_STREAM.equals(item.mode)) {
            if (!visibleStream(item.name, Uri.parse(item.directUri))) throw new IOException("此视频归入附加内容，可在来源中打开");
            if (!PosterExtras.numberedStamp(item.name).isEmpty()) {
                boolean kept = false;
                for (CinemaPrefs.SavedEntry stream : visibleStreams(context)) if (stream.uri.equals(item.directUri)) kept = true;
                if (!kept) throw new IOException("此收藏短片可在来源目录中打开");
            }
            JSONObject row = fromBeginning ? null : WatchHistory.findMatch(CoreBridge.historyAll(context),
                    item.mode, "", item.directUri, item.name);
            long position = row == null || CoreBridge.historyIsCompleted(row) ? 0 : row.optLong("position");
            return buildPlayIntent(context, item.mode, item.sibling(), java.util.Collections.emptyList(), position, null);
        }
        List<FolderMediaHelper.SiblingItem> siblings = new ArrayList<>();
        Map<String, FolderMediaHelper.SiblingItem> episodes = new LinkedHashMap<>();
        Map<String, Integer> scores = new HashMap<>();
        boolean found = false, deferredSelection = false;
        PosterClipFilter<Boolean> clips = PosterExtras.numberedStamp(item.name).isEmpty() ? null : new PosterClipFilter<>();
        Map<String, PosterLibraryPath> locations = new HashMap<>();
        // Only queue the same show's episodes. Movies and alternate editions stay individually selectable.
        try (Cursor c = store(context).getReadableDatabase().rawQuery(
                "SELECT id,name,space,uri,size,title,year,season,episode,folder_path,folder_name,disc FROM files WHERE mode=? AND scope=? AND folder=? ORDER BY name,file",
                new String[]{item.mode, item.scope, item.folderId})) {
            while (c.moveToNext()) {
                String name = c.getString(1);
                String path = c.getString(9);
                if (path.isEmpty()) path = PosterLibraryPath.folder(item.mode, item.folderId, c.getString(10));
                PosterLibraryPath location = locations.get(path);
                if (location == null) { location = new PosterLibraryPath(path); locations.put(path, location); }
                if (!location.accepts(name, c.getInt(8) > 0) || PosterLibraryPath.iso(name) || !c.getString(11).isEmpty()) continue;
                FolderMediaHelper.SiblingItem file = new FolderMediaHelper.SiblingItem(c.getString(0), name,
                        c.getString(2), c.getString(3), false, c.getLong(4));
                if (PosterLibraryPath.localArtifact(item.mode, name, file.size)) {
                    if (clips != null) {
                        Folder owner = new Folder(item.mode, item.scope, item.folderId, c.getString(10), "", false, path);
                        deferClip(context, clips, owner, file, c.getInt(8) > 0, null);
                    }
                    continue;
                }
                if (FolderMediaHelper.isSubtitleFilename(name)) {
                    siblings.add(file);
                    continue;
                }
                boolean selected = item.id.equals(file.id) && item.space.equals(file.space)
                        && item.directUri.equals(file.directUri);
                if (clips != null) {
                    Folder owner = new Folder(item.mode, item.scope, item.folderId, c.getString(10), "", false, path);
                    if (deferClip(context, clips, owner, file, c.getInt(8) > 0, selected) && selected) deferredSelection = true;
                }
                if (selected) found = true;
                if (item.parsed.episodeBadge.isEmpty()) {
                    if (selected) siblings.add(file);
                    continue;
                }
                if (!item.title.equalsIgnoreCase(c.getString(5)) || !item.year.equals(c.getString(6))) continue;
                MediaTitleParser.Info next = MediaTitleParser.parse(name);
                if (next.episodeBadge.isEmpty() && c.getInt(8) > 0) {
                    next = PosterLibraryScanner.episodeInfo(next, item.title, item.year, c.getInt(7), c.getInt(8),
                            MediaTitleParser.parse(item.folderName));
                }
                if (next.episodeBadge.isEmpty()) continue;
                String slot = next.seasonNumber + "/" + next.episodeNumber;
                int score = 0;
                for (String spec : next.specs) if (item.parsed.specs.contains(spec)) score++;
                if (selected) score = Integer.MAX_VALUE;
                Integer previous = scores.get(slot);
                if (previous == null || score > previous) {
                    scores.put(slot, score);
                    episodes.put(slot, file);
                }
            }
        }
        if (!found || deferredSelection && !clips.retained().contains(true)) {
            throw new IOException("此文件已不在影视库中，可在来源目录中打开");
        }
        siblings.addAll(episodes.values());
        JSONObject history = fromBeginning ? null : WatchHistory.findMatch(CoreBridge.historyAll(context), item.mode,
                CoreBridge.DRIVE_LOCAL.equals(item.mode) ? "" : item.id, item.directUri, item.name);
        long position = history == null || CoreBridge.historyIsCompleted(history) ? 0L : history.optLong("position");
        return buildPlayIntent(context, item.mode, item.sibling(), siblings, position, null);
    }

    /** Shared with the directory player so both entry points retain the same playback contract. */
    static Intent buildPlayIntent(Context context, String mode, FolderMediaHelper.SiblingItem item,
                                  List<FolderMediaHelper.SiblingItem> siblings, long position, String variant) throws IOException {
        if (PosterLibraryPath.iso(item.name)) return indexedDiscIntent(context, mode, item.id, item.directUri, position);
        Intent play = new Intent(context, PlaybackActivity.class);
        play.putExtra("title", item.name);
        play.putExtra("driveId", mode);
        play.putExtra("fileId", item.id);
        play.putExtra("positionMs", Math.max(0L, position));
        if (CoreBridge.DRIVE_LOCAL.equals(mode) || CoreBridge.DRIVE_STREAM.equals(mode)) {
            play.setData(Uri.parse(item.directUri));
            if (CoreBridge.DRIVE_STREAM.equals(mode)) play.putExtra("parallel", CinemaPrefs.parallelEnabled(context));
            if (item.directUri.startsWith("content:")) play.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            CoreBridge.ResolvedMedia rm = CoreBridge.resolveCloudMedia(context, mode, item.id, item.space, variant);
            play.setData(Uri.parse(rm.url));
            play.putExtra("fileSpace", item.space);
            play.putExtra("userAgent", rm.userAgent);
            play.putExtra("variantLabel", rm.variantLabel);
            if (!rm.subtitleGcid.isEmpty()) play.putExtra("subtitleGcid", rm.subtitleGcid);
            play.putExtra("parallel", CinemaPrefs.parallelEnabled(context));
        }
        FolderMediaHelper.attachFolderPlaylist(play, item.id, item.name, siblings);
        return play;
    }
}

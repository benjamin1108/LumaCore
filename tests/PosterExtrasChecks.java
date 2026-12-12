package dev.luma.tv;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Exercises filtering at discovery, after loading a pre-existing library, and when selecting a version. */
final class PosterExtrasChecks {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static void run(Context context) throws Exception {
        for (String name : Arrays.asList("Samples", "TRAILERS", "BD Extras", "Blu-ray Extras", "Special Features", "花絮",
                "It.Extras-Grym", "Dont.Breathe.Extras-Grym", "Saw.Extras-Grym", "Featurettes")) {
            check(PosterExtras.directory(name), "unrecognized extras folder: " + name);
        }
        for (String name : Arrays.asList("Trailer Park Boys", "Extras", "Specials", "Season 0", "Sample People (2000)")) {
            check(!PosterExtras.directory(name), "main feature or specials folder hidden: " + name);
        }
        check(PosterExtras.directory("Extras", "It.2017.BluRay.1080p") && !PosterExtras.directory("Extras", "TV")
                && !PosterExtras.directory("Extras", "The.Show.2022.S01.1080p"), "context for ambiguous Extras directories");
        for (String name : Arrays.asList("Unthinkable.2010.BluRay.1080p.DTS.x264-CHD.Sample.mkv",
                "sample-Movie.2023.1080p.BluRay.x264.mkv", "Movie.Name-trailer.mp4", "《沙丘》官方预告片.mp4",
                "流浪地球2.幕後花絮.1080p.mkv")) {
            check(PosterExtras.filename(name), "unrecognized extra: " + name);
        }
        for (String name : Arrays.asList("Trailer Park Boys.S01E01.1080p.mkv", "The.Sample.2020.1080p.mkv",
                "Extras.S01E01.mkv", "Show.S00E01.Behind.the.Scenes.mkv", "01.mp4", "300.mkv", "1917.2019.mkv")) {
            check(!PosterExtras.filename(name), "main feature hidden: " + name);
        }
        scans();
        tinyFiles();
        localDirectory(context);
        oldLibrary(context);
        numberedLibrary(context);
        streams(context);
        System.out.println("PASS extras filtering across scans, cached versions, episode queues and saved streams");
    }

    private static FolderMediaHelper.SiblingItem file(String name, boolean directory, long kib) {
        return new FolderMediaHelper.SiblingItem(name, name, "", "", directory, kib * 1024L);
    }

    private static PosterLibraryScanner.Page page(FolderMediaHelper.SiblingItem... entries) {
        return new PosterLibraryScanner.Page(Arrays.asList(entries), "", false);
    }

    private static void scans() throws Exception {
        List<PosterLibrary.Item> combined = new ArrayList<>();
        for (String mode : Arrays.asList(CoreBridge.DRIVE_LOCAL, CoreBridge.DRIVE_XUNLEI, CoreBridge.DRIVE_QUARK)) {
            PosterLibrary.Folder root = new PosterLibrary.Folder(mode, mode + "-fixture", "root", "Library");
            int[] counted = {0};
            List<PosterLibrary.Item> items = PosterLibraryScanner.collect(root, root.name, (id, cursor, number) -> {
                if (id.equals("root")) return page(file("Festival.2024", true, 0), file("It.Extras-Grym", true, 0),
                        file("Dont.Breathe.Extras-Grym", true, 0), file("Saw.Extras-Grym", true, 0), file("Featurettes", true, 0));
                check(id.equals("Festival.2024"), "scanner descended into an extras subtree: " + id);
                return page(file("Festival.2024.1080p.mkv", false, 7),
                        file("Festival.2024.2160p.REMUX.Sample.mkv", false, 3_000_000L),
                        file("Festival.2024.zh.srt", false, 50));
            }, () -> {}, (dirs, videos) -> counted[0] = videos);
            check(counted[0] == 1 && items.size() == 2, "progress counts feature only and retains sidecar: " + mode);
            for (PosterLibrary.Item item : items) {
                if (FolderMediaHelper.isVideoFilename(item.name)) combined.add(item);
            }
            PosterLibrary.Folder extrasRoot = new PosterLibrary.Folder(mode, root.scope, "extra", "Special Features");
            check(PosterLibraryScanner.collect(extrasRoot, "", (id, cursor, number) -> {
                throw new AssertionError("listed a manually selected extras root");
            }, () -> {}, (dirs, videos) -> {}).isEmpty(), "selected extras root");
        }
        List<PosterWallTitle> titles = PosterWallTitle.canonical(PosterWallTitle.group(combined, Collections.emptyList()));
        check(titles.size() == 1 && titles.get(0).files.size() == 3 && titles.get(0).editions().equals("3 个版本")
                && titles.get(0).preferred.name.equals("Festival.2024.1080p.mkv"), "preview never wins over real copies");
    }

    private static PosterLibrary.Item local(PosterLibrary.Folder folder, String name, String uri) {
        MediaTitleParser.Info parsed = MediaTitleParser.parse(name);
        return new PosterLibrary.Item(folder, new FolderMediaHelper.SiblingItem(uri, name, "", uri, false, 64 * 1024),
                parsed, parsed.cleanTitle, parsed.year);
    }

    static void tinyFiles() throws Exception {
        String local = CoreBridge.DRIVE_LOCAL;
        for (String id : Arrays.asList(PosterDirectories.LOCAL_MEDIASTORE_ALL, "/storage/ABCD-1234", "saf:fixture")) {
            PosterLibrary.Folder root = new PosterLibrary.Folder(local, "local", id, "Movies", "", true, "Movies");
            FolderMediaHelper.SiblingItem tiny = new FolderMediaHelper.SiblingItem("shadow", "Feature.2024.mkv",
                    "", "file:///shadow.mkv", false, 1024);
            FolderMediaHelper.SiblingItem movie = new FolderMediaHelper.SiblingItem("movie", tiny.name,
                    "", "file:///real.mkv", false, 4_000_000_000L);
            int[] counted = {0};
            List<PosterLibrary.Item> files = PosterLibraryScanner.collect(root, "", (folder, cursor, n) ->
                    page(tiny, movie, file("._Feature.2024.mkv", false, 16), file("Feature.2024.zh.srt", false, 1)),
                    () -> {}, (dirs, videos) -> counted[0] = videos);
            check(files.size() == 2 && counted[0] == 1 && files.get(0).id.equals("movie")
                    && files.get(1).name.endsWith(".srt"), "retain real file and small subtitle " + id);
        }
        check(PosterLibraryPath.localArtifact(local, "a.mp4", 4096)
                && !PosterLibraryPath.localArtifact(local, "a.mp4", 4097)
                && !PosterLibraryPath.localArtifact(local, "a.mp4", 0)
                && !PosterLibraryPath.localArtifact(local, "a.mp4", -1)
                && !PosterLibraryPath.localArtifact(CoreBridge.DRIVE_XUNLEI, "a.mp4", 1024),
                "tiny local videos only, retain unknown sizes and cloud entries");
    }

    private static void localDirectory(Context context) throws Exception {
        java.io.File dir = new java.io.File(context.getDatabasePath("poster-library.db").getParentFile(), "storage");
        check(dir.mkdir(), "create isolated storage fixture");
        String[] names = {"Feature.2024.mkv", "._Feature.2024.mkv", "Feature.2024.zh.srt",
                "Feature.2024.4K.mkv", "Feature.2024.1080p.mkv", "Unknown.mp4", "Tiny.iso"};
        long[] sizes = {1024, 8192, 40, 4097, 4096, 0, 1024};
        for (int i = 0; i < names.length; i++) {
            try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(new java.io.File(dir, names[i]), "rw")) {
                f.setLength(sizes[i]);
            }
        }
        PosterDirectories source = new PosterDirectories(context, CoreBridge.DRIVE_LOCAL);
        PosterLibrary.Folder root = new PosterLibrary.Folder("local", "local", dir.getPath(), "storage");
        Set<String> expected = new HashSet<>(Arrays.asList(names[2], names[3], names[5]));
        for (int pass = 0; pass < 2; pass++) {
            Set<String> browser = new HashSet<>();
            for (FolderMediaHelper.SiblingItem f : source.read(root.id, "", 1, null).entries) browser.add(f.name);
            check(browser.equals(expected), "actual directory hides tiny video, keeps subtitle and unknown size");
            CancellationSignal signal = new CancellationSignal();
            List<PosterLibrary.Item> scanned = PosterLibraryScanner.collect(root, "", (id, cursor, n) ->
                    source.read(id, cursor, n, signal), signal::throwIfCanceled, (dirs, videos) -> {});
            Set<String> found = new HashSet<>();
            for (PosterLibrary.Item f : scanned) found.add(f.name);
            check(found.equals(expected), "real scan and directory agree");
            Object token = PosterLibrary.begin(root);
            try { PosterLibrary.replace(context, root, token, scanned, signal); }
            finally { PosterLibrary.end(root, token); }
            check(PosterLibrary.countVideos(context, root) == 2, "rescan counts only real and unknown-size videos");
        }
        for (int i = 0; i < names.length; i++) {
            java.io.File file = new java.io.File(dir, names[i]);
            check(file.exists() && file.length() == sizes[i], "filter never changes original files");
        }
        PosterLibrary.removeFolder(context, root);
    }

    private static void numberedLibrary(Context context) throws Exception {
        PosterLibrary.Folder root = new PosterLibrary.Folder("local","local","/clip-fixture","Collection");
        List<PosterLibrary.Item> delivered = new ArrayList<>();
        int[] progress = {0};
        String one = "【clips.example】 (1).mp4", two = "【clips.example】 (2).mp4", three = "【clips.example】 (3).mp4";
        PosterLibraryScanner.walk(root, "", (id,cursor,number)->{
            if (number == 1) return new PosterLibraryScanner.Page(Arrays.asList(
                    file(one,false,9),file("1917.mkv",false,75),file("本店有海量高清片库可供代拷.mp4",false,40)), "next", true);
            check(delivered.size() == 1 && delivered.get(0).name.equals("1917.mkv"),
                    "ordinary film appears on page one; candidate never flashes on the wall");
            return page(file(three,false,7),file(two,false,3),file("IMG_0001.MOV",false,20),
                    file("【other.example】 (1).mp4",false,5),file("网络录像合集.mp4",false,75));
        }, null, ()->{}, (dirs,videos)->progress[0]=videos, delivered::addAll);
        check(progress[0] == 4 && delivered.size() == 4, "tiny middle segment still completes cross-page clip group");
        for (PosterLibrary.Item item : delivered) {
            check(!item.name.contains("clips.example"), "no neighbor of a filtered tiny segment reappears");
        }

        // Simulate the previous release's indexed siblings before its next scan.
        List<PosterLibrary.Item> legacy = new ArrayList<>();
        for (String name : Arrays.asList(one,two,three,"1917.mkv")) {
            legacy.add(local(root,name,android.net.Uri.fromFile(new java.io.File("/clip-fixture",name)).toString()));
        }
        Object ticket = PosterLibrary.begin(root);
        try { PosterLibrary.replace(context,root,ticket,legacy,new CancellationSignal()); }
        finally { PosterLibrary.end(root,ticket); }
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(context.getDatabasePath("poster-library.db").getPath(),
                null, SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("UPDATE files SET size=1024 WHERE file=?", new Object[]{legacy.get(1).storageKey});
        }
        List<String> visible = new ArrayList<>();
        for (PosterLibrary.Item item : PosterLibrary.videos(context)) if (root.id.equals(item.folderId)) visible.add(item.name);
        check(visible.equals(Collections.singletonList("1917.mkv")), "previously indexed stamped collection hidden immediately");
        try {
            PosterLibrary.playIntent(context,legacy.get(0),true);
            throw new AssertionError("stale wall selection launched a filtered numbered clip");
        } catch (IOException expected) { /* Still accessible from its normal directory. */ }
        Intent ordinary = PosterLibrary.buildPlayIntent(context,"local",legacy.get(0).sibling(),
                Arrays.asList(legacy.get(0).sibling(),legacy.get(1).sibling()),0,null);
        check(ordinary.getDataString().equals(legacy.get(0).directUri)
                && ordinary.getStringArrayListExtra(FolderMediaHelper.EXTRA_PLAYLIST_TITLES).size()==2,
                "directory playback and its sibling list remain usable");
        PosterLibrary.removeFolder(context,root);
    }

    private static void oldLibrary(Context context) throws Exception {
        PosterLibrary.Folder root = new PosterLibrary.Folder("local", "local", "/archive/season", "Season 01");
        PosterLibrary.Item first = local(root, "LibraryCheck.S01E01.mkv", "file:///archive/season/e1.mkv");
        PosterLibrary.Item second = local(root, "LibraryCheck.S01E02.mkv", "file:///archive/season/e2.mkv");
        Object ticket = PosterLibrary.begin(root);
        try {
            PosterLibrary.replace(context, root, ticket, Arrays.asList(first, second), new CancellationSignal());
        } finally {
            PosterLibrary.end(root, ticket);
        }
        PosterLibrary.Item oldSample = local(root, "LibraryCheck.S01E03.1080p.Sample.mkv", "file:///archive/season/e3.mkv");
        PosterLibrary.Folder nested = new PosterLibrary.Folder("local", "local", "/archive/It.Extras-Grym/other", "other");
        PosterLibrary.Item oldExtra = local(nested, "Author.of.Fear-Grym.mkv", "file:///archive/It.Extras-Grym/other/Author.of.Fear-Grym.mkv");
        PosterLibrary.Folder featurettes = new PosterLibrary.Folder("local", "local", "/archive/Featurettes", "Featurettes");
        PosterLibrary.Item interview = local(featurettes, "Dracula Retold.mkv", "file:///archive/Featurettes/Dracula%20Retold.mkv");
        String tree = "content://com.android.externalstorage.documents/tree/primary%3AMovies/document/";
        String subdirectory = "primary%3AMovies%2FSaw.Extras-Grym%2FDisc2";
        PosterLibrary.Folder saf = new PosterLibrary.Folder("local", "local", "saf:" + tree + subdirectory, "Disc2");
        PosterLibrary.Item safBonus = local(saf, "Production.mkv", tree + subdirectory + "%2FProduction.mkv");
        PosterLibrary.Item shadow = new PosterLibrary.Item(root, new FolderMediaHelper.SiblingItem(
                "shadow", first.name, "", "file:///archive/shadow.mkv", false, 1024), first.parsed, first.title, first.year);
        // Write raw records exactly as a previous scan could have left them. Do not pass them through today's scanner.
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(context.getDatabasePath("poster-library.db").getPath(),
                null, SQLiteDatabase.OPEN_READWRITE)) {
            for (PosterLibrary.Item item : Arrays.asList(oldSample, oldExtra, interview, safBonus, shadow)) {
                db.execSQL("INSERT INTO files(file,mode,scope,folder,folder_name,id,name,space,uri,size,video,title,year,season,episode)"
                        + " VALUES(?,?,?,?,?,?,?,?,?,?,1,?,?,?,?)", new Object[]{item.key, item.mode, item.scope, item.folderId,
                        item.folderName, item.id, item.name, item.space, item.directUri, item.size, item.title, item.year,
                        item.parsed.seasonNumber, item.parsed.episodeNumber});
                db.execSQL("INSERT INTO membership(root,file,generation) VALUES(?,?,?)", new Object[]{root.key(), item.key, "old"});
            }
        }
        Set<String> visible = new HashSet<>();
        for (PosterLibrary.Item item : PosterLibrary.videos(context)) visible.add(item.key);
        check(visible.contains(first.key) && visible.contains(second.key) && !visible.contains(oldSample.key)
                && !visible.contains(oldExtra.key) && !visible.contains(interview.key) && !visible.contains(safBonus.key),
                "old SQLite cache filtered before rescanning, including encoded SAF ancestry");
        check(!visible.contains(shadow.key), "no same-name 1 KiB edition in previously saved library");
        try {
            PosterLibrary.playIntent(context, shadow, true);
            throw new AssertionError("stale tiny edition launched");
        } catch (IOException expected) { /* The real file remains available. */ }
        Intent playback = PosterLibrary.playIntent(context, first, true);
        check(Arrays.asList(first.name, second.name).equals(
                playback.getStringArrayListExtra(FolderMediaHelper.EXTRA_PLAYLIST_TITLES)), "cached sample excluded from auto-next");
        try {
            PosterLibrary.playIntent(context, oldSample, true);
            throw new AssertionError("stale selected sample started playback from wall");
        } catch (IOException expected) {
            // An existing, pre-refresh selection is rejected by the wall's playback entry point.
        }
        PosterLibrary.removeFolder(context, root);
    }

    private static void streams(Context base) throws Exception {
        String keep = "https://fixture.invalid/movies/The.Sample.2020.mp4?label=sample";
        String byPath = "https://fixture.invalid/Special%20Features/extra.mp4";
        String byName = "https://fixture.invalid/library/Film.2020.Sample.mp4";
        String byLabel = "https://fixture.invalid/play/42";
        JSONArray saved = new JSONArray().put(new JSONObject().put("uri", keep).put("title", "The Sample (2020)"))
                .put(new JSONObject().put("uri", byPath).put("title", "Interview"))
                .put(new JSONObject().put("uri", byName).put("title", "Saved link"))
                .put(new JSONObject().put("uri", byLabel).put("title", "Film.2020.Sample"));
        Context context = new ContextWrapper(base) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                SharedPreferences defaults = base.getSharedPreferences(name, mode);
                return (SharedPreferences) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{SharedPreferences.class},
                        (proxy, method, args) -> "getString".equals(method.getName()) && "saved_streams".equals(args[0])
                                ? saved.toString() : method.invoke(defaults, args));
            }
        };
        List<String> visible = new ArrayList<>();
        for (PosterLibrary.Item item : PosterLibrary.videos(context)) {
            if (CoreBridge.DRIVE_STREAM.equals(item.mode)) visible.add(item.directUri);
        }
        check(visible.equals(Collections.singletonList(keep)), "saved stream title, decoded path and query handling");
    }
}

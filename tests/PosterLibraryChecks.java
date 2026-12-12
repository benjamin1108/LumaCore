package dev.luma.tv;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class PosterLibraryChecks {
    private static void check(boolean condition, String scenario) {
        if (!condition) throw new AssertionError(scenario);
    }

    private static FolderMediaHelper.SiblingItem entry(String name, boolean directory) {
        return new FolderMediaHelper.SiblingItem(name, name, "", directory ? "" : "file:///fixture/" + name,
                directory, directory ? 0 : 123_000);
    }

    private static PosterLibraryScanner.Page page(boolean more, String cursor, FolderMediaHelper.SiblingItem... entries) {
        return new PosterLibraryScanner.Page(Arrays.asList(entries), cursor, more);
    }

    private static void publish(Context context, PosterLibrary.Folder root, List<PosterLibrary.Item> files) {
        Object ticket = PosterLibrary.begin(root);
        try { PosterLibrary.replace(context, root, ticket, files, new CancellationSignal()); }
        finally { PosterLibrary.end(root, ticket); }
    }

    static void run(String cachePath) throws Exception {
        File dir = new File(cachePath, "poster-library");
        check(dir.mkdirs(), "isolated SQLite directory");
        String movie = "沙丘.Dune.2021.2160p.DV.Atmos.mkv";
        PosterLibraryPath films = new PosterLibraryPath("/Movies");
        PosterNameIndex cold = new PosterNameIndex(dir);
        MediaTitleParser.Info original = cold.accepted(movie, films, false);
        cold.save();
        PosterNameIndex warm = new PosterNameIndex(dir);
        MediaTitleParser.Info restored = warm.accepted(movie, films, false);
        check(restored.specs.equals(original.specs) && restored.year.equals(original.year)
                && restored.cleanTitle.equals(original.cleanTitle) && restored.releaseSuffix.equals(original.releaseSuffix)
                && restored.subtitleQuery.equals(original.subtitleQuery), "parsed video survives a cold reopen");
        check(warm.accepted(movie, new PosterLibraryPath("/Movies/Trailers"), false) == null
                && warm.accepted("sample.mkv", films, false) == null, "names cannot bypass live directory or extras filters");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(new File(dir, "wall-names"))) {
            out.write(1);
        }
        check(new PosterNameIndex(dir).accepted(movie, films, false).specs.equals(original.specs),
                "truncated index falls back to filename parsing");
        Context context = new ContextWrapper(null) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return (SharedPreferences) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class[]{SharedPreferences.class}, (proxy, method, args) -> args.length == 2 ? args[1] : null);
            }
            @Override public Context getApplicationContext() { return this; }
            @Override public File getCacheDir() { return dir; }
            @Override public File getDatabasePath(String name) { return new File(dir, name); }
            @Override public SQLiteDatabase openOrCreateDatabase(String name, int mode,
                    SQLiteDatabase.CursorFactory factory, DatabaseErrorHandler errors) {
                return SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).getPath(), factory, errors);
            }
            @Override public String getPackageName() { return "dev.luma.tv"; }
        };
        PosterLibrary.Folder root = new PosterLibrary.Folder("local", "local", "/fixture", "影视");
        List<PosterLibrary.Item> files = PosterLibraryScanner.collect(root, root.name, (id, cursor, number) -> {
            if (id.equals("/fixture")) return page(false, "", entry("繁花.2023", true), entry("无关.txt", false));
            if (id.equals("繁花.2023")) return page(false, "", entry("Season 1", true));
            if (number == 1) return page(true, "next", entry("S01E02.mkv", false), entry("S01E02.zh.srt", false));
            check(number == 2 && cursor.equals("next"), "uses provider pagination");
            return page(false, "", entry("S01E01.mkv", false), entry("S01E02.1080p.mkv", false), entry("另一部.2024.mkv", false));
        }, () -> {}, (folders, videos) -> {});
        check(files.size() == 5, "recursive scan includes sidecars and skips miscellaneous files");
        check(files.get(0).title.equals("繁花") && files.get(0).year.equals("2023"), "episode-only files inherit show and year");
        publish(context, root, files);
        List<PosterLibrary.Item> videos = PosterLibrary.videos(context);
        check(videos.size() == 4 && PosterLibrary.folders(context).size() == 1, "video and directory database reads");
        List<PosterLibrary.Item> grouping = new ArrayList<>(videos);
        for (String name : Arrays.asList("另一部.2024.2160p.mkv", "另一部.1982.mkv")) {
            MediaTitleParser.Info parsed = MediaTitleParser.parse(name);
            grouping.add(new PosterLibrary.Item(root, entry(name, false), parsed, parsed.cleanTitle, parsed.year));
        }
        List<PosterWallTitle> titles = PosterWallTitle.group(grouping, Collections.emptyList());
        check(titles.size() == 3, "remakes keep separate posters");
        for (PosterWallTitle title : titles) {
            if (title.series) {
                check(title.query.equals("繁花") && title.files.size() == 3 && title.editions().equals("2 集"),
                        "quality variants grouped under the same show");
                check(title.files.get(0).parsed.episodeNumber == 1 && title.files.get(2).parsed.episodeNumber == 2,
                        "numeric episode order");
            } else if (title.year.equals("2024")) {
                check(title.editions().equals("2 个版本"), "same movie grouped by year and name");
            }
        }
        PosterLibrary.Item active = videos.get(2);
        long firstSeen = active.addedAt;
        publish(context, root, files);
        check(firstSeen > 0 && firstSeen == PosterLibrary.videos(context).get(2).addedAt, "rescan preserves first-seen time");
        PosterWallTitle played = PosterLibrary.playbackAlias(context, active.mode, active.id, active.space, active.directUri, active.name);
        check(played != null && played.series && played.files.size() == 3, "directory and playlist recover the same scoped show match");
        check(active.name.equals("S01E02.mkv"), "expected persisted episode");
        Intent play = PosterLibrary.playIntent(context, active, true);
        check(play.getStringExtra("fileId").equals(active.id) && play.getDataString().equals(active.directUri),
                "stable launch identity");
        check(play.getStringArrayListExtra(FolderMediaHelper.EXTRA_PLAYLIST_TITLES)
                        .equals(Arrays.asList("S01E01.mkv", "S01E02.mkv")), "queue skips unrelated movies and alternate cuts");
        check(play.getStringArrayListExtra("subtitleNames").contains("S01E02.zh.srt"), "persisted sibling subtitles");

        PosterLibrary.Folder nested = new PosterLibrary.Folder("local", "local", "Season 1", "Season 1");
        publish(context, nested, Collections.singletonList(files.get(0)));
        check(PosterLibrary.videos(context).size() == 4, "overlapping folder imports de-duplicate videos");
        CancellationSignal cancel = new CancellationSignal();
        cancel.cancel();
        Object ticket = PosterLibrary.begin(root);
        try {
            PosterLibrary.replace(context, root, ticket, Collections.emptyList(), cancel);
            throw new AssertionError("cancelled scan committed");
        } catch (android.os.OperationCanceledException expected) {
            check(PosterLibrary.videos(context).size() == 4, "cancel rolls back stale entry deletion");
        } finally { PosterLibrary.end(root, ticket); }
        publish(context, root, Collections.emptyList());
        check(PosterLibrary.videos(context).size() == 1, "refresh removes missing files while keeping another root's media");
        Object stale = PosterLibrary.begin(nested);
        PosterLibrary.removeFolder(context, nested);
        try {
            PosterLibrary.replace(context, nested, stale, files, new CancellationSignal());
            throw new AssertionError("obsolete scan restored removed root");
        } catch (java.util.concurrent.CancellationException expected) {
            check(PosterLibrary.videos(context).isEmpty(), "removed source stays removed");
        }
        try {
            PosterLibraryScanner.collect(root, root.name, (id, cursor, number) -> page(true, "repeated", entry("m.mkv", false)),
                    () -> {}, (folders, count) -> {});
            throw new AssertionError("repeating page accepted");
        } catch (IOException expected) {
            check(expected.getMessage().contains("分页"), "reports repeated pages");
        }
        checkCloudRemoval(context);
        List<PosterLibrary.Folder> auto = PosterAutoSync.connectedRoots("account-X", "account-Q", true,
                Collections.singletonMap("content://test/tree/a", "已授权资料库"));
        check(auto.size() == 4 && auto.get(0).id.equals("") && auto.get(1).id.equals("0"),
                "connected cloud accounts discover drive roots without enrollment");
        check(PosterAutoSync.connectedRoots("", "another-account", false, Collections.emptyMap()).size() == 1
                && !auto.get(1).key().equals(PosterAutoSync.connectedRoots("", "another-account", false,
                Collections.emptyMap()).get(0).key()), "account switch isolates cloud scans");
        PosterLibrary.Folder automatic = auto.get(2);
        Object first = PosterLibrary.begin(automatic);
        PosterLibrary.markAttempt(context, automatic, System.currentTimeMillis());
        PosterLibrary.publish(context, automatic, first, Collections.singletonList(files.get(0)), new CancellationSignal(), false);
        check(PosterLibrary.videos(context).size() == 1 && PosterLibrary.syncTimes(context,automatic)[0] == 0,
                "first page immediately visible before full scan");
        PosterLibrary.publish(context, automatic, first, Collections.singletonList(files.get(2)), new CancellationSignal(), true);
        PosterLibrary.end(automatic, first);
        Object retry = PosterLibrary.begin(automatic);
        PosterLibrary.publish(context, automatic, retry, Collections.singletonList(files.get(2)), new CancellationSignal(), false);
        check(PosterLibrary.videos(context).size() == 2, "incomplete refresh preserves items on unread pages");
        PosterLibrary.publish(context, automatic, retry, Collections.emptyList(), new CancellationSignal(), true);
        PosterLibrary.end(automatic, retry);
        check(PosterLibrary.videos(context).size() == 1 && PosterLibrary.syncTimes(context,automatic)[0] > 0,
                "only successful final page prunes obsolete files");
        check(PosterLibrary.dropDisconnectedLocalRoots(context, Collections.emptySet()) && PosterLibrary.videos(context).isEmpty(),
                "revoked local permission removes its automatic membership");
        long now = 100_000_000;
        check(PosterAutoSync.due(now,0,0) && !PosterAutoSync.due(now,now-1,now-10)
                && !PosterAutoSync.due(now,0,now-1) && PosterAutoSync.due(now,0,now-PosterAutoSync.RETRY_MS),
                "cold discovery, successful scan freshness and interrupted retry");
        String pack = "The.Bad.Kids.EP01-12.2020.4K.HDR.WEB-DL.HEVC.AAC-HQC";
        List<String> visitOrder = new ArrayList<>();
        List<PosterLibrary.Item> inferred = PosterLibraryScanner.collect(automatic, "", (id,cursor,number) -> {
            visitOrder.add(id);
            if (id.equals(automatic.id) && number == 1) return page(true,"page2",entry(pack,true),entry("Samples",true));
            if (id.equals(automatic.id)) return page(false,"",entry("1917.mkv",false),entry("300.mkv",false));
            check(id.equals(pack), "dedicated samples directory skipped");
            List<FolderMediaHelper.SiblingItem> children = new ArrayList<>();
            for (int ep = 12; ep > 0; ep--) children.add(entry(ep + ".mp4",false));
            children.add(entry("Sample.mkv",false));
            children.add(entry("trailer-1080p.mp4",false));
            return new PosterLibraryScanner.Page(children,"",false);
        },()->{},(folders,v)->{});
        check(visitOrder.get(1).equals(pack), "progressive scan visits first subfolder ahead of remaining root pages");
        check(inferred.size() == 14, "sample clips removed without dropping numeric feature films");
        publish(context, automatic, inferred);
        List<PosterLibrary.Item> indexed = PosterLibrary.videos(context);
        PosterLibrary.Item firstEpisode = null;
        for (PosterLibrary.Item item : indexed) {
            if (item.folderName.equals(pack)) {
                check(item.title.equals("The Bad Kids") && item.year.equals("2020")
                        && item.parsed.seasonNumber == 1 && item.parsed.episodeNumber > 0
                        && item.parsed.specs.contains("4K") && PosterWallTitle.fileFacts(item).contains("HEVC"),
                        "persisted inferred show identity, episode and quality");
                if (item.parsed.episodeNumber == 1) firstEpisode = item;
            } else check(item.parsed.episodeBadge.isEmpty(), "standalone numeric title remains a film");
        }
        check(firstEpisode != null && PosterWallTitle.group(indexed, Collections.emptyList()).size() == 3,
                "one show for twelve numeric files and two distinct numeric films");
        List<String> numberedQueue = PosterLibrary.playIntent(context,firstEpisode,true)
                .getStringArrayListExtra(FolderMediaHelper.EXTRA_PLAYLIST_TITLES);
        check(numberedQueue.size() == 12 && numberedQueue.get(1).equals("2.mp4") && numberedQueue.get(11).equals("12.mp4"),
                "numeric pack members play in episode order after database reload");
        PosterExtrasChecks.run(context);
        PosterClipChecks.run();
        discs(context);
        System.out.println("PASS recursive poster library scans, SQLite reconciliation, sidecars and episode queue");
    }

    private static void checkCloudRemoval(Context context) throws Exception {
        String mode = CoreBridge.DRIVE_XUNLEI;
        PosterLibrary.Folder drive = new PosterLibrary.Folder(mode, "", "", "Fixture Drive", "", true);
        PosterLibrary.Folder manual = new PosterLibrary.Folder(mode, "", "folder", "Fixture Import");
        FolderMediaHelper.SiblingItem earlier = new FolderMediaHelper.SiblingItem("file-A", "A.2020.mkv", "", "",
                false, 1000, "", "", 1000);
        FolderMediaHelper.SiblingItem later = new FolderMediaHelper.SiblingItem("file-B", "B.2010.mkv", "", "",
                false, 1, "", "", 2000);
        PosterLibraryScanner.Reader reader = (id, cursor, n) -> n == 1 ? page(true, "page2", earlier) : page(false, "", later);
        List<FolderMediaHelper.SiblingItem> raw = PosterDirectories.listing(drive.id, reader, new CancellationSignal());
        check(raw.size() == 2 && raw.get(1).addedAt == 2000, "newer smaller file on the last directory page is available to sort");
        List<PosterLibrary.Item> contents = PosterLibraryScanner.collect(drive, "", reader, () -> {}, (f, v) -> {});
        publish(context, drive, contents);
        publish(context, manual, contents);
        Object ticket = PosterLibrary.begin(drive);
        PosterLibrary.publish(context, drive, ticket, Collections.singletonList(contents.get(1)), new CancellationSignal(), false);
        check(!PosterLibrary.removedFromCloud(context, mode, earlier.id, ""), "partial listing cannot mark a history file deleted");
        PosterLibrary.publish(context, drive, ticket, Collections.emptyList(), new CancellationSignal(), true);
        PosterLibrary.end(drive, ticket);
        check(PosterLibrary.removedFromCloud(context, mode, earlier.id, "")
                        && !PosterLibrary.removedFromCloud(context, mode, later.id, ""),
                "complete cloud scan retires a removed file even when a manual import covered it");
        publish(context, drive, contents);
        check(!PosterLibrary.removedFromCloud(context, mode, earlier.id, ""), "restored cloud files become playable again");
        PosterLibrary.removeFolder(context, manual);
        PosterLibrary.removeFolder(context, drive);
    }

    private static void discs(Context context) throws Exception {
        PosterLibrary.Folder root = new PosterLibrary.Folder("local", "local", "/disc-fixture", "Library");
        String feature = "{\"playlist\":\"00800.mpls\",\"cuts\":[],\"tracks\":{}}";
        String release = "[4ksj.com]僵尸世界大战.World.War.Z.2013.COMPLETE.UHD.BLURAY-4K世界";
        String copy = release.replace("UHD.", "UHD(1).");
        PosterLibraryScanner.DiscProbe valid = new PosterLibraryScanner.DiscProbe() {
            public String folder(String id) { return id.equals("incomplete-disc") ? "" : feature; }
            public String iso(FolderMediaHelper.SiblingItem file) { return file.name.equals("A.Movie.2004.ISO") ? feature : ""; }
        };
        PosterLibraryScanner.Reader tree = (id, cursor, pageNumber) -> {
            if (id.equals(root.id)) return page(false, "", entry(release, true), entry("Subfolder", true),
                    entry("1917.mkv", false), entry("Handheld.MTS", false), entry("00001.m2ts", false),
                    entry("A.Movie.2004.ISO", false), entry("Setup.2024.BluRay.iso", false));
            if (id.equals("Subfolder")) return page(false, "", entry(copy, true), entry("Broken", true));
            if (id.equals(release) || id.equals(copy) || id.equals("Broken")) {
                String child = id.equals("Broken") ? "incomplete-disc" : id + "-folder";
                return page(false, "", new FolderMediaHelper.SiblingItem(child, "bDmV", "", "", true, 0));
            }
            throw new AssertionError("indexed Blu-ray internal folders " + id);
        };
        int[] count = {0};
        List<PosterLibrary.Item> files = PosterLibraryScanner.collect(root, "", tree, valid, ()->{}, (dirs,v)->count[0]=v);
        check(count[0] == 6 && files.size() == 6, "two disc packages, one verified ISO and three ordinary videos");
        publish(context, root, files);
        List<PosterLibrary.Item> discs = new ArrayList<>();
        for (PosterLibrary.Item item : PosterLibrary.videos(context)) {
            if (!item.disc.isEmpty() && !PosterLibraryPath.iso(item.name)) discs.add(item);
        }
        List<PosterWallTitle> wall = PosterWallTitle.group(discs, Collections.emptyList());
        check(discs.size() == 2 && wall.size() == 1 && wall.get(0).query.equals("僵尸世界大战 World War Z")
                && wall.get(0).year.equals("2013") && wall.get(0).files.size() == 2, "same film gets two intact disc editions");
        org.json.JSONObject movie = new org.json.JSONObject().put("id",72190).put("title","僵尸世界大战")
                .put("original_title","World War Z").put("release_date","2013-06-19");
        check(PosterMetadataProvider.choose(new org.json.JSONObject().put("results", new org.json.JSONArray().put(movie)),
                wall.get(0).query, wall.get(0).year, false) == 72190, "disc title matches localized and original TMDB names");
        PosterLibrary.Item selected = discs.get(0);
        check(feature.equals(PosterLibrary.discManifest(context, "local", selected.id))
                && PosterWallTitle.fileFacts(selected).contains("蓝光原盘")
                && PosterLibrary.playIntent(context, selected, true).getDataString().equals(selected.historyUri()),
                "persisted feature launches the disc player with stable identity after reloading the database");
        FolderMediaHelper.SiblingItem iso = entry("A.Movie.2004.ISO", false);
        Intent directIso = PosterLibrary.buildPlayIntent(context, "local", iso, Collections.emptyList(), 3150, null);
        check(DiscPlayback.isDisc(directIso.getData()) && directIso.getLongExtra("positionMs", -1) == 3150
                && iso.id.equals(directIso.getStringExtra("fileId")), "directory ISO action uses verified disc playback");
        try {
            PosterLibrary.buildPlayIntent(context, "local", entry("Setup.2024.BluRay.iso",false),
                    Collections.emptyList(), 0, null);
            throw new AssertionError("unverified ISO was sent directly to the video player");
        } catch (PosterLibrary.UnindexedDisc expected) { /* Directory UI offers scanning this folder. */ }
        Intent queue = new Intent();
        FolderMediaHelper.attachFolderPlaylist(queue, "1917.mkv", "1917.mkv",
                Arrays.asList(entry("1917.mkv",false), iso, entry("Handheld.MTS",false)));
        check(queue.getStringArrayListExtra(FolderMediaHelper.EXTRA_PLAYLIST_TITLES).size() == 2
                && !queue.getStringArrayListExtra(FolderMediaHelper.EXTRA_PLAYLIST_TITLES).contains(iso.name),
                "ordinary directory auto-next never receives an ISO URI");

        PosterLibrary.Folder direct = new PosterLibrary.Folder("local", "local", selected.id, "BDMV", "",
                false, selected.folderPath + "/BDMV");
        PosterLibraryScanner.Reader noListing = (id,cursor,n)->{throw new AssertionError("listed clip components");};
        List<PosterLibrary.Item> same = PosterLibraryScanner.collect(direct, "", noListing, valid, ()->{}, (f,v)->{});
        check(same.size() == 1 && same.get(0).key.equals(selected.key) && same.get(0).title.equals(selected.title),
                "direct BDMV import identifies the same package");
        PosterLibrary.Folder stream = new PosterLibrary.Folder("local","local","some-stream","STREAM","",false,
                selected.folderPath + "/BDMV/BACKUP/STREAM");
        check(PosterLibraryScanner.collect(stream, "", noListing, valid, ()->{}, (f,v)->{}).isEmpty(),
                "manually selecting a descendant cannot resurrect clips");
        File physical = new File(context.getDatabasePath("poster-library.db").getParentFile(), release + "/bDmV");
        check(physical.mkdirs(), "create readable MediaStore fixture");
        java.util.Set<String> seen = new java.util.HashSet<>();
        List<FolderMediaHelper.SiblingItem> flat = new ArrayList<>();
        for (String path : Arrays.asList(physical + "/STREAM", physical + "/BACKUP/STREAM", physical + "/PLAYLIST")) {
            PosterLibraryPath location = new PosterLibraryPath(path);
            check(!location.accepts("00001.m2ts", false), "flattened components cannot become cards");
            PosterDirectories.mediaStoreDisc(location.bdmv, "", seen, flat);
        }
        PosterDirectories.mediaStoreDisc(physical + "/unavailable/BDMV", "", seen, flat);
        check(flat.size() == 1 && flat.get(0).directory, "MediaStore promotes a readable package once and skips inaccessible ones");
        PosterLibrary.Folder mediaStore = new PosterLibrary.Folder("local", "local", PosterDirectories.LOCAL_MEDIASTORE_ALL, "本机视频");
        List<PosterLibrary.Item> media = PosterLibraryScanner.collect(mediaStore, "", (id,cursor,n)->{
            check(mediaStore.id.equals(id), "flattened discovery only lists MediaStore");
            return new PosterLibraryScanner.Page(flat, "", false);
        }, valid, ()->{}, (f,v)->{});
        check(media.size() == 1 && media.get(0).title.equals(selected.title) && media.get(0).id.equals(physical.getPath()),
                "MediaStore alone finds the complete feature with the actual release name");

        PosterLibraryScanner.DiscProbe unavailable = new PosterLibraryScanner.DiscProbe() {
            public String folder(String id) throws IOException { throw new IOException("fixture timeout"); }
            public String iso(FolderMediaHelper.SiblingItem file) throws IOException { throw new IOException("fixture timeout"); }
        };
        PosterLibrary.ScanDiscs recovery = new PosterLibrary.ScanDiscs(context, root, new CancellationSignal(), unavailable);
        List<PosterLibrary.Item> retry = PosterLibraryScanner.collect(root, "", tree, recovery, ()->{}, (f,v)->{});
        check(retry.size() == 6 && recovery.retry, "temporary disc failure reuses validated items and keeps scanning normal videos");
        FolderMediaHelper.SiblingItem changed = new FolderMediaHelper.SiblingItem("A.Movie.2004.ISO","A.Movie.2004.ISO",
                "", "", false, 9999);
        check(recovery.iso(changed).isEmpty(), "changed ISO size cannot reuse a stale manifest");
        check(!PosterLibrary.visibleStream("Feature", android.net.Uri.parse("https://local/BdMv/STREAM/00001.m2ts"))
                && !PosterLibrary.visibleStream("Feature", android.net.Uri.parse("https://local/film.ISO"))
                && PosterLibrary.visibleStream("Feature", android.net.Uri.parse("https://local/00001.mts")),
                "saved streams distinguish exposed disc parts from standalone transport streams");
        PosterLibrary.removeFolder(context, root);
        try {
            PosterLibrary.playIntent(context, selected, true);
            throw new AssertionError("removed disc was still launchable");
        } catch (IOException expected) { /* The wall selection was stale after removal. */ }
        String rawId = "/storage/ABCD-1234/Archive/Rip/BDMV";
        String grantId = "saf:content://com.android.externalstorage.documents/tree/ABCD-1234%3AArchive/"
                + "document/ABCD-1234%3AArchive%2FRip%2FBDMV";
        PosterLibrary.Folder raw = new PosterLibrary.Folder("local","local",rawId,"BDMV");
        PosterLibrary.Folder grant = new PosterLibrary.Folder("local","local",grantId,"BDMV");
        List<PosterLibrary.Item> rawDisc = PosterLibraryScanner.collect(raw,"",noListing,valid,()->{},(f,v)->{});
        List<PosterLibrary.Item> grantedDisc = PosterLibraryScanner.collect(grant,"",noListing,valid,()->{},(f,v)->{});
        publish(context, raw, rawDisc);
        check(feature.equals(PosterLibrary.discManifest(context,"local",grantId)), "original SAF id resolves an indexed physical disc");
        publish(context, grant, grantedDisc);
        int physicalCopies = 0;
        for (PosterLibrary.Item item : PosterLibrary.videos(context)) if (rawId.equals(item.playId)) physicalCopies++;
        check(physicalCopies == 1 && grantedDisc.get(0).key.equals(rawDisc.get(0).key)
                && !grantedDisc.get(0).storageKey.equals(rawDisc.get(0).storageKey), "SAF and MediaStore have one edition with independent source ownership");
        org.json.JSONObject old = new org.json.JSONObject().put("drive","local").put("fileId",grantId)
                .put("uri",DiscPlayback.uri("local",grantId).toString()).put("position",7100);
        check(PosterLibrary.discHistory(Collections.singletonList(old),"local",rawId,rawId,"Rip")==old,
                "resume an older SAF id after the physical source takes over");
        PosterLibrary.removeFolder(context, raw);
        check(feature.equals(PosterLibrary.discManifest(context,"local",rawId))
                && rawId.equals(PosterLibrary.indexedDiscIntent(context,"local",grantId,0).getStringExtra("fileId")),
                "history and directory lookup survive removal of a duplicate access path");
        PosterLibrary.removeFolder(context, grant);
        System.out.println("PASS disc scan, direct roots, ISO validation, persisted play, separate editions and retry");
    }
}

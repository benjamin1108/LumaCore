package dev.luma.tv;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

/** A metadata correction changes a poster identity while leaving every playable copy addressable. */
public final class PosterWallTitleChecks {
    private static void check(boolean value, String description) {
        if (!value) throw new AssertionError(description);
    }

    private static PosterLibrary.Item item(String mode, String id, String name) {
        MediaTitleParser.Info parsed = MediaTitleParser.parse(name);
        PosterLibrary.Folder folder = new PosterLibrary.Folder(mode, "fixture", "folder", "movies");
        FolderMediaHelper.SiblingItem file = new FolderMediaHelper.SiblingItem(id, name, "", "", false, 100);
        return new PosterLibrary.Item(folder, file, parsed, parsed.cleanTitle, parsed.year);
    }

    private static PosterWallTitle forFile(List<PosterWallTitle> titles, PosterLibrary.Item item) {
        for (PosterWallTitle title : titles) if (title.aliasFor(item.key) != null) return title;
        throw new AssertionError("Missing file " + item.name);
    }

    private static void checkLaunch() throws Exception {
        JSONObject older = new JSONObject().put("position", 420000).put("duration", 650000)
                .put("title", "Show.S01E01.mkv").put("uri", "file:///earlier");
        JSONObject latest = new JSONObject().put("position", 10000).put("duration", 660000)
                .put("title", "Show.S01E02.mkv").put("uri", "file:///latest");
        List<JSONObject> rows = Arrays.asList(latest, older);
        check(RecentPlay.atLaunch(Collections.emptyList()) == null, "first launch goes to posters");
        check(RecentPlay.atLaunch(rows) == latest, "resume exactly the latest file and episode");
        check(!new RecentPlay(latest, null, null).episode.isEmpty(), "episode visible before metadata");
        latest.put("position", 656000);
        check(RecentPlay.atLaunch(rows) == latest, "use the same completion boundary as playback");
        latest.put("position", 656001);
        check(RecentPlay.atLaunch(rows) == null, "finished episode never promotes an older unfinished one");
        latest.put("position", 9999);
        check(RecentPlay.atLaunch(rows) == null, "accidental open never promotes an earlier film");
        latest.put("position", 41000).put("duration", 0);
        check(RecentPlay.atLaunch(rows) == null, "unknown duration is not a continuation prompt");
        latest.put("duration", 660000).remove("uri");
        check(RecentPlay.atLaunch(rows) == null, "malformed newest record never scans backward");
        check(PosterGrid.next(7, 10, 1, 3, 4) == 9 && PosterGrid.next(9, 10, -1, 3, 4) == 7,
                "four-column history restores its column after a short last row");
        System.out.println("PASS latest playback only, completed episode, history navigation");
    }

    static void run() throws Exception {
        checkLaunch();
        PosterLibrary.Item earth = item(CoreBridge.DRIVE_LOCAL, "earth", "流浪地球2.2023.2160p.mkv");
        PosterWallTitle movie = PosterWallTitle.group(Collections.singletonList(earth), Collections.emptyList()).get(0);
        for (String query : new String[]{"LLDQ2", "流浪dq2", "地球", "ｌｌ地球"})
            check(new TitleSearch(query).rank(movie) < TitleSearch.NONE, "packaged library search " + query);
        check(new TitleSearch("cqsl").rank("重庆森林") < TitleSearch.NONE, "polyphonic initials on Android");
        System.out.println("PASS packaged search dictionary, title text and mixed Chinese initials");
        for (int count : new int[]{1, 9, 10, 17, 18, 260, 261, 270}) {
            for (int column = 0; column < Math.min(count, PosterGrid.COLUMNS); column++) {
                int position = column;
                for (int step = 0; step < 60; step++) {
                    int next = PosterGrid.next(position, count, 1, column);
                    check(next >= position && next < count, "continuous down never reverses or escapes");
                    position = next;
                }
                check(position / PosterGrid.COLUMNS == (count - 1) / PosterGrid.COLUMNS, "reaches final row");
                while (position >= PosterGrid.COLUMNS) {
                    position = PosterGrid.next(position, count, -1, column);
                    check(position % PosterGrid.COLUMNS == column, "up from a short row restores the preferred column");
                }
                check(PosterGrid.next(position, count, -1, column) == -1, "up from the first row reaches filters");
            }
        }
        check(PosterWallTitle.group(Arrays.asList(item(CoreBridge.DRIVE_XUNLEI, "alpha", "video.mkv"),
                item(CoreBridge.DRIVE_XUNLEI, "beta", "video.mkv")), Collections.emptyList()).size() == 2,
                "each undated placeholder can acquire its own match from subtitle evidence");
        PosterLibrary.Item dune = item(CoreBridge.DRIVE_XUNLEI, "one", "Dune.2021.mkv");
        PosterLibrary.Item shaQiu = item(CoreBridge.DRIVE_QUARK, "two", "沙丘.2021.2160p.mkv");
        PosterLibrary.Item dub = item(CoreBridge.DRIVE_STREAM, "stream", "Dune.2021.1080p.mkv");
        PosterLibrary.Item remake = item(CoreBridge.DRIVE_LOCAL, "old", "Dune.1984.mkv");
        PosterLibrary.Item tv = item(CoreBridge.DRIVE_LOCAL, "tv", "Dune.S01E01.mkv");
        JSONObject watched = new JSONObject().put("drive", shaQiu.mode).put("fileId", shaQiu.id)
                .put("title", shaQiu.name).put("updatedAt", 500).put("position", 15);
        List<PosterWallTitle> aliases = PosterWallTitle.group(Arrays.asList(dune, shaQiu, dub, remake, tv, shaQiu),
                Collections.singletonList(watched));
        check(aliases.size() == 4, "editions, remakes and media types group separately");
        PosterWallTitle english = forFile(aliases, dune);
        PosterWallTitle chinese = forFile(aliases, shaQiu);
        english.meta = new JSONObject().put("tmdbId", 11);
        chinese.meta = new JSONObject().put("tmdbId", 11).put("poster", "https://fixture.invalid/poster.jpg");
        forFile(aliases, tv).meta = new JSONObject().put("tmdbId", 11);
        forFile(aliases, remake).meta = new JSONObject().put("tmdbId", 12);
        List<PosterWallTitle> merged = PosterWallTitle.canonical(aliases);
        check(merged.size() == 3, "one poster per TMDB type and id");
        PosterWallTitle poster = forFile(merged, shaQiu);
        check(poster.key.equals("tmdb/movie/11") && poster.files.size() == 3 && poster.preferred == shaQiu,
                "all playable copies preserved, continue watching follows the right version");
        check(poster.ownsQuery(chinese.key) && poster.ownsQuery(english.key) && poster.aliasFor(dub.key) == english
                && poster.aliasFor(shaQiu.key) == chinese && poster.aliasFor(tv.key) == null, "correction routes to alias");
        check(poster.queryNames().size() == 2 && poster.sources().contains("夸克") && poster.sources().contains("迅雷")
                && poster.sources().contains("网络流") && poster.editions().equals("3 个版本"), "aliases and source labels");
        check(forFile(merged, tv).key.equals("tmdb/tv/11") && forFile(merged, remake) != poster,
                "movie and show IDs are independent");
        String key = poster.key;
        chinese.meta = new JSONObject().put("tmdbId", 22);
        List<PosterWallTitle> corrected = PosterWallTitle.canonical(aliases);
        check(corrected.size() == 4 && forFile(corrected, dune).key.equals(key)
                && forFile(corrected, dune).files.size() == 2 && forFile(corrected, shaQiu).files.size() == 1,
                "single alias correction splits display without moving the other files");
        chinese.meta = null;
        check(forFile(PosterWallTitle.canonical(aliases), shaQiu).aliasFor(shaQiu.key) == chinese,
                "unmatched alias recovers original lookup identity");
        quality();
        punctuation();
        crossTypeIdentity();
        System.out.println("PASS canonical poster identity, remakes, cross-source editions and correction isolation");
    }

    private static void crossTypeIdentity() throws Exception {
        PosterLibrary.Item miniseries = item("local", "complete", "It.1990.BluRay.mkv");
        PosterLibrary.Item episode = item("local", "ep", "It.1990.S01E01.mkv");
        PosterLibrary.Item movie = item("local", "feature", "Other.2019.mkv");
        List<PosterWallTitle> aliases = PosterWallTitle.group(Arrays.asList(miniseries, episode, movie),
                Collections.emptyList());
        forFile(aliases, miniseries).meta = new JSONObject().put("tmdbId", 42).put("mediaType", "tv");
        forFile(aliases, episode).meta = new JSONObject().put("tmdbId", 42).put("mediaType", "tv");
        forFile(aliases, movie).meta = new JSONObject().put("tmdbId", 42).put("mediaType", "movie");
        List<PosterWallTitle> tiles = PosterWallTitle.canonical(aliases);
        PosterWallTitle tv = forFile(tiles, miniseries);
        check(tiles.size() == 2 && tv.series && tv.files.size() == 2 && tv.key.equals("tmdb/tv/42")
                && tv != forFile(tiles, movie), "verified TV namespace joins episodes and isolates equal-number movie IDs");
        check(tv.editions().equals("1 集 · 1 个未编号文件"), "an unnumbered TV file is not assigned a fictitious episode");
    }

    private static void punctuation() throws Exception {
        PosterLibrary.Item straight = item("local", "straight", "Ender's.Game.2013.mkv");
        PosterLibrary.Item curly = item("xunlei", "curly", "Ender’s-Game.2013.mkv");
        PosterLibrary.Item width = item("local", "width", "Ｅｎｄｅｒｓ　Ｇａｍｅ.2013.mkv");
        PosterLibrary.Item joined = item("local", "joined", "EndersGame.2013.mkv");
        PosterLibrary.Item earlier = item("local", "earlier", "Enders.Game.2001.mkv");
        PosterLibrary.Item undated = item("local", "undated", "Ender’s.Game.mkv");
        PosterLibrary.Item bare = item("local", "bare1", "01.mp4");
        PosterLibrary.Item otherBare = item("local", "bare2", "01.mp4");
        PosterLibrary.Item copyNumber = item("local", "copy-a", "(2).mp4");
        PosterLibrary.Item otherCopy = item("xunlei", "copy-b", "(2).mp4");
        List<PosterWallTitle> raw = PosterWallTitle.group(Arrays.asList(straight, curly, width, joined, earlier, undated,
                bare, otherBare, copyNumber, otherCopy), Collections.emptyList());
        List<PosterWallTitle> gallery = PosterWallTitle.canonical(raw);
        PosterWallTitle movie = forFile(gallery, straight);
        check(movie.files.size() == 3 && movie.aliasFor(curly.key) == forFile(raw, curly)
                && movie.aliasFor(joined.key) == null && movie.aliasFor(earlier.key) == null
                && movie.aliasFor(undated.key) == null, "same-year punctuation and width normalization preserves word boundaries");
        check(forFile(gallery, bare) != forFile(gallery, otherBare), "bare filenames are independent until identified");
        check(forFile(gallery, copyNumber) != forFile(gallery, otherCopy) && !raw.get(0).key.startsWith("file/"),
                "copy counters alone neither identify a film nor outrank named works");
        forFile(raw, straight).meta = new JSONObject().put("tmdbId", 71);
        forFile(raw, curly).meta = new JSONObject().put("tmdbId", 72);
        gallery = PosterWallTitle.canonical(raw);
        check(forFile(gallery, straight).files.size() == 1 && forFile(gallery, curly).files.size() == 1
                && forFile(gallery, width).files.size() == 1, "conflicting verified IDs block fuzzy fallback");
    }

    private static void quality() throws Exception {
        PosterLibrary.Item hd = item(CoreBridge.DRIVE_QUARK, "1080", "Film.2020.1080p.REMUX.mkv");
        PosterLibrary.Item uhd = item(CoreBridge.DRIVE_LOCAL, "4k-web", "Film.2020.2160p.WEB-DL.mkv");
        PosterLibrary.Item hdr = item(CoreBridge.DRIVE_XUNLEI, "hdr", "Film.2020.2160p.REMUX.HDR.mkv");
        PosterLibrary.Item cinema = item(CoreBridge.DRIVE_XUNLEI, "dv", "Film.2020.2160p.REMUX.DV.Atmos.mkv");
        List<PosterLibrary.Item> variants = Arrays.asList(uhd, cinema, hd, hdr);
        PosterWallTitle movie = PosterWallTitle.group(variants, Collections.emptyList()).get(0);
        check(movie.preferred == cinema && movie.files.equals(Arrays.asList(cinema, hdr, uhd, hd)),
                "quality order across movie copies");
        JSONObject watched = new JSONObject().put("drive", hd.mode).put("fileId", hd.id).put("updatedAt", 42);
        check(PosterWallTitle.group(variants, Collections.singletonList(watched)).get(0).preferred == hd,
                "last watched version wins over quality default");
        PosterLibrary.Item first = item(CoreBridge.DRIVE_LOCAL, "a", "TV.S01E01.1080p.mkv");
        PosterLibrary.Item same = item(CoreBridge.DRIVE_LOCAL, "b", "TV.S01E01.1080p.mkv");
        PosterLibrary.Item next = item(CoreBridge.DRIVE_LOCAL, "c", "TV.S01E02.2160p.REMUX.mkv");
        List<PosterLibrary.Item> episodes = Arrays.asList(next, same, first);
        PosterWallTitle tv = PosterWallTitle.group(episodes, Collections.emptyList()).get(0);
        check(tv.files.equals(Arrays.asList(first, same, next)) && tv.preferred == first,
                "identical scores use stable file identities and later episodes keep their order");
        Collections.reverse(episodes);
        check(PosterWallTitle.group(episodes, Collections.emptyList()).get(0).preferred == first,
                "deterministic across listings");
    }
}

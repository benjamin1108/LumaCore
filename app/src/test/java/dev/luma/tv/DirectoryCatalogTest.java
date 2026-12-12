package dev.luma.tv;

import static org.junit.Assert.*;
import org.junit.Test;

public class DirectoryCatalogTest {
    private final DirectoryCatalog catalog = new DirectoryCatalog(CoreBridge.DRIVE_XUNLEI, "mine");
    private final DirectoryCatalog.Film early = film("1984");
    private final DirectoryCatalog.Film late = film("2021");

    private static DirectoryCatalog.Film film(String year) {
        return new DirectoryCatalog.Film("同名", year, "简介", "poster/" + year, "still/" + year, "");
    }

    private static PosterLibrary.Item video(String drive, String scope, String folder, String path,
                                             String space, String id, String name, String uri) {
        String directory = path.substring(path.lastIndexOf('/') + 1);
        PosterLibrary.Folder parent = new PosterLibrary.Folder(drive, scope, folder, directory, "", false, path);
        FolderMediaHelper.SiblingItem file = new FolderMediaHelper.SiblingItem(id, name, space, uri, false, 120);
        MediaTitleParser.Info info = MediaTitleParser.parse(name);
        return new PosterLibrary.Item(parent, file, info, info.cleanTitle, info.year);
    }

    private static PosterLibrary.Item item(String folder, String path, String id, String name) {
        return video(CoreBridge.DRIVE_XUNLEI, "mine", folder, path, "s", id, name, "");
    }

    @Test public void exactAccountSpaceIdAndEditionOnly() {
        catalog.add(item("dir", "Movies", "1", "film.mkv"), early);
        catalog.add(item("dir", "Movies", "2", "film.mkv"), late);
        catalog.add(video(CoreBridge.DRIVE_QUARK, "mine", "dir", "Movies", "s", "1", "film.mkv", ""), late);
        catalog.add(video(CoreBridge.DRIVE_XUNLEI, "other", "dir", "Movies", "s", "1", "film.mkv", ""), late);
        assertSame(early, catalog.file("s", "1", "", "film.mkv", 120));
        assertSame(late, catalog.file("s", "2", "", "film.mkv", 120));
        assertNull(catalog.file("other", "1", "", "film.mkv", 120));
        assertNull(catalog.file("s", "3", "", "film.mkv", 120));
        assertNull(catalog.file("s", "1", "", "film.mkv", 200));
        assertNull(catalog.file("s", "1", "", "renamed.mkv", 120));
        assertNull(catalog.folder("s", "dir", "Movies"));
    }

    @Test public void unknownAndNestedFilesVetoFolderArt() {
        catalog.add(item("a", "Root/Movies", "1", "film.mkv"), early);
        assertSame(early, catalog.folder("s", "a", "Movies"));
        assertNull(catalog.folder("s", "b", "Movies"));
        assertNull(catalog.folder("s", "a", "Changed"));
        catalog.add(item("b", "Root/Movies/More", "2", "film.mkv"), late);
        assertNull(catalog.folder("s", "a", "Movies"));
        assertSame(late, catalog.folder("s", "b", "More"));
        catalog.add(item("b", "Root/Movies/More", "3", "unknown.mkv"), null);
        assertNull(catalog.folder("s", "b", "More"));
        assertNull(catalog.folder("s", "a", "Movies"));
    }

    @Test public void episodesShareArtButKeepFileSpecificBadges() {
        catalog.add(item("tv", "Shows/Season 1", "a", "Example.S01E01.mp4"), late);
        catalog.add(item("tv", "Shows/Season 1", "b", "Example.S01E02.mp4"), late);
        assertSame(late, catalog.folder("s", "tv", "Season 1"));
        assertEquals("S01E01", catalog.episode("s", "a", ""));
        assertEquals("S01E02", catalog.episode("s", "b", ""));
    }

    @Test public void localFileUsesItsUri() {
        DirectoryCatalog local = new DirectoryCatalog(CoreBridge.DRIVE_LOCAL, "local");
        local.add(video(CoreBridge.DRIVE_LOCAL, "local", "local-dir", "Movies", "", "1", "movie.mp4",
                "file:///disk/movie.mp4"), late);
        assertSame(late, local.file("", "1", "file:///disk/movie.mp4", "movie.mp4", 120));
        assertNull(local.file("", "1", "file:///other/movie.mp4", "movie.mp4", 120));
    }
}

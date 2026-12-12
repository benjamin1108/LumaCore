package dev.luma.tv;

import android.content.Context;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A read-only projection of the library for one drive account. Built once off the UI thread. */
final class DirectoryCatalog {
    static final class Film {
        final String title, facts, synopsis, poster, backdrop, original;

        Film(String title, String facts, String synopsis, String poster, String backdrop, String original) {
            this.title = title;
            this.facts = facts;
            this.synopsis = synopsis;
            this.poster = poster;
            this.backdrop = backdrop;
            this.original = original;
        }
    }

    private static final class Edition {
        final Film film;
        final String name, episode;
        final long size;

        Edition(Film film, PosterLibrary.Item file) {
            this.film = film;
            name = file.name;
            size = file.size;
            episode = file.parsed.episodeBadge;
        }
    }

    final String mode, scope;
    private final Map<String, Edition> files = new HashMap<>();
    private final Map<String, String> folderPaths = new HashMap<>();
    private final Map<String, Film> folders = new HashMap<>();

    DirectoryCatalog(String mode, String scope) {
        this.mode = mode;
        this.scope = scope;
    }

    static DirectoryCatalog read(Context context, String mode, String scope) throws IOException {
        DirectoryCatalog catalog = new DirectoryCatalog(mode, scope);
        if (scope.isEmpty()) return catalog;
        // The file-scoped metadata key includes all editions, even those on other drives.
        // Apply manual corrections and merge aliases exactly as the library does, then filter.
        List<PosterWallTitle> groups = PosterWallTitle.group(PosterLibrary.videos(context), Collections.emptyList());
        new PosterMetadata(context, PosterMetadata.Config.load(context)).cachedForWall(groups);
        for (PosterWallTitle title : PosterWallTitle.canonical(groups)) {
            String cover = title.value("poster");
            Film film = title.meta == null ? null : new Film(title.name(), title.facts(), title.value("overview"),
                    cover.isEmpty() ? title.value("textlessPoster") : cover,
                    title.value("backdrop"), title.value("backdropOriginal"));
            for (PosterLibrary.Item file : title.files) catalog.add(file, film);
        }
        return catalog;
    }

    private static String fileKey(String space, String id, String uri) {
        return PosterLibrary.keyOf(space, uri.isEmpty() ? id : uri);
    }

    void add(PosterLibrary.Item file, Film film) {
        if (!mode.equals(file.mode) || !scope.equals(file.scope) || scope.isEmpty()) return;
        if (film != null) files.put(fileKey(file.space, file.id, file.directUri), new Edition(film, file));
        if (file.folderId.isEmpty() || file.folderPath.isEmpty()) return;
        // Only an actual indexed folder ID can establish a match. Ancestor paths can veto
        // that match if another edition in a nested directory belongs to a different film.
        String folder = PosterLibrary.keyOf(file.space, file.folderId, file.folderName);
        folderPaths.put(folder, file.folderPath);
        String path = file.folderPath;
        while (!path.isEmpty()) {
            String key = PosterLibrary.keyOf(file.space, path);
            if (!folders.containsKey(key)) folders.put(key, film);
            else if (folders.get(key) != film) folders.put(key, null);
            int slash = path.lastIndexOf('/');
            if (slash < 0) break;
            path = path.substring(0, slash);
        }
    }

    Film folder(String space, String id, String name) {
        String path = folderPaths.get(PosterLibrary.keyOf(space, id, name));
        return path == null ? null : folders.get(PosterLibrary.keyOf(space, path));
    }

    Film file(String space, String id, String uri, String name, long size) {
        Edition entry = files.get(fileKey(space, id, uri));
        if (entry == null || !entry.name.equals(name) || size > 0 && entry.size > 0 && entry.size != size) return null;
        return entry.film;
    }

    String episode(String space, String id, String uri) {
        Edition entry = files.get(fileKey(space, id, uri));
        return entry == null ? "" : entry.episode;
    }
}

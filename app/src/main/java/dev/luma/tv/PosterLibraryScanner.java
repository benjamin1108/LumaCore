package dev.luma.tv;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads folder pages in turns so the first nested videos appear even in widely paginated drives. */
final class PosterLibraryScanner {
    static final class Page {
        final List<FolderMediaHelper.SiblingItem> entries;
        final String nextCursor;
        final boolean hasMore;
        Page(List<FolderMediaHelper.SiblingItem> entries, String nextCursor, boolean hasMore) {
            this.entries = entries;
            this.nextCursor = nextCursor;
            this.hasMore = hasMore;
        }
    }
    interface Reader { Page read(String folderId, String cursor, int page) throws Exception; }
    interface DiscProbe {
        String folder(String bdmvId) throws Exception;
        String iso(FolderMediaHelper.SiblingItem image) throws Exception;
    }
    interface Progress { void update(int folders, int videos); }
    interface Batch { void accept(List<PosterLibrary.Item> files); }

    private static final Pattern SEASON_DIR = Pattern.compile(
            "(?iu)^(?:season[ ._-]*\\d+|s\\d+|第[\\d一二三四五六七八九十百零〇两]+季|specials)$");
    private static final Pattern EPISODE_FIRST = Pattern.compile(
            "(?iu)^\\s*(?:s\\d{1,2}[ ._-]*e\\d{1,3}|(?:e|ep|episode)\\s*\\d{1,3}|第\\s*\\d{1,4}\\s*[集话期章节回])(?:\\b|[ ._-]|$).*");
    private static final Pattern PACK = Pattern.compile(
            "(?i)(?:^|[. _\\[(\\-])(?:S(\\d{1,2})[. _-]*)?EP?(\\d{1,3})\\s*[-–~至]\\s*(?:EP?)?(\\d{1,3})(?=$|[. _\\])\\-])");
    private static final Pattern SEASON_NUMBER = Pattern.compile("(?i)^(?:S(?:eason)?[ ._-]*(\\d{1,2})|第\\s*(\\d{1,2})\\s*季)$");

    static String seriesHint(String folderName, String parentHint) {
        return SEASON_DIR.matcher(folderName.trim()).matches() ? parentHint : folderName;
    }

    private static final class Pending {
        final PosterLibrary.Folder folder;
        final PosterLibraryPath location;
        final String hint;
        final MediaTitleParser.Info folderTitle;
        final int season, firstEpisode, lastEpisode;
        long addedAt;
        String cursor = "";
        int pageNumber = 1, emptyPages = 0;
        Set<String> pageIds, cursors;
        final PosterClipFilter<PosterLibrary.Item> clips = new PosterClipFilter<>();
        Pending(PosterLibrary.Folder folder, String hint) {
            this.folder = folder;
            this.location = new PosterLibraryPath(folder.path);
            this.hint = hint;
            folderTitle = MediaTitleParser.parse(hint);
            Matcher pack = PACK.matcher(hint);
            Matcher seasonDir = SEASON_NUMBER.matcher(folder.name.trim());
            if (pack.find()) {
                season = pack.group(1) == null ? 1 : Integer.parseInt(pack.group(1));
                firstEpisode = Integer.parseInt(pack.group(2));
                lastEpisode = Integer.parseInt(pack.group(3));
            } else if (seasonDir.matches() && !hint.equals(folder.name) && !hint.isEmpty()) {
                season = Integer.parseInt(seasonDir.group(1) == null ? seasonDir.group(2) : seasonDir.group(1));
                firstEpisode = 1;
                lastEpisode = 999;
            } else {
                season = 0;
                firstEpisode = 1;
                lastEpisode = 0;
            }
        }
    }

    static MediaTitleParser.Info episodeInfo(MediaTitleParser.Info file, String title, String year,
                                             int season, int episode, MediaTitleParser.Info folderTitle) {
        if (episode < 1 || (file.episodeNumber == episode && file.seasonNumber == season)) return file;
        String badge = String.format(Locale.ROOT, "S%02dE%02d", season, episode);
        return new MediaTitleParser.Info(file.rawName, title, year, badge, season, episode, title + " " + badge,
                file.specs.isEmpty() ? folderTitle.specs : file.specs,
                file.releaseSuffix.isEmpty() ? folderTitle.releaseSuffix : file.releaseSuffix);
    }
    static List<PosterLibrary.Item> collect(PosterLibrary.Folder root, String rootHint, Reader reader,
                                            Runnable checkCancelled, Progress progress) throws Exception {
        return collect(root, rootHint, reader, null, checkCancelled, progress);
    }
    static List<PosterLibrary.Item> collect(PosterLibrary.Folder root, String rootHint, Reader reader,
                                            DiscProbe discs, Runnable checkCancelled, Progress progress) throws Exception {
        List<PosterLibrary.Item> files = new ArrayList<>();
        walk(root, rootHint, reader, discs, checkCancelled, progress, files::addAll);
        return files;
    }

    static void walk(PosterLibrary.Folder root, String rootHint, Reader reader, DiscProbe discs, Runnable checkCancelled,
                     Progress progress, Batch batch) throws Exception {
        ArrayDeque<Pending> pending = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        Pending first = new Pending(root, rootHint);
        if (!first.location.excluded) pending.add(first);
        visited.add(root.id);
        int videos = 0;
        int directories = 0;
        while (!pending.isEmpty()) {
            checkCancelled.run();
            Pending current = pending.removeFirst();
            PosterLibrary.Folder folder = current.folder;
            if (current.pageNumber == 1) directories++;
            if (!current.location.bdmv.isEmpty()) {
                if (current.location.discRoot && discs != null) {
                    String manifest = discs.folder(folder.id);
                    checkCancelled.run();
                    if (!manifest.isEmpty()) {
                        batch.accept(java.util.Collections.singletonList(discFolder(folder, current.location.bdmv, manifest, current.addedAt)));
                        videos++;
                    }
                }
                progress.update(directories, videos);
                continue;
            }
            MediaTitleParser.Info folderTitle = current.folderTitle;
            Page page = reader.read(folder.id, current.cursor, current.pageNumber++);
            if (current.pageIds == null) current.pageIds = new HashSet<>();
            List<PosterLibrary.Item> files = new ArrayList<>();
            boolean added = false;
            for (FolderMediaHelper.SiblingItem file : page.entries) {
                checkCancelled.run();
                if (!current.pageIds.add(file.id)) continue;
                added = true;
                if (PosterLibraryPath.localArtifact(root.mode, file.name, file.directory ? 0 : file.size)) {
                    if (!file.directory) {
                        String parent = PosterDirectories.LOCAL_MEDIASTORE_ALL.equals(folder.id) ? file.scanParent : folder.path;
                        current.clips.defer(parent, parent, false, file.name, null);
                    }
                    continue;
                }
                if (file.directory) {
                    String hint = seriesHint(file.name, current.hint);
                    String path = PosterLibraryPath.append(folder.path, file.name);
                    if (PosterDirectories.LOCAL_MEDIASTORE_ALL.equals(folder.id) && file.id.startsWith("/")) path = file.id;
                    Pending child = new Pending(new PosterLibrary.Folder(root.mode, root.scope, file.id, file.name, hint, false, path), hint);
                    child.addedAt = child.location.discRoot && current.addedAt > 0 ? current.addedAt : file.addedAt;
                    if (!child.location.excluded && visited.add(file.id)) pending.add(child);
                } else {
                    boolean video = FolderMediaHelper.isVideoFilename(file.name);
                    if (!video && !FolderMediaHelper.isSubtitleFilename(file.name)) continue;
                    int numeric = video ? FolderMediaHelper.numericBasename(file.name) : -1;
                    boolean inferred = numeric >= current.firstEpisode && numeric <= current.lastEpisode
                            && !folderTitle.cleanTitle.isEmpty();
                    if (!current.location.accepts(file.name, inferred)) continue;
                    String manifest = "";
                    if (PosterLibraryPath.iso(file.name)) {
                        manifest = discs == null ? "" : discs.iso(file);
                        checkCancelled.run();
                        if (manifest.isEmpty()) continue;
                    }
                    MediaTitleParser.Info info = MediaTitleParser.parse(file.name);
                    if (inferred) {
                        info = episodeInfo(info, folderTitle.cleanTitle, folderTitle.year,
                                current.season, numeric, folderTitle);
                    }
                    boolean useHint = !folderTitle.cleanTitle.isEmpty() && !info.episodeBadge.isEmpty()
                            && EPISODE_FIRST.matcher(info.cleanTitle).matches();
                    PosterLibrary.Folder owner = folder;
                    if (!file.scanParent.isEmpty()) owner = new PosterLibrary.Folder(folder.mode, folder.scope,
                            folder.id, folder.name, folder.hint, folder.automatic, file.scanParent);
                    PosterLibrary.Item indexed = new PosterLibrary.Item(owner, file, info,
                            useHint ? folderTitle.cleanTitle : info.cleanTitle,
                            useHint && info.year.isEmpty() ? folderTitle.year : info.year, manifest);
                    String siblings = PosterDirectories.LOCAL_MEDIASTORE_ALL.equals(folder.id) ? file.scanParent : folder.path;
                    if (video && current.clips.defer(siblings, owner.path, inferred || !info.episodeBadge.isEmpty(),
                            file.name, indexed)) continue;
                    if (video) videos++;
                    if (video && (CoreBridge.DRIVE_XUNLEI.equals(root.mode) || CoreBridge.DRIVE_QUARK.equals(root.mode))) {
                        PosterPreview.remember(indexed, file.thumbnail);
                    }
                    files.add(indexed);
                    if (files.size() == 160) {
                        batch.accept(files);
                        files = new ArrayList<>();
                    }
                }
            }
            if (!page.hasMore) {
                List<PosterLibrary.Item> remaining = current.clips.retained();
                videos += remaining.size();
                files.addAll(remaining);
            }
            if (!files.isEmpty()) batch.accept(files);
            progress.update(directories, videos);
            if (!page.hasMore) continue;
            current.cursor = page.nextCursor;
            if (current.cursors == null) current.cursors = new HashSet<>();
            current.emptyPages = page.entries.isEmpty() ? current.emptyPages + 1 : 0;
            if ((!current.cursor.isEmpty() && !current.cursors.add(current.cursor))
                    || (!added && !page.entries.isEmpty()) || current.emptyPages > 10) {
                throw new IOException("网盘目录分页重复，请稍后重新扫描");
            }
            pending.addLast(current);
        }
        checkCancelled.run();
    }

    private static PosterLibrary.Item discFolder(PosterLibrary.Folder folder, String bdmv, String manifest, long addedAt) {
        int slash = bdmv.lastIndexOf('/');
        String parent = slash < 0 ? "" : bdmv.substring(0, slash);
        String name = parent.substring(parent.lastIndexOf('/') + 1);
        if (name.isEmpty()) name = "蓝光原盘";
        // Providers append " (1)" to a copied release folder. Keep it in the edition label.
        String query = name.replaceFirst("\\s+[(（]\\d{1,3}[)）]$", "");
        MediaTitleParser.Info info = MediaTitleParser.parse(query);
        PosterLibrary.Folder owner = new PosterLibrary.Folder(folder.mode, folder.scope, folder.id, name, "", false,
                parent.isEmpty() ? name : parent);
        FolderMediaHelper.SiblingItem entry = new FolderMediaHelper.SiblingItem(folder.id, name, "", "", false, 0,
                "", "", addedAt);
        return new PosterLibrary.Item(owner, entry, info, info.cleanTitle, info.year, manifest);
    }
    private PosterLibraryScanner() {}
}

package dev.luma.tv;

import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.text.TextUtils;
import dev.luma.tv.drive.QuarkDrive;
import dev.luma.tv.drive.XunleiAuth;
import dev.luma.tv.drive.XunleiCatalog;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Shared folder reader for the directory browser and the automatic indexer. */
final class PosterDirectories {
    static final String LOCAL_ROOT_HUB = "__ROOT_HUB__";
    static final String LOCAL_MEDIASTORE_ALL = "__MEDIASTORE_ALL__";
    static final String LOCAL_ADD_SAF = "__ADD_SAF__";
    static final String SAF_PREFIX = "saf:";

    private final Context context;
    private final String mode;

    PosterDirectories(Context context, String mode) {
        this.context = context.getApplicationContext();
        this.mode = mode;
    }

    /** Read a single directory completely so a later cloud page can supply the newest or first-named entry. */
    static List<FolderMediaHelper.SiblingItem> listing(String folderId, PosterLibraryScanner.Reader reader,
                                                       CancellationSignal cancel) throws Exception {
        List<FolderMediaHelper.SiblingItem> result = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>(), cursors = new java.util.HashSet<>();
        String cursor = "";
        int emptyPages = 0;
        for (int pageNumber = 1; ; pageNumber++) {
            cancel.throwIfCanceled();
            PosterLibraryScanner.Page page = reader.read(folderId, cursor, pageNumber);
            cancel.throwIfCanceled();
            int before = result.size();
            for (FolderMediaHelper.SiblingItem file : page.entries) {
                if (seen.add(PosterLibrary.keyOf(file.space, file.id))) result.add(file);
            }
            if (!page.hasMore) return result;
            emptyPages = page.entries.isEmpty() ? emptyPages + 1 : 0;
            cursor = page.nextCursor;
            if ((!cursor.isEmpty() && !cursors.add(cursor)) || (!page.entries.isEmpty() && before == result.size())
                    || emptyPages > 10) throw new IOException("网盘目录分页重复，请刷新目录");
        }
    }

    PosterLibraryScanner.Page read(String folderId, String cursor, int pageNumber,
                                                       CancellationSignal scan) throws Exception {
        List<FolderMediaHelper.SiblingItem> out = new ArrayList<>();
        if (CoreBridge.DRIVE_XUNLEI.equals(mode)) {
            XunleiCatalog catalog = XunleiAuth.restoreCatalog(context);
            if (catalog == null) throw new XunleiUnauthedException("迅雷云盘未登录");
            XunleiCatalog.Page p = catalog.list(folderId, cursor);
            for (XunleiCatalog.Entry e : p.entries) {
                out.add(new FolderMediaHelper.SiblingItem(e.id, e.name, e.space, "", e.directory, e.size, e.thumbnail, "", e.addedAt));
            }
            return new PosterLibraryScanner.Page(out, p.nextCursor, !TextUtils.isEmpty(p.nextCursor));
        }

        if (CoreBridge.DRIVE_QUARK.equals(mode)) {
            QuarkDrive.Page p = QuarkDrive.list(context, folderId, pageNumber);
            if (scan != null && p.incomplete) throw new IOException("夸克目录分页不完整，请稍后重试");
            for (QuarkDrive.Entry e : p.entries) {
                out.add(new FolderMediaHelper.SiblingItem(e.id, e.name, "", "", e.directory, e.size, e.thumbnail, "", e.addedAt));
            }
            return new PosterLibraryScanner.Page(out, "", p.hasMore);
        }

        // MODE_LOCAL
        List<FolderMediaHelper.SiblingItem> local = listLocalDirectory(folderId, scan);
        if (scan == null) {
            // Directory browsing bypasses PosterLibraryScanner.
            for (FolderMediaHelper.SiblingItem row : local) {
                if (!PosterLibraryPath.localArtifact(mode, row.name, row.directory ? 0 : row.size)) out.add(row);
            }
            return new PosterLibraryScanner.Page(out, "", false);
        }
        return new PosterLibraryScanner.Page(local, "", false);
    }

    private List<FolderMediaHelper.SiblingItem> listLocalDirectory(String folderId, CancellationSignal scan) throws IOException {
        List<FolderMediaHelper.SiblingItem> out = new ArrayList<>();
        if (LOCAL_ROOT_HUB.equals(folderId)) {
            out.add(new FolderMediaHelper.SiblingItem(LOCAL_MEDIASTORE_ALL, "本机全部视频合集（自动扫描）", "", "", true, 0L));
            File ext = Environment.getExternalStorageDirectory();
            if (ext != null && ext.exists()) {
                out.add(new FolderMediaHelper.SiblingItem(ext.getAbsolutePath(), "内部存储 · " + ext.getAbsolutePath(), "", "", true, 0L));
            }
            // Detect USB / OTG / external volumes
            File storageRoot = new File("/storage");
            File[] vols = storageRoot.listFiles();
            if (vols != null) {
                for (File v : vols) {
                    String n = v.getName();
                    if ("emulated".equals(n) || "self".equals(n)) continue;
                    if (v.isDirectory() && v.canRead()) {
                        out.add(new FolderMediaHelper.SiblingItem(v.getAbsolutePath(), "USB 外置存储 · " + n, "", "", true, 0L));
                    }
                }
            }
            for (CinemaPrefs.SavedEntry saf : CinemaPrefs.savedSafFolders(context)) {
                out.add(new FolderMediaHelper.SiblingItem(SAF_PREFIX + saf.uri, "授权目录 · " + saf.title, "", "", true,
                        0L, "", "", saf.addedAt));
            }
            out.add(new FolderMediaHelper.SiblingItem(LOCAL_ADD_SAF, "+ 添加本地 / USB / NAS 授权目录", "", "", false, 0L));
            return out;
        }

        if (LOCAL_MEDIASTORE_ALL.equals(folderId)) {
            List<String> columns = new ArrayList<>(java.util.Arrays.asList(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE,
                MediaStore.MediaColumns.DATA
            ));
            if (scan != null) {
                columns.add(MediaStore.Video.Media.BUCKET_DISPLAY_NAME);
                if (Build.VERSION.SDK_INT >= 29) {
                    columns.add(MediaStore.MediaColumns.RELATIVE_PATH);
                    columns.add(MediaStore.MediaColumns.VOLUME_NAME);
                }
            }
            columns.add(MediaStore.Video.Media.DATE_ADDED);
            java.util.Map<String, PosterLibraryPath> paths = new java.util.HashMap<>();
            java.util.Set<String> discs = new java.util.HashSet<>();
            try (Cursor cur = context.getContentResolver().query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    columns.toArray(new String[0]),
                    null,
                    null,
                    MediaStore.Video.Media.DATE_ADDED + " DESC", scan)) {
                if (cur == null) throw new IOException("无法读取系统视频库，请检查存储授权");
                int idCol = cur.getColumnIndexOrThrow(MediaStore.Video.Media._ID);
                int nameCol = cur.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME);
                int sizeCol = cur.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE);
                int addedCol = cur.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED);
                while (cur.moveToNext()) {
                    if (scan != null) scan.throwIfCanceled();
                    long id = cur.getLong(idCol);
                    String name = cur.getString(nameCol);
                    String raw = cur.getString(3);
                    String scanParent = "";
                    if (scan != null) {
                        String parent = raw != null && raw.startsWith("/") ? new File(raw).getParent() : null;
                        if (TextUtils.isEmpty(parent) && Build.VERSION.SDK_INT >= 29) parent = cur.getString(5);
                        if (!TextUtils.isEmpty(parent)) {
                            if (parent.startsWith("/")) scanParent = parent;
                            else if (Build.VERSION.SDK_INT >= 29 && !TextUtils.isEmpty(cur.getString(6))) {
                                scanParent = cur.getString(6) + "/" + parent;
                            }
                        }
                        if (TextUtils.isEmpty(parent)) parent = cur.getString(4);
                        if (parent == null) parent = "";
                        PosterLibraryPath path = paths.get(parent);
                        if (path == null) { path = new PosterLibraryPath(parent); paths.put(parent, path); }
                        if (!path.bdmv.isEmpty() && !path.excluded) {
                            mediaStoreDisc(path.bdmv, Build.VERSION.SDK_INT >= 29 ? cur.getString(6) : "", discs, out);
                            continue;
                        }
                        if (!path.accepts(name, false)) continue;
                    }
                    long sz = cur.getLong(sizeCol);
                    Uri uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
                    String sourceId = PosterLibraryPath.iso(name) && raw != null && raw.startsWith("/") ? raw : Long.toString(id);
                    out.add(new FolderMediaHelper.SiblingItem(sourceId, name, "", uri.toString(), false, sz, "", scanParent,
                            cur.getLong(addedCol) * 1000L));
                }
            }
            return out;
        }

        if (folderId.startsWith(SAF_PREFIX)) {
            return listSafDirectory(folderId.substring(SAF_PREFIX.length()), scan);
        }

        File dir = new File(folderId);
        if (scan != null && folderId.startsWith("/storage/")) {
            String state = Environment.getExternalStorageState(dir);
            if (!Environment.MEDIA_MOUNTED.equals(state) && !Environment.MEDIA_MOUNTED_READ_ONLY.equals(state)) {
                throw new IOException("存储卷已断开，请连接设备后重新扫描");
            }
        }
        File[] files = dir.listFiles();
        if (files == null) throw new IOException("无法读取目录，请确认存储设备已连接，并检查目录访问授权。");
        File canonicalDir = scan != null ? dir.getCanonicalFile() : null;
        for (File f : files) {
            if (scan != null) scan.throwIfCanceled();
            if (f.getName().startsWith(".")) continue;
            boolean isDir = f.isDirectory();
            String uri = isDir ? "" : Uri.fromFile(f).toString();
            if (scan != null && isDir) {
                File canonical = f.getCanonicalFile();
                if (!canonicalDir.equals(canonical.getParentFile()) || !canonical.getName().equals(f.getName())) continue;
                if ("Android".equals(dir.getName()) && ("data".equals(f.getName()) || "obb".equals(f.getName()))) continue;
            }
            out.add(new FolderMediaHelper.SiblingItem(f.getAbsolutePath(), f.getName(), "", uri, isDir,
                    isDir ? 0L : f.length(), "", "", fileTime(f)));
        }
        return out;
    }

    static void mediaStoreDisc(String path, String volume, java.util.Set<String> seen,
                               List<FolderMediaHelper.SiblingItem> entries) {
        File directory = new File(path);
        if (!directory.isAbsolute()) {
            File storage;
            if ("external_primary".equals(volume)) storage = Environment.getExternalStorageDirectory();
            else if (volume != null && volume.matches("(?i)[0-9a-f]{4}-[0-9a-f]{4}")) {
                storage = new File("/storage", volume.toUpperCase(java.util.Locale.ROOT));
            } else return;
            directory = new File(storage, path);
        }
        String id = directory.getAbsolutePath();
        if (seen.add(id) && directory.isDirectory() && directory.canRead()) {
            entries.add(new FolderMediaHelper.SiblingItem(id, "BDMV", "", "", true, 0, "", "", fileTime(directory)));
        }
    }

    private static long fileTime(File file) {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                long created = java.nio.file.Files.readAttributes(file.toPath(),
                        java.nio.file.attribute.BasicFileAttributes.class).creationTime().toMillis();
                if (created > 0) return created;
            } catch (IOException | UnsupportedOperationException ignored) { }
        }
        return file.lastModified();
    }

    /** Before v6 a MediaStore row did not retain its real directory. Resolve only ambiguous stamped names. */
    static String legacyMediaParent(Context context, String rawUri) {
        Uri uri = Uri.parse(rawUri);
        if (!"content".equals(uri.getScheme()) || !MediaStore.AUTHORITY.equals(uri.getAuthority())) return "";
        String[] columns = Build.VERSION.SDK_INT >= 29 ? new String[]{MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.VOLUME_NAME, MediaStore.MediaColumns.RELATIVE_PATH}
                : new String[]{MediaStore.MediaColumns.DATA};
        try (Cursor c = context.getContentResolver().query(uri, columns, null, null, null)) {
            if (c == null || !c.moveToFirst()) return "";
            String path = c.getString(0);
            if (path != null && path.startsWith("/")) {
                String parent = new File(path).getParent();
                return parent == null ? "" : parent;
            }
            if (columns.length > 1 && !TextUtils.isEmpty(c.getString(1)) && !TextUtils.isEmpty(c.getString(2))) {
                return c.getString(1) + "/" + c.getString(2);
            }
        } catch (RuntimeException unavailable) { /* Keep an unverified item until the next full scan. */ }
        return "";
    }

    private List<FolderMediaHelper.SiblingItem> listSafDirectory(String rawUri, CancellationSignal scan) throws IOException {
        List<FolderMediaHelper.SiblingItem> out = new ArrayList<>();
        Uri parsed = Uri.parse(rawUri);
        String docId = DocumentsContract.isDocumentUri(context, parsed)
                ? DocumentsContract.getDocumentId(parsed)
                : DocumentsContract.getTreeDocumentId(parsed);
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(parsed, docId);
        String[] proj = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        };
        try (Cursor c = context.getContentResolver().query(childrenUri, proj, null, null, null, scan)) {
            if (c == null) throw new IOException("无法读取授权目录，请确认设备已连接。");
            if (scan != null && (c.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING)
                    || !TextUtils.isEmpty(c.getExtras().getString(DocumentsContract.EXTRA_ERROR)))) {
                throw new IOException("存储提供方尚未返回完整目录，请稍后重新扫描");
            }
            while (c.moveToNext()) {
                if (scan != null) scan.throwIfCanceled();
                String childId = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                long size = c.isNull(3) ? 0L : c.getLong(3);
                if (TextUtils.isEmpty(name) || name.startsWith(".")) continue;
                boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                Uri docUri = DocumentsContract.buildDocumentUriUsingTree(parsed, childId);
                out.add(new FolderMediaHelper.SiblingItem(
                        isDir ? (SAF_PREFIX + docUri.toString()) : childId,
                        name,
                        "",
                        isDir ? "" : docUri.toString(),
                        isDir,
                        size, "", "", c.getLong(4)));
            }
        }
        if (scan != null && out.isEmpty()) {
            Uri directory = DocumentsContract.buildDocumentUriUsingTree(parsed, docId);
            try (Cursor c = context.getContentResolver().query(directory,
                    new String[]{DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null, scan)) {
                if (c == null || !c.moveToFirst() || !DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(0))) {
                    throw new IOException("授权目录不可用，请重新连接存储设备");
                }
            }
        }
        return out;
    }

    static final class XunleiUnauthedException extends java.io.IOException {
        XunleiUnauthedException(String msg) { super(msg); }
    }

}

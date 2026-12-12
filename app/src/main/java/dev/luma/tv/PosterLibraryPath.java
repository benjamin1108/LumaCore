package dev.luma.tv;

import android.net.Uri;
import android.provider.DocumentsContract;
import java.util.regex.Pattern;

/** Directory evidence used by the poster index, including flattened MediaStore and saved-stream entries. */
final class PosterLibraryPath {
    private static final String EXTERNAL = "com.android.externalstorage.documents";
    private static final Pattern REMOVABLE = Pattern.compile("(?i)[0-9a-f]{4}-[0-9a-f]{4}");
    private static final Pattern SEASON = Pattern.compile("(?iu)^(?:s(?:eason)?[ ._-]*\\d{1,2}|第[零〇一二三四五六七八九十百\\d]+季)$");
    final boolean excluded;
    final String bdmv;
    final boolean discRoot;
    private final boolean season;
    private final String ambiguous;

    PosterLibraryPath(String path) {
        String normalized = path.replace('\\', '/').replaceFirst("/+$", "");
        java.util.regex.Matcher disc = DISC.matcher(normalized);
        bdmv = disc.find() ? normalized.substring(0, disc.end()) : "";
        discRoot = !bdmv.isEmpty() && normalized.length() == bdmv.length();
        boolean skip = false, seasonFolder = false;
        String unsure = "", parent = "";
        for (String name : path.split("[/\\\\]+")) {
            if (name.isEmpty()) continue;
            if (PosterExtras.directory(name, parent)) { skip = true; break; }
            if (PosterExtras.ambiguousDirectory(name)) { unsure = name; seasonFolder = false; }
            if (SEASON.matcher(name.trim()).matches()) seasonFolder = true;
            parent = name;
        }
        excluded = skip;
        ambiguous = unsure;
        season = seasonFolder;
    }

    private static final Pattern DISC = Pattern.compile("(?i)(?:^|/)BDMV(?=/|$)");

    // Android providers may report missing sizes as zero. Never discard an unknown-size
    // video, a playlist, a subtitle or a virtual Blu-ray title based on its size alone.
    static boolean localArtifact(String mode, String name, long bytes) {
        return CoreBridge.DRIVE_LOCAL.equals(mode) && name != null
                && (name.startsWith("._") || (bytes > 0 && bytes <= 4096 && FolderMediaHelper.isVideoFilename(name)));
    }

    static boolean iso(String name) {
        return name != null && name.toLowerCase(java.util.Locale.ROOT).endsWith(".iso");
    }

    /** ExternalStorageProvider documents have a documented volume:relative-path identity. */
    static String physicalDisc(String id, String resource) {
        if (id.startsWith("/")) return id;
        String raw = id.startsWith(PosterDirectories.SAF_PREFIX) ? id.substring(PosterDirectories.SAF_PREFIX.length()) : resource;
        if (raw == null || !raw.startsWith("content:")) return "";
        Uri uri = Uri.parse(raw);
        if (!EXTERNAL.equals(uri.getAuthority())) return "";
        try {
            String doc = uri.getPathSegments().contains("document") ? DocumentsContract.getDocumentId(uri)
                    : DocumentsContract.getTreeDocumentId(uri);
            int separator = doc.indexOf(':');
            if (separator <= 0) return "";
            String volume = doc.substring(0, separator), relative = doc.substring(separator + 1);
            if (relative.isEmpty() || relative.startsWith("/") || relative.contains("//")
                    || ("/" + relative + "/").contains("/../") || ("/" + relative + "/").contains("/./")) return "";
            if ("primary".equalsIgnoreCase(volume)) return new java.io.File(
                    android.os.Environment.getExternalStorageDirectory(), relative).getPath();
            if (REMOVABLE.matcher(volume).matches()) return "/storage/" + volume.toUpperCase(java.util.Locale.ROOT) + "/" + relative;
        } catch (IllegalArgumentException ignored) { /* A provider-specific opaque document is kept distinct. */ }
        return "";
    }

    static String externalDiscKey(String mode, String physical) {
        if (physical.isEmpty()) return "";
        String primary = android.os.Environment.getExternalStorageDirectory().getPath() + "/";
        if (physical.startsWith(primary)) return PosterLibrary.keyOf(mode, EXTERNAL, "primary:" + physical.substring(primary.length()));
        if (!physical.startsWith("/storage/")) return "";
        int end = physical.indexOf('/', 9);
        if (end < 0) return "";
        String volume = physical.substring(9, end);
        return REMOVABLE.matcher(volume).matches() ? PosterLibrary.keyOf(mode, EXTERNAL,
                volume.toUpperCase(java.util.Locale.ROOT) + ":" + physical.substring(end + 1)) : "";
    }

    boolean accepts(String name, boolean knownEpisode) {
        return name != null && !PosterExtras.filename(name) && acceptsVideoName(name, knownEpisode);
    }

    boolean acceptsVideoName(String name, boolean knownEpisode) {
        if (excluded || !bdmv.isEmpty()) return false;
        if (ambiguous.isEmpty() || knownEpisode) return true;
        MediaTitleParser.Info parsed = MediaTitleParser.parse(name);
        if (!parsed.episodeBadge.isEmpty()) return true;
        if (season && (FolderMediaHelper.numericBasename(name) > 0 || FolderMediaHelper.isSubtitleFilename(name))) return true;
        // A film called "Extras" inside its own movie folder is a valid separate work.
        return parsed.cleanTitle.equalsIgnoreCase(ambiguous);
    }

    static String append(String parent, String name) {
        return parent == null || parent.isEmpty() ? name : parent + "/" + name;
    }

    static String folder(String mode, String id, String name) {
        if (!CoreBridge.DRIVE_LOCAL.equals(mode)) return name;
        if (id.startsWith("/")) return id;
        if (id.startsWith(PosterDirectories.SAF_PREFIX)) {
            Uri uri = Uri.parse(id.substring(PosterDirectories.SAF_PREFIX.length()));
            // Only Android's ExternalStorageProvider defines a volume:path document ID.
            if ("com.android.externalstorage.documents".equals(uri.getAuthority())) {
                try {
                    String doc = uri.getPathSegments().contains("document") ? DocumentsContract.getDocumentId(uri)
                            : DocumentsContract.getTreeDocumentId(uri);
                    return doc.substring(doc.indexOf(':') + 1);
                } catch (IllegalArgumentException ignored) { /* Use the provider's display name below. */ }
            }
        }
        return name;
    }
}

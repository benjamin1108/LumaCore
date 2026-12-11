package dev.luma.tv;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Read-only optical image. Files are described by byte extents in the original image. */
final class DiscImage {
    interface Reader {
        long size();
        byte[] read(long offset, int length) throws IOException;
    }
    enum Kind { BLURAY, DVD, INSTALLER, DATA, UNKNOWN }
    static final int BLOCK = 2048, MAX_READ = 1 << 20;

    static final class Extent {
        final long offset, length;
        Extent(long offset, long length) { this.offset = offset; this.length = length; }
    }
    static final class File {
        final long size;
        final List<Extent> extents;
        File(long size, List<Extent> extents) {
            this.size = size;
            this.extents = Collections.unmodifiableList(new ArrayList<>(extents));
        }
        static File contiguous(long start, long length) {
            return new File(length, Collections.singletonList(new Extent(start, length)));
        }
        List<Extent> slice(long start, long count) throws Invalid {
            if (start < 0 || count < 0 || start > size - count) throw new Invalid();
            List<Extent> found = new ArrayList<>();
            for (Extent extent : extents) {
                if (count == 0) break;
                if (start >= extent.length) { start -= extent.length; continue; }
                long take = Math.min(count, extent.length - start);
                found.add(new Extent(extent.offset + start, take));
                count -= take;
                start = 0;
            }
            if (count != 0) throw new Invalid();
            return found;
        }
    }
    static final class Invalid extends IOException {
        Invalid() { super("无效或不支持的光盘结构"); }
    }
    static class Node {
        final String name;
        final boolean directory;
        File data;
        Node(String name, boolean directory, File data) {
            this.name = name; this.directory = directory; this.data = data;
        }
    }
    abstract static class Fs {
        final DiscImage image;
        Node root;
        Fs(DiscImage image) { this.image = image; }
        abstract Map<String,Node> children(Node dir) throws IOException;
        File open(Node node) throws IOException { return node.data; }

        static void add(Map<String,Node> names, Node node) throws Invalid {
            if (node.name.isEmpty() || node.name.indexOf('/') >= 0 || node.name.indexOf('\\') >= 0
                    || node.name.indexOf(0) >= 0 || ".".equals(node.name) || "..".equals(node.name)) throw new Invalid();
            if (names.size() >= 8192 || names.put(node.name.toUpperCase(Locale.ROOT), node) != null) throw new Invalid();
        }
    }
    private final Reader source;
    private Fs fs;
    Kind kind = Kind.UNKNOWN;
    private boolean probing = true;
    private int calls, bytes;
    private final Map<Node,Map<String,Node>> directories = new LinkedHashMap<>();
    private DiscImage(Reader source) { this.source = source; }

    static DiscImage inspect(Reader source) throws IOException {
        DiscImage image = new DiscImage(source);
        if (source.size() <= 0) return image;
        Fs iso = null;
        Kind isoKind = Kind.UNKNOWN;
        try {
            iso = DiscIso9660.mount(image);
            isoKind = image.identify(iso);
        } catch (Invalid malformed) { iso = null; }
        if (isoKind != Kind.INSTALLER) {
            try {
                Fs udf = DiscUdf.mount(image);
                Kind udfKind = image.identify(udf);
                if (udf != null && (udfKind != Kind.DATA || isoKind == Kind.UNKNOWN || isoKind == Kind.DATA)) {
                    image.kind = udfKind;
                    image.probing = false;
                    return image;
                }
            } catch (Invalid malformed) { /* ISO/UDF bridges may still contain a valid ISO filesystem. */ }
        }
        image.fs = iso;
        image.kind = isoKind;
        image.directories.clear();
        image.probing = false;
        return image;
    }

    private Kind identify(Fs candidate) throws IOException {
        fs = candidate;
        directories.clear();
        if (candidate == null) return Kind.UNKNOWN;
        Map<String,Node> top = directory(fs.root);
        boolean windows = top.containsKey("SOURCES") && (top.containsKey("SETUP.EXE") || top.containsKey("BOOTMGR")
                || top.containsKey("EFI") || top.containsKey("BOOT"));
        boolean linux = (top.containsKey("CASPER") || top.containsKey("LIVE") || top.containsKey("ISOLINUX")
                || top.containsKey("INSTALL.AMD") || top.containsKey("ARCH") || top.containsKey("LIVEOS"))
                && (top.containsKey(".DISK") || top.containsKey("EFI") || top.containsKey("BOOT") || top.containsKey("ISOLINUX.CFG"));
        if (windows || linux) return Kind.INSTALLER;
        if (signature("BDMV/index.bdmv", "INDX", true)) {
            for (String name : list("BDMV/PLAYLIST")) {
                if (!name.matches("(?i)[0-9]{5}\\.mpls")) continue;
                File playlist = file("BDMV/PLAYLIST/" + name);
                if (playlist == null || playlist.size < 40 || playlist.size > MAX_READ) continue;
                byte[] bytes = read(playlist, 0, (int)playlist.size);
                BluRayPlaylist info;
                try { info = BluRayPlaylist.parse(name, bytes); }
                catch (IOException malformed) { continue; }
                File clip = file("BDMV/STREAM/" + info.clips.get(0).id + ".m2ts");
                if (clip != null && clip.size >= 192) return Kind.BLURAY;
            }
        }
        if (signature("VIDEO_TS/VIDEO_TS.IFO", "DVDVIDEO-VMG", false)) {
            for (String name : list("VIDEO_TS")) {
                String upper = name.toUpperCase(Locale.ROOT);
                if (upper.matches("VTS_[0-9]{2}_0\\.IFO") && signature("VIDEO_TS/" + name, "DVDVIDEO-VTS", false)) {
                    File vob = file("VIDEO_TS/" + upper.substring(0, 7) + "1.VOB");
                    if (vob != null && vob.size >= 2048 && u32(read(vob, 0, 4), 0) == 0xba010000L) return Kind.DVD;
                }
            }
        }
        return Kind.DATA;
    }
    private boolean signature(String path, String magic, boolean versioned) throws IOException {
        File f = file(path);
        int len = magic.length() + (versioned ? 4 : 0);
        if (f == null || f.size < len) return false;
        String header = ascii(read(f, 0, len), 0, len);
        return versioned ? header.matches(magic + "(0100|0200|0240|0300)") : header.equals(magic);
    }
    byte[] raw(long offset, int length) throws IOException {
        if (length < 0 || length > MAX_READ || offset < 0 || offset > source.size() - length) throw new Invalid();
        if (probing && (++calls > 256 || (bytes += length) > 4 * MAX_READ)) throw new Invalid();
        byte[] result = source.read(offset, length);
        if (result == null || result.length != length) throw new IOException("镜像读取不完整");
        return result;
    }
    long size() { return source.size(); }
    byte[] read(File f, long offset, int length) throws IOException {
        if (length < 0 || length > MAX_READ) throw new Invalid();
        List<Extent> spans = f.slice(offset, length);
        if (spans.size() == 1) return raw(spans.get(0).offset, length);
        byte[] result = new byte[length];
        int pos = 0;
        for (Extent span : spans) {
            int n = (int) span.length;
            System.arraycopy(raw(span.offset, n), 0, result, pos, n);
            pos += n;
        }
        return result;
    }
    Map<String,Node> directory(Node node) throws IOException {
        Map<String,Node> names = directories.get(node);
        if (names == null) {
            names = fs.children(node);
            if (directories.size() >= 24) directories.remove(directories.keySet().iterator().next());
            directories.put(node, names);
        }
        return names;
    }
    private Node lookup(String path) throws IOException {
        if (fs == null || path == null || path.length() > 1024) return null;
        Node node = fs.root;
        int depth = 0;
        for (String name : path.split("/")) {
            if (name.isEmpty()) continue;
            if (node == null || !node.directory || ++depth > 12) return null;
            node = directory(node).get(name.toUpperCase(Locale.ROOT));
        }
        return node;
    }
    File file(String path) throws IOException {
        Node node = lookup(path);
        return node == null || node.directory ? null : fs.open(node);
    }
    List<String> list(String path) throws IOException {
        Node node = lookup(path);
        if (node == null || !node.directory) return Collections.emptyList();
        List<String> names = new ArrayList<>();
        for (Node child : directory(node).values()) names.add(child.name);
        return names;
    }
    static int u16(byte[] b, int p) { return (b[p] & 255) | (b[p+1] & 255) << 8; }
    static long u32(byte[] b, int p) { return u16(b,p) | (long)u16(b,p+2) << 16; }
    static String ascii(byte[] b, int p, int len) { return new String(b,p,len,StandardCharsets.US_ASCII); }
}

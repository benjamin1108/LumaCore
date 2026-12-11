package dev.luma.tv;

import static dev.luma.tv.DiscImage.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** ECMA-119 primary/Joliet directories and Level 3 multi-extent files. */
final class DiscIso9660 extends DiscImage.Fs {
    private final int block;
    private final boolean joliet;
    private final long volumeSize;

    static Fs mount(DiscImage image) throws IOException {
        if (image.size() < 17L * BLOCK) return null;
        byte[] descriptors = image.raw(16L * BLOCK, (int)Math.min(32L * BLOCK, image.size() - 16L * BLOCK));
        DiscIso9660 primary = null, unicode = null;
        for (int p = 0; p + BLOCK <= descriptors.length; p += BLOCK) {
            if (!ascii(descriptors,p+1,5).equals("CD001") || descriptors[p+6] != 1) break;
            int type = descriptors[p] & 255;
            if (type == 255) break;
            if (type == 1) primary = new DiscIso9660(image, descriptors, p, false);
            if (type == 2 && descriptors[p+88] == '%' && descriptors[p+89] == '/'
                    && "@CE".indexOf((char)descriptors[p+90]) >= 0) unicode = new DiscIso9660(image, descriptors, p, true);
        }
        return primary == null ? null : (unicode == null ? primary : unicode);
    }
    private DiscIso9660(DiscImage image, byte[] v, int p, boolean joliet) throws IOException {
        super(image);
        this.joliet = joliet;
        block = u16(v,p+128);
        if (block != 512 && block != 1024 && block != 2048) throw new Invalid();
        volumeSize = both32(v,p+80) * block;
        if (volumeSize <= 0 || volumeSize > image.size()) throw new Invalid();
        if ((v[p+156] & 255) < 34 || (v[p+181] & 2) == 0) throw new Invalid();
        root = new Node("", true, extent(v,p+156));
    }
    private static long both32(byte[] b, int p) throws Invalid {
        long little = u32(b,p);
        long big = (long)(b[p+4] & 255) << 24 | (b[p+5] & 255) << 16 | (b[p+6] & 255) << 8 | (b[p+7] & 255);
        if (little != big) throw new Invalid();
        return little;
    }
    private File extent(byte[] record, int p) throws Invalid {
        long start = (both32(record,p+2) + (record[p+1] & 255)) * block;
        long size = both32(record,p+10);
        if (start > volumeSize - size || record[p+26] != 0 || record[p+27] != 0) throw new Invalid();
        return File.contiguous(start,size);
    }
    @Override Map<String,Node> children(Node dir) throws IOException {
        if (dir.data.size > MAX_READ) throw new Invalid();
        byte[] data = image.read(dir.data, 0, (int)dir.data.size);
        Map<String,Node> names = new LinkedHashMap<>();
        String pending = null;
        List<Extent> spans = new ArrayList<>();
        long total = 0;
        for (int p = 0; p < data.length;) {
            int len = data[p] & 255;
            if (len == 0) { p = (p / block + 1) * block; continue; }
            if (len < 34 || len > data.length - p || (p % block) + len > block) throw new Invalid();
            int n = data[p+32] & 255;
            int flags = data[p+25] & 255;
            if (n == 0 || n > len - 33) throw new Invalid();
            if (!(n == 1 && (data[p+33] == 0 || data[p+33] == 1)) && (flags & 4) == 0) {
                if (joliet && (n & 1) != 0) throw new Invalid();
                String name = new String(data,p+33,n,joliet ? StandardCharsets.UTF_16BE : StandardCharsets.US_ASCII)
                        .replaceFirst(";[0-9]+$", "").replaceFirst("\\.$", "");
                if (pending != null && !pending.equals(name)) throw new Invalid();
                File current = extent(data,p);
                total += current.size;
                spans.addAll(current.extents);
                if (spans.size() > 4096 || total > image.size()) throw new Invalid();
                if ((flags & 128) != 0) {
                    if ((flags & 2) != 0) throw new Invalid();
                    pending = name;
                } else {
                    add(names,new Node(name,(flags & 2) != 0,new File(total,spans)));
                    spans.clear();
                    pending = null;
                    total = 0;
                }
            }
            p += len;
        }
        if (pending != null) throw new Invalid();
        return names;
    }
}

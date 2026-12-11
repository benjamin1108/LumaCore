package dev.luma.tv;

import static dev.luma.tv.DiscImage.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** ECMA-167 file entries and UDF 2.50/2.60 metadata partitions on read-only optical media. */
final class DiscUdf extends DiscImage.Fs {
    private final File[] partitions;
    private final Map<Long,File> entries = new LinkedHashMap<>();

    static Fs mount(DiscImage image) throws IOException {
        long last = image.size() / BLOCK - 1;
        long[] anchors = {256, last - 256, last};
        for (long sector : anchors) {
            if (sector < 256 || sector > last) continue;
            byte[] anchor = image.raw(sector * BLOCK,BLOCK);
            if (!validTag(anchor,0,2,sector)) continue;
            for (int at : new int[]{16,24}) {
                long size = u32(anchor,at), start = u32(anchor,at+4);
                if (size < BLOCK || size > 256L * BLOCK || start > (image.size() - size) / BLOCK) continue;
                try { return mountSequence(image,start,size); }
                catch (Invalid badCopy) { /* Check the reserve sequence or a later anchor. */ }
            }
        }
        return null;
    }
    private static Fs mountSequence(DiscImage image,long start,long size) throws IOException {
        byte[] vds = image.raw(start * BLOCK,(int)size);
        Map<Integer,File> physical = new HashMap<>();
        int lvd = -1;
        for (int p = 0; p + BLOCK <= vds.length; p += BLOCK) {
            int tag = u16(vds,p);
            if (!validTag(vds,p,tag,start + p/BLOCK)) throw new Invalid();
            if (tag == 8) break;
            if (tag == 5) {
                long base = u32(vds,p+188) * BLOCK, length = u32(vds,p+192) * BLOCK;
                if (length == 0 || base > image.size() - length) throw new Invalid();
                physical.put(u16(vds,p+22),File.contiguous(base,length));
            }
            if (tag == 6) lvd = p;
        }
        if (lvd < 0 || u32(vds,lvd+212) != BLOCK) throw new Invalid();
        int table = bounded(u32(vds,lvd+264),BLOCK-440), count = bounded(u32(vds,lvd+268),32);
        if (count == 0) throw new Invalid();
        DiscUdf udf = new DiscUdf(image,count);
        int[] physicalIds = new int[count], mapOffsets = new int[count];
        int mapStart = lvd+440, end = mapStart+table, p = mapStart;
        for (int i=0;i<count;i++) {
            if (end - p < 2) throw new Invalid();
            int type = vds[p] & 255, length = vds[p+1] & 255;
            if (length < 2 || length > end - p) throw new Invalid();
            mapOffsets[i] = p;
            if (type == 1 && length == 6) {
                physicalIds[i] = u16(vds,p+4);
                udf.partitions[i] = physical.get(physicalIds[i]);
                if (udf.partitions[i] == null) throw new Invalid();
            } else if (type == 2 && length == 64 && ascii(vds,p+5,23).equals("*UDF Metadata Partition")) {
                physicalIds[i] = u16(vds,p+38);
            } else throw new Invalid();
            p += length;
        }
        if (p != end) throw new Invalid();
        for (int i=0;i<count;i++) {
            if (udf.partitions[i] != null) continue;
            int backing = -1;
            for (int j=0;j<count;j++) {
                if (vds[mapOffsets[j]] == 1 && physicalIds[j] == physicalIds[i]) backing = j;
            }
            if (backing < 0) throw new Invalid();
            int map = mapOffsets[i];
            for (int copy=0;copy<2;copy++) {
                long block = u32(vds,map+40+copy*4);
                if (block == 0xffffffffL) continue;
                try {
                    udf.partitions[i] = udf.entry(backing,block,copy == 0 ? 250 : 251);
                    break;
                } catch (Invalid badCopy) { /* A metadata mirror has its own file entry. */ }
            }
            if (udf.partitions[i] == null) throw new Invalid();
        }
        long fsdBlock = u32(vds,lvd+252);
        byte[] fsd = udf.sector(u16(vds,lvd+256),fsdBlock);
        if (!validTag(fsd,0,256,fsdBlock)) throw new Invalid();
        udf.root = new UdfNode("",true,u16(fsd,408),u32(fsd,404));
        return udf;
    }
    private DiscUdf(DiscImage image,int count) { super(image); partitions = new File[count]; }

    private static final class UdfNode extends Node {
        final int partition;
        final long block;
        UdfNode(String name,boolean directory,int partition,long block) {
            super(name,directory,null); this.partition=partition; this.block=block;
        }
    }
    private static int bounded(long n,int maximum) throws Invalid {
        if (n < 0 || n > maximum) throw new Invalid();
        return (int)n;
    }
    private static boolean validTag(byte[] b,int p,int id,long location) {
        if (p < 0 || b.length - p < 16 || u16(b,p) != id) return false;
        int version=u16(b,p+2),sum=0;
        if ((version != 2 && version != 3) || (location >= 0 && u32(b,p+12) != location)) return false;
        for (int i=0;i<16;i++) if (i != 4) sum += b[p+i] & 255;
        if ((sum & 255) != (b[p+4] & 255)) return false;
        int n=u16(b,p+10),crc=0;
        if (n > b.length-p-16) return false;
        for (int i=p+16;i<p+16+n;i++) {
            crc ^= (b[i] & 255) << 8;
            for (int bit=0;bit<8;bit++) crc = ((crc << 1) ^ ((crc & 0x8000) == 0 ? 0 : 0x1021)) & 0xffff;
        }
        return crc == u16(b,p+8);
    }
    private File partition(int ref) throws Invalid {
        if (ref < 0 || ref >= partitions.length || partitions[ref] == null) throw new Invalid();
        return partitions[ref];
    }
    private byte[] sector(int ref,long block) throws IOException { return image.read(partition(ref),block * BLOCK,BLOCK); }
    @Override File open(Node node) throws IOException {
        UdfNode file = (UdfNode)node;
        if (file.data == null) file.data = entry(file.partition,file.block,file.directory ? 4 : 5);
        return file.data;
    }
    private File entry(int ref,long block,int expectedType) throws IOException {
        long key = ((long)ref << 40) | ((long)expectedType << 32) | block;
        File cached = entries.get(key);
        if (cached != null) return cached;
        byte[] fe = sector(ref,block);
        int tag = u16(fe,0);
        if ((tag != 261 && tag != 266) || !validTag(fe,0,tag,block) || (fe[27] & 255) != expectedType) throw new Invalid();
        long high = u32(fe,60);
        if (high > 0x7fffffffL) throw new Invalid();
        long size = high << 32 | u32(fe,56);
        if (size > image.size()) throw new Invalid();
        int base = tag == 261 ? 176 : 216;
        int start = base + bounded(u32(fe,base-8),BLOCK-base);
        int length = bounded(u32(fe,base-4),BLOCK-start);
        int mode = u16(fe,34) & 7;
        List<Extent> spans = new ArrayList<>();
        if (mode == 3) {
            if (size > length) throw new Invalid();
            spans.addAll(partition(ref).slice(block * BLOCK + start,size));
        } else {
            if (mode != 0 && mode != 1) throw new Invalid();
            int stride = mode == 0 ? 8 : 16;
            long remaining = size;
            int continuations = 0;
            while (remaining > 0) {
                if (length < stride || length % stride != 0) throw new Invalid();
                long ad = u32(fe,start), count = ad & 0x3fffffffL, position = u32(fe,start+4);
                int target = mode == 0 ? ref : u16(fe,start+8);
                start += stride;
                length -= stride;
                if ((ad >>> 30) == 3) {
                    if (++continuations > 32 || length != 0 || count < 24 || count > BLOCK) throw new Invalid();
                    fe = sector(target,position);
                    if (!validTag(fe,0,258,position)) throw new Invalid();
                    start = 24;
                    length = bounded(u32(fe,20),(int)count-start);
                } else {
                    if ((ad >>> 30) != 0 || count == 0) throw new Invalid();
                    long take = Math.min(remaining,count);
                    spans.addAll(partition(target).slice(position * BLOCK,take));
                    remaining -= take;
                    if (spans.size() > 8192) throw new Invalid();
                }
            }
        }
        File file = new File(size,spans);
        if (entries.size() >= 1024) entries.remove(entries.keySet().iterator().next());
        entries.put(key,file);
        return file;
    }
    @Override Map<String,Node> children(Node dir) throws IOException {
        File file = open(dir);
        if (file.size > MAX_READ) throw new Invalid();
        byte[] bytes = image.read(file,0,(int)file.size);
        Map<String,Node> names = new LinkedHashMap<>();
        for (int p=0;p<bytes.length;) {
            if (bytes.length-p < 38 || !validTag(bytes,p,257,-1)) throw new Invalid();
            int flags = bytes[p+18] & 255, len = bytes[p+19] & 255, start = 38 + u16(bytes,p+36);
            int record = (start + len + 3) & ~3;
            if (record > bytes.length-p || u16(bytes,p+10) > record-16) throw new Invalid();
            if ((flags & (4|8)) == 0) {
                if (len < 2) throw new Invalid();
                int offset = p + start, code = bytes[offset] & 255;
                if (code != 8 && (code != 16 || (len & 1) == 0)) throw new Invalid();
                String name = new String(bytes,offset+1,len-1,code == 8 ? StandardCharsets.ISO_8859_1 : StandardCharsets.UTF_16BE);
                add(names,new UdfNode(name,(flags & 2) != 0,u16(bytes,p+28),u32(bytes,p+24)));
            }
            p += record;
        }
        return names;
    }
}

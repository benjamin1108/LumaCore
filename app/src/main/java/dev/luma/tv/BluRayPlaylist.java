package dev.luma.tv;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The ordered primary-angle PlayItems in a Blu-ray or UHD Blu-ray Movie PlayList. */
final class BluRayPlaylist {
    static final class Clip {
        final String id;
        final int stcId, angleCount;
        /** Absolute, unsigned timestamps on the clip's STC sequence, in 1 / 45,000 seconds. */
        final long in45k, out45k;

        private Clip(String id, int stcId, int angleCount, long in45k, long out45k) {
            this.id = id;
            this.stcId = stcId;
            this.angleCount = angleCount;
            this.in45k = in45k;
            this.out45k = out45k;
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Clip)) return false;
            Clip clip = (Clip) other;
            return id.equals(clip.id) && stcId == clip.stcId && in45k == clip.in45k && out45k == clip.out45k;
        }

        @Override public int hashCode() {
            int hash = 31 * id.hashCode() + stcId;
            return 31 * (31 * hash + (int) in45k) + (int) out45k;
        }
    }

    final String filename;
    final List<Clip> clips;
    final long duration45k;
    private final long unique45k;

    static final class Clock {
        final long start45k, end45k, startSpn, firstStart45k;
        final boolean first;

        private Clock(long start45k, long end45k, long startSpn, long firstStart45k, boolean first) {
            this.start45k = start45k;
            this.end45k = end45k;
            this.startSpn = startSpn;
            this.firstStart45k = firstStart45k;
            this.first = first;
        }
    }

    private BluRayPlaylist(String filename, List<Clip> clips) {
        this.filename = filename;
        this.clips = Collections.unmodifiableList(clips);
        long total = 0;
        for (Clip clip : clips) total += clip.out45k - clip.in45k;
        duration45k = total;
        unique45k = unionDuration(clips);
    }

    static BluRayPlaylist parse(String filename, byte[] bytes) throws IOException {
        int start = firstSection(bytes, "MPLS");
        int end = boundedEnd(start + 4, u32(bytes, start), bytes.length);
        if (end - start < 10) throw new IOException("Truncated PlayList");
        int count = u16(bytes, start + 6);
        int subPaths = u16(bytes, start + 8);
        int pos = start + 10;
        if (count == 0 || count > (end - pos) / 36) throw new IOException("Invalid PlayItem count");
        List<Clip> clips = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            if (end - pos < 2) throw new IOException("Missing PlayItem");
            int body = pos + 2;
            int next = boundedEnd(body, u16(bytes, pos), end);
            if (next - body < 34) throw new IOException("Truncated PlayItem");
            String id = ascii(bytes, body, 5);
            for (int d = 0; d < 5; d++) {
                if (id.charAt(d) < '0' || id.charAt(d) > '9') throw new IOException("Invalid clip identifier");
            }
            if (!ascii(bytes, body + 5, 4).equals("M2TS")) throw new IOException("Unsupported clip codec");
            long in = u32(bytes, body + 12);
            long out = u32(bytes, body + 16);
            if (out <= in) throw new IOException("Empty or reversed clip interval");
            int angleCount = 1;
            int streams = body + 32;
            if ((bytes[body + 10] & 0x10) != 0) {
                angleCount = bytes[streams] & 0xff;
                if (angleCount == 0) throw new IOException("Missing primary angle");
                streams = boundedEnd(streams + 2, (angleCount - 1) * 10, next);
            }
            if (next - streams < 2) throw new IOException("Missing STN table");
            boundedEnd(streams + 2, u16(bytes, streams), next);
            clips.add(new Clip(id, bytes[body + 11] & 0xff, angleCount, in, out));
            pos = next;
        }
        // Secondary video/audio subpaths must stay inside the playlist but do not extend its timeline.
        for (int i = 0; i < subPaths; i++) {
            if (end - pos < 4) throw new IOException("Missing SubPath");
            pos = boundedEnd(pos + 4, u32(bytes, pos), end);
        }
        return new BluRayPlaylist(filename == null ? "" : filename, clips);
    }

    static long clipStart45k(byte[] clpi, int stcId) throws IOException {
        return clock(clpi, stcId).start45k;
    }

    static Clock clock(byte[] clpi, int stcId) throws IOException {
        int start = firstSection(clpi, "HDMV");
        int end = boundedEnd(start + 4, u32(clpi, start), clpi.length);
        if (end - start < 6) throw new IOException("Missing CLPI SequenceInfo");
        int atcCount = clpi[start + 5] & 0xff;
        int pos = start + 6;
        long firstStart = -1;
        Clock selected = null;
        for (int atc = 0; atc < atcCount; atc++) {
            if (end - pos < 6) throw new IOException("Truncated ATC sequence");
            int stcCount = clpi[pos + 4] & 0xff;
            int offsetId = clpi[pos + 5] & 0xff;
            pos += 6;
            if (offsetId + stcCount > 256 || stcCount > (end - pos) / 14)
                throw new IOException("Invalid STC sequence count");
            for (int i = 0; i < stcCount; i++, pos += 14) {
                long in = u32(clpi, pos + 6);
                boolean first = firstStart < 0;
                if (first) firstStart = in;
                if (stcId == offsetId + i) {
                    long out = u32(clpi, pos + 10);
                    if (out <= in || selected != null) throw new IOException("Invalid or ambiguous STC sequence");
                    selected = new Clock(in, out, u32(clpi, pos + 2), firstStart, first);
                }
            }
        }
        if (selected == null) throw new IOException("PlayItem STC missing from CLPI");
        return selected;
    }

    /** Longest distinct clip coverage first. Repeating a clip or part of it cannot inflate its rank. */
    private static final Comparator<BluRayPlaylist> MAIN_FIRST = (left, right) -> {
        int order = Long.compare(right.unique45k, left.unique45k);
        if (order == 0) order = Long.compare(left.duration45k, right.duration45k);
        if (order == 0) order = left.filename.compareToIgnoreCase(right.filename);
        return order != 0 ? order : left.filename.compareTo(right.filename);
    };

    static BluRayPlaylist selectMain(List<BluRayPlaylist> playlists) {
        BluRayPlaylist best = null;
        for (BluRayPlaylist list : playlists) {
            if (list != null && (best == null || MAIN_FIRST.compare(list, best) < 0)) best = list;
        }
        return best;
    }

    /** Only primary-angle timelines that differ in clip, STC, order or trim points appear separately. */
    static List<BluRayPlaylist> rankedDistinct(List<BluRayPlaylist> playlists) {
        List<BluRayPlaylist> sorted = new ArrayList<>();
        for (BluRayPlaylist list : playlists) if (list != null) sorted.add(list);
        Collections.sort(sorted, MAIN_FIRST);
        Set<List<Clip>> seen = new HashSet<>();
        List<BluRayPlaylist> result = new ArrayList<>();
        for (BluRayPlaylist list : sorted) if (seen.add(list.clips)) result.add(list);
        return Collections.unmodifiableList(result);
    }

    private static long unionDuration(List<Clip> clips) {
        List<Clip> sorted = new ArrayList<>(clips);
        Collections.sort(sorted, (left, right) -> {
            int order = left.id.compareTo(right.id);
            if (order == 0) order = Integer.compare(left.stcId, right.stcId);
            return order != 0 ? order : Long.compare(left.in45k, right.in45k);
        });
        long total = 0, end = 0;
        Clip previous = null;
        for (Clip clip : sorted) {
            if (previous == null || !clip.id.equals(previous.id) || clip.stcId != previous.stcId) end = 0;
            total += Math.max(0, clip.out45k - Math.max(clip.in45k, end));
            end = Math.max(end, clip.out45k);
            previous = clip;
        }
        return total;
    }

    private static int boundedEnd(int start, long length, int limit) throws IOException {
        if (length > limit - start) throw new IOException("Truncated disc section");
        return start + (int) length;
    }

    private static int firstSection(byte[] bytes, String signature) throws IOException {
        if (bytes == null || bytes.length < 40 || !ascii(bytes, 0, 4).equals(signature))
            throw new IOException("Missing " + signature + " header");
        String version = ascii(bytes, 4, 4);
        if (!version.equals("0100") && !version.equals("0200") && !version.equals("0240") && !version.equals("0300"))
            throw new IOException("Unsupported " + signature + " version");
        long address = u32(bytes, 8);
        if (address < 40 || address > bytes.length - 4) throw new IOException("Invalid first section address");
        return (int) address;
    }

    private static String ascii(byte[] data, int pos, int length) {
        return new String(data, pos, length, StandardCharsets.US_ASCII);
    }

    private static int u16(byte[] data, int pos) {
        return ((data[pos] & 0xff) << 8) | (data[pos + 1] & 0xff);
    }

    private static long u32(byte[] data, int pos) {
        return ((long) u16(data, pos) << 16) | u16(data, pos + 2);
    }
}

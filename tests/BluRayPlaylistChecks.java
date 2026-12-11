package dev.luma.tv;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Standalone JVM fixtures for disc timestamps, main-angle branching and title selection. */
public final class BluRayPlaylistChecks {
    private static final int SECTION = 64;

    private static byte[] ascii(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }

    private static ByteBuffer start(String header) {
        ByteBuffer out = ByteBuffer.allocate(2048);
        out.put(ascii(header)).putInt(SECTION).position(SECTION + 4);
        return out;
    }

    private static byte[] finish(ByteBuffer out) {
        out.putInt(SECTION, out.position() - SECTION - 4);
        return Arrays.copyOf(out.array(), out.position());
    }

    private static byte[] item(String id, int stc, long in, long end, boolean secondAngle) {
        ByteBuffer out = ByteBuffer.allocate(128);
        out.put(ascii(id + "M2TS")).putShort((short) (secondAngle ? 0x15 : 5)).put((byte) stc);
        out.putInt((int) in).putInt((int) end).position(32);
        if (secondAngle) out.put((byte) 2).put((byte) 1).put(ascii("00442M2TS")).put((byte) 0);
        out.putShort((short) 14).put(new byte[14]);
        return Arrays.copyOf(out.array(), out.position());
    }

    private static byte[] playlist(byte[]... items) {
        ByteBuffer out = start("MPLS0300");
        out.putShort((short) 0).putShort((short) items.length).putShort((short) 1);
        for (byte[] item : items) out.putShort((short) item.length).put(item);
        out.putInt(6).put(new byte[6]); // Empty secondary path is outside the primary movie timeline.
        return finish(out);
    }

    private static byte[] clpi() {
        ByteBuffer out = start("HDMV0200");
        out.put((byte) 0).put((byte) 2);
        out.putInt(0).put((byte) 2).put((byte) 4);
        out.putShort((short) 0x1001).putInt(3).putInt(27_000_000).putInt(33_000_000);
        out.putShort((short) 0x1002).putInt(200_000).putInt(2_500).putInt(40_000);
        out.putInt(400_000).put((byte) 1).put((byte) 9);
        out.putShort((short) 0x1001).putInt(400_003).putInt(0x8000_0040).putInt(0x8001_0040);
        return finish(out);
    }

    private static void check(boolean passed, String label) {
        if (!passed) throw new AssertionError(label);
    }

    private interface Attempt { void run() throws IOException; }

    private static void rejected(String label, Attempt attempt) {
        try { attempt.run(); }
        catch (IOException expected) { return; }
        throw new AssertionError(label);
    }

    public static void main(String[] args) throws IOException {
        byte[] a = item("00020", 4, 0x8000_0040L, 0x8001_0040L, true);
        byte[] b = item("00010", 0, 42_000, 132_000, false);
        byte[] bytes = playlist(a, b);
        BluRayPlaylist main = BluRayPlaylist.parse("00800.mpls", bytes);
        BluRayPlaylist.Clip first = main.clips.get(0);
        check(first.id.equals("00020") && first.stcId == 4 && first.angleCount == 2
                && first.in45k == 0x8000_0040L && first.out45k == 0x8001_0040L, "primary angle and unsigned PTS");
        check(main.clips.size() == 2 && main.clips.get(1).id.equals("00010")
                && main.duration45k == 65_536 + 90_000, "seamless play order and duration");
        BluRayPlaylist duplicate = BluRayPlaylist.parse("00900.mpls", playlist(a, b));
        BluRayPlaylist reordered = BluRayPlaylist.parse("00801.mpls", playlist(b, a));
        BluRayPlaylist loop = BluRayPlaylist.parse("00000.mpls", playlist(a, b, b, b));
        BluRayPlaylist overlap = BluRayPlaylist.parse("00001.mpls", playlist(b, item("00010", 0, 69_000, 144_000, false)));
        BluRayPlaylist parallelStc = BluRayPlaylist.parse("00100.mpls", playlist(b, item("00010", 1, 42_000, 132_000, false)));
        List<BluRayPlaylist> candidates = Arrays.asList(duplicate, reordered, null, overlap, loop, main);
        check(BluRayPlaylist.selectMain(candidates) == main
                && BluRayPlaylist.rankedDistinct(candidates).equals(Arrays.asList(main, reordered, loop, overlap)),
                "longest unique content, deterministic duplicate handling and preserved alternate edits");
        check(BluRayPlaylist.selectMain(Arrays.asList(main, parallelStc)) == parallelStc,
                "independent clocks in one M2TS do not collapse");
        check(BluRayPlaylist.selectMain(Collections.emptyList()) == null, "empty disc");
        byte[] badAddress = bytes.clone();
        ByteBuffer.wrap(badAddress).putInt(8, 0xffff_fffc);
        rejected("unsigned section address", () -> BluRayPlaylist.parse("", badAddress));
        byte[] outside = bytes.clone();
        ByteBuffer.wrap(outside).putInt(SECTION, 10);
        rejected("item cannot cross PlayList end even if bytes follow", () -> BluRayPlaylist.parse("", outside));
        byte[] angles = a.clone();
        angles[32] = 20;
        rejected("truncated secondary angle list", () -> BluRayPlaylist.parse("", playlist(angles)));
        byte[] badId = a.clone();
        badId[1] = '/';
        rejected("clip IDs cannot be paths", () -> BluRayPlaylist.parse("", playlist(badId)));
        rejected("reversed trim bounds", () -> BluRayPlaylist.parse("", playlist(item("00052", 2, 61, 10, false))));
        rejected("truncated subpath", () -> BluRayPlaylist.parse("", Arrays.copyOf(bytes, bytes.length - 4)));
        byte[] clpi = clpi();
        BluRayPlaylist.Clock begin = BluRayPlaylist.clock(clpi, 4), later = BluRayPlaylist.clock(clpi, 9);
        check(begin.first && begin.startSpn == 3 && begin.start45k == 27_000_000
                && begin.end45k == 33_000_000, "first presentation clock after transport headers");
        check(!later.first && later.startSpn == 400_003 && later.firstStart45k == begin.start45k
                && later.start45k == 0x8000_0040L && later.end45k == 0x8001_0040L, "later ATC with its own STC offset");
        check(BluRayPlaylist.clipStart45k(clpi, 5) == 2_500, "multiple STCs within one ATC");
        rejected("missing STC", () -> BluRayPlaylist.clock(clpi, 0));
        rejected("truncated CLPI", () -> BluRayPlaylist.clock(Arrays.copyOf(clpi, clpi.length - 1), 4));
        byte[] duplicateStc = clpi.clone();
        duplicateStc[SECTION + 6 + 6 + 28 + 5] = 5;
        rejected("ambiguous STC identity", () -> BluRayPlaylist.clock(duplicateStc, 5));
        System.out.println("PASS Blu-ray MPLS primary clips, trimmed timelines, feature selection and CLPI clocks");
    }
}

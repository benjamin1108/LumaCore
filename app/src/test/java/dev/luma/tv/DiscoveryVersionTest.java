package dev.luma.tv;

import static org.junit.Assert.*;

import net.membercrawler.Crawler;
import org.junit.Test;

public class DiscoveryVersionTest {
    private DiscoveryVersion release(String name, String format) {
        return DiscoveryVersion.from(new Crawler.Magnet("fixture", name, format, "11.33 GB"), "远岸");
    }

    @Test public void readsTheMagnetAloneAndCombinesCopiesWithoutAnotherLookup() {
        String uri = "magnet:?xt=urn:btih:0000000000000000000000000000000000000001";
        Crawler.Magnet bare = new Crawler.Magnet(uri + "&xl=1073741824", "", "", "");
        Crawler.Magnet named = new Crawler.Magnet(uri + "&dn=Far%20Shore.2160p.mkv", "", "", "");
        for (java.util.List<Crawler.Magnet> order : java.util.Arrays.asList(
                java.util.Arrays.asList(bare, named), java.util.Arrays.asList(named, bare))) {
            java.util.Iterator<Crawler.Magnet> merged = DiscoveryVersion.distinct(order).iterator();
            DiscoveryVersion version = DiscoveryVersion.from(merged.next(), "远岸");
            assertFalse(merged.hasNext());
            assertEquals("Far Shore.2160p.mkv", version.original);
            assertEquals(version.original, version.edition);
            assertEquals("4K", version.quality);
            assertEquals("1 GiB", version.size);
        }
    }

    @Test public void distinguishesSeriesEpisodesEvenWithFullVideoTags() {
        assertTrue(release("Example.S03E02.2160p.WEB-DL.mkv", "").edition.startsWith("S03E02"));
        assertTrue(release("Example.S03.1080p.BluRay.全8集", "").edition.startsWith("S03  ·  全8集"));
        assertTrue(release("Example.第2季.第10集", "").edition.contains("第10集"));
    }

    @Test public void cardCaptionDisplaysSeasonHdrAudioCodecAndSizeForHashOnlyMagnet() {
        String caption = "Blade.Runner.2099.S01.2160p.AMZN.WEB-DL.DV.HDR10+.DDP5.1.Atmos.H265.MP4-BTM";
        DiscoveryVersion result = DiscoveryVersion.from(new Crawler.Magnet(
                "magnet:?xt=urn:btih:0000000000000000000000000000000000000001", caption, "2160p", "53.50GB"), "银翼杀手");
        assertEquals(caption, result.original);
        assertEquals("4K", result.quality);
        assertEquals("S01  ·  WEB-DL  ·  Dolby Vision  ·  HDR10+", result.edition);
        assertEquals("DDP5.1  ·  Atmos  ·  H.265  ·  BTM", result.sound);
        assertEquals("53.50GB", result.size);
    }

    @Test public void comparesTheReleaseWithoutLosingItsOriginalName() {
        String full = "Shelter.2026.2160p.AMZN.WEB-DL.HDR.DDP5.1.H265.MP4-BEN.THE.MEN";
        DiscoveryVersion result = release(full, "WEB-4K");
        assertEquals("4K", result.quality);
        assertEquals("WEB-DL  ·  HDR", result.edition);
        assertEquals("DDP5.1  ·  H.265  ·  BEN.THE.MEN", result.sound);
        assertEquals("11.33 GB", result.size);
        assertEquals(full, result.original);
    }

    @Test public void keepsDifferentEncodesAndDoesNotRepeatSiteQuality() {
        DiscoveryVersion first = release("Shelter.2026.1080p.BluRay.DD5.1.x264-playHD", "1080P-蓝光高清");
        assertEquals("1080P", first.quality);
        assertEquals("Blu-ray", first.edition);
        assertEquals("DD5.1  ·  x264  ·  playHD", first.sound);
        DiscoveryVersion other = release("Shelter.2026.1080p.BluRay.TrueHD.5.1-ParkHD.mkv", "");
        assertEquals("TrueHD 5.1  ·  ParkHD", other.sound);
    }

    @Test public void preservesAudioChannelsAndAvoidsFakeGroups() {
        DiscoveryVersion result = release("Film.2026.2160p.WEB-DL.DV.TrueHD.7.1.Atmos.HEVC.mkv", "");
        assertEquals("WEB-DL  ·  Dolby Vision", result.edition);
        assertEquals("TrueHD 7.1  ·  Atmos  ·  HEVC", result.sound);
    }

    @Test public void missingSpecsDoNotInventAQualityOrSize() {
        DiscoveryVersion unknown = release("", "");
        assertEquals("远岸", unknown.edition);
        assertEquals("磁力", unknown.quality);
        assertEquals("站点未标注画质", unknown.sound);
        assertEquals("远岸 1/2", DiscoveryVersion.filmName("远岸 1/2 / 另一片名"));
        assertEquals("剪辑特别版", release("剪辑特别版", "").edition);
        DiscoveryVersion share = DiscoveryVersion.share(2);
        assertEquals("夸克", share.quality);
        assertEquals("分享 2", share.edition);
        assertEquals("", share.size);
    }
}

package dev.luma.tv;

import static net.membercrawler.MemberSite.Source.BUGUTV;
import static net.membercrawler.MemberSite.Source.JYHUI;
import static org.junit.Assert.*;
import java.net.URI;
import java.util.Collections;
import net.membercrawler.MemberSite;
import net.membercrawler.MemberSite.Source;
import org.junit.Test;

public final class DiscoveryCatalogTest {
    private static DiscoveryCatalog catalog(Source source, String saved) {
        return new DiscoveryCatalog(source, saved, Collections.emptySet());
    }

    private static DiscoveryCatalog.Group group(DiscoveryCatalog c, String name) {
        for (DiscoveryCatalog.Group g : c.groups) if (name.equals(g.title)) return g;
        throw new AssertionError("Missing group " + name);
    }

    private static String url(DiscoveryCatalog c, String name, String label) {
        for (DiscoveryCatalog.Option o : group(c, name).options) if (o.label.equals(label)) return o.url;
        throw new AssertionError("Missing label " + label);
    }

    @Test public void everyRouteRestoresOnlyOnItsOwnSite() {
        for (Source src : Source.values()) {
            DiscoveryCatalog c = catalog(src, "");
            assertEquals(src.firstPage, c.url);
            Source other = src == JYHUI ? BUGUTV : JYHUI;
            for (DiscoveryCatalog.Group group : c.groups) {
                for (DiscoveryCatalog.Option o : group.options) {
                    assertTrue(src.allows(o.url));
                    assertEquals(o.url, catalog(src, o.url).url);
                    assertEquals(other.firstPage, catalog(other, o.url).url);
                }
            }
            assertEquals(src.firstPage, catalog(src, MemberSite.searchPage(src, "海")).url);
        }
    }

    @Test public void seriesNeverInheritsMovieOnlyFormats() {
        DiscoveryCatalog c = catalog(JYHUI, "");
        String movie3d = url(c, "电影", "3D 原盘");
        assertTrue(movie3d.endsWith("/?type=movie&res_filter=3d&sort_by=year"));
        DiscoveryCatalog series = catalog(JYHUI, url(catalog(JYHUI, movie3d), "剧集", "全部剧集"));
        assertTrue(series.url.endsWith("/?type=series&sort_by=update_time"));
        assertEquals(3, group(series, "剧集").options.size());
        String disc = url(series, "剧集", "4K UHD 原盘");
        assertTrue(disc.endsWith("/?type=series&res_filter=4k_uhd&sort_by=year"));
        assertTrue(url(catalog(JYHUI, disc), "排序", "最近更新").endsWith("res_filter=4k_uhd&sort_by=update_time"));
        assertTrue(url(c, "专题影单", "全部影单").endsWith("/playlist/"));
    }

    @Test public void indexCombinesAndClearsOneDimensionAtATime() {
        DiscoveryCatalog c = catalog(JYHUI, "");
        for (String[] pair : new String[][]{{"索引 · 类型", "剧集"}, {"索引 · 题材", "科幻"}, {"索引 · 地区", "中国大陆"},
                {"索引 · 年份", "2025"}, {"排序", "豆瓣评分"}}) c = catalog(JYHUI, url(c, pair[0], pair[1]));
        assertEquals("special_category=series&genre=科幻&region=中国大陆&movie_year=2025&sort_by=douban_rating",
                URI.create(c.url).getQuery());
        assertTrue(c.summary.contains("中国大陆"));
        assertEquals("special_category=series&genre=科幻&region=中国大陆&movie_year=1999&sort_by=douban_rating",
                URI.create(catalog(JYHUI, c.customYear("1999")).url).getQuery());
        assertEquals("special_category=series&genre=科幻&movie_year=2025&sort_by=douban_rating",
                URI.create(url(c, "索引 · 地区", "全部")).getQuery());
        assertNull(URI.create(url(c, "索引 · 类型", "重置索引")).getQuery());
    }

    @Test public void buguUsesIndependentPathsAndGlobalTags() {
        DiscoveryCatalog c = new DiscoveryCatalog(BUGUTV, "", Collections.singleton("西部"));
        assertTrue(url(c, "4K", "4K 剧集").endsWith("/4ktv"));
        assertTrue(url(c, "蓝光", "蓝光演唱会").endsWith("/bluraymovie/audiotest"));
        assertTrue(url(c, "合辑", "精选合辑").endsWith("/4kzhuanti"));
        assertTrue(url(c, "合辑", "全部合辑").endsWith("/series"));
        assertTrue(url(c, "专属", "专属资源").endsWith("/zuanshu"));
        DiscoveryCatalog demo = catalog(BUGUTV, url(c, "演示片", "DTS 演示片"));
        assertTrue(url(demo, "排序", "热度").endsWith("/4kdemo/dtsdomo?order=views"));
        assertEquals("/tag/西部", URI.create(url(c, "题材", "西部")).getPath());
        assertEquals("题材 · 西部", catalog(BUGUTV, url(c, "题材", "西部")).summary);
        for (MemberSite.BuguFeed legacy : MemberSite.BuguFeed.values()) assertEquals(legacy.url, catalog(BUGUTV, legacy.url).url);
    }
}

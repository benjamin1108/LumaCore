package net.membercrawler;

import static net.membercrawler.MemberSite.Source.BUGUTV;
import static net.membercrawler.MemberSite.Source.JYHUI;
import static org.junit.Assert.*;

import java.io.IOException;
import org.junit.Test;

public final class DiscoveryListTest {
    private static final String JY = "https://www.jyhui.net";
    private static final String BUGU = "https://www.bugutv.vip";
    private static final String MOVIE = "<div id=movie-grid><div class=movie-card><a href='/movie/88/'>"
            + "<div class=card-main-title>远航 第三季</div><span class=card-sub-title>Voyage</span></a></div></div>";
    private static final String POST = "<main><div class=posts-wrapper><article class=post-grid>"
            + "<h2 class=entry-title><a href='/48.html'>南岸</a></h2></article></div></main>";
    private static final String COLLECTIONS = "<div class=series-item><div class=series-item-thumb><img src='/cover.jpg'></div>"
            + "<div class=series-item-title><h2><a href='/series/ocean'>海洋</a></h2></div></div>";
    private static MemberSite site(MemberSite.Source src, String first) {
        return new MemberSite(src, first, url -> { throw new AssertionError("Unexpected network"); });
    }

    @Test public void followsRealRedirectAndKeepsSeriesAndDiscConstraints() throws IOException {
        for (String type : new String[]{"movie", "series"}) {
            String first = JY + "/?type=" + type + "&res_filter=4k_uhd&sort_by=year";
            String redirected = first.replace("/?", "/page/2/?") + "&paged=2";
            MemberSite site = new MemberSite(JYHUI, first, url -> new MemberSite.LoadedPage(redirected, MOVIE
                    + "<nav class=movie-pagination><a class=next href='/?paged=3'>更多</a></nav>"));
            Crawler.Page page = site.list(first + "&paged=2");
            assertEquals("远航 第三季", page.items.get(0).title);
            assertEquals(first + "&paged=3", page.nextPage);
            rejects(site, redirected.replace("4k_uhd", "bluray"), MOVIE);
            rejects(site, redirected.replace("type=" + type, "type=other"), MOVIE);
            rejects(site, redirected.replace("/page/", "/outside/"), MOVIE);
            rejects(site, redirected.replace("www.jyhui.net", "www.bugutv.vip"), MOVIE);
        }
    }

    @Test public void searchPreservesUtf8AndSeparatesNoMatchesFromLayoutErrors() throws IOException {
        String keyword = "%E5%9C%B0%E7%90%83%20%26%2B";
        String jy = MemberSite.searchPage(JYHUI, " 地球 &+ ");
        assertEquals(JY + "/search-results/?keyword=" + keyword, jy);
        MemberSite index = site(JYHUI, jy);
        Crawler.Page result = index.parseList(jy, MOVIE + "<div class=movie-pagination><a class=next href='"
                + jy + "&paged=2'>下一页</a></div>");
        assertEquals(jy + "&paged=2", result.nextPage);
        rejects(index, JY + "/search-results/?keyword=different", MOVIE);
        assertTrue(index.parseList(jy, "<div class=no-movies>未找到</div>").items.isEmpty());
        rejects(index, jy, "<div>模板改变</div>");
        String bg = MemberSite.searchPage(BUGUTV, "地球 &+");
        assertEquals(BUGU + "/?s=" + keyword, bg);
        MemberSite search = site(BUGUTV, bg);
        Crawler.Page matches = search.parseList(bg, POST + "<div class=pagination><a class=next href='/page/2?s="
                + keyword + "'>更多</a></div>");
        assertEquals(BUGU + "/page/2?s=" + keyword, matches.nextPage);
        assertEquals("48", search.parseList(matches.nextPage, POST).items.get(0).id);
        rejects(search, bg, "<body class=search-no-results></body>");
        assertTrue(search.parseList(bg, "<body class=search-no-results><main><div class=posts-wrapper>"
                + "暂无符合条件的内容</div></main></body>").items.isEmpty());
        rejects(search, BUGU + "/page/2", POST);
    }

    @Test public void playlistOpensAListThenConvertsOnlyLocalIdsToMovies() throws IOException {
        String root = JY + "/playlist/";
        Crawler.Page list = site(JYHUI, root).parseList(root, "<div class=playlist-grid>"
                + "<a class=playlist-card href='/playlist/%E6%B5%B7/'><img class=hero-poster src='/ocean.png'>"
                + "<h2 class=card-title>海</h2></a></div><div class=playlist-pagination>"
                + "<a class=next href='/playlist/page/2/'>下页</a></div>");
        assertEquals(root + "page/2/", list.nextPage);
        String url = list.items.get(0).url;
        assertTrue(MemberSite.isCollection(JYHUI, url));
        assertFalse(MemberSite.isCollection(BUGUTV, url));
        assertFalse(MemberSite.isCollection(JYHUI, root + "%2E%2E/"));
        Crawler.Page contents = site(JYHUI, url).parseList(url, "<div class=playlist-list>"
                + "<a class=movie-item href='/?movie_id=22'><h2 class=item-title>1. 远航</h2></a>"
                + "<a class=movie-item href='https://example.org/?movie_id=30'>站外</a></div>");
        assertEquals(1, contents.items.size());
        assertEquals("远航", contents.items.get(0).title);
        assertEquals(JY + "/movie/22", contents.items.get(0).url);
    }

    @Test public void curatedBuguPreservesOrderAndUsesCoversFromAllCollections() throws IOException {
        String root = BUGU + "/4kzhuanti";
        MemberSite curated = new MemberSite(BUGUTV, root, url -> new MemberSite.LoadedPage(url, url.equals(root)
                ? "<div class=entry-content><a href='/series/night'>夜色</a><a href='/series/ocean/'>海洋</a>"
                    + "<a href='/series/ocean/'>海洋</a><a href='/3.html'>说明</a></div>" : COLLECTIONS));
        Crawler.Page list = curated.list(root);
        assertEquals(2, list.items.size());
        assertEquals("夜色", list.items.get(0).title);
        Crawler.Item ocean = list.items.get(1);
        assertEquals(BUGU + "/cover.jpg", ocean.cover);
        assertTrue(MemberSite.isCollection(BUGUTV, ocean.url));
        assertEquals("48", site(BUGUTV, ocean.url).parseList(ocean.url, POST).items.get(0).id);
    }

    @Test public void buguDemoKeepsItsOwnSortAndOnlyReadsSiteTags() throws IOException {
        String root = BUGU + "/4kdemo/dtsdomo?order=views";
        MemberSite site = site(BUGUTV, root);
        Crawler.Page page = site.parseList(root, POST + "<main><ul class=filter>"
                + "<li><a href='/tag/%e7%a7%91%e5%b9%bb'>科幻</a><a href='https://example.org/tag/冒险'>冒险</a></li>"
                + "</ul></main><nav class=pagination><a class=next href='/4kdemo/dtsdomo/page/2'>更多</a></nav>");
        assertEquals(BUGU + "/4kdemo/dtsdomo/page/2?order=views", page.nextPage);
        assertEquals(java.util.Collections.singletonList("科幻"), page.tags);
        rejects(site, page.nextPage.replace("dtsdomo", "8kdemo"), POST);
        rejects(site, page.nextPage.replace("views", "date"), POST);
    }

    private static void rejects(MemberSite site, String url, String html) throws IOException {
        try { site.parseList(url, html); fail("Expected invalid list"); }
        catch (MemberSite.ListException expected) { assertFalse(expected.getMessage().contains("https://")); }
    }
}

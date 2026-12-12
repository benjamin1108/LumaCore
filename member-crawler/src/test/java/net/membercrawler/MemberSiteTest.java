package net.membercrawler;

import java.io.IOException;

/** 使用虚构影片和磁链，覆盖两站已观察到的模板、会员页和列表分页。 */
public final class MemberSiteTest {
    private static final String URI_A = "magnet:?xt=urn:btih:0000000000000000000000000000000000000001";
    private static final String URI_B = "magnet:?xt=urn:btih:0000000000000000000000000000000000000002";
    private static final String URI_C = "magnet:?xt=urn:btih:0000000000000000000000000000000000000003";

    private static MemberSite site(MemberSite.Source source) {
        return new MemberSite(source, source.firstPage, url -> { throw new IOException("离线测试禁止访问网络"); });
    }

    @org.junit.Test public void verifyJy() throws IOException {
        MemberSite site = site(MemberSite.Source.JYHUI);
        String grid = "<div id=movie-grid><div class=movie-card><a href='/movie/42'><img data-src='/a.jpg' alt='测试片'></a>" +
                "<a href='/movie/42/'></a><a href='/tv/19/'></a><a href='https://other.example/movie/1'></a></div></div>";
        Crawler.Page result = site.parseList(site.firstPage(), grid + "<div class=movie-pagination>" +
                "<a href='/?type=movie&amp;sort_by=update_time&amp;paged=2'>下一页</a></div>");
        check(result.items.size() == 1 && result.items.get(0).id.equals("42"));
        check(result.nextPage.endsWith("?type=movie&sort_by=update_time&paged=2"));
        Crawler.Item item = result.items.get(0);
        check(item.title.equals("测试片") && item.cover.equals("https://www.jyhui.net/a.jpg"));
        check(MemberSite.Source.JYHUI.allows(item.url));
        check(!MemberSite.Source.JYHUI.allows("https://www.jyhui.cc/movie/42"));
        check(!MemberSite.Source.JYHUI.allows("https://www.jyhui.net@example.org/"));
        check(!MemberSite.Source.BUGUTV.allows(item.url));
        String html = "<main class=movie-detail-container><h1 class=archive-movie-title><h1 class=archive-movie-title " +
                "title='测试片 Sample'>测试片</h1></h1><div class=archive-main-poster><img src='/cover.webp'></div>" +
                "<div class=archive-summary><h2>剧情简介</h2><p>甲与乙相遇。</p></div><div class=movie-downloads>" +
                "<ul class=magnet-list><li class=magnet-item><span class=magnet-type>WEB-4K</span>" +
                "<a class=magnet-title href='" + URI_A + "&amp;dn=Sample'>Sample.2160p</a>" +
                "<button data-clipboard='" + URI_A + "&amp;dn=Sample'></button><span class=magnet-size>2.5 GB</span></li>" +
                "<li><textarea>" + URI_B + "</textarea></li></ul></div><section class=related>" +
                "<a href='" + URI_C + "'>相关推荐</a><img src='else.webp'></section></main>";
        Crawler.Movie movie = site.parseDetail(item, item.url, html);
        check(movie.title.equals("测试片 Sample") && movie.summary.equals("甲与乙相遇。"));
        check(movie.images.size() == 1 && movie.images.get(0).equals("https://www.jyhui.net/cover.webp"));
        check(movie.magnets.size() == 2 && movie.magnets.contains(URI_A + "&dn=Sample"));
        check(movie.releases.size() == 2 && movie.releases.get(0).label.equals("Sample.2160p"));
        check(movie.releases.get(0).format.equals("WEB-4K") && movie.releases.get(0).size.equals("2.5 GB"));
        check(movie.releases.get(1).label.isEmpty() && movie.status == Crawler.ResourceStatus.MAGNETS_FOUND);
        String quark = "https://pan.quark.cn/s/sample?pwd=AB12";
        String share = html.replace("<ul class=magnet-list>", "<button data-clipboard-text='" + quark
                + "'>复制</button><ul class=magnet-list>");
        check(site.parseDetail(item, item.url, share).resourcePages.contains(quark));
        rejects(() -> site.parseDetail(item, "https://www.jyhui.net/movie/41/", html));
        rejects(() -> site.parseList(site.firstPage(), "<form id=join-form></form>"));
        rejects(() -> site.parseList(site.firstPage(), grid + "<div class=movie-pagination><a href='https://other.example'>下一页</a></div>"));
    }

    @org.junit.Test public void verifyBugu() throws IOException {
        MemberSite site = site(MemberSite.Source.BUGUTV);
        String grid = "<div class=archive><div class=posts-wrapper><article class=post-grid>" +
                "<h2 class=entry-title><a href='/42.html'>虚构影片</a></h2></article></div></div>";
        Crawler.Page result = site.parseList(site.firstPage(), grid + "<nav class=pagination>" +
                "<a class=next href='/4kmovie/page/2'>下一页</a></nav>");
        check(result.items.size() == 1 && result.nextPage.endsWith("/4kmovie/page/2"));
        check(result.items.get(0).title.equals("虚构影片"));
        for (MemberSite.BuguFeed feed : MemberSite.BuguFeed.values()) {
            MemberSite category = new MemberSite(MemberSite.Source.BUGUTV, feed.url,
                    url -> new MemberSite.LoadedPage(url, grid));
            check(category.list(feed.url).items.get(0).id.equals("42"));
        }
        check(site.parseList(result.nextPage, grid).nextPage == null);
        Crawler.Item item = result.items.get(0);
        String intro = "<article class=article-content id=post-42><h1 class=entry-title>海风</h1><div class=entry-content>" +
                "<figure><img src='data:image/gif;base64,NA' data-src='/cover.jpg'></figure>" +
                "<p>◎译名 海风</p><p>◎简　　介</p><p>第一段。</p><p>第二段。</p><p>◎获奖情况</p><p>某奖项。</p>";
        String end = "<div class=content-template><a href='" + URI_C + "'>示例</a><img src='/help.png'></div></div></article>";
        String content = "<div class=ripay-content><div>示例.2160p【7.8GB】<br><a href='" + URI_A + "'>" + URI_A + "</a>" +
                "<p>示例.1080p【2 GiB】<br><a href='" + URI_B + "'>" + URI_B + "</a></p></div></div>";
        Crawler.Movie movie = site.parseDetail(item, item.url, intro + content + end);
        check(movie.summary.equals("第一段。\n第二段。") && movie.images.size() == 1);
        check(movie.magnets.size() == 2 && movie.releases.size() == 2 && movie.resourcePages.isEmpty());
        check(movie.releases.get(0).label.equals("示例.2160p") && movie.releases.get(1).size.equals("2 GiB"));
        check(site.parseDetail(item, item.url, intro + end).status == Crawler.ResourceStatus.NO_LINKS);
        String purchase = "<div class=ripay-content>购买后查看</div>";
        check(site.parseDetail(item, item.url, intro + purchase + end).status == Crawler.ResourceStatus.ACCESS_REQUIRED);
        String cloud = "<div class=ripay-content><a href='https://drive.example/s/1'>网盘</a></div>";
        check(site.parseDetail(item, item.url, intro + cloud + end).status == Crawler.ResourceStatus.LINKS_ONLY);
        rejects(() -> site.parseDetail(item, item.url, intro + "<div class=ripay-content>登录后可查看</div>" + end));
        rejects(() -> site.parseList(site.firstPage(), "<form id=loginform></form>"));
        rejects(() -> site.parseList("https://www.bugutv.vip/4ktv", grid));
    }

    private interface IoTask { void run() throws IOException; }
    private static void rejects(IoTask task) throws IOException {
        try { task.run(); } catch (IOException expected) { return; }
        throw new AssertionError("预期抛出页面校验错误");
    }
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
}

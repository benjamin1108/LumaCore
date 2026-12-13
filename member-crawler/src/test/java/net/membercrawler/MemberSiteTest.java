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
        check(movie.releases.size() == 2 && movie.releases.get(0).label.equals("Sample"));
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

    private static java.util.List<Crawler.Magnet> versions(String content) throws IOException {
        MemberSite site = site(MemberSite.Source.BUGUTV);
        Crawler.Item item = new Crawler.Item("42", "https://www.bugutv.vip/42.html");
        Crawler.Movie movie = site.parseDetail(item, item.url, "<article class=article-content id=post-42>"
                + "<h1 class=entry-title>虚构影片</h1><div class=entry-content><div class=ripay-content>"
                + content + "</div></div></article>");
        for (int i = 0; i < movie.magnets.size(); i++)
            check(movie.magnets.get(i).equals(movie.releases.get(i).uri));
        return movie.releases;
    }

    @org.junit.Test public void magnetMetadataHasPriorityOverPageText() throws IOException {
        String link = URI_A + "&dn=%E6%B5%B7%E9%A3%8E+Part%2B1.2160p.BluRay.mkv"
                + "&xl=1610612736&tr=https%3A%2F%2Ftracker.invalid%2Fprivate%3Fpass%3Dsecret";
        Crawler.Magnet version = versions("<a href='" + link.replace("&", "&amp;")
                + "'>不同的标题.1080p【42 GB】</a>").get(0);
        check(version.uri.equals(link));
        check(version.label.equals("海风 Part+1.2160p.BluRay.mkv"));
        check(version.format.equals("2160p") && version.size.equals("1.5 GiB"));
        Crawler.Magnet plain = versions("<pre>" + link + "</pre>").get(0);
        check(plain.label.equals(version.label) && plain.size.equals(version.size));
        check(plain.uri.equals(link));
    }

    @org.junit.Test public void buguPlainTextAndNestedControlsKeepLabelsLocal() throws IOException {
        java.util.List<Crawler.Magnet> rows = versions("<pre><code>First.2160p.WEB-DL.mkv 【18.2 GB】\n"
                + URI_A + "\nSecond.1080p.mkv [3.4GiB] " + URI_B + "\n" + URI_C + "</code></pre>");
        check(rows.size() == 3);
        check(rows.get(0).label.equals("First.2160p.WEB-DL.mkv") && rows.get(0).size.equals("18.2 GB"));
        check(rows.get(1).label.equals("Second.1080p.mkv") && rows.get(1).size.equals("3.4GiB"));
        check(rows.get(2).label.isEmpty() && rows.get(2).size.isEmpty());
        rows = versions("<p><strong>资源名：第三版.4K.mkv</strong></p><p>大小：7.5 GB</p>"
                + "<div><span><button data-clipboard-text='" + URI_A + "'><em>复制磁力链接</em></button></span></div>"
                + "<p>匿名内容</p><div><input value='" + URI_B + "'></div>"
                + "<p>末版.BluRay.1080p【8GB】<br><a href='" + URI_C + "'>点击下载</a></p>");
        check(rows.get(0).label.equals("第三版.4K.mkv") && rows.get(0).size.equals("7.5 GB"));
        check(rows.get(0).format.equals("4K") && rows.get(1).label.isEmpty());
        check(rows.get(2).label.equals("末版.BluRay.1080p") && rows.get(2).size.equals("8GB"));
        rows = versions("<p><a href='" + URI_A + "'>第一版.mkv</a> [2 GB] "
                + "<a href='" + URI_B + "'>第二版.mkv</a>【6GB】 <a href='" + URI_C + "'>磁力下载</a></p>");
        check(rows.get(0).size.equals("2 GB") && rows.get(1).size.equals("6GB"));
        check(rows.get(2).size.isEmpty() && rows.get(2).label.isEmpty());
    }

    @org.junit.Test public void buguFilenameOutsideMemberCardBelongsToItsFirstMagnetOnly() throws IOException {
        MemberSite site = site(MemberSite.Source.BUGUTV);
        Crawler.Item item = new Crawler.Item("42", "https://www.bugutv.vip/42.html");
        String filename = "Blade.Runner.2099.S01.2160p.AMZN.WEB-DL.DV.HDR10+.DDP5.1.Atmos.H265.MP4-BTM";
        String prefix = "<article class=article-content id=post-42><h1 class=entry-title>剧集</h1><div class=entry-content>"
                + "<p><strong>磁力链接下载：</strong></p><p><strong>4K Web 杜比视界</strong></p><p>"
                + filename + "【53.50GB】<br></p>";
        String inside = "<div class='ripay-content card mb-4'><div class=card-body><div>";
        String end = "</div></div></div>";
        String a = "<a href='" + URI_A + "'>" + URI_A + "</a>";
        String b = "<a href='" + URI_B + "'>" + URI_B + "</a>";
        String c = "<a href='" + URI_C + "'>" + URI_C + "</a>";
        java.util.List<Crawler.Magnet> rows = site.parseDetail(item, item.url, prefix + inside + a + "<br>" + b
                + end + "<p>Another.S02.1080p.mkv【17GB】</p>" + inside + c + end).releases;
        check(rows.size() == 3);
        check(rows.get(0).label.equals(filename) && rows.get(0).size.equals("53.50GB"));
        check(rows.get(0).format.equals("2160p") && rows.get(0).uri.equals(URI_A));
        check(rows.get(1).label.isEmpty() && rows.get(1).size.isEmpty());
        check(rows.get(2).label.equals("Another.S02.1080p.mkv") && rows.get(2).size.equals("17GB"));
        rows = site.parseDetail(item, item.url, prefix + inside + "Inside.S01E01.1080p【3GB】<br>" + a
                + "<p>Inside.S01E02.1080p【4GB】<br>" + b + "</p>" + end).releases;
        check(rows.get(0).label.equals("Inside.S01E01.1080p") && rows.get(1).size.equals("4GB"));
        for (String gap : new String[]{"<hr>", "<p>口令：test.4K【7GB】</p>", "<p>推荐内容</p>", "<p></p>"}) {
            Crawler.Magnet result = site.parseDetail(item, item.url, prefix + gap + inside + a + end).releases.get(0);
            check(result.label.isEmpty() && result.size.isEmpty());
        }
    }

    @org.junit.Test public void malformedOrPrivateFieldsNeverBecomeLabels() throws IOException {
        for (String value : new String[]{"%E6%A", "%E6%B5", "https%3A%2F%2Fprivate.invalid%2Fcode",
                "%E6%8F%90%E5%8F%96%E7%A0%81%3Aexample", "magnet%3A%3Fxt%3Dprivate", "pwd%3Dexample",
                "fake%0Asensitive", "%252F%252Fprivate"}) {
            String uri = URI_A + "&dn=" + value + "&xl=9999999999999999999";
            Crawler.Magnet version = versions("<p>密码：fake 4K</p><p>" + uri + "</p>").get(0);
            check(version.label.isEmpty() && version.size.isEmpty() && version.uri.equals(uri));
        }
        Crawler.Magnet version = versions("<p>正确.720p.mkv【3 GB】<br>" + URI_A + "&dn=%GG&xl=0</p>").get(0);
        check(version.label.equals("正确.720p.mkv") && version.size.equals("3 GB"));
    }

    private interface IoTask { void run() throws IOException; }
    private static void rejects(IoTask task) throws IOException {
        try { task.run(); } catch (IOException expected) { return; }
        throw new AssertionError("预期抛出页面校验错误");
    }
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
}

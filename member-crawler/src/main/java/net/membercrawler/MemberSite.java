package net.membercrawler;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 极影会的电影库和布谷 TV 的电影分类。每个实例对应一个列表入口。 */
public final class MemberSite implements Crawler.Site {
    public static final class LoginRequired extends IOException {
        private static final long serialVersionUID = 1L;
        LoginRequired() { super("站点需要重新验证"); }
    }

    public enum Source {
        JYHUI("jyhui", "www.jyhui.net", "https://www.jyhui.net/?type=movie&sort_by=update_time", "/movie/([0-9]+)/?"),
        BUGUTV("bugutv", "www.bugutv.vip", "https://www.bugutv.vip/4kmovie", "/([0-9]+)\\.html");

        public final String id, host, firstPage;
        private final Pattern detailPath;

        Source(String id, String host, String firstPage, String detailPath) {
            this.id = id;
            this.host = host;
            this.firstPage = firstPage;
            this.detailPath = Pattern.compile(detailPath);
        }

        public boolean allows(String url) {
            if (url == null) return false;
            try {
                URI uri = URI.create(url);
                return "https".equalsIgnoreCase(uri.getScheme()) && host.equalsIgnoreCase(uri.getHost())
                        && uri.getRawUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443);
            } catch (IllegalArgumentException e) { return false; }
        }
    }

    public enum BuguFeed {
        MOVIE_4K("/4kmovie"), UHD_DISC("/4kuhd"), BLURAY_MOVIE("/bluraymovie/bluray-movie"),
        BLURAY_3D("/bluraymovie/3dmovie");

        public final String url;
        BuguFeed(String path) { this.url = "https://www.bugutv.vip" + path; }
    }

    /** 宿主可返回 WebView 完成页面渲染后的地址和 HTML。引擎可以并发调用此接口。 */
    public interface PageLoader { LoadedPage load(String url) throws IOException; }

    public static final class LoadedPage {
        public final String finalUrl, html;
        public LoadedPage(String finalUrl, String html) { this.finalUrl = finalUrl; this.html = html; }
    }

    private interface DocumentLoader { Document load(String url) throws IOException; }

    private static final Pattern INTRO = Pattern.compile("(?:◎\\s*)?(?:剧情\\s*)?简[\\s\\p{Z}]*介[\\s\\p{Z}：:]*");
    private static final Pattern INTRO_END = Pattern.compile("◎|磁力链接下载|网盘下载|资源下载|影片截图|新手帮助区");
    private static final Pattern LOGIN = Pattern.compile("(?:请先登录|登录后(?:方可|才能|可)?(?:查看|下载)|登录查看|登录后刷新)");
    private static final Pattern LOCKED = Pattern.compile("(?:隐藏内容|开通会员|升级会员|购买后|解锁后|立即购买|付费阅读|购买查看|仅限会员)");

    private final Source source;
    private final String firstPage;
    private final DocumentLoader loader;

    public MemberSite(Source source, SiteHttpClient client) { this(source, source.firstPage, client); }

    public MemberSite(Source source, String firstPage, SiteHttpClient client) {
        this(source, firstPage, (DocumentLoader) url -> {
            SiteHttpClient.Response response = client.get(URI.create(url));
            return Jsoup.parse(new ByteArrayInputStream(response.body), null, response.uri.toString());
        });
    }

    public MemberSite(Source source, String firstPage, PageLoader loader) {
        this(source, firstPage, (DocumentLoader) url -> {
            LoadedPage page = loader.load(url);
            if (page == null || page.finalUrl == null || page.html == null) throw new IOException("页面加载器未返回完整页面");
            return Jsoup.parse(page.html, page.finalUrl);
        });
    }

    private MemberSite(Source source, String firstPage, DocumentLoader loader) {
        this.source = source;
        this.firstPage = firstPage;
        this.loader = loader;
        if (!source.allows(firstPage)) throw new IllegalArgumentException("列表入口必须是本站 HTTPS 地址");
    }

    @Override public String id() { return source.id; }
    @Override public String firstPage() { return firstPage; }

    @Override public Crawler.Page list(String pageUrl) throws IOException {
        requireListAddress(pageUrl);
        return readList(loader.load(pageUrl));
    }

    @Override public Crawler.Movie detail(Crawler.Item item) throws IOException {
        requireDetailAddress(item, item.url);
        return readDetail(item, loader.load(item.url));
    }

    public Crawler.Page parseList(String pageUrl, String html) throws IOException {
        return readList(Jsoup.parse(html, pageUrl));
    }

    public Crawler.Movie parseDetail(Crawler.Item item, String pageUrl, String html) throws IOException {
        return readDetail(item, Jsoup.parse(html, pageUrl));
    }

    Crawler.Page readList(Document doc) throws IOException {
        requireMemberPage(doc);
        requireListAddress(doc.location());
        boolean jy = source == Source.JYHUI;
        Element grid = doc.selectFirst(jy ? "#movie-grid" : ".archive .posts-wrapper");
        if (grid == null) throw new IOException("未找到电影列表，请检查登录状态和页面结构");
        Elements links = grid.select(jy ? ".movie-card > a[href]" : "article.post-grid .entry-title a[href]");
        Map<String, Crawler.Item> unique = new LinkedHashMap<>();
        for (Element a : links) {
            String url = MemberHtml.httpUrl(a, "href");
            String id = detailId(url);
            if (id == null || unique.containsKey(id)) continue;
            // Let the TV show the feed immediately and fetch the member links only on selection.
            Element card = a.closest(jy ? ".movie-card" : "article.post-grid");
            Element image = card.selectFirst("img");
            String title = a.attr("title").trim();
            if (title.isEmpty()) title = jy ? card.select(".movie-title, h2, h3").text() : a.text();
            if (title.isEmpty() && image != null) title = image.attr("alt").trim();
            if (title.isEmpty()) title = a.text();
            unique.put(id, new Crawler.Item(id, url, title, image == null ? "" : MemberHtml.imageUrl(image)));
        }
        if (unique.isEmpty()) throw new IOException("已找到列表容器，未识别到影片条目");
        Elements navigation = doc.select(jy ? ".movie-pagination a[href]" : ".pagination a[href]");
        String next = null;
        for (Element a : navigation) {
            if (a.hasClass("next") || a.text().trim().equals("下一页")) {
                next = MemberHtml.httpUrl(a, "href");
                requireListAddress(next);
                break;
            }
        }
        return new Crawler.Page(new ArrayList<>(unique.values()), next);
    }

    private Crawler.Movie readDetail(Crawler.Item item, Document doc) throws IOException {
        requireMemberPage(doc);
        requireDetailAddress(item, doc.location());
        boolean jy = source == Source.JYHUI;
        Element article = doc.selectFirst(jy ? ".movie-detail-container" : "article.article-content#post-" + item.id);
        if (article == null) throw new IOException("未找到影片正文，请检查登录状态和页面结构");
        String title = article.select(jy ? "h1.archive-movie-title" : "h1.entry-title").text();
        Element fullTitle = jy ? article.selectFirst("h1.archive-movie-title[title]") : null;
        if (fullTitle != null && !fullTitle.attr("title").trim().isEmpty()) title = fullTitle.attr("title").trim();
        if (title.isEmpty()) throw new IOException("未找到影片标题");
        Element content = jy ? article : article.selectFirst(".entry-content");
        if (content == null) throw new IOException("未找到影片内容区");
        if (!jy) content.select(".content-template, .post-note, .entry-share, .widget, .sidebar").remove();

        String summary = jy ? content.select(".archive-summary p").text() : buguSummary(content);
        Set<String> images = new LinkedHashSet<>();
        Elements stills = content.select(jy ? ".archive-main-poster img, .archive-summary img" : "figure img, p img");
        for (Element img : stills) {
            String url = MemberHtml.imageUrl(img);
            if (!url.isEmpty()) images.add(url);
        }
        if (images.isEmpty()) {
            String url = MemberHtml.httpUrl(doc.selectFirst("meta[property=og:image]"), "content");
            if (!url.isEmpty()) images.add(url);
        }
        Element resources = jy ? content.selectFirst(".movie-downloads") : content;
        Map<String, Crawler.Magnet> releases = MemberHtml.releases(resources, jy);
        Set<String> magnets = releases.keySet();
        Set<String> pages = new LinkedHashSet<>();
        if (resources != null) {
            for (Element a : resources.select(jy ? ".magnet-list a[href]" : ".ripay-content a[href], a[download][href]")) {
                String url = MemberHtml.httpUrl(a, "href");
                if (!url.isEmpty()) pages.add(url);
            }
            // Some member pages put the share on a copy button instead of a download anchor.
            for (Element link : resources.select("a[href], [data-clipboard], [data-clipboard-text], input[value]")) {
                for (String attribute : new String[]{"href", "data-clipboard", "data-clipboard-text", "value"}) {
                    String value = link.attr(attribute).trim();
                    if (value.startsWith("https://pan.quark.cn/s/")) pages.add(value);
                }
            }
        }
        String gate = resources == null ? "" : resources.text();
        if (magnets.isEmpty() && pages.isEmpty() && LOGIN.matcher(gate).find()) throw new LoginRequired();
        Crawler.ResourceStatus status;
        if (!magnets.isEmpty()) status = Crawler.ResourceStatus.MAGNETS_FOUND;
        else if (!pages.isEmpty()) status = Crawler.ResourceStatus.LINKS_ONLY;
        else if (LOCKED.matcher(gate).find()) status = Crawler.ResourceStatus.ACCESS_REQUIRED;
        else status = Crawler.ResourceStatus.NO_LINKS;
        return new Crawler.Movie(title, summary, new ArrayList<>(images), new ArrayList<>(magnets), status,
                new ArrayList<>(pages), new ArrayList<>(releases.values()));
    }

    private static String buguSummary(Element content) {
        StringBuilder summary = new StringBuilder();
        boolean collecting = false;
        for (Element block : content.children()) {
            if (!block.tagName().equals("p")) {
                if (collecting) break;
                continue;
            }
            String paragraph = block.text();
            if (!collecting) {
                Matcher intro = INTRO.matcher(paragraph);
                if (!intro.find()) continue;
                collecting = true;
                paragraph = paragraph.substring(intro.end()).trim();
            }
            Matcher end = INTRO_END.matcher(paragraph);
            boolean finished = end.find();
            String piece = finished ? paragraph.substring(0, end.start()).trim() : paragraph;
            if (!piece.isEmpty()) {
                if (summary.length() > 0) summary.append('\n');
                summary.append(piece);
            }
            if (finished) break;
        }
        return summary.toString();
    }

    private String detailId(String url) {
        if (!source.allows(url)) return null;
        Matcher match = source.detailPath.matcher(URI.create(url).getRawPath());
        return match.matches() ? match.group(1) : null;
    }

    private void requireDetailAddress(Crawler.Item item, String url) throws IOException {
        if (!item.id.equals(detailId(url))) throw new IOException("详情页跳转离开了原影片，请检查会话");
    }

    private static void requireMemberPage(Document doc) throws IOException {
        if (doc.selectFirst("form#loginform, form#loginForm, form#join-form") != null) {
            throw new LoginRequired();
        }
    }

    private void requireListAddress(String url) throws IOException {
        if (!source.allows(url)) throw new IOException("列表跳转离开了站点");
        String path = URI.create(url).getRawPath().replaceFirst("/+$", "");
        String feed = URI.create(firstPage).getRawPath().replaceFirst("/+$", "");
        if (!path.equals(feed) && !(source == Source.BUGUTV && path.matches(Pattern.quote(feed) + "/page/[0-9]+"))) {
            throw new IOException("列表跳转离开了当前分类");
        }
    }
}

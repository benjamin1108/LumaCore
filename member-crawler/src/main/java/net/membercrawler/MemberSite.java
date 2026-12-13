package net.membercrawler;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.Collections;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One site and one immutable feed, including its search or category constraints. */
public final class MemberSite implements Crawler.Site {
    /** A known list format or navigation failure. Only fixed strings are shown on TV. */
    public static final class ListException extends IOException {
        private static final long serialVersionUID = 1L;
        private ListException(String message) { super(message); }
    }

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

    public static String searchPage(Source source, String text) {
        String keyword = text.trim();
        if (keyword.isEmpty()) return source.firstPage;
        try {
            String encoded = URLEncoder.encode(keyword, "UTF-8").replace("+", "%20");
            return source == Source.JYHUI ? "https://" + source.host + "/search-results/?keyword=" + encoded
                    : "https://" + source.host + "/?s=" + encoded;
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }

    /** 用于离线测试或宿主提供的页面加载器。 */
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
    private final String keyword;
    private final DocumentLoader loader;

    public MemberSite(Source source, SiteHttpClient client) { this(source, source.firstPage, client); }

    public MemberSite(Source source, String firstPage, SiteHttpClient client) {
        this(source, firstPage, (DocumentLoader) url -> {
            URI target = URI.create(url);
            SiteHttpClient.Response response = source == Source.BUGUTV && !query(target, "s").isEmpty()
                    ? client.getSearch(target, 6300) : client.get(target);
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
        keyword = query(URI.create(firstPage), source == Source.JYHUI ? "keyword" : "s");
    }

    @Override public String id() { return source.id; }
    @Override public String firstPage() { return firstPage; }

    @Override public Crawler.Page list(String pageUrl) throws IOException {
        requireListAddress(pageUrl);
        Crawler.Page page = readList(loader.load(pageUrl));
        if (source != Source.BUGUTV || !URI.create(firstPage).getPath().equals("/4kzhuanti")) return page;
        // The editor's article links to collections in a specific order but omits their artwork.
        // One catalogue request supplies covers for the whole row, without opening each collection.
        String all = "https://" + source.host + "/series";
        try {
            Crawler.Page covers = new MemberSite(source, all, loader).list(all);
            Map<String, Crawler.Item> lookup = new LinkedHashMap<>();
            for (Crawler.Item item : covers.items) lookup.put(item.id, item);
            List<Crawler.Item> featured = new ArrayList<>();
            for (Crawler.Item item : page.items) featured.add(lookup.getOrDefault(item.id, item));
            return new Crawler.Page(featured, null);
        } catch (LoginRequired | java.io.InterruptedIOException e) {
            throw e;
        } catch (IOException unavailable) {
            return page;
        }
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
        String path = URI.create(firstPage).getPath().replaceFirst("/+$", "");
        if (path.equals(jy ? "/playlist" : "/series") || !jy && path.equals("/4kzhuanti"))
            return collections(doc, jy, path.equals("/4kzhuanti"));
        boolean playlist = jy && isCollection(source, firstPage);
        Element grid = doc.selectFirst(playlist ? ".playlist-list" : jy ? "#movie-grid" : ".posts-wrapper");
        if (!jy && !keyword.isEmpty() && grid == null && doc.body().text().trim().isEmpty())
            throw new ListException("站点暂未返回搜索结果，请稍后重试");
        if (grid == null &&
                (doc.selectFirst(".no-results, .no-posts, .no-movies, .empty-results") != null
                 || doc.text().matches("(?s).*(未找到|没有找到|没有符合|暂无相关|没有相关|未搜索到|暂无影片).*")))
            return new Crawler.Page(Collections.emptyList(), null);
        if (grid == null) throw new ListException("未识别到影片列表，请稍后重试");
        Elements links = grid.select(playlist ? "a.movie-item[href]" : jy ? ".movie-card > a[href]"
                : "article.post-grid .entry-title a[href]");
        Map<String, Crawler.Item> unique = new LinkedHashMap<>();
        for (Element a : links) {
            String url = MemberHtml.httpUrl(a, "href");
            if (playlist && source.allows(url)) {
                URI entry = URI.create(url);
                String movie = query(entry, "movie_id");
                if (entry.getPath().equals("/") && movie.matches("[0-9]+")) url = "https://" + source.host + "/movie/" + movie;
            }
            String id = detailId(url);
            if (id == null || unique.containsKey(id)) continue;
            // Let the TV show the feed immediately and fetch the member links only on selection.
            Element card = playlist ? a : a.closest(jy ? ".movie-card" : "article.post-grid");
            Element image = card.selectFirst("img");
            String title = a.attr("title").trim();
            if (playlist) title = card.select(".item-title").text().replaceFirst("^\\d+[.、]\\s*", "");
            if (title.isEmpty() && jy) title = card.select(".card-main-title").text();
            if (title.isEmpty()) title = jy ? card.select(".movie-title, h2, h3").text() : a.text();
            if (title.isEmpty() && image != null) title = image.attr("alt").trim();
            if (title.isEmpty()) title = a.text();
            unique.put(id, new Crawler.Item(id, url, title, image == null ? "" : MemberHtml.imageUrl(image)));
        }
        if (unique.isEmpty() && (!links.isEmpty() || keyword.isEmpty() && !path.equals("/search-results")
                && grid.selectFirst(".no-results, .no-posts, .no-movies, .empty-results") == null))
            throw new ListException("未识别到影片条目，请稍后重试");
        Set<String> tags = new LinkedHashSet<>();
        if (!jy) {
            for (Element a : doc.select("main ul.filter a[href*=/tag/]")) {
                String url = MemberHtml.httpUrl(a, "href");
                String label = a.text().trim();
                if (source.allows(url) && label.matches("[\\p{L}\\p{N}]{1,12}")
                        && URI.create(url).getPath().replaceFirst("/+$", "").equals("/tag/" + label)) tags.add(label);
            }
        }
        return new Crawler.Page(new ArrayList<>(unique.values()), next(doc, jy ? ".movie-pagination" : ".pagination"),
                new ArrayList<>(tags));
    }

    public static boolean isCollection(Source source, String url) {
        if (!source.allows(url)) return false;
        URI uri = URI.create(url);
        String path = uri.getPath();
        return uri.getRawQuery() == null && !path.contains("\\") && !path.contains("/.")
                && path.matches((source == Source.JYHUI ? "/playlist/" : "/series/") + "[^/]+/?");
    }

    private Crawler.Page collections(Document doc, boolean jy, boolean featured) throws IOException {
        Map<String, Crawler.Item> unique = new LinkedHashMap<>();
        String selector = jy ? ".playlist-grid a.playlist-card[href]" : featured
                ? ".entry-content a[href]" : ".series-item .series-item-title a[href]";
        for (Element a : doc.select(selector)) {
            String url = MemberHtml.httpUrl(a, "href");
            if (!isCollection(source, url)) continue;
            Element card = jy || featured ? a : a.closest(".series-item");
            Element image = card.selectFirst(jy ? "img.hero-poster, img" : ".series-item-thumb img, img");
            String title = jy ? a.select(".card-title").text() : a.text();
            String id = URI.create(url).getPath().replaceFirst("/+$", "");
            if (!title.isEmpty()) unique.put(id, new Crawler.Item(id, url, title, image == null ? "" : MemberHtml.imageUrl(image)));
        }
        if (unique.isEmpty()) throw new ListException(jy ? "未识别到专题影单" : "未识别到合辑");
        return new Crawler.Page(new ArrayList<>(unique.values()), featured ? null
                : next(doc, jy ? ".playlist-pagination" : ".pagination"));
    }

    private String next(Document doc, String selector) throws IOException {
        Elements navigation = doc.select(selector + " a[href]");
        String next = null;
        for (Element a : navigation) {
            if (a.hasClass("next") || a.text().trim().equals("下一页")) {
                String link = MemberHtml.httpUrl(a, "href");
                requireListAddress(link, true);
                URI uri = URI.create(link);
                URI first = URI.create(firstPage);
                if (source == Source.JYHUI && !first.getPath().startsWith("/playlist/")) {
                    next = nextJyPage(link);
                } else {
                    next = "https://" + source.host + uri.getRawPath()
                            + (first.getRawQuery() == null ? "" : "?" + first.getRawQuery());
                }
                break;
            }
        }
        return next;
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

    private static String query(URI uri, String key) {
        String query = uri.getRawQuery();
        if (query == null) return "";
        for (String pair : query.split("&")) {
            if (!pair.startsWith(key + "=")) continue;
            try {
                return URLDecoder.decode(pair.substring(key.length() + 1), "UTF-8");
            } catch (java.io.UnsupportedEncodingException impossible) {
                throw new AssertionError(impossible);
            }
        }
        return "";
    }

    // JY advertises ?paged=N but redirects to /page/N/?...&paged=N.
    // Rebuild each cursor on the original list, never on the previous page's path.
    private String nextJyPage(String link) throws IOException {
        URI uri = URI.create(link);
        String number = query(uri, "paged");
        if (number.isEmpty()) number = uri.getRawPath().replaceFirst("^.*/page/", "").replaceFirst("/$", "");
        if (!number.matches("[1-9][0-9]{0,6}")) throw new ListException("站点的下一页地址无效");
        return firstPage + (firstPage.contains("?") ? "&" : "?") + "paged=" + number;
    }

    private void requireListAddress(String url) throws IOException {
        requireListAddress(url, false);
    }

    private void requireListAddress(String url, boolean navigation) throws IOException {
        if (!source.allows(url)) throw new ListException("列表跳转离开了站点");
        URI uri = URI.create(url);
        URI first = URI.create(firstPage);
        String path = uri.getPath().replaceFirst("/+$", "");
        String feed = first.getPath().replaceFirst("/+$", "");
        if (!path.equals(feed) && !path.matches(Pattern.quote(feed) + "/page/[1-9][0-9]{0,6}"))
            throw new ListException("列表跳转离开了当前分类");
        for (String key : source == Source.JYHUI
                ? new String[]{"type", "res_filter", "genre", "region", "special_category", "movie_year", "sort_by", "keyword"}
                : new String[]{"order", "s"}) {
            String value = query(uri, key);
            // Some next links omit active filters. They are restored before the actual request.
            if (navigation && value.isEmpty()) continue;
            if (!value.equals(query(first, key))) throw new ListException(
                    key.equals("keyword") || key.equals("s") ? "站点未保留搜索条件" : "列表跳转离开了当前分类");
        }
    }
}

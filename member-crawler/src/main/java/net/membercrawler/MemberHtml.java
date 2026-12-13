package net.membercrawler;

import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeVisitor;

import static net.membercrawler.MagnetInfo.PRIVATE;
import static net.membercrawler.MagnetInfo.QUALITY;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 从文章里读取页面已给出的链接和图片。所有方法都在本地解析 HTML。 */
final class MemberHtml {
    private static final Pattern TEXT_MAGNET = Pattern.compile(
            "magnet:\\?[^\\s\\p{Z}<>\"“”‘’，。；、【】（）]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern TORRENT_TOPIC = Pattern.compile(
            "(?:^|&)xt=(?:urn:|urn%3a)(?:btih|btmh)(?::|%3a)[a-z0-9]+(?:&|$)",
            Pattern.CASE_INSENSITIVE);

    private MemberHtml() {}

    private static final String[] LINK_ATTRIBUTES = {"href", "data-clipboard", "data-clipboard-text", "value"};
    private static final Pattern RELEASE = Pattern.compile(
            "(?i)\\.(?:mkv|mp4|m2ts|ts|iso|avi|mov|torrent)\\b|blu[. -]?ray|web[. -]?(?:dl|rip)|"
            + "remux|[hx][. -]?26[45]|HEVC|蓝光|原盘");
    private static final Pattern SIZE = Pattern.compile(
            "(?i)(?:文件大小|大小|体积)?\\s*[:：]?\\s*[【\\[(（]?\\s*(\\d{1,6}(?:[.,]\\d+)?\\s*(?:[KMGT]i?B|[GMT]))"
            + "(?![a-z0-9])\\s*[】\\])）]?");
    private static final Pattern ACTION = Pattern.compile(
            "(?i)(?:点击|一键)?(?:复制|立即)?(?:磁力链?接?|磁链|下载地址|链接|下载|复制|copy|magnet|download)"
            + "(?:下载|链接|地址|复制)?[：:\\s]*$");
    private static final Pattern LEADING = Pattern.compile("^(?:文件名|资源名|名称|版本名)\\s*[：:]\\s*");

    static Map<String, Crawler.Magnet> releases(Element scope, boolean jy) {
        ReleaseReader reader = new ReleaseReader(jy);
        if (scope != null) scope.traverse(reader);
        return reader.rows;
    }

    // Read the document in display order. Every URI consumes its own preceding caption,
    // even when the same URI also occurs on a copy button or in a nested text node.
    private static final class ReleaseReader implements NodeVisitor {
        final Map<String, Crawler.Magnet> rows = new LinkedHashMap<>();
        final StringBuilder line = new StringBuilder();
        final boolean jy;
        String previous = "";
        Crawler.Magnet precedingLink;
        Element control;

        ReleaseReader(boolean jy) { this.jy = jy; }

        @Override public void head(Node node, int depth) {
            if (node instanceof TextNode) {
                if (control != null) return;
                String text = ((TextNode) node).getWholeText();
                Matcher magnet = TEXT_MAGNET.matcher(text);
                int offset = 0;
                while (magnet.find()) {
                    append(text.substring(offset, magnet.start()));
                    add((Element) node.parent(), magnet.group(), "");
                    offset = magnet.end();
                }
                append(text.substring(offset));
            } else if (node instanceof Element) {
                Element element = (Element) node;
                if (element.isBlock() || element.normalName().equals("br")) endLine();
                if (boundary(element) && !hasExternalCaption(element)) previous = "";
                for (String key : LINK_ATTRIBUTES) {
                    String value = element.attr(key).trim();
                    if (!value.regionMatches(true, 0, "magnet:?", 0, 8)) continue;
                    String caption = element.text();
                    if (clean(caption).isEmpty()) caption = element.attr("title");
                    if (clean(caption).isEmpty()) caption = element.attr("data-filename");
                    add(element, value, caption);
                    if (control == null && (element.normalName().equals("a")
                            || element.normalName().equals("button"))) control = element;
                }
            }
        }

        @Override public void tail(Node node, int depth) {
            if (control == node) control = null;
            if (!(node instanceof Element)) return;
            Element element = (Element) node;
            if (element.isBlock()) endLine();
            if (boundary(element)) previous = "";
        }

        private boolean boundary(Element element) {
            return element.hasClass("ripay-content") || element.normalName().equals("li")
                    || element.normalName().equals("tr") || element.normalName().equals("hr");
        }

        // Bugu sometimes puts the filename and size in <p>…<br></p> immediately BEFORE
        // the member card. Carry only that one caption. The first link consumes it, and
        // a caption inside the card still supersedes it. Never cross a second boundary.
        private boolean hasExternalCaption(Element element) {
            if (jy || !element.hasClass("ripay-content") || previous.isEmpty()) return false;
            Element paragraph = element.previousElementSibling();
            if (paragraph == null || !paragraph.normalName().equals("p")
                    || !previous.equals(clean(paragraph.text()))) return false;
            boolean release = RELEASE.matcher(previous).find();
            boolean quality = QUALITY.matcher(previous).find();
            return (release || quality) && (SIZE.matcher(previous).find() || release && quality);
        }

        private void append(String text) {
            int start = 0;
            for (int i = 0; i < text.length(); i++) {
                if (text.charAt(i) == '\n' || text.charAt(i) == '\r') {
                    line.append(text, start, i);
                    endLine();
                    start = i + 1;
                }
            }
            line.append(text, start, text.length());
        }

        private void endLine() {
            Crawler.Magnet inline = precedingLink;
            precedingLink = null;
            String value = line.toString().trim();
            line.setLength(0);
            if (value.isEmpty()) return;
            if (PRIVATE.matcher(value).find()) {
                previous = "";
                return;
            }
            String next = clean(value);
            if (next.isEmpty()) return;
            // "<a>First.mkv</a> [2 GB] <a>Second.mkv</a>" — the trailing size
            // belongs to the first link and may never be borrowed by the second.
            if (inline != null && SIZE.matcher(next).matches()) {
                if (inline.size.isEmpty()) rows.put(inline.uri, new Crawler.Magnet(
                        inline.uri, inline.label, inline.format, sizeOf(next)));
                return;
            }
            // A size can be on its own line, immediately following a filename.
            if (!previous.isEmpty() && SIZE.matcher(next).matches() && !SIZE.matcher(previous).find()) {
                next = previous + " " + next;
            }
            previous = next;
        }

        private void add(Element element, String uri, String direct) {
            endLine();
            String adjacent = previous;
            previous = "";
            if (!TORRENT_TOPIC.matcher(uri.substring(8)).find()) return;
            Element row = jy ? element.closest(".magnet-item") : null;
            String label = clean(row == null ? direct : row.select(".magnet-title").text());
            String format = row == null ? "" : clean(row.select(".magnet-type").text());
            String size = row == null ? "" : sizeOf(row.select(".magnet-size").text());
            if (!jy && label.isEmpty() && (QUALITY.matcher(adjacent).find() || RELEASE.matcher(adjacent).find()
                    || SIZE.matcher(adjacent).find())) label = adjacent;
            if (size.isEmpty()) size = sizeOf(label);
            if (size.isEmpty() && !jy && SIZE.matcher(adjacent).matches()) size = sizeOf(adjacent);
            if (!size.isEmpty()) label = SIZE.matcher(label).replaceFirst(" ").trim();
            Crawler.Magnet old = rows.get(uri);
            if (old != null) {
                if (!old.label.isEmpty()) label = old.label;
                if (!old.size.isEmpty()) size = old.size;
                if (!old.format.isEmpty()) format = old.format;
            }
            precedingLink = new Crawler.Magnet(uri, label, format, size);
            rows.put(uri, precedingLink);
        }
    }

    private static String clean(String text) {
        String value = text.replaceAll("[\\s\\p{Z}]+", " ").trim();
        if (value.length() > 320 || PRIVATE.matcher(value).find()) return "";
        value = ACTION.matcher(value).replaceFirst("").trim();
        return LEADING.matcher(value).replaceFirst("").trim();
    }

    private static String sizeOf(String label) {
        Matcher size = SIZE.matcher(label);
        return size.find() ? size.group(1) : "";
    }

    static String imageUrl(Element element) {
        if (element == null) return "";
        for (String attr : new String[]{"data-original", "data-lazy-src", "data-src", "src"}) {
            String url = httpUrl(element, attr);
            if (!url.isEmpty()) return url;
        }
        return "";
    }

    static String httpUrl(Element element, String attribute) {
        if (element == null || element.attr(attribute).trim().isEmpty()) return "";
        String absolute = element.absUrl(attribute);
        try {
            URI uri = URI.create(absolute.replace(" ", "%20"));
            if (uri.getHost() != null && uri.getUserInfo() == null &&
                    ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
                return uri.toString();
            }
        } catch (IllegalArgumentException ignored) {
            // 略过单条格式错误的图片或资源地址，保留同一页上的其他字段。
        }
        return "";
    }
}

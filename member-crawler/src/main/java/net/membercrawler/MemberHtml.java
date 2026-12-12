package net.membercrawler;

import org.jsoup.nodes.Element;

import java.net.URI;
import java.util.LinkedHashSet;
import java.util.Set;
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

    static Set<String> magnets(Element scope) {
        Set<String> result = new LinkedHashSet<>();
        if (scope == null) return result;
        for (Element element : scope.select("[href], [data-clipboard], [data-clipboard-text], input[value]")) {
            for (String attribute : new String[]{"href", "data-clipboard", "data-clipboard-text", "value"}) {
                String value = element.attr(attribute).trim();
                if (value.regionMatches(true, 0, "magnet:?", 0, 8)) addMagnet(result, value);
            }
        }
        Matcher text = TEXT_MAGNET.matcher(scope.text());
        while (text.find()) addMagnet(result, text.group());
        return result;
    }

    private static void addMagnet(Set<String> result, String value) {
        // 保留页面提供的 dn、tr 等参数及其原始编码。
        if (TORRENT_TOPIC.matcher(value.substring(8)).find()) result.add(value);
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

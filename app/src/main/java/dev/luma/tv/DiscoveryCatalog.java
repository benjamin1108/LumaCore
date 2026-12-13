package dev.luma.tv;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.membercrawler.MemberSite.Source;

/** Native categories. A selection is a validated site route, never a shared ordinal or a search term. */
final class DiscoveryCatalog {
    static final class Group {
        final String title;
        final int columns;
        final List<Option> options = new ArrayList<>();
        Group(String title, int columns) { this.title = title; this.columns = columns; }
        int selected() {
            for (int i = 0; i < options.size(); i++) if (options.get(i).selected) return i;
            return -1;
        }
    }

    static final class Option {
        final String label, url;
        final boolean selected, customYear;
        Option(String label, String url, boolean selected) {
            this(label, url, selected, false);
        }
        Option(String label, String url, boolean selected, boolean customYear) {
            this.label = label;
            this.url = url;
            this.selected = selected;
            this.customYear = customYear;
        }
    }

    private static final String[] GENRES = "剧情 喜剧 动作 爱情 科幻 战争 动画 悬疑 惊悚 情色 恐怖 犯罪 纪录片 冒险 奇幻 灾难 历史 传记 音乐 家庭".split(" ");
    private static final String[] REGIONS = "美国 中国大陆 韩国 日本 英国 香港 台湾 法国 意大利 德国 印度 泰国 俄罗斯 西班牙 伊朗 加拿大 澳大利亚".split(" ");
    private static final String[] TAGS = "传奇 传记 冒险 剧情 动作 动画 历史 古装 喜剧 奇幻 恐怖 悬疑 惊悚 爱情 犯罪 科幻 纪录片 战争".split(" ");
    private static final String[][] BUGU = {
            {"4K", "4K 电影", "/4kmovie", "4K 剧集", "/4ktv", "4K UHD 原盘", "/4kuhd",
                    "杜比视界", "/dolbyvision", "4K 纪录片", "/4kdocu"},
            {"蓝光", "全部蓝光资源", "/bluraymovie", "蓝光电影", "/bluraymovie/bluray-movie",
                    "3D 蓝光", "/bluraymovie/3dmovie", "蓝光纪录片", "/bluraymovie/documentary",
                    "蓝光演唱会", "/bluraymovie/audiotest"},
            {"演示片", "全部演示片", "/4kdemo", "4K 演示片", "/4kdemo/4ktv-4ktv",
                    "杜比演示片", "/4kdemo/dolbydomo", "DTS 演示片", "/4kdemo/dtsdomo", "8K 演示片", "/4kdemo/8kdemo"},
            {"合辑", "精选合辑", "/4kzhuanti", "全部合辑", "/series"},
            {"专属", "专属资源", "/zuanshu"}
    };
    private static final String[] ORDER = {"", "date", "views", "modified", "comment_count", "rand"};
    private static final String[] ORDER_LABELS = {"默认", "最新", "热度", "更新", "评论", "随机"};
    private static final String[] INDEX_KEYS = {"special_category", "genre", "region", "movie_year", "sort_by"};
    private static final String[] SORT_LABELS = {"最近更新", "上映年份", "豆瓣评分"};
    private static final String[] SORT = {"update_time", "year", "douban_rating"};

    final List<Group> groups = new ArrayList<>();
    final String base;
    String url, summary, compact;
    private final String[] indexFilters = new String[INDEX_KEYS.length];
    int activeGroup;

    DiscoveryCatalog(Source source, String saved, Set<String> tags) {
        base = "https://" + source.host;
        URI current = URI.create(source.allows(saved) ? saved : source.firstPage);
        if (!param(current, "keyword").isEmpty() || !param(current, "s").isEmpty()) current = URI.create(source.firstPage);
        if (source == Source.JYHUI) jy(current);
        else bugu(current, tags);
        if (url == null) {
            activeGroup = 0;
            url = source.firstPage;
            summary = source == Source.JYHUI ? "电影" : "4K 电影";
            groups.get(0).options.set(0, new Option(groups.get(0).options.get(0).label, url, true));
        }
        compact = summary;
        String[] parts = summary.split(" · ");
        if (parts.length > 3) compact = parts[0] + " · " + parts[1] + " · " + parts[parts.length - 1]
                + "  ＋" + (parts.length - 3);
    }

    private Group group(String title, int columns) {
        Group group = new Group(title, columns);
        groups.add(group);
        return group;
    }

    private void choose(String target, String text) {
        activeGroup = groups.size() - 1;
        url = target;
        summary = text;
    }

    private void jy(URI current) {
        boolean index = current.getPath().equals("/search-results/");
        boolean playlists = current.getPath().equals("/playlist/");
        int sort = Math.max(0, Arrays.asList(SORT).indexOf(param(current, "sort_by")));
        if (!index && sort > 1) sort = 0;
        for (boolean series : new boolean[]{false, true}) {
            String type = series ? "series" : "movie";
            Group group = group(series ? "剧集" : "电影", 2);
            String[] filters = {"", "4k_uhd", "bluray", "3d"};
            String[] labels = {"全部" + group.title, "4K UHD 原盘", "蓝光原盘（含 4K）", "3D 原盘"};
            for (int i = 0; i < (series ? 3 : 4); i++) {
                boolean selected = current.getPath().equals("/") && param(current, "type").equals(type)
                        && param(current, "res_filter").equals(filters[i]);
                int order = selected ? sort : i == 0 ? 0 : 1;
                String target = base + "/?type=" + type + (i == 0 ? "" : "&res_filter=" + filters[i]) + "&sort_by=" + SORT[order];
                group.options.add(new Option(labels[i], target, selected));
                if (selected) choose(target, group.title + (i == 0 ? "" : " · " + labels[i])
                        + (order == 0 ? "" : " · " + SORT_LABELS[order]));
            }
        }
        Group lists = group("专题影单", 2);
        lists.options.add(new Option("全部影单", base + "/playlist/", playlists));
        if (playlists) choose(base + "/playlist/", lists.title);

        int year = Calendar.getInstance().get(Calendar.YEAR);
        String[] years = new String[16];
        for (int i = 0; i < years.length; i++) years[i] = String.valueOf(year - i);
        String[][] values = {{"movies", "series"}, GENRES, REGIONS, years, SORT};
        String[] names = {"索引 · 类型", "索引 · 题材", "索引 · 地区", "索引 · 年份", "排序"};
        String[] active = indexFilters;
        StringBuilder title = new StringBuilder("索引");
        for (int i = 0; i < active.length; i++) {
            String value = index ? param(current, INDEX_KEYS[i]) : "";
            int selected = Arrays.asList(values[i]).indexOf(value);
            boolean custom = i == 3 && value.matches("[12][0-9]{3}");
            active[i] = selected < 0 && !custom ? "" : value;
            if (!active[i].isEmpty()) title.append(" · ").append(indexLabel(i, selected, value));
        }
        if (index) choose(indexUrl(active, -1, ""), title.toString());
        for (int i = 0; i < active.length; i++) {
            if (i == 4 && !index) {
                if (!playlists && url != null) {
                    Group order = group("排序", 2);
                    for (int j = 0; j < 2; j++) order.options.add(new Option(SORT_LABELS[j],
                            url.substring(0, url.indexOf("&sort_by=")) + "&sort_by=" + SORT[j], j == sort));
                }
                break;
            }
            Group g = group(names[i], 3);
            g.options.add(new Option(i == 4 ? "默认" : "全部", indexUrl(active, i, ""), index && active[i].isEmpty()));
            for (int j = 0; j < values[i].length; j++) {
                String value = values[i][j];
                g.options.add(new Option(indexLabel(i, j, value), indexUrl(active, i, value), index && active[i].equals(value)));
            }
            if (i == 0) g.options.add(new Option("重置索引", base + "/search-results/", false));
            if (i == 3) {
                boolean other = !active[i].isEmpty() && !Arrays.asList(years).contains(active[i]);
                g.options.add(new Option(other ? active[i] + " 年" : "其他年份", url, other, true));
            }
        }
    }

    String customYear(String year) {
        if (!year.matches("[12][0-9]{3}")) throw new IllegalArgumentException("请输入四位年份");
        return indexUrl(indexFilters, 3, year);
    }

    private static String indexLabel(int i, int j, String value) {
        if (i == 0) return j == 0 ? "电影" : "剧集";
        return i == 4 ? SORT_LABELS[j] : value;
    }

    private String indexUrl(String[] active, int replace, String value) {
        StringBuilder target = new StringBuilder(base + "/search-results/");
        char sep = '?';
        for (int i = 0; i < active.length; i++) {
            String v = i == replace ? value : active[i];
            if (v.isEmpty()) continue;
            target.append(sep).append(INDEX_KEYS[i]).append('=').append(encode(v));
            sep = '&';
        }
        return target.toString();
    }

    private void bugu(URI current, Set<String> extra) {
        int sort = Math.max(0, Arrays.asList(ORDER).indexOf(param(current, "order")));
        String suffix = sort == 0 ? "" : "?order=" + ORDER[sort];
        String path = current.getPath();
        boolean collection = false;
        for (String[] routes : BUGU) {
            Group group = group(routes[0], 2);
            for (int i = 1; i < routes.length; i += 2) {
                boolean selected = path.equals(routes[i + 1]);
                String target = base + routes[i + 1];
                if (selected) {
                    collection = routes[0].equals("合辑");
                    if (!collection) target += suffix;
                    choose(target, routes[i]);
                }
                group.options.add(new Option(routes[i], target, selected));
            }
        }
        Group tags = group("题材", 3);
        Set<String> all = new LinkedHashSet<>(Arrays.asList(TAGS));
        all.addAll(extra);
        if (path.startsWith("/tag/")) all.add(path.substring(5));
        for (String tag : all) {
            if (!tag.matches("[\\p{L}\\p{N}]{1,12}")) continue;
            boolean selected = path.equals("/tag/" + tag);
            String target = base + "/tag/" + encode(tag).toLowerCase(Locale.ROOT) + (selected ? suffix : "");
            tags.options.add(new Option(tag, target, selected));
            if (selected) choose(target, "题材 · " + tag);
        }
        if (collection || url == null) return;
        if (sort != 0) summary += " · " + ORDER_LABELS[sort];
        Group order = group("排序", 3);
        String category = url.split("\\?", 2)[0];
        for (int i = 0; i < ORDER.length; i++) order.options.add(new Option(ORDER_LABELS[i],
                category + (i == 0 ? "" : "?order=" + ORDER[i]), sort == i));
    }

    private static String param(URI uri, String key) {
        String raw = uri.getRawQuery();
        if (raw != null) for (String pair : raw.split("&")) {
            if (pair.startsWith(key + "=")) {
                try { return URLDecoder.decode(pair.substring(key.length() + 1), "UTF-8"); }
                catch (UnsupportedEncodingException impossible) { throw new AssertionError(impossible); }
            }
        }
        return "";
    }

    private static String encode(String value) {
        try { return URLEncoder.encode(value, "UTF-8"); }
        catch (UnsupportedEncodingException impossible) { throw new AssertionError(impossible); }
    }
}

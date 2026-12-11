package dev.luma.tv.drive;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import dev.luma.tv.SubtitleLanguages;
import okhttp3.HttpUrl;
import org.json.JSONArray;
import org.json.JSONObject;

/** Synthetic provider responses and real subtitle encodings. Requires no network or account. */
public final class SubtitleSearchChecks {
    private interface CheckedAction { void run() throws Exception; }

    private static void expectFailure(CheckedAction action) throws Exception {
        try {
            action.run();
            throw new AssertionError("Invalid subtitle response was accepted");
        } catch (IOException expected) {
            // Network and file errors must remain distinguishable from an empty successful search.
        }
    }

    private static void check(boolean condition, String scenario) {
        if (!condition) throw new AssertionError(scenario);
    }

    private static JSONObject response(JSONArray rows) throws Exception {
        return new JSONObject().put("code", 0).put("data", rows);
    }

    private static JSONObject row(String url, String ext, String name) throws Exception {
        return new JSONObject().put("url", "https://subtitle.v.geilijiasu.com/" + url)
                .put("ext", ext).put("name", name);
    }

    private static void checkLanguageFilters() throws Exception {
        String[] labels = {"英语", "简体", "繁体", "英语&繁体", "简体&英语", "英语&简体", "繁体&英语", "其他"};
        int[] counts = {9, 25, 11, 2, 12, 2, 3, 4};
        JSONArray rows = new JSONArray();
        for (int g = 0; g < labels.length; g++) {
            for (int n = 0; n < counts[g]; n++) {
                rows.put(row("hit-" + rows.length(), "srt", "film.srt")
                        .put("languages", new JSONArray().put(labels[g])));
            }
        }
        List<SubtitleSearch.Hit> hits = SubtitleSearch.parseHits(response(rows));
        Map<String, List<Integer>> groups = SubtitleSearch.groupByLanguage(hits);
        check(hits.size() == 68 && groups.size() == 4, "actual provider language combinations");
        check(groups.get("简体").size() == 39 && groups.get("英语").size() == 28
                && groups.get("繁体").size() == 16 && groups.get("其他").size() == 4, "bilingual filter counts");
        check("简体&英语".equals(hits.get(0).language)
                && "简英双语".equals(hits.get(0).languageLabel), "top result keeps provider and normalized language");
        for (List<Integer> group : groups.values()) {
            for (int i = 1; i < group.size(); i++) check(group.get(i) > group.get(i - 1), "result order");
        }
        JSONArray mixed = new JSONArray()
                .put(row("a", "srt", "a").put("languages", new JSONArray().put("　简体＆英语 / 简体，英语；/")))
                .put(row("b", "srt", "b").put("languages", new JSONArray().put("简体、英语｜pt-BR + 英语")))
                .put(row("c", "srt", "c").put("languages", new JSONArray().put("　； ＆ ")));
        groups = SubtitleSearch.groupByLanguage(SubtitleSearch.parseHits(response(mixed)));
        check(groups.size() == 3 && groups.get("简体").equals(Arrays.asList(0, 1))
                && groups.get("英语").equals(Arrays.asList(0, 1))
                && groups.get("pt-BR").equals(Arrays.asList(1)), "punctuation, blanks and duplicate labels");
    }

    private static JSONObject labeled(String name, String ext, String languages) throws Exception {
        return row(name, ext, name).put("languages", new JSONArray().put(languages));
    }

    private static void checkRecommendations() throws Exception {
        JSONArray rows = new JSONArray()
                .put(labeled("neutral.ass", "ass", "英语"))
                .put(labeled("Show.国语.srt", "srt", "未知语言"))
                .put(labeled("Show.cht-eng.ass", "ass", "其他"))
                .put(labeled("Show.chs.ass", "ass", ""))
                .put(labeled("Show.srt", "srt", "英语&简体"))
                .put(labeled("first.ssa", "ssa", "简体&英语"))
                .put(labeled("second.zh-Hans.en.ass", "ass", ""))
                .put(labeled("The.English.Patient.1996.ass", "ass", ""))
                .put(labeled("Show.双语.ass", "ass", ""))
                .put(labeled("Show.English.srt", "srt", ""));
        List<SubtitleSearch.Hit> hits = SubtitleSearch.parseHits(response(rows));
        String[] expected = {"first.ssa", "second.zh-Hans.en.ass", "Show.srt", "Show.chs.ass",
                "Show.cht-eng.ass", "Show.国语.srt", "neutral.ass", "The.English.Patient.1996.ass",
                "Show.双语.ass", "Show.English.srt"};
        for (int i = 0; i < expected.length; i++) check(expected[i].equals(hits.get(i).name), "rank at " + i);
        check("简英双语".equals(hits.get(1).languageLabel) && "ASS".equals(hits.get(1).format), "filename language tags");
        check("SSA".equals(hits.get(0).format) && "繁英双语".equals(hits.get(4).languageLabel), "scripts and exact format");
        check("中文".equals(hits.get(5).languageLabel) && "语言未知".equals(hits.get(7).languageLabel), "unknown script and title");
        check("双语".equals(hits.get(8).languageLabel) && "英语".equals(hits.get(9).languageLabel), "untagged scripts and English suffix");
        check(SubtitleSearch.preferredHitIndex(Arrays.asList(hits.get(6), hits.get(3), hits.get(0))) == 2,
                "best choice even when candidate list is unsorted");
        check(SubtitleSearch.preferredHitIndex(hits.subList(6, hits.size())) == -1, "no automatic non-Chinese choice");
        check(SubtitleSearch.preferenceRank("title", "zh-Hans+en", "text/x-ssa") == 0
                && SubtitleSearch.preferenceRank("title", "简英双语", "ass") == 0, "embedded and file ranking agree");
        check(SubtitleSearch.preferenceRank("Film.ChsEng.ass", "und", "") == 0
                && SubtitleSearch.preferenceRank("title", "简/英", "ssa") == 0, "compact tags and language aliases");
        check(SubtitleSearch.preferenceRank("Film.chteng.ssa", "", "") == 4
                && SubtitleSearch.preferenceRank("Film.[简英双语].ass", "", "") == 0, "compact traditional and CJK tags");
        check(SubtitleSearch.preferenceRank("Film.Chinese.Simplified.and.English.ass", "", "") == 0
                && SubtitleSearch.preferenceRank("Film.English.Simplified.Chinese.ass", "", "") == 0
                && SubtitleSearch.preferenceRank("Film.Chinese.Simplified.ssa", "", "") == 2
                && SubtitleSearch.preferenceRank("Film.English.ass", "", "") < 0, "English language names and scripts");
        check(SubtitleSearch.preferenceRank("The.English.Patient.1996.Chinese.Simplified.ssa", "", "") == 2,
                "English in a movie title does not turn a Chinese subtitle bilingual");
        check(SubtitleSearch.preferenceRank("Film.chteng.ass", "简体", "") == 2,
                "inconsistent filename script does not add an unverified English track");
        String subrip = "application/x-subrip";
        int simplified = SubtitleLanguages.preferenceRank("Chinese (Simplified)", "zh", subrip);
        int traditional = SubtitleLanguages.preferenceRank("Chinese [Traditional]", "zh", subrip);
        int cantonese = SubtitleLanguages.preferenceRank("Chinese (Cantonese)", "zh", subrip);
        check(simplified == 3 && traditional == 7 && cantonese == 11,
                "embedded tracks with the same zh language code must prefer script labels: "
                        + simplified + ", " + traditional + ", " + cantonese);
        check("繁体中文".equals(new SubtitleLanguages("Chinese (Traditional)", "").displayLabel())
                && "简体中文".equals(new SubtitleLanguages("Chinese【Simplified】", "und").displayLabel()),
                "standalone embedded script labels with different brackets");
        check("英语".equals(new SubtitleLanguages("English (SDH)", "und").displayLabel())
                && SubtitleLanguages.preferenceRank("English [SDH]", "", subrip) == -1,
                "English accessibility tracks have no Chinese preference");
        check("繁英双语".equals(new SubtitleLanguages("Chinese (Traditional)/English (SDH)", "").displayLabel()),
                "bilingual embedded name with qualifiers");
        check(SubtitleSearch.preferenceRank("The.Shining.ass", "", "") < 0
                && SubtitleSearch.preferenceRank("电影.srt", "", "") < 0, "titles alone do not imply a language");
        JSONArray signed = new JSONArray().put(row("movie.srt?token=a", "srt", "name"))
                .put(row("movie.srt?token=b", "srt", "rename")).put(row("different.srt", "srt", "name"));
        List<SubtitleSearch.Hit> ids = SubtitleSearch.parseHits(response(signed));
        check(ids.get(0).stableId().matches("[0-9a-f]{64}") && ids.get(0).stableId().equals(ids.get(1).stableId())
                && !ids.get(0).stableId().equals(ids.get(2).stableId()), "stable across signing and distinct files");
        JSONArray longList = new JSONArray();
        for (int i = 0; i < 80; i++) longList.put(labeled(i + ".srt", "srt", "英语"));
        longList.put(labeled("late.chseng.ass", "ass", ""));
        List<SubtitleSearch.Hit> top = SubtitleSearch.parseHits(response(longList));
        check(top.size() == 80 && top.get(0).name.equals("late.chseng.ass")
                && top.get(1).name.equals("0.srt"), "truncate after ranking the complete response");
    }

    private static void checkAutomaticCandidates() throws Exception {
        JSONArray rows = new JSONArray()
                .put(row("one.ass?sig=a", "ass", "one.chseng.ass"))
                .put(row("one.ass?sig=b", "ass", "same.chseng.ass"))
                .put(labeled("two.ssa", "ssa", "简英双语"))
                .put(labeled("three.srt", "srt", "简英双语"))
                .put(labeled("four.ass", "ass", "简体"))
                .put(labeled("manual.srt", "srt", "英语"));
        List<SubtitleSearch.Hit> hits = SubtitleSearch.parseHits(response(rows));
        SubtitleSearch.Hit one = hits.get(0), two = hits.get(2), three = hits.get(3), english = hits.get(5);
        check(SubtitleSearch.automaticCandidates(hits, "missing", Integer.MAX_VALUE)
                .equals(Arrays.asList(one, two, three)), "missing saved choice, signed alias deduplication and three-file cap");
        check(SubtitleSearch.automaticCandidates(hits, english.stableId(), Integer.MAX_VALUE)
                .equals(Arrays.asList(english, one, two)), "saved English comes first with two ranked fallbacks");
        check(SubtitleSearch.automaticCandidates(hits, one.stableId(), 1).equals(Arrays.asList(one, two)),
                "exact match tried once and equally ranked local subtitle wins");
        check(SubtitleSearch.automaticCandidates(hits, "missing", 0).isEmpty(),
                "best local track suppresses all automatic downloads");
        check(SubtitleSearch.automaticCandidates(hits, english.stableId(), 0).equals(Arrays.asList(english)),
                "saved English can still override the best local track");
        check(SubtitleSearch.automaticCandidates(Arrays.asList(english, three, two), null, -1)
                .equals(Arrays.asList(two, three)), "unsorted source and no local Chinese track");
    }

    public static void main(String[] args) throws Exception {
        checkLanguageFilters();
        checkRecommendations();
        checkAutomaticCandidates();
        String id = "abcdef0123456789abcdef0123456789abcdef01";
        check(SubtitleSearch.namesByGcid("").isEmpty() && SubtitleSearch.namesByGcid(id.substring(0, 32)).isEmpty(),
                "missing fingerprint or 32-digit MD5 does not trigger title-based subtitle lookup");
        HttpUrl matched = SubtitleSearch.buildQuery(" 片名 & S01E01 ", id, 10999);
        check("片名 & S01E01".equals(matched.queryParameter("name")), "original search text and escaping");
        check(id.equals(matched.queryParameter("gcid")) && "10".equals(matched.queryParameter("duration")),
                "automatic file identity");
        HttpUrl manual = SubtitleSearch.buildQuery("New query", "", 0);
        check(manual.querySize() == 1 && "New query".equals(manual.queryParameter("name")), "title-only query");
        expectFailure(() -> SubtitleSearch.buildQuery("  ", null, 0));

        check(SubtitleSearch.parseHits(response(new JSONArray())).isEmpty(), "genuine empty results");
        expectFailure(() -> SubtitleSearch.parseHits(new JSONObject().put("code", 1).put("data", new JSONArray())));
        expectFailure(() -> SubtitleSearch.parseHits(new JSONObject().put("code", 0)));
        expectFailure(() -> SubtitleSearch.parseHits(new JSONObject().put("code", 0).put("data", "invalid")));
        expectFailure(() -> SubtitleSearch.parseHits(response(new JSONArray().put(row("timed", "ttml", "unsupported")))));
        expectFailure(() -> SubtitleSearch.parseHits(response(new JSONArray().put(
                row("wrong-host", "srt", "sample").put("url", "https://example.invalid/sub.srt")))));
        JSONArray rows = new JSONArray()
                .put(row("first", ".SRT", " ").put("simple_name", "Useful name").put("languages",
                        new JSONArray().put("简体").put("英语").put("简体").put(JSONObject.NULL)))
                .put(row("first", "srt", "duplicate"))
                .put(row("second", "vtt", "").put("name", JSONObject.NULL));
        List<SubtitleSearch.Hit> hits = SubtitleSearch.parseHits(response(rows));
        check(hits.size() == 2 && "Useful name".equals(hits.get(0).name)
                && "简体 / 英语".equals(hits.get(0).language), "ranking, labels and language list");
        check("字幕 2.vtt".equals(hits.get(1).name), "unnamed results can be identified");

        String timing = "1\n00:00:01,000 --> 00:00:03,000\n";
        String simplified = timing + "简体中文 / English";
        check(simplified.equals(SubtitleSearch.decodeSubtitle(
                simplified.getBytes(Charset.forName("GB18030")), "简体 / 英语")), "GB bilingual text");
        String traditional = timing + "繁體字幕";
        check(traditional.equals(SubtitleSearch.decodeSubtitle(
                traditional.getBytes(Charset.forName("Big5")), "繁体 / 英语")), "Big5 bilingual text");
        String english = timing + "café";
        check(english.equals(SubtitleSearch.decodeSubtitle(
                english.getBytes(Charset.forName("windows-1252")), "英语")), "Western legacy text");
        check(simplified.equals(SubtitleSearch.decodeSubtitle(
                simplified.getBytes(StandardCharsets.UTF_16), "")), "UTF-16 with BOM");
        check(simplified.equals(SubtitleSearch.decodeSubtitle(
                ("\uFEFF" + simplified).getBytes(StandardCharsets.UTF_8), "")), "UTF-8 with BOM");
        expectFailure(() -> SubtitleSearch.decodeSubtitle(new byte[0], ""));
        expectFailure(() -> SubtitleSearch.decodeSubtitle("{\"error\":true}".getBytes(StandardCharsets.UTF_8), ""));
        expectFailure(() -> SubtitleSearch.decodeSubtitle(
                "<!DOCTYPE HTML><!-- -->".getBytes(StandardCharsets.UTF_8), ""));
        System.out.println("PASS online subtitle queries, service responses, labels and downloaded text");
    }
}

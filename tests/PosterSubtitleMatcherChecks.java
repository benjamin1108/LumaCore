package dev.luma.tv;

import java.util.Arrays;
import java.util.List;

/** Pure JVM checks for title evidence obtained from a hash-specific subtitle lookup. */
public final class PosterSubtitleMatcherChecks {
    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
    }

    private static List<PosterSubtitleMatcher.Candidate> movie(String... names) {
        return PosterSubtitleMatcher.candidates(Arrays.asList(names), "", false, -1, 0);
    }

    private static List<PosterSubtitleMatcher.Candidate> series(int season, int episode, String... names) {
        return PosterSubtitleMatcher.candidates(Arrays.asList(names), "", true, season, episode);
    }

    public static void main(String[] args) {
        List<PosterSubtitleMatcher.Candidate> found = movie(
                "【人人影视字幕组】The.Matrix.1999.BluRay.2160p.HEVC.ChsEng.srt", "字幕 1.ass");
        check(found.size() == 1 && found.get(0).title.equals("The Matrix") && found.get(0).year.equals("1999")
                && !found.get(0).series && found.get(0).votes == 1, "strong filename, group, quality and language");
        found = movie("Departures.简体中文.srt","Departures.cht.ass","Departures.cht.srt");
        check(found.size() == 1 && found.get(0).title.equals("Departures") && found.get(0).votes == 2,
                "two independent names, conversion duplicates do not add votes");
        check(movie("Departures.zh.srt","DEPARTURES.ZH.ASS").isEmpty(),"one weak filename");
        check(movie("Dune.zh.srt", "星际穿越.chs.ass").isEmpty(), "unrelated weak names cannot corroborate one another");
        found = movie("【字幕库】《寄生虫》.Parasite.2019.1080p.繁体.srt");
        check(found.size() == 2 && found.get(0).title.equals("寄生虫") && found.get(1).title.equals("Parasite")
                && found.get(0).year.equals("2019"), "bilingual aliases for downstream TMDB ID agreement");
        found = movie("天使爱美丽.Amélie.2001.BluRay.srt");
        check(found.size() == 2 && found.get(0).title.equals("天使爱美丽") && found.get(1).title.equals("Amélie"),
                "mixed Han and accented Latin titles on older Android ICU");
        found = movie("chi简体中文ASS.ass", "%E6%80%AA%E7%89%A9BD.srt.srt",
                "Kaibutsu.2023.JPN.BluRay.720p.x264.AC3-CMCT.chs.srt", "chi繁体中文ASS.ass");
        check(found.size() == 2 && found.get(0).title.equals("怪物") && found.get(0).year.equals("2023")
                && found.get(1).title.equals("Kaibutsu") && found.get(1).year.equals("2023"),
                "SHIELD Kaibutsu hash, encoded Chinese alias and language-only tracks");
        found = movie("[战略特勤组].Unthinkable.2010.Bluray.720p.x264.chs&eng.srt", "战略特勤组 (1).ass");
        check(found.size() == 2 && found.get(0).title.equals("战略特勤组") && found.get(0).votes == 2
                && found.get(1).title.equals("Unthinkable") && found.get(1).year.equals("2010"),
                "SHIELD Unthinkable hash and copied subtitle filename");
        check(movie("chi简体中文ASS.ass", "chi繁体中文ASS.ass", "%25E6%2580%25AA.2020.srt").isEmpty(),
                "no query from language labels or repeatedly encoded filenames");
        found = PosterSubtitleMatcher.corroborated(Arrays.asList("[catalog.pw][我们].Us.2019.2160p.BluRay.ass",
                        "engEnglish.srt","unrelated.2019.ass"), Arrays.asList("Us"),"2019",false,-1,0);
        check(found.size()==2 && found.get(0).title.equals("我们") && found.get(1).title.equals("Us"),
                "a trusted bilingual subtitle can survive unrelated debris in the hash listing");
        check(PosterSubtitleMatcher.corroborated(Arrays.asList("无关.Unrelated.2019.srt"), Arrays.asList("Us"),
                "2019",false,-1,0).isEmpty(), "unanchored bilingual hints cannot identify a file");
        check(movie("Dune.1984.chs.srt","Dune.2021.eng.ass").isEmpty(), "conflicting remake years");
        check(movie("Solaris.1972.chs.srt","Stalker.1972.eng.ass").isEmpty(), "conflicting titles");
        check(PosterSubtitleMatcher.candidates(Arrays.asList("Dune.1984.chs.srt"),"2021",false,-1,0).isEmpty(),
                "reject source year mismatch");
        found = series(2,3,"The.Bear.2x03.1080p.zh.srt");
        check(found.size() == 1 && found.get(0).title.equals("The Bear") && found.get(0).series
                && found.get(0).season == 2 && found.get(0).episode == 3, "episode matches");
        found = series(-1, 2, "The.Bear.S99E02.eng.srt");
        check(found.size() == 1 && found.get(0).season == 99 && found.get(0).episode == 2,
                "propagate subtitle season for provider validation when source season is unknown");
        found = series(2,3,"繁花.第二季.第三集.中文字幕.ass");
        check(found.size() == 1 && found.get(0).title.equals("繁花"),"Chinese season and episode");
        check(series(2,3,"The.Bear.S02E04.eng.srt").isEmpty(), "episode mismatch");
        check(series(2,3,"The.Bear.S02E03-E05.eng.srt").isEmpty(), "reject multi-episode subtitle");
        check(series(2,3,"The.Bear.第一季.S02E03.eng.srt").isEmpty(), "one subtitle contradicts its own season");
        check(series(0,3,"The.Bear.S02E03.eng.srt").isEmpty(), "known specials season is not unknown");
        check(series(-1,3,"The.Bear.S02E03.chs.srt","The.Bear.S03E03.eng.srt").isEmpty(), "subtitles disagree on season");
        check(movie("The.Bear.S02E03.2023.eng.srt").isEmpty(), "cannot use TV evidence for a movie");
        check(movie("字幕 1.srt","简体中文.ass","English.forced.srt","1080p.2021.ass","01.srt",
                "公众号关注.2024.srt","www.example.com.Film.2021.srt","deadbeefdeadbeefdeadbeefdeadbeef.2020.ass").isEmpty(),
                "ignore generic names, advertisements and hashes");
        found = movie("1917.2019.1080p.zh.srt");
        check(found.size() == 1 && found.get(0).title.equals("1917") && found.get(0).year.equals("2019"),
                "preserve numeric movie title with explicit release year");
        check(!PosterSubtitleMatcher.validTitle("1917"), "numeric-only folder identity cannot justify shared evidence");
        found = movie("Johnny.English.2003.1080p.eng.srt");
        check(found.size() == 1 && found.get(0).title.equals("Johnny English"),
                "a language word before the release year remains part of the title");
        System.out.println("PASS hash subtitle title evidence, confidence, aliases and contradictions");
    }
}

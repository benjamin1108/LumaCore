package dev.luma.tv;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Headless filename metadata parser:
 * extracts clean title, release year, season/episode tags, subtitle query, and technical specs
 * (4K / 1080P / Dolby Vision / HDR / Atmos / REMUX) with zero UI or color coupling.
 */
public final class MediaTitleParser {
    public static final class Info {
        public final String rawName;
        public final String cleanTitle;
        public final String year;
        public final String episodeBadge;
        public final int seasonNumber;
        public final int episodeNumber;
        public final String subtitleQuery;
        public final List<String> specs;
        final String releaseSuffix;

        Info(
                String rawName,
                String cleanTitle,
                String year,
                String episodeBadge,
                int seasonNumber,
                int episodeNumber,
                String subtitleQuery,
                List<String> specs,
                String releaseSuffix) {
            this.rawName = rawName;
            this.cleanTitle = cleanTitle;
            this.year = year;
            this.episodeBadge = episodeBadge;
            this.seasonNumber = seasonNumber;
            this.episodeNumber = episodeNumber;
            this.subtitleQuery = subtitleQuery;
            this.specs = Collections.unmodifiableList(specs);
            this.releaseSuffix = releaseSuffix;
        }
    }

    private static final Pattern LEADING_AD_BRACKETS =
            Pattern.compile("^(\\s*[\\[【(（][^\\]】)）]{2,40}[\\]】)）]\\s*)+");
    private static final Pattern LIST_NUMBER = Pattern.compile("^0[0-9]{1,2}\\.\\s+(?=\\p{L})");
    private static final Pattern EXT_PATTERN =
            Pattern.compile("(?i)\\.(mkv|mp4|mov|avi|ts|mts|m2ts|webm|m4v|iso|flv|rmvb|wmv|srt|ass|ssa|vtt)$");
    private static final Pattern SXXEXX =
            Pattern.compile("(?i)(?:^|[.\\s_\\-\\[\\(])S(\\d{1,2})\\s*[._\\-]?\\s*E(\\d{1,3})(?:$|[.\\s_\\-\\]\\)])");
    private static final Pattern EP_ONLY =
            Pattern.compile("(?i)(?:^|[.\\s_\\-\\[\\(])(?:EP?|Episode)\\s*(\\d{1,3})(?:$|[.\\s_\\-\\]\\)])");
    private static final Pattern CN_EP =
            Pattern.compile("第\\s*(\\d{1,4})\\s*[集话期章节回]");
    private static final Pattern YEAR_PATTERN =
            Pattern.compile("(?:^|[.\\s_\\-\\[\\(（【])((?:18(?:8[89]|9\\d)|19\\d{2}|20[0-3]\\d))(?=$|[.\\s_\\-\\]\\)）】])");
    private static final Pattern TECH_CUTOFF =
            Pattern.compile("(?i)(?:^|[.\\s_\\-\\[\\(])("
                    + "2160p|1080p|720p|480p|4k|8k|uhd|fhd|"
                    + "bluray|blu-ray|remux|web-dl|webdl|webrip|hdrip|bdrip|dvdrip|hdtv|"
                    + "x264|x265|h264|h265|hevc|avc|av1|10bit|hdr10(?:\\+|[ ._-]?plus)?|hdr|dv|dovi|dolby|"
                    + "atmos|truehd|dts-hd|dts|ddp5|aac|flac|imax|extended|proper|repack"
                    + ")(?:$|[.\\s_\\-\\]\\)])");

    private static final Pattern SPEC_4K = Pattern.compile("(?i)(^|[.\\s_\\-\\[\\(])(2160p|4k|uhd)($|[.\\s_\\-\\]\\)])");
    private static final Pattern SPEC_1080 = Pattern.compile("(?i)(^|[.\\s_\\-\\[\\(])(1080p|fhd)($|[.\\s_\\-\\]\\)])");
    private static final Pattern SPEC_DV = Pattern.compile("(?i)(^|[.\\s_\\-\\[\\(])(dv|dovi|dolby[.\\s_-]?vision)($|[.\\s_\\-\\]\\)])");
    private static final Pattern SPEC_HDR = Pattern.compile("(?i)(^|[.\\s_\\-\\[\\(])(hdr10(?:\\+|[ ._-]?plus)?|hdr|hlg)($|[.\\s_\\-\\]\\)])");
    private static final Pattern SPEC_ATMOS = Pattern.compile("(?i)(^|[.\\s_\\-\\[\\(])atmos($|[.\\s_\\-\\]\\)])");
    private static final Pattern SPEC_REMUX = Pattern.compile("(?i)(^|[.\\s_\\-\\[\\(])remux($|[.\\s_\\-\\]\\)])");

    private MediaTitleParser() {}

    public static Info parse(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return new Info("", "", "", "", 0, 0, "", Collections.emptyList(), "");
        }
        String working = raw.trim();
        working = EXT_PATTERN.matcher(working).replaceFirst("");
        working = LEADING_AD_BRACKETS.matcher(working).replaceFirst("");
        working = LIST_NUMBER.matcher(working).replaceFirst("");

        int season = 0;
        int episode = 0;
        String epBadge = "";
        int earliestCut = working.length();

        Matcher mSe = SXXEXX.matcher(working);
        if (mSe.find()) {
            season = safeInt(mSe.group(1));
            episode = safeInt(mSe.group(2));
            epBadge = String.format(Locale.ROOT, "S%02dE%02d", season, episode);
            if (mSe.start() > 1) earliestCut = Math.min(earliestCut, mSe.start());
        } else {
            Matcher mCn = CN_EP.matcher(working);
            if (mCn.find()) {
                episode = safeInt(mCn.group(1));
                epBadge = String.format(Locale.ROOT, "第 %02d 集", episode);
                if (mCn.start() > 1) earliestCut = Math.min(earliestCut, mCn.start());
            } else {
                Matcher mEp = EP_ONLY.matcher(working);
                if (mEp.find()) {
                    episode = safeInt(mEp.group(1));
                    epBadge = String.format(Locale.ROOT, "E%02d", episode);
                    if (mEp.start() > 1) earliestCut = Math.min(earliestCut, mEp.start());
                }
            }
        }

        Matcher mTech = TECH_CUTOFF.matcher(working);
        if (mTech.find() && mTech.start() > 0) {
            earliestCut = Math.min(earliestCut, mTech.start());
        }

        // A year can also be part of the film's actual title, e.g. "Wonder Woman 1984 (2020)".
        // Prefer the last release year ahead of technical tags, retaining earlier title numbers.
        String year = "";
        int yearCut = earliestCut;
        Matcher mYear = YEAR_PATTERN.matcher(working);
        while (mYear.find()) {
            if (mYear.start() > 0 && (year.isEmpty() || mYear.start() < earliestCut)) {
                year = mYear.group(1);
                yearCut = Math.min(earliestCut, mYear.start());
            }
        }
        earliestCut = yearCut;

        String core = working.substring(0, earliestCut)
                .replace('.', ' ')
                .replace('_', ' ')
                .replaceAll("\\s+", " ")
                .replaceAll("[\\[\\(\\-\\s]+$", "")
                .trim();

        if (core.isEmpty()) {
            core = working.replace('.', ' ').replace('_', ' ').replaceAll("\\s+", " ").trim();
        }
        if (core.isEmpty()) core = raw.trim();

        StringBuilder subQuery = new StringBuilder(core);
        if (!epBadge.isEmpty()) subQuery.append(' ').append(epBadge);
        else if (!year.isEmpty()) subQuery.append(' ').append(year);

        List<String> specs = new ArrayList<>(4);
        if (SPEC_4K.matcher(raw).find()) specs.add("4K");
        else if (SPEC_1080.matcher(raw).find()) specs.add("1080P");
        if (SPEC_DV.matcher(raw).find()) specs.add("Dolby Vision");
        else if (SPEC_HDR.matcher(raw).find()) specs.add("HDR");
        if (SPEC_ATMOS.matcher(raw).find()) specs.add("Atmos");
        if (SPEC_REMUX.matcher(raw).find()) specs.add("REMUX");

        return new Info(raw, core, year, epBadge, season, episode, subQuery.toString().trim(), specs,
                working.substring(earliestCut));
    }

    private static int safeInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return 0;
        }
    }
}

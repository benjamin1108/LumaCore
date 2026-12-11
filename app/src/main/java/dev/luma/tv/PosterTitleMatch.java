package dev.luma.tv;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** Comparison of source names with names credited by TMDB. Scores, rank and votes are not identity evidence. */
final class PosterTitleMatch {
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern LATIN_ACCENTS = Pattern.compile("[\u00c0-\u024f\u1e00-\u1eff]");
    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}\\p{M}\\p{N}]+");
    private static final Pattern ARTICLES = Pattern.compile("\\b(?:the|an|a)\\b");

    private static String words(String title) {
        String s = Normalizer.normalize(title, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        Matcher accents = LATIN_ACCENTS.matcher(s);
        StringBuffer result = new StringBuffer();
        while (accents.find()) {
            String decomposed = Normalizer.normalize(accents.group(), Normalizer.Form.NFD);
            accents.appendReplacement(result, Matcher.quoteReplacement(MARKS.matcher(decomposed).replaceAll("")));
        }
        s = accents.appendTail(result).toString().replace("&", " and ").replace("’", "").replace("'", "");
        return SEPARATORS.matcher(s).replaceAll(" ").trim();
    }

    static boolean same(String a, String b) {
        if (a == null || b == null) return false;
        String left = words(a), right = words(b);
        if (left.isEmpty() || right.isEmpty()) return false;
        if (left.equals(right)) return true;
        // Keep word boundaries. In particular, "now here" is not the title "nowhere".
        String leftCore = ARTICLES.matcher(left).replaceAll("").trim().replaceAll(" +", " ");
        String rightCore = ARTICLES.matcher(right).replaceAll("").trim().replaceAll(" +", " ");
        return leftCore.equals(rightCore) && leftCore.split(" ").length >= 3;
    }

    static List<String> parts(String title) {
        // Only split a pair of complete names in different scripts. Digits and sequel markers
        // stay with their name. Alternating scripts (for example a brand within a name) stay intact.
        List<String> parts = new ArrayList<>();
        int script = 0, change = -1;
        for (int i = 0; i < title.length(); i++) {
            char c = title.charAt(i);
            int next = c >= '\u3400' && c <= '\u9fff' ? 1 : c < 128 && Character.isLetter(c) ? 2 : 0;
            if (next == 0 || next == script) continue;
            if (script != 0) {
                if (change >= 0) return parts;
                change = i;
            }
            script = next;
        }
        if (change > 0) {
            String a = trimPart(title.substring(0, change)), b = trimPart(title.substring(change));
            if (!a.isEmpty() && !b.isEmpty()) { parts.add(a); parts.add(b); }
        }
        return parts;
    }

    private static String trimPart(String s) {
        return s.replaceAll("^[\\p{P}\\s]+|[\\p{P}\\s]+$", "");
    }

    static Set<String> names(JSONObject row, boolean tv) {
        Set<String> names = new LinkedHashSet<>();
        add(names, row, tv ? "name" : "title");
        add(names, row, tv ? "original_name" : "original_title");
        JSONObject alternatives = row.optJSONObject("alternative_titles");
        if (alternatives != null) {
            JSONArray rows = alternatives.optJSONArray(tv ? "results" : "titles");
            for (int i = 0; rows != null && i < rows.length(); i++) add(names, rows.optJSONObject(i), "title");
        }
        JSONObject translations = row.optJSONObject("translations");
        JSONArray rows = translations == null ? null : translations.optJSONArray("translations");
        for (int i = 0; rows != null && i < rows.length(); i++) {
            JSONObject translation = rows.optJSONObject(i);
            if (translation != null) add(names, translation.optJSONObject("data"), tv ? "name" : "title");
        }
        return names;
    }

    private static void add(Set<String> names, JSONObject row, String key) {
        if (row != null && !row.isNull(key) && !row.optString(key).trim().isEmpty()) names.add(row.optString(key).trim());
    }

    static boolean matches(String title, Set<String> names) {
        for (String name : names) if (same(title, name)) return true;
        List<String> pair = parts(title);
        if (pair.size() != 2) return false;
        boolean first = false, second = false;
        for (String name : names) {
            first |= same(pair.get(0), name);
            second |= same(pair.get(1), name);
        }
        return first && second;
    }

    static boolean regionalYear(JSONObject raw, String year) {
        JSONObject releases = raw.optJSONObject("release_dates");
        JSONArray countries = releases == null ? null : releases.optJSONArray("results");
        for (int i = 0; countries != null && i < countries.length(); i++) {
            JSONObject country = countries.optJSONObject(i);
            JSONArray dates = country == null ? null : country.optJSONArray("release_dates");
            for (int j = 0; dates != null && j < dates.length(); j++) {
                JSONObject date = dates.optJSONObject(j);
                if (date != null && date.optString("release_date").startsWith(year + "-")) return true;
            }
        }
        return false;
    }

    static boolean adjacent(String a, String b) {
        return a.matches("[0-9]{4}") && b.matches("[0-9]{4}") && Math.abs(Integer.parseInt(a) - Integer.parseInt(b)) == 1;
    }
}

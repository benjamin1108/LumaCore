package dev.luma.tv;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Locale;

/** Match one character at a time, so polyphonic titles never need a list of permutations. */
final class TitleSearch {
    static final int NONE = Integer.MAX_VALUE;
    private final String literal, compact;

    TitleSearch(String query) {
        literal = normalize(query.trim());
        compact = compact(literal);
    }

    int rank(PosterWallTitle title) {
        int best = rank(title.name());
        if (best == 0) return best;
        best = Math.min(best, rank(title.value("originalTitle")));
        for (String name : title.queryNames()) best = Math.min(best, rank(name));
        return Math.min(best, rank(title.value("collection")));
    }

    int rank(String value) {
        if (literal.isEmpty()) return 0;
        if (value.isEmpty()) return NONE;
        String text = normalize(value);
        if (text.equals(literal)) return 0;
        if (text.contains(literal)) return 1;
        if (compact.isEmpty()) return NONE;
        String title = compact(text);
        if (title.equals(compact)) return 0;
        if (title.contains(compact)) return 1;
        for (int start = 0; start <= title.length() - compact.length(); start++) {
            int offset = 0;
            while (offset < compact.length() && matches(title.charAt(start + offset), compact.charAt(offset)))
                offset++;
            if (offset == compact.length()) return title.length() == compact.length() ? 2 : start == 0 ? 3 : 4;
        }
        return NONE;
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    private static String compact(String text) {
        StringBuilder result = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int code = text.codePointAt(i);
            if (Character.isLetterOrDigit(code) || code == '〇') result.appendCodePoint(code);
            i += Character.charCount(code);
        }
        return result.toString();
    }

    private static boolean matches(char actual, char typed) {
        if (actual == typed) return true;
        if (actual == '〇') return typed == 'l' || typed == '0';
        if (typed < 'a' || typed > 'z' || actual < 0x3400 || actual >= 0xa000) return false;
        return (Initials.MASKS[actual - 0x3400] & (1 << (typed - 'a'))) != 0;
    }

    // Lazy and shared across searches. Loading the small local table works on pre-ICU Android TVs.
    private static final class Initials {
        static final int[] MASKS = read();

        private static int[] read() {
            int[] masks = new int[0xa000 - 0x3400];
            try (InputStream stream = TitleSearch.class.getResourceAsStream("han-initials.txt")) {
                if (stream == null) return masks;
                BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
                int index = 0;
                for (String line; (line = reader.readLine()) != null; ) {
                    if (index < masks.length) {
                        for (int i = 0; i < line.length(); i++) {
                            char initial = line.charAt(i);
                            if (initial != '-') masks[index] = 1 << (initial - 'a');
                            index++;
                        }
                    } else {
                        for (int i = 1; i < line.length(); i++)
                            masks[line.charAt(0) - 0x3400] |= 1 << (line.charAt(i) - 'a');
                    }
                }
            } catch (IOException ignored) {
                // A missing table must not prevent ordinary text search.
            }
            return masks;
        }
    }
}

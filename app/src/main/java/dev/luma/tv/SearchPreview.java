package dev.luma.tv;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** A session-local snapshot of display names. No per-key requests or persisted input. */
final class SearchPreview {
    static final String KEYS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ1234567890";
    static final int COLUMNS = 6, LETTERS = KEYS.length(), LIMIT = 5;
    static final int RIGHT_PANE = -1;

    static final class Choice {
        final String key, title, caption, cover;
        final List<String> aliases = new ArrayList<>();

        Choice(String key, String title, String caption, String cover) {
            this.key = key;
            this.title = title;
            this.caption = caption;
            this.cover = cover;
        }

        void addNames(PosterWallTitle movie) {
            aliases.add(movie.name());
            aliases.add(movie.value("originalTitle"));
            aliases.add(movie.value("collection"));
            aliases.addAll(movie.queryNames());
        }

        int rank(TitleSearch search) {
            int score = search.rank(title);
            for (String alias : aliases) {
                if (score == 0) break;
                if (!alias.equals(title)) score = Math.min(score, search.rank(alias));
            }
            return score;
        }
    }

    final List<Choice> top = new ArrayList<>(LIMIT);
    int total;

    SearchPreview(List<Choice> choices, String query) {
        this(choices, query, () -> false);
    }

    SearchPreview(List<Choice> choices, String query, BooleanSupplier stale) {
        TitleSearch search = new TitleSearch(query);
        int[] ranks = new int[LIMIT];
        for (Choice item : choices) {
            if (stale.getAsBoolean()) return;
            int rank = item.rank(search);
            if (rank == TitleSearch.NONE) continue;
            total++;
            // Equal ranks retain the order of the full list. Keep only the five visible rows.
            int pos = 0;
            while (pos < top.size() && ranks[pos] <= rank) pos++;
            if (pos == LIMIT) continue;
            if (top.size() == LIMIT) top.remove(LIMIT - 1);
            for (int j = top.size(); j > pos; j--) ranks[j] = ranks[j - 1];
            top.add(pos, item);
            ranks[pos] = rank;
        }
    }

    static String erase(String query) {
        return query.isEmpty() ? query : query.substring(0, query.offsetByCodePoints(query.length(), -1));
    }

    static int horizontal(int index, int direction) {
        int first = index < LETTERS ? index / COLUMNS * COLUMNS : LETTERS;
        int end = first + (index < LETTERS ? COLUMNS : 3);
        if (index + direction >= end) return RIGHT_PANE;
        return Math.max(first, index + direction);
    }

    static int vertical(int index, int direction, int column) {
        if (index >= LETTERS) {
            if (direction > 0) return index;
            int start = (index - LETTERS) * 2;
            return LETTERS - COLUMNS + (column / 2 == index - LETTERS ? column : start);
        }
        int target = index + COLUMNS * direction;
        if (target >= LETTERS) return LETTERS + (index % COLUMNS) / 2;
        return target < 0 ? index : target;
    }
}

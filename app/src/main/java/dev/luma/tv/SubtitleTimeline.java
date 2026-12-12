package dev.luma.tv;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Match the rhythm of dialogue across languages without comparing the words. */
final class SubtitleTimeline {
    static final int ANCHORS = 8;
    private static final int TOLERANCE = 350;
    private static final int MAX_SHIFT = 120_000;
    private static final int IN_SYNC = 120;

    static final class Point {
        final long start, end;
        Point(long start, long end) { this.start = start; this.end = end; }
    }

    static final class Match {
        static final Match NONE = new Match(0, 0, Integer.MAX_VALUE);
        final int count, error;
        final long shift;
        Match(int count, long shift, int error) {
            this.count = count;
            this.shift = shift;
            this.error = error;
        }
        boolean exact() { return count > 0 && shift == 0; }
        // Order by agreement, then timing precision. Original language/format
        // preferences break ties because callers use a stable sort.
        int compare(Match other) {
            if (exact() != other.exact()) return exact() ? -1 : 1;
            if (count != other.count) return other.count - count;
            int precision = Integer.compare(error, other.error);
            return precision != 0 ? precision : Long.compare(Math.abs(shift), Math.abs(other.shift));
        }
        String label() {
            if (count == 0) return "";
            return exact() ? count + " 处吻合" : String.format(Locale.ROOT, "%d 处对齐 %+.2f 秒", count, shift / 1000.0);
        }
    }

    // Bilingual lines, overlapping styles and stereo copies are a single instant.
    static void add(List<Point> points, long start, long end) {
        if (start < 0 || end > 0 && (end - start < 240 || end - start > 18_000)) return;
        if (!points.isEmpty() && start - points.get(points.size() - 1).start < 240) return;
        points.add(new Point(start, end));
    }

    static Match match(List<Point> reference, List<Point> online) {
        int n = Math.min(ANCHORS, reference.size());
        if (n < 3 || online.size() < 3) return Match.NONE;
        // Deliberately use the opening cues. Skip unmatched studio credits, signs
        // and missing lines on either side while preserving one-to-one order.
        long earliest = reference.get(0).start - MAX_SHIFT;
        long latest = reference.get(n - 1).start + MAX_SHIFT;
        int begin = 0;
        while (begin < online.size() && online.get(begin).start < earliest) begin++;
        int end = begin;
        while (end < online.size() && online.get(end).start <= latest && end - begin < 256) end++;
        Match best = Match.NONE;
        long[] deltas = new long[n];
        for (int i = 0; i < n; i++) {
            for (int j = begin; j < end; j++) {
                long offset = reference.get(i).start - online.get(j).start;
                if (Math.abs(offset) > MAX_SHIFT) continue;
                int hits = 0, durations = 0, durationError = 0, cursor = begin;
                long first = -1, last = -1;
                for (int a = 0; a < n && cursor < end; a++) {
                    Point ref = reference.get(a);
                    long target = ref.start - offset;
                    while (cursor < end && online.get(cursor).start < target - TOLERANCE) cursor++;
                    if (cursor == end || online.get(cursor).start > target + TOLERANCE) continue;
                    if (cursor + 1 < end && Math.abs(online.get(cursor + 1).start - target)
                            < Math.abs(online.get(cursor).start - target)) cursor++;
                    Point candidate = online.get(cursor++);
                    if (ref.end > ref.start && candidate.end > candidate.start) {
                        long difference = Math.abs((ref.end - ref.start) - (candidate.end - candidate.start));
                        if (difference > 1400) continue;
                        durationError += (int) difference;
                        durations++;
                    }
                    if (hits == 0) first = ref.start;
                    last = ref.start;
                    deltas[hits++] = ref.start - candidate.start;
                }
                if (hits < Math.max(3, (n + 1) / 2) || last - first < 3500) continue;
                Arrays.sort(deltas, 0, hits);
                long median = (deltas[(hits - 1) / 2] + deltas[hits / 2]) / 2;
                int error = 0;
                for (int k = 0; k < hits; k++) error += (int) Math.abs(deltas[k] - median);
                error /= hits;
                if (error > 180 || Math.abs(median) > MAX_SHIFT) continue;
                if (durations > 0) error += durationError / durations / 4;
                boolean exact = Math.abs(median) <= IN_SYNC;
                if (exact && error > 200) continue;
                if (!exact && hits < 4 && durations < 3) continue;
                // A few coincidental overlaps must not beat an entire shifted track.
                if (exact && hits * 3 < n * 2) continue;
                Match fit = new Match(hits, exact ? 0 : median, error);
                if (fit.compare(best) < 0) best = fit;
            }
        }
        return best;
    }

    private SubtitleTimeline() {}
}

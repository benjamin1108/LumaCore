package dev.luma.tv;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Match the rhythm of dialogue across languages without comparing the words. */
final class SubtitleTimeline {
    static final int ANCHORS = 8;
    private static final int TOLERANCE = 350;
    // A short opening can't establish whether a long intro or recap was cut.
    // Longer adjustments remain available through the manual offset controls.
    private static final int MAX_AUTO_SHIFT = 10_000;
    private static final int IN_SYNC = 120;

    static final class Point {
        final long start, end;
        Point(long start, long end) { this.start = start; this.end = end; }
        @Override public boolean equals(Object o) {
            return o instanceof Point && start == ((Point) o).start && end == ((Point) o).end;
        }
        @Override public int hashCode() { return 31 * Long.hashCode(start) + Long.hashCode(end); }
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

    /** A snapshot of independent tracks. Never splice different translations into a single timeline. */
    static final class Reference {
        private final List<List<Point>> tracks = new ArrayList<>();
        final int size;

        Reference(Iterable<List<Point>> input) {
            int most = 0;
            for (List<Point> points : input) {
                if (points.isEmpty()) continue;
                int n = Math.min(ANCHORS, points.size());
                most = Math.max(most, n);
                // Many languages in a single MP4 share exactly the same timings.
                List<Point> opening = points.subList(0, n);
                if (!tracks.contains(opening)) tracks.add(new ArrayList<>(opening));
            }
            size = most;
        }

        Match match(List<Point> online) {
            if (size < 3 || online.size() < 3) return Match.NONE;
            Match best = Match.NONE;
            // Check unshifted dialogue in every language before trying offsets, even
            // when another language splits the same line into many more cues.
            for (List<Point> track : tracks) {
                Match raw = fit(track, online, 0, 0);
                if (raw.compare(best) < 0) best = raw;
            }
            if (best.exact()) return best;
            Alternatives offsets = new Alternatives();
            for (List<Point> track : tracks) {
                if (track.size() < Math.max(4, size - 2)) continue;
                offsets.accept(shiftedMatch(track, online));
            }
            return offsets.result();
        }
    }

    private static final class Alternatives {
        private Match best = Match.NONE, rival = Match.NONE;

        void accept(Match candidate) {
            if (candidate.count == 0) return;
            boolean different = Math.abs(best.shift - candidate.shift) > TOLERANCE;
            if (candidate.compare(best) < 0) {
                if (different) rival = best;
                best = candidate;
            } else if (different && candidate.compare(rival) < 0) {
                rival = candidate;
            }
        }

        Match result() {
            return rival.count > 0 && rival.count >= best.count - 1 && rival.error <= best.error + 60
                    ? Match.NONE : best;
        }
    }

    private static Match shiftedMatch(List<Point> reference, List<Point> online) {
        int n = reference.size();
        long earliest = reference.get(0).start - MAX_AUTO_SHIFT;
        long latest = reference.get(n - 1).start + MAX_AUTO_SHIFT;
        int begin = 0;
        while (begin < online.size() && online.get(begin).start < earliest) begin++;
        int end = begin;
        while (end < online.size() && online.get(end).start <= latest && end - begin < 256) end++;
        Alternatives offsets = new Alternatives();
        for (Point ref : reference) {
            for (int j = begin; j < end; j++) {
                long offset = ref.start - online.get(j).start;
                if (Math.abs(offset) > MAX_AUTO_SHIFT || Math.abs(offset) <= IN_SYNC) continue;
                offsets.accept(fit(reference, online, offset, begin));
            }
        }
        return offsets.result();
    }

    private static Match fit(List<Point> track, List<Point> online, long offset, int cursor) {
        int n = track.size();
        boolean raw = offset == 0;
        int required = raw ? Math.max(3, (n + 1) / 2) : Math.max(4, (3 * n + 3) / 4);
        if (n < required) return Match.NONE;
        long[] deltas = new long[n];
        int hits = 0, durations = 0, durationError = 0;
        long first = -1, last = -1;
        for (int a = 0; a < n && cursor < online.size(); a++) {
            if (hits + n - a < required) return Match.NONE;
            Point ref = track.get(a);
            long target = ref.start - offset;
            while (cursor < online.size() && online.get(cursor).start < target - TOLERANCE) cursor++;
            if (cursor == online.size() || online.get(cursor).start > target + TOLERANCE) continue;
            if (cursor + 1 < online.size() && Math.abs(online.get(cursor + 1).start - target)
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
        if (hits < required || last - first < (raw ? 3500 : 6000)) return Match.NONE;
        Arrays.sort(deltas, 0, hits);
        long median = (deltas[(hits - 1) / 2] + deltas[hits / 2]) / 2;
        if (raw != (Math.abs(median) <= IN_SYNC) || Math.abs(median) > MAX_AUTO_SHIFT) return Match.NONE;
        int error = 0;
        for (int k = 0; k < hits; k++) error += (int) Math.abs(deltas[k] - median);
        error /= hits;
        if (error > (raw ? 150 : 100)) return Match.NONE;
        if (!raw) {
            // Without cue durations (e.g. MP4), four coincidences aren't enough.
            if (hits < 5 && durations < 3) return Match.NONE;
            if (Math.abs(median) > 4000 && (hits < 7 || last - first < 15000 || error > 70)) return Match.NONE;
        }
        if (durations > 0) error += durationError / durations / 4;
        return new Match(hits, raw ? 0 : median, error);
    }

    private SubtitleTimeline() {}
}

package dev.luma.tv;

import dev.luma.tv.BilingualSubtitles.Script;
import dev.luma.tv.SidecarSubtitle.Entry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Some SRTs append a second translation of the entire movie on a different clock. */
final class BilingualSrt {
    private static final int MIN_LINES = 24;
    private static final long MAX_DELTA_MS = 10_000;

    static List<Entry> synchronize(List<Entry> source) {
        if (source.size() < 2 * MIN_LINES) return source;
        int split = -1;
        for (int i = 1; i < source.size(); i++) {
            if (source.get(i).startMs >= source.get(i - 1).startMs) continue;
            if (split != -1 || source.get(i - 1).startMs - source.get(i).startMs < 60_000) return source;
            split = i;
        }
        if (split < MIN_LINES || source.size() - split < MIN_LINES) return source;
        List<Entry> first = source.subList(0, split);
        List<Entry> second = source.subList(split, source.size());
        Script a = dominant(first), b = dominant(second);
        if (a == b || a == Script.OTHER || b == Script.OTHER) return source;
        List<Entry> chinese = a == Script.HAN ? first : second;
        List<Entry> latin = a == Script.LATIN ? first : second;
        long delta = displacement(chinese, latin);
        if (Math.abs(delta) < 240 || latin.get(0).startMs + delta < 0
                || !consistent(chinese, latin, delta)) return source;

        // Preserve Chinese as the common clock. Embedded anchors and the viewer's
        // manual adjustment still move both translations together relative to the video.
        List<Entry> result = new ArrayList<>(source.size());
        result.addAll(chinese);
        for (Entry line : latin) {
            result.add(new Entry(line.startMs + delta, line.endMs + delta, line.cue));
        }
        return result;
    }

    private static Script dominant(List<Entry> lines) {
        int han = 0, latin = 0;
        for (Entry line : lines) {
            Script script = BilingualSubtitles.script(line.cue.text);
            if (script == Script.HAN) han++;
            if (script == Script.LATIN) latin++;
        }
        if (han * 10 >= lines.size() * 9) return Script.HAN;
        if (latin * 10 >= lines.size() * 9) return Script.LATIN;
        return Script.OTHER;
    }

    // Only pairs with identical durations may vote. Bound the neighborhood and
    // reject repetitive timing patterns with competing offsets, including zero.
    private static long displacement(List<Entry> chinese, List<Entry> latin) {
        Map<Long, Integer> votes = new HashMap<>();
        int left = 0;
        for (Entry c : chinese) {
            while (left < latin.size() && latin.get(left).startMs < c.startMs - MAX_DELTA_MS) left++;
            for (int j = left; j < latin.size(); j++) {
                Entry e = latin.get(j);
                long delta = c.startMs - e.startMs;
                if (delta < -MAX_DELTA_MS) break;
                if (j - left >= 32) return 0;
                if (c.endMs - e.endMs != delta) continue;
                Integer count = votes.get(delta);
                votes.put(delta, count == null ? 1 : count + 1);
            }
        }
        int best = 0, next = 0;
        long delta = 0;
        for (Map.Entry<Long, Integer> vote : votes.entrySet()) {
            if (vote.getValue() > best) {
                next = best;
                best = vote.getValue();
                delta = vote.getKey();
            } else next = Math.max(next, vote.getValue());
        }
        return next * 2 >= best ? 0 : delta;
    }

    // Prove the same correction across the whole film with one-to-one pairs.
    // An alternate cut, opening-only coincidence or progressive drift must fail.
    private static boolean consistent(List<Entry> chinese, List<Entry> latin, long delta) {
        int matches = 0, j = 0;
        int[] thirds = new int[3];
        for (int i = 0; i < chinese.size() && j < latin.size(); i++) {
            Entry c = chinese.get(i);
            while (j < latin.size() && latin.get(j).startMs + delta < c.startMs) j++;
            if (j == latin.size()) break;
            Entry e = latin.get(j);
            if (e.startMs + delta == c.startMs && e.endMs + delta == c.endMs) {
                matches++;
                thirds[i * 3 / chinese.size()]++;
                j++;
            }
        }
        for (int count : thirds) if (count * 3 * 10 < chinese.size() * 7) return false;
        return matches * 100 >= Math.max(chinese.size(), latin.size()) * 85;
    }

    private BilingualSrt() {}
}

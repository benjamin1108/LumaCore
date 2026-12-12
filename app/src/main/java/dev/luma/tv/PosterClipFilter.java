package dev.luma.tv;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;

/** Holds only anonymous site-stamped candidates until all siblings (including later pages) are known. */
final class PosterClipFilter<T> {
    private final Map<String, Map<Integer, List<T>>> groups = new LinkedHashMap<>();

    boolean defer(String directory, String path, boolean episode, String name, T item) {
        if (episode || directory.isEmpty()) return false;
        Matcher stamp = PosterExtras.stamp(name);
        if (stamp == null || PosterExtras.seriesFolder(path)) return false;
        String domain = stamp.group(1) == null ? stamp.group(2) : stamp.group(1);
        String group = directory.length() + ":" + directory + domain;
        int number = Integer.parseInt(stamp.group(3));
        Map<Integer, List<T>> numbers = groups.get(group);
        if (numbers == null) { numbers = new LinkedHashMap<>(); groups.put(group, numbers); }
        List<T> copies = numbers.get(number);
        if (copies == null) { copies = new ArrayList<>(); numbers.put(number, copies); }
        // A tiny local file can complete a numbered sequence without being playable itself.
        if (item != null) copies.add(item);
        return true;
    }

    List<T> retained() {
        List<T> retained = new ArrayList<>();
        for (Map<Integer, List<T>> numbers : groups.values()) {
            for (Map.Entry<Integer, List<T>> entry : numbers.entrySet()) {
                int n = entry.getKey();
                boolean left = numbers.containsKey(n - 1), right = numbers.containsKey(n + 1);
                if (left && (right || numbers.containsKey(n - 2)) || right && numbers.containsKey(n + 2)) continue;
                retained.addAll(entry.getValue());
            }
        }
        return retained;
    }
}

package dev.luma.tv;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import net.membercrawler.Crawler;

/** One account's in-memory list for one category. Only successful responses advance the cursor. */
final class DiscoveryFeed {
    private static final long LIFETIME = TimeUnit.MINUTES.toMillis(15);
    final String first;
    final List<Crawler.Item> items = new ArrayList<>();
    private final Set<String> ids = new HashSet<>();
    private final Set<String> visited = new HashSet<>();
    String next;
    int position, offset;
    long refreshed;

    DiscoveryFeed(String first) {
        this.first = first;
    }

    boolean stale(long now) {
        return refreshed == 0 || now < refreshed || now - refreshed >= LIFETIME;
    }

    boolean nearEnd() {
        return next != null && position >= items.size() - 4;
    }

    void accept(String url, Crawler.Page page, long now) {
        if (url.equals(first)) {
            // Keep a deep selection in the already visited tail when a new head overlaps it.
            String selected = items.isEmpty() ? null : items.get(position).id;
            List<Crawler.Item> previous = new ArrayList<>(items);
            items.clear();
            ids.clear();
            append(page.items);
            int overlap = -1;
            if (page.nextPage != null) {
                for (int i = 0; i < previous.size(); i++) {
                    if (ids.contains(previous.get(i).id)) overlap = i;
                }
            }
            if (overlap >= 0 && overlap + 1 < previous.size() && visited.size() > 1) {
                append(previous.subList(overlap + 1, previous.size()));
                // The suffix ends at the old cursor. Keep its pagination history intact.
            } else {
                visited.clear();
                next = page.nextPage;
            }
            refreshed = now;
            position = 0;
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).id.equals(selected)) {
                    position = i;
                    break;
                }
            }
            if (position == 0) offset = 0;
        } else {
            append(page.items);
            next = page.nextPage;
        }
        visited.add(url);
        if (visited.contains(next)) next = null;
    }

    private void append(List<Crawler.Item> batch) {
        for (Crawler.Item item : batch) if (ids.add(item.id)) items.add(item);
    }
}

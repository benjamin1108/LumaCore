package dev.luma.tv;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import net.membercrawler.Crawler;
import org.junit.Test;

public class DiscoveryFeedTest {
    private final DiscoveryFeed feed = new DiscoveryFeed("first");

    private static Crawler.Page page(String next, String... ids) {
        List<Crawler.Item> items = new ArrayList<>();
        for (String id : ids) items.add(new Crawler.Item(id, "https://example.org/" + id));
        return new Crawler.Page(items, next);
    }

    private static List<String> ids(DiscoveryFeed feed) {
        List<String> values = new ArrayList<>();
        for (Crawler.Item item : feed.items) values.add(item.id);
        return values;
    }

    @Test public void successfulEmptyResultsAreNotARefreshLoop() {
        assertTrue(feed.stale(100));
        feed.accept("first", page(null), 100);
        assertFalse(feed.stale(110));
        assertTrue(feed.stale(1000000));
    }

    @Test public void appendsInSourceOrderAndStopsLoops() {
        feed.accept("first", page("second", "1", "1", "2", "3", "4", "5"), 100);
        assertFalse(feed.nearEnd());
        feed.position++;
        assertTrue(feed.nearEnd());
        feed.accept("second", page("third", "4", "5", "6"), 120);
        feed.accept("third", page("second", "6", "7"), 130);
        assertEquals(List.of("1", "2", "3", "4", "5", "6", "7"), ids(feed));
        assertEquals(1, feed.position);
        assertNull(feed.next);
        assertFalse(feed.nearEnd());
    }

    @Test public void refreshRetainsSelectedIdAndAlreadyVisitedTail() {
        feed.accept("first", page("second", "a", "b", "c"), 100);
        feed.accept("second", page("third", "d", "e"), 150);
        feed.position = 4;
        feed.accept("first", page("second", "x", "a", "b"), 200);
        assertEquals(List.of("x", "a", "b", "c", "d", "e"), ids(feed));
        assertEquals("e", feed.items.get(feed.position).id);
        assertEquals("third", feed.next);
        feed.accept("third", page(null, "e", "f"), 220);
        assertEquals(7, feed.items.size());
        assertNull(feed.next);
    }

    @Test public void fullReplacementDropsObsoleteSelectionAndCursor() {
        feed.accept("first", page("second", "a", "b"), 100);
        feed.accept("second", page("third", "c"), 120);
        feed.position = 2;
        feed.accept("first", page(null, "z"), 200);
        assertEquals(List.of("z"), ids(feed));
        assertEquals(0, feed.position);
        assertNull(feed.next);
    }

    @Test public void staleAfterFifteenMinutesRegardlessOfRecentPagination() {
        assertTrue(feed.stale(0));
        feed.accept("first", page("second", "a"), 100);
        feed.accept("second", page(null, "b"), 5000);
        assertFalse(feed.stale(100 + 899_999));
        assertTrue(feed.stale(100 + 900_000));
        assertTrue(feed.stale(50));
    }

    @Test public void categoriesKeepIndependentIdentitiesAndCursors() {
        DiscoveryFeed other = new DiscoveryFeed("other");
        feed.accept("first", page("second", "a", "b"), 100);
        feed.position = 1;
        other.accept("other", page("other", "b"), 200);
        assertEquals(List.of("b"), ids(other));
        assertEquals(0, other.position);
        assertNull(other.next);
        assertEquals(1, feed.position);
        assertEquals("second", feed.next);
    }
}

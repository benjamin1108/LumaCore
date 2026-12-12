package net.membercrawler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 供单进程演示、测试使用。需要跨次启动恢复时替换成持久化 Store。 */
public final class MemoryStore implements Crawler.Store {
    public static final class Record {
        public final Crawler.Item item;
        public final Crawler.Movie movie;

        Record(Crawler.Item item, Crawler.Movie movie) {
            this.item = item;
            this.movie = movie;
        }
    }

    private static final class State {
        final Map<String, String> cursors = new HashMap<>();
        final Map<String, Crawler.Item> pending = new LinkedHashMap<>();
        final Map<String, Record> saved = new LinkedHashMap<>();
    }

    private final Map<String, State> sites = new HashMap<>();

    private State state(String siteId) {
        State state = sites.get(siteId);
        if (state == null) {
            state = new State();
            sites.put(siteId, state);
        }
        return state;
    }

    @Override public synchronized String cursor(String siteId, String feed) {
        return state(siteId).cursors.get(feed);
    }

    @Override public synchronized void discover(String siteId, String feed, List<Crawler.Item> items, String nextCursor) {
        State state = state(siteId);
        for (Crawler.Item item : items) {
            if (!state.saved.containsKey(item.id)) state.pending.put(item.id, item);
        }
        state.cursors.put(feed, nextCursor);
    }

    @Override public synchronized List<Crawler.Item> pending(String siteId, int limit) {
        List<Crawler.Item> result = new ArrayList<>();
        for (Crawler.Item item : state(siteId).pending.values()) {
            if (result.size() >= limit) break;
            result.add(item);
        }
        return result;
    }

    @Override public synchronized void save(String siteId, Crawler.Item item, Crawler.Movie movie) {
        State state = state(siteId);
        state.saved.put(item.id, new Record(item, movie));
        state.pending.remove(item.id);
        if (movie.status == Crawler.ResourceStatus.ACCESS_REQUIRED) state.pending.put(item.id, item);
    }

    @Override public synchronized void retry(String siteId, Crawler.Item item) {
        State state = state(siteId);
        Crawler.Item pending = state.pending.remove(item.id);
        if (pending != null) state.pending.put(item.id, pending);
    }

    public synchronized List<Record> records(String siteId) {
        return Collections.unmodifiableList(new ArrayList<>(state(siteId).saved.values()));
    }
}

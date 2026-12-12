package net.membercrawler;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** Offline discovery, retry and queue regression checks. */
public final class CrawlerTest {
    private static final class TestSite implements Crawler.Site {
        final String id;
        String first = "p1";
        final Set<String> locked = new HashSet<>();
        final Map<String, Crawler.Page> pages = new HashMap<>();
        final List<String> listings = new ArrayList<>();
        final Set<String> failed = Collections.synchronizedSet(new HashSet<String>());
        final AtomicInteger active = new AtomicInteger();
        final AtomicInteger peak = new AtomicInteger();

        TestSite(String id) {
            this.id = id;
        }

        void page(String url, String next, String... ids) {
            List<Crawler.Item> items = new ArrayList<>();
            for (String id : ids) items.add(new Crawler.Item(id, id + ".html"));
            pages.put(url, new Crawler.Page(items, next));
        }

        @Override public String id() { return id; }
        @Override public String firstPage() { return first; }

        @Override public Crawler.Page list(String url) throws IOException {
            listings.add(url);
            Crawler.Page page = pages.get(url);
            if (page == null) throw new IOException("列表读取失败");
            return page;
        }

        @Override public Crawler.Movie detail(Crawler.Item item) throws IOException {
            int running = active.incrementAndGet();
            peak.accumulateAndGet(running, Math::max);
            try {
                if (failed.contains(item.id)) throw new IOException("详情读取失败");
                Crawler.ResourceStatus status = locked.contains(item.id)
                    ? Crawler.ResourceStatus.ACCESS_REQUIRED : Crawler.ResourceStatus.NO_LINKS;
                return new Crawler.Movie(item.id, "", Arrays.asList("poster.png"), Collections.<String>emptyList(),
                    status, Collections.<String>emptyList());
            } finally {
                active.decrementAndGet();
            }
        }
    }

    @org.junit.Test public void incrementalDiscovery() throws Exception {
        Crawler crawler = new Crawler(2);
        MemoryStore store = new MemoryStore();
        TestSite a = new TestSite("A");
        a.page("p1", "p2", "3", "3", "2");
        a.page("p2", "p3", "2", "1");
        a.failed.add("3");

        Crawler.Report first = crawler.run(a, store, 2, 2);
        check(first.pagesRead == 2 && first.detailsSaved == 1 && first.failures.size() == 1);
        check("p3".equals(store.cursor("A", "p1")));
        check(store.pending("A", 10).get(0).id.equals("1"));

        // 游标页暂时无法访问，已发现的首页条目仍可落入队列，恢复后继续处理。
        a.page("p1", "p2", "4", "3");
        try {
            crawler.run(a, store, 2, 0);
            throw new AssertionError("预期列表报错");
        } catch (IOException expected) {
            check("p3".equals(store.cursor("A", "p1")));
            check(store.pending("A", 10).size() == 3);
        }
        a.page("p3", null, "0");
        a.failed.clear();
        Crawler.Report second = new Crawler(2).run(a, store, 2, 10);
        check(second.detailsSaved == 4 && store.records("A").size() == 5);
        check(store.cursor("A", "p1") == null);
        check(a.peak.get() > 0 && a.peak.get() <= 2);
        check(a.listings.equals(Arrays.asList("p1","p2","p1","p3","p1","p3")));

        // 再扫同一组页面时只产生列表请求。
        Crawler.Report repeat = crawler.run(a, store, 3, 10);
        check(repeat.detailsSaved == 0 && repeat.failures.isEmpty());
        TestSite b = new TestSite("B");
        b.page("p1", "p1", "2");
        Crawler.Report isolated = crawler.run(b, store, 3, 10);
        check(isolated.pagesRead == 1 && isolated.detailsSaved == 1 && store.records("B").size() == 1);

        TestSite bad = new TestSite("C");
        bad.page("p1", null, "bad", "ok");
        bad.failed.add("bad");
        crawler.run(bad, store, 1, 1);
        check(crawler.run(bad, store, 0, 1).detailsSaved == 1);
        check(store.pending("C", 1).get(0).id.equals("bad"));
        testLatestAndMultipleFeeds(crawler);
        testMembershipRestored(crawler);
        System.out.println("CrawlerTest 通过");
    }

    private static void testLatestAndMultipleFeeds(Crawler crawler) throws Exception {
        MemoryStore store = new MemoryStore();
        TestSite feedA = new TestSite("shared");
        feedA.first = "a1";
        feedA.page("a1", "a2", "pinned", "a");
        feedA.page("a2", "a3", "a", "b");
        feedA.page("a3", null, "historical");

        crawler.run(feedA, store, 1, 5);
        check("a2".equals(store.cursor("shared", "a1")));
        feedA.page("a2", "a3", "pinned", "new");
        Crawler.Report latest = crawler.runLatest(feedA, store, 2, 5);
        check(latest.pagesRead == 2 && latest.detailsSaved == 1);
        check(!feedA.listings.contains("a3") && "a2".equals(store.cursor("shared", "a1")));

        TestSite feedB = new TestSite("shared");
        feedB.first = "b1";
        feedB.page("b1", "b2", "new", "other");
        Crawler.Report other = crawler.run(feedB, store, 1, 5);
        check(other.detailsSaved == 1 && store.records("shared").size() == 4);
        check("b2".equals(store.cursor("shared", "b1")) && "a2".equals(store.cursor("shared", "a1")));
        check(crawler.runLatest(feedB, store, 1, 5).detailsSaved == 0);

        MemoryStore fresh = new MemoryStore();
        check(crawler.runLatest(feedA, fresh, 1, 5).pagesRead == 1);
        check(fresh.cursor("shared", "a1") == null && fresh.records("shared").size() == 2);
    }

    private static void testMembershipRestored(Crawler crawler) throws Exception {
        MemoryStore store = new MemoryStore();
        TestSite site = new TestSite("access");
        site.page("p1", null, "locked", "ok");
        site.locked.add("locked");
        Crawler.Report first = crawler.runLatest(site, store, 1, 1);
        check(first.detailsSaved == 1 && first.accessRequired == 1);
        check(store.records("access").get(0).movie.status == Crawler.ResourceStatus.ACCESS_REQUIRED);
        check(store.pending("access", 2).get(0).id.equals("ok"));
        crawler.runLatest(site, store, 1, 1);
        site.locked.clear();
        Crawler.Report restored = crawler.runLatest(site, store, 1, 1);
        check(restored.detailsSaved == 1 && restored.accessRequired == 0);
        check(store.records("access").size() == 2 && store.pending("access", 2).isEmpty());
    }

    private static void check(boolean test) {
        if (!test) throw new AssertionError();
    }
}

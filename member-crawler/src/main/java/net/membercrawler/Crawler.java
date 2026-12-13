package net.membercrawler;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Java 8 增量抓取。run 是阻塞调用，Android 宿主可在后台任务中调用。 */
public final class Crawler {
    public interface Site {
        String id();
        String firstPage();
        Page list(String pageUrl) throws IOException;
        // 详情方法可能被多个线程同时调用。
        Movie detail(Item item) throws IOException;
    }

    public interface Store {
        // 游标按 (siteId, feed) 隔离；feed 为该分类的首页 URL。null 表示从首页重新扫描。
        String cursor(String siteId, String feed) throws IOException;
        // 在同一事务中按 (siteId, item.id) 插入尚未见过的任务并保存游标。
        void discover(String siteId, String feed, List<Item> items, String nextCursor) throws IOException;
        // 按队列顺序返回最多 limit 个互不重复的待处理项。
        List<Item> pending(String siteId, int limit) throws IOException;
        // 原子保存影片。ACCESS_REQUIRED 调到队尾供后续重试，其余状态移出待处理队列。
        void save(String siteId, Item item, Movie movie) throws IOException;
        // 将失败项移至队尾，避免一条长期故障的记录占满后续任务的配额。
        void retry(String siteId, Item item) throws IOException;
    }

    public static final class Item {
        public final String id;
        public final String url;
        public final String title;
        public final String cover;

        public Item(String id, String url) {
            this(id, url, "", "");
        }

        public Item(String id, String url, String title, String cover) {
            this.id = required(id, "item.id");
            this.url = required(url, "item.url");
            this.title = title;
            this.cover = cover;
        }
    }

    public static final class Page {
        public final List<Item> items;
        public final String nextPage;
        public final List<String> tags;

        public Page(List<Item> items, String nextPage) {
            this(items, nextPage, java.util.Collections.emptyList());
        }

        public Page(List<Item> items, String nextPage, List<String> tags) {
            this.items = copy(items);
            this.tags = copy(tags);
            this.nextPage = nextPage == null ? null : required(nextPage, "nextPage");
        }
    }

    public enum ResourceStatus {
        MAGNETS_FOUND, LINKS_ONLY, ACCESS_REQUIRED, NO_LINKS
    }

    /** 影片详情页上同一版本的原始链接、发布名、格式与体积。 */
    public static final class Magnet {
        public final String uri;
        public final String label;
        public final String format;
        public final String size;
        private final MagnetInfo info;

        public Magnet(String uri, String label, String format, String size) {
            this.uri = required(uri, "magnet.uri");
            info = new MagnetInfo(this.uri);
            this.label = !info.name.isEmpty() ? info.name : label == null ? "" : label;
            this.format = info.format(this.label, format == null ? "" : format);
            this.size = !info.size.isEmpty() ? info.size : size == null ? "" : size;
        }

        /** Only combine links after verifying they refer to the same torrent. */
        public Magnet withDetailsFrom(Magnet other) {
            Magnet primary = info.name.isEmpty() && !other.info.name.isEmpty() ? other : this;
            Magnet fallback = primary == this ? other : this;
            return new Magnet(primary.uri,
                    primary.label.isEmpty() ? fallback.label : primary.label,
                    primary.format.isEmpty() ? fallback.format : primary.format,
                    primary.size.isEmpty() || !fallback.info.size.isEmpty() ? fallback.size : primary.size);
        }
    }

    public static final class Movie {
        public final String title;
        public final String summary;
        /** 图片原始地址，优先放置海报。 */
        public final List<String> images;
        public final List<String> magnets;
        public final ResourceStatus status;
        public final List<String> resourcePages;
        public final List<Magnet> releases;

        public Movie(String title, String summary, List<String> images, List<String> magnets) {
            this(title, summary, images, magnets,
                magnets.isEmpty() ? ResourceStatus.NO_LINKS : ResourceStatus.MAGNETS_FOUND,
                Collections.<String>emptyList());
        }

        public Movie(String title, String summary, List<String> images, List<String> magnets,
                     ResourceStatus status, List<String> resourcePages) {
            this(title, summary, images, magnets, status, resourcePages, Collections.<Magnet>emptyList());
        }

        public Movie(String title, String summary, List<String> images, List<String> magnets,
                     ResourceStatus status, List<String> resourcePages, List<Magnet> releases) {
            this.title = required(title, "movie.title");
            this.summary = summary == null ? "" : summary;
            this.images = copy(images);
            this.magnets = copy(magnets);
            if (status == null) throw new IllegalArgumentException("缺少资源状态");
            this.status = status;
            this.resourcePages = copy(resourcePages);
            this.releases = copy(releases);
        }
    }

    public static final class Failure {
        public final Item item;
        public final IOException error;

        Failure(Item item, IOException error) {
            this.item = item;
            this.error = error;
        }
    }

    public static final class Report {
        public final int pagesRead;
        public final int detailsSaved;
        /** 已保存可见元数据、仍需重试资源的数量，计入 detailsSaved。 */
        public final int accessRequired;
        public final List<Failure> failures;

        Report(int pagesRead, int detailsSaved, int accessRequired, List<Failure> failures) {
            this.pagesRead = pagesRead;
            this.detailsSaved = detailsSaved;
            this.accessRequired = accessRequired;
            this.failures = copy(failures);
        }
    }

    private final int parallelism;
    private final Set<String> activeSites = new HashSet<>();

    public Crawler(int parallelism) {
        if (parallelism < 1) throw new IllegalArgumentException("parallelism 须为正整数");
        this.parallelism = parallelism;
    }

    /**
     * 两个配额均按本次、本站计算。maxPages >= 2 时优先刷新首页并接续历史游标。
     * 单个宿主应复用同一 Crawler，跨进程运行时由宿主按站点串行调度。
     * Store 的全部调用位于调用 run 的线程。
     */
    public Report run(Site site, Store store, int maxPages, int maxDetails) throws IOException {
        return execute(site, store, maxPages, maxDetails, false);
    }

    /** 定时发现新片。每次从该分类首页按预算逐页检查，保持该分类的历史回填游标。 */
    public Report runLatest(Site site, Store store, int maxPages, int maxDetails) throws IOException {
        return execute(site, store, maxPages, maxDetails, true);
    }

    private Report execute(Site site, Store store, int maxPages, int maxDetails, boolean latestOnly)
            throws IOException {
        if (maxPages < 0 || maxDetails < 0) throw new IllegalArgumentException("抓取配额须 >= 0");
        String siteId = required(site.id(), "site.id");
        synchronized (activeSites) {
            if (!activeSites.add(siteId)) throw new IllegalStateException("同一站点已有抓取任务");
        }
        try {
            int pages = discover(site, siteId, store, maxPages, latestOnly);
            List<Item> jobs = maxDetails == 0 ? Collections.<Item>emptyList() : store.pending(siteId, maxDetails);
            return fetchDetails(site, siteId, store, pages, jobs);
        } finally {
            synchronized (activeSites) {
                activeSites.remove(siteId);
            }
        }
    }

    private static int discover(Site site, String siteId, Store store, int limit, boolean latestOnly) throws IOException {
        if (limit == 0) return 0;
        String first = required(site.firstPage(), "site.firstPage");
        String cursor = store.cursor(siteId, first);
        Set<String> visited = new HashSet<>();
        // 有积压时先抓首页的新片，再从上次已提交的游标继续翻页。
        if (!latestOnly && cursor != null && !first.equals(cursor) && limit >= 2) {
            Page front = site.list(first);
            store.discover(siteId, first, front.items, cursor);
            visited.add(first);
        }
        String url = latestOnly || cursor == null ? first : cursor;
        while (url != null && visited.size() < limit) {
            Page page = site.list(url);
            visited.add(url);
            String next = visited.contains(page.nextPage) ? null : page.nextPage;
            store.discover(siteId, first, page.items, latestOnly ? cursor : next);
            url = next;
        }
        return visited.size();
    }

    private Report fetchDetails(Site site, String siteId, Store store, int pages, List<Item> items)
            throws IOException {
        List<Failure> failures = new ArrayList<>();
        if (items.isEmpty()) return new Report(pages, 0, 0, failures);
        int workers = Math.min(parallelism, items.size());
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CompletionService<DetailResult> completed = new ExecutorCompletionService<>(pool);
        int saved = 0;
        int accessRequired = 0;
        try {
            int submitted = 0;
            while (submitted < workers) submit(completed, site, items.get(submitted++));
            for (int i = 0; i < items.size(); i++) {
                DetailResult result = completed.take().get();
                if (result.error == null) {
                    store.save(siteId, result.item, result.movie);
                    saved++;
                    if (result.movie.status == ResourceStatus.ACCESS_REQUIRED) accessRequired++;
                } else {
                    store.retry(siteId, result.item);
                    failures.add(new Failure(result.item, result.error));
                }
                if (submitted < items.size()) submit(completed, site, items.get(submitted++));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            InterruptedIOException interrupted = new InterruptedIOException("抓取已中断，未提交的任务留待重试");
            interrupted.initCause(e);
            throw interrupted;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Error) throw (Error) cause;
            throw new IOException("解析详情时出现异常，未提交的任务留待重试", cause);
        } finally {
            pool.shutdownNow();
        }
        return new Report(pages, saved, accessRequired, failures);
    }

    private static void submit(CompletionService<DetailResult> completed, final Site site, final Item item) {
        completed.submit(new Callable<DetailResult>() {
            @Override public DetailResult call() {
                try {
                    Movie movie = site.detail(item);
                    if (movie == null) throw new IOException("详情解析未返回影片");
                    return new DetailResult(item, movie, null);
                } catch (IOException e) {
                    return new DetailResult(item, null, e);
                }
            }
        });
    }

    private static final class DetailResult {
        final Item item;
        final Movie movie;
        final IOException error;

        DetailResult(Item item, Movie movie, IOException error) {
            this.item = item;
            this.movie = movie;
            this.error = error;
        }
    }

    private static String required(String value, String name) {
        if (value == null || value.trim().isEmpty()) throw new IllegalArgumentException(name + " 不能为空");
        return value;
    }

    private static <T> List<T> copy(List<T> values) {
        return Collections.unmodifiableList(new ArrayList<>(values));
    }
}

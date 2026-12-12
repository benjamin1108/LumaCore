package dev.luma.tv;

import dev.luma.tv.drive.SubtitleSearch;
import dev.luma.tv.drive.SubtitleSearch.Hit;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Compare short candidate prefixes on workers. Only the selected file is downloaded in full. */
final class OnlineSubtitleRanking {
    private static final int PARALLEL = 3;
    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(PARALLEL);
    interface Current { boolean check(); }
    final List<Hit> hits;
    private final Map<Hit, SubtitleTimeline.Match> matches = new HashMap<>();

    SubtitleTimeline.Match timing(Hit hit) {
        SubtitleTimeline.Match result = matches.get(hit);
        return result == null ? SubtitleTimeline.Match.NONE : result;
    }

    OnlineSubtitleRanking(List<Hit> candidates, List<SubtitleTimeline.Point> reference, Current current) {
        hits = new ArrayList<>(candidates);
        if (reference.size() < 3 || hits.isEmpty()) return;
        ExecutorCompletionService<Result> tasks = new ExecutorCompletionService<>(WORKERS);
        List<Future<Result>> pending = new ArrayList<>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        int next = 0;
        boolean perfect = false;
        try {
            while (current.check() && System.nanoTime() < deadline) {
                while (!perfect && pending.size() < PARALLEL && next < hits.size()) {
                    Hit candidate = hits.get(next++);
                    pending.add(tasks.submit(() -> new Result(candidate, reference)));
                }
                if (pending.isEmpty()) break;
                Future<Result> ready = tasks.poll(120, TimeUnit.MILLISECONDS);
                if (ready == null) continue;
                pending.remove(ready);
                try {
                    Result result = ready.get();
                    matches.put(result.hit, result.fit);
                    if (result.fit.exact() && result.fit.count == reference.size() && result.fit.error <= 50)
                        perfect = true;
                } catch (java.util.concurrent.ExecutionException ignored) {
                    // An unreadable prefix must not remove a manual download option.
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            for (Future<Result> request : pending) request.cancel(true);
        }
        Collections.sort(hits, (a, b) -> timing(a).compare(timing(b)));
    }

    private static final class Result {
        final Hit hit;
        final SubtitleTimeline.Match fit;
        Result(Hit hit, List<SubtitleTimeline.Point> reference) throws IOException {
            this.hit = hit;
            fit = SubtitleTimeline.match(reference, SidecarSubtitle.parse(SubtitleSearch.opening(hit)).timeline());
        }
    }
}

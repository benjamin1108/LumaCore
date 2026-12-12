package dev.luma.tv;

import android.Manifest;
import android.content.Context;
import android.content.UriPermission;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Process-wide discovery. Each connected source owns an independent, progressively readable snapshot. */
final class PosterAutoSync {
    static final long FRESH_MS = 6L * 60 * 60 * 1000;
    static final long RETRY_MS = 2L * 60 * 1000;
    private static final ExecutorService discovery = Executors.newSingleThreadExecutor();
    private static final ExecutorService readers = Executors.newFixedThreadPool(3);
    private static final Map<String, Job> jobs = new LinkedHashMap<>();
    private static final Set<Runnable> listeners = new HashSet<>();
    private static String streamSignature = "";
    private static int streamCount;
    private static long revision;
    private static long lastDelivery;
    private static boolean deliveryPending;
    private static Context context;
    private static String discoveryError = "";
    private static final Runnable reschedule = () -> {
        Context c;
        synchronized (PosterAutoSync.class) { c = listeners.isEmpty() ? null : context; }
        if (c != null) sync(c, false);
    };

    private static final class Job {
        final PosterLibrary.Folder root;
        final CancellationSignal cancel = new CancellationSignal();
        int videos, directories;
        boolean active, repeat;
        String state = "等待同步";
        Job(PosterLibrary.Folder root) { this.root = root; }
    }

    static synchronized void addListener(Runnable listener) { listeners.add(listener); }
    static synchronized void removeListener(Runnable listener) {
        listeners.remove(listener);
        if (listeners.isEmpty()) LumaApp.MAIN.removeCallbacks(reschedule);
    }
    static synchronized long revision() { return revision; }
    static synchronized boolean running() {
        for (Job job : jobs.values()) if (job.active) return true;
        return false;
    }
    static synchronized int sourceCount() { return jobs.size() + (streamCount == 0 ? 0 : 1); }
    static synchronized List<String> sourceStatus() {
        List<String> status = new ArrayList<>();
        for (Job job : jobs.values()) {
            String detail = job.active ? "已发现 " + job.videos + " 个视频 · " + job.directories + " 个目录" : job.state;
            status.add(job.root.name + " · " + detail);
        }
        if (streamCount > 0) status.add("收藏串流 · " + streamCount + " 条");
        if (!discoveryError.isEmpty()) status.add(discoveryError);
        return status;
    }
    static synchronized String status() {
        int count = 0;
        int files = 0;
        boolean error = !discoveryError.isEmpty();
        for (Job job : jobs.values()) {
            if (job.active) { count++; files += job.videos; }
            error |= job.state.startsWith("同步失败") || job.state.startsWith("部分光盘");
        }
        if (count > 0) return "正在同步 " + count + " 个片源 · 已发现 " + files + " 个视频";
        return error ? "部分片源同步失败" : "";
    }

    static void sync(Context source, boolean force) {
        sync(source, force, false);
    }

    static void manualSync(Context source) {
        sync(source, true, true);
    }

    private static void sync(Context source, boolean force, boolean repeatIfActive) {
        Context app = source.getApplicationContext();
        synchronized (PosterAutoSync.class) { context = app; }
        discovery.execute(() -> {
            try { reconcile(app, force, repeatIfActive); }
            catch (RuntimeException e) {
                synchronized (PosterAutoSync.class) { discoveryError = "无法读取片源，请重新同步"; }
                notifyViews(false);
                scheduleNext(RETRY_MS);
            }
        });
    }

    static boolean due(long now, long success, long attempt) {
        if (attempt > success) return attempt > now || now - attempt >= RETRY_MS;
        return success == 0 || success > now || now - success >= FRESH_MS;
    }

    static List<PosterLibrary.Folder> connectedRoots(String xunlei, String quark, boolean mediaStore,
                                                     Map<String, String> trees) {
        List<PosterLibrary.Folder> roots = new ArrayList<>();
        if (!xunlei.isEmpty()) roots.add(new PosterLibrary.Folder(CoreBridge.DRIVE_XUNLEI, xunlei, "", "迅雷云盘", "", true));
        if (!quark.isEmpty()) roots.add(new PosterLibrary.Folder(CoreBridge.DRIVE_QUARK, quark, "0", "夸克网盘", "", true));
        if (mediaStore) roots.add(new PosterLibrary.Folder(CoreBridge.DRIVE_LOCAL, "local",
                PosterDirectories.LOCAL_MEDIASTORE_ALL, "本机视频", "", true));
        for (Map.Entry<String, String> tree : trees.entrySet()) {
            roots.add(new PosterLibrary.Folder(CoreBridge.DRIVE_LOCAL, "local", PosterDirectories.SAF_PREFIX + tree.getKey(),
                    tree.getValue(), tree.getValue(), true));
        }
        return roots;
    }

    private static void reconcile(Context c, boolean force, boolean repeatIfActive) {
        Map<String, String> names = new HashMap<>();
        for (CinemaPrefs.SavedEntry folder : CinemaPrefs.savedSafFolders(c)) names.put(folder.uri, folder.title);
        Map<String, String> trees = new LinkedHashMap<>();
        for (UriPermission grant : c.getContentResolver().getPersistedUriPermissions()) {
            Uri uri = grant.getUri();
            List<String> segments = uri.getPathSegments();
            if (!grant.isReadPermission() || segments.size() < 2 || !"tree".equals(segments.get(0))) continue;
            String label = names.get(uri.toString());
            if (label == null || label.isEmpty()) label = uri.getLastPathSegment();
            trees.put(uri.toString(), label == null || label.isEmpty() ? "授权目录" : label);
        }
        boolean mediaStore = c.checkSelfPermission(Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_VIDEO
                : Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        List<PosterLibrary.Folder> roots = connectedRoots(PosterLibrary.account(c, CoreBridge.DRIVE_XUNLEI),
                PosterLibrary.account(c, CoreBridge.DRIVE_QUARK), mediaStore, trees);
        roots.addAll(PosterLibrary.pendingLocalImports(c));
        Set<String> active = new HashSet<>();
        for (PosterLibrary.Folder f : roots) active.add(f.key());
        StringBuilder signature = new StringBuilder();
        int eligibleStreams = 0;
        for (CinemaPrefs.SavedEntry entry : PosterLibrary.visibleStreams(c)) {
            signature.append(entry.uri).append('\n').append(entry.title).append('\n');
            eligibleStreams++;
        }
        synchronized (PosterAutoSync.class) {
            discoveryError = "";
            if (!active.equals(jobs.keySet()) || !streamSignature.contentEquals(signature)) revision++;
            streamSignature = signature.toString();
            streamCount = eligibleStreams;
            java.util.Iterator<Map.Entry<String,Job>> entries = jobs.entrySet().iterator();
            while (entries.hasNext()) {
                Map.Entry<String,Job> old = entries.next();
                if (!active.contains(old.getKey())) { old.getValue().cancel.cancel(); entries.remove(); }
            }
        }
        if (PosterLibrary.dropDisconnectedLocalRoots(c, active)) notifyViews(true);
        for (PosterLibrary.Folder root : roots) {
            long[] times = PosterLibrary.syncTimes(c, root);
            boolean cached = !force && !due(System.currentTimeMillis(), times[0], times[1]);
            int cachedVideos = -1;
            if (cached && times[0] >= times[1]) {
                synchronized (PosterAutoSync.class) {
                    if (!jobs.containsKey(root.key())) cachedVideos = 0;
                }
                if (cachedVideos == 0) cachedVideos = PosterLibrary.countVideos(c, root);
            }
            synchronized (PosterAutoSync.class) {
                Job job = jobs.get(root.key());
                if (job == null) { job = new Job(root); jobs.put(root.key(), job); }
                if (job.active) {
                    if (repeatIfActive) job.repeat = true;
                    else if (force && CloudLogin.cloud(root.mode)) {
                        // Returning from the launcher during a long scan must still
                        // validate the session now, without starting another full scan.
                        int check = CloudLogin.generation(root.mode);
                        LumaApp.runIo(() -> verifyRoot(c, root, check));
                    }
                    continue;
                }
                if (cached) {
                    if (job.state.equals("等待同步")) job.state = times[1] > times[0] ? "同步失败 · 等待重试"
                            : "已同步 " + Math.max(0, cachedVideos) + " 个视频";
                    continue;
                }
                job.active = true;
                job.videos = 0;
                job.directories = 0;
                Job selected = job;
                readers.execute(() -> scan(c, selected));
            }
        }
        notifyViews(false);
        scheduleNext(RETRY_MS);
    }

    private static void verifyRoot(Context c, PosterLibrary.Folder root, int check) {
        try {
            new PosterDirectories(c, root.mode).read(root.id, "", 1, new CancellationSignal());
            CloudLogin.checked(root.mode, check, true);
        } catch (Exception error) {
            if (CloudLogin.expired(error)) CloudLogin.checked(root.mode, check, false);
        }
    }

    private static void scan(Context c, Job job) {
        int check = CloudLogin.generation(job.root.mode);
        PosterLibrary.Folder root = job.root;
        Object ticket = PosterLibrary.begin(root);
        String result;
        try {
            PosterLibrary.markAttempt(c, root, System.currentTimeMillis());
            PosterDirectories source = new PosterDirectories(c, root.mode);
            PosterLibrary.ScanDiscs discs = new PosterLibrary.ScanDiscs(c, root, job.cancel,
                    new PosterDiscProbe(c, root.mode, job.cancel));
            List<PosterLibrary.Item> pending = new ArrayList<>();
            long[] lastWrite = {0};
            PosterLibraryScanner.walk(root, root.hint, (folder, cursor, page) -> {
                if (!root.scope.equals(PosterLibrary.account(c, root.mode))) {
                    throw new java.util.concurrent.CancellationException();
                }
                PosterLibraryScanner.Page data = source.read(folder, cursor, page, job.cancel);
                if (!root.scope.equals(PosterLibrary.account(c, root.mode))) {
                    throw new java.util.concurrent.CancellationException();
                }
                // The first real, authenticated root listing doubles as the startup
                // check, so the normal launch path makes no redundant network call.
                if (page == 1 && root.id.equals(folder)) CloudLogin.checked(root.mode, check, true);
                return data;
            }, discs, job.cancel::throwIfCanceled, (folders, videos) -> {
                synchronized (PosterAutoSync.class) { job.directories = folders; job.videos = videos; }
                notifyViews(false);
            }, files -> {
                pending.addAll(files);
                long now = SystemClock.elapsedRealtime();
                if (lastWrite[0] != 0 && pending.size() < 160 && now - lastWrite[0] < 1000) return;
                PosterLibrary.publish(c, root, ticket, pending, job.cancel, false);
                pending.clear();
                lastWrite[0] = now;
                notifyViews(true);
            });
            PosterLibrary.publish(c, root, ticket, pending, job.cancel, true);
            discs.scheduleRetry();
            result = discs.retry ? "部分光盘暂时不可读 · 已同步 " + job.videos + " 个视频，将重试"
                    : "已同步 " + job.videos + " 个视频";
            notifyViews(true);
        } catch (android.os.OperationCanceledException | java.util.concurrent.CancellationException e) {
            result = "同步已取消";
        } catch (Exception e) {
            if (CloudLogin.expired(e)) CloudLogin.checked(root.mode, check, false);
            result = "同步失败 · " + failureReason(e);
        } finally { PosterLibrary.end(root, ticket); }
        synchronized (PosterAutoSync.class) {
            job.state = result;
            job.active = job.repeat && jobs.get(root.key()) == job && !job.cancel.isCanceled();
            job.repeat = false;
            if (job.active) {
                job.videos = job.directories = 0;
                readers.execute(() -> scan(c, job));
            }
        }
        notifyViews(false);
    }

    private static String failureReason(Exception error) {
        if (CloudLogin.expired(error)) return "网盘授权已失效，请重新登录";
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.net.SocketTimeoutException) return "连接超时，将自动重试";
            if (cause instanceof java.net.UnknownHostException || cause instanceof java.net.ConnectException) {
                return "无法连接片源，将自动重试";
            }
        }
        String reason = error.getMessage();
        return reason == null || reason.isEmpty() ? "请检查片源连接" : reason;
    }

    private static synchronized void notifyViews(boolean changed) {
        if (changed) revision++;
        if (deliveryPending || listeners.isEmpty()) return;
        deliveryPending = true;
        long delay = Math.max(0, lastDelivery + 1500 - SystemClock.uptimeMillis());
        LumaApp.MAIN.postDelayed(() -> {
            List<Runnable> targets;
            synchronized (PosterAutoSync.class) {
                deliveryPending = false;
                lastDelivery = SystemClock.uptimeMillis();
                targets = new ArrayList<>(listeners);
            }
            for (Runnable listener : targets) listener.run();
        }, delay);
    }
    private static synchronized void scheduleNext(long delay) {
        LumaApp.MAIN.removeCallbacks(reschedule);
        if (!listeners.isEmpty()) LumaApp.MAIN.postDelayed(reschedule, delay);
    }
    private PosterAutoSync() {}
}

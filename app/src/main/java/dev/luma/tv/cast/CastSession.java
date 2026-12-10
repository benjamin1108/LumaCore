package dev.luma.tv.cast;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Process-wide state of the DLNA renderer. Network threads read the cached snapshot; commands
 * are always delivered to the attached player on the main thread.
 */
public final class CastSession {
    public static final String NO_MEDIA = "NO_MEDIA_PRESENT",
            STOPPED = "STOPPED",
            PLAYING = "PLAYING",
            PAUSED = "PAUSED_PLAYBACK",
            TRANSITIONING = "TRANSITIONING";

    /** Implemented by the playback screen while it shows a cast item. */
    public interface Player {
        void castLoad(Media media);

        void castPlay();

        void castPause();

        void castStop();

        void castSeek(long positionMs);
    }

    /** Starts the playback screen when none is attached. */
    interface Launcher {
        void launch(Media media);
    }

    public interface Listener {
        void changed();
    }

    public static final class Media {
        public final String uri, metadata, title, mime;

        Media(String uri, String metadata, String title, String mime) {
            this.uri = uri;
            this.metadata = metadata == null ? "" : metadata;
            this.title = title;
            this.mime = mime;
        }
    }

    private static final CastSession INSTANCE = new CastSession();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private Player player;
    private Launcher launcher;
    /** The item a playback screen is currently being opened for (until it attaches). */
    private Media launching;
    private Media media, next;
    private String state = NO_MEDIA;
    private long position, duration;
    private boolean running;
    private String deviceName = "", address = "";

    public static CastSession get() {
        return INSTANCE;
    }

    private CastSession() {}

    // ---- Snapshot (any thread) ----

    public synchronized String state() {
        return state;
    }

    public synchronized Media media() {
        return media;
    }

    synchronized Media next() {
        return next;
    }

    public synchronized long position() {
        return position;
    }

    public synchronized long duration() {
        return duration;
    }

    public synchronized boolean running() {
        return running;
    }

    public synchronized String deviceName() {
        return deviceName;
    }

    /** "ip:port" of the renderer, or empty while waiting for a network. */
    public synchronized String address() {
        return address;
    }

    synchronized void setRunning(boolean value, String name, String where) {
        running = value;
        deviceName = name == null ? "" : name;
        address = where == null ? "" : where;
        if (!value) launcher = null;
        fire();
    }

    synchronized void setLauncher(Launcher value) {
        launcher = value;
    }

    /** If the player cannot open (e.g. Android blocked a background start), stop waiting. */
    private void watchLaunch(Media m) {
        launching = m;
        main.postDelayed(() -> {
            synchronized (CastSession.this) {
                if (launching == m) launching = null;
                if (player == null && media == m && TRANSITIONING.equals(state)) {
                    state = STOPPED;
                    fire();
                }
            }
        }, 12_000);
    }

    public void addListener(Listener l) {
        listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void fire() {
        main.post(() -> {
            for (Listener l : listeners) l.changed();
        });
    }

    // ---- Player side (main thread) ----

    /** Called by the playback screen once its player exists; {@code uri} is what it is playing. */
    public synchronized void attach(Player p, String uri) {
        player = p;
        launching = null;
        Media m = media;
        // The phone may have switched videos while this screen was opening.
        if (m != null && !m.uri.equals(uri)) main.post(() -> p.castLoad(m));
    }

    /** Called when the playback screen stops showing the cast item. */
    public synchronized void detach(Player p) {
        if (player != p) return;
        player = null;
        if (media != null) update(STOPPED, position, duration);
    }

    /** Reports the player's current state; cheap enough to call twice a second. */
    public synchronized void report(Player p, String newState, long positionMs, long durationMs) {
        if (player != p) return;
        update(newState, positionMs, durationMs);
    }

    /** The current item ended. Returns the queued next item, if the controller supplied one. */
    public synchronized Media advance(Player p) {
        if (player != p || next == null) return null;
        media = next;
        next = null;
        position = 0;
        duration = 0;
        state = TRANSITIONING;
        fire();
        return media;
    }

    private void update(String newState, long positionMs, long durationMs) {
        boolean changed = !newState.equals(state) || Math.abs(durationMs - duration) > 1000;
        state = newState;
        position = Math.max(0, positionMs);
        duration = Math.max(0, durationMs);
        if (changed) fire();
    }

    // ---- Controller side (network threads) ----

    synchronized void setUri(Media m) {
        media = m;
        next = null;
        position = 0;
        duration = 0;
        state = TRANSITIONING;
        Player target = player;
        Launcher start = launcher;
        boolean opening = target == null && launching != null;
        main.post(() -> {
            if (target != null) target.castLoad(m);
            else if (start != null && !opening) start.launch(m);
        });
        if (target == null) watchLaunch(m);
        fire();
    }

    synchronized void setNext(Media m) {
        next = m;
    }

    /** Returns false when there is nothing to play. */
    synchronized boolean play() {
        if (media == null) return false;
        Player target = player;
        Launcher start = launcher;
        Media m = media;
        if (target == null) {
            // SetAVTransportURI already opened the player for this item; Play just confirms it.
            if (launching == m) return true;
            state = TRANSITIONING;
            watchLaunch(m);
            fire();
        }
        main.post(() -> {
            if (target != null) target.castPlay();
            else if (start != null) start.launch(m);
        });
        return true;
    }

    synchronized boolean pause() {
        Player target = player;
        if (target == null) return false;
        main.post(target::castPause);
        return true;
    }

    synchronized void stop() {
        Player target = player;
        // Ignore the closing screen's last progress reports.
        player = null;
        launching = null;
        if (media != null) {
            state = STOPPED;
            position = 0;
            fire();
        }
        if (target != null) main.post(target::castStop);
    }

    synchronized boolean seek(long positionMs) {
        Player target = player;
        if (target == null) return false;
        position = Math.max(0, positionMs);
        main.post(() -> target.castSeek(positionMs));
        return true;
    }
}

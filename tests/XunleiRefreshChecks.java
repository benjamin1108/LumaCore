package dev.luma.tv.drive;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Exercise concurrent clients without contacting the provider or using device credentials. */
public final class XunleiRefreshChecks {
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static XunleiAuth.Session session(String owner, String version) {
        return new XunleiAuth.Session("fixture", "", version, "fixture-" + version, owner, "", "");
    }

    public static void run() throws Exception {
        XunleiAuth.Session old = session("one", "old"), current = session("one", "current");
        AtomicReference<XunleiAuth.Session> store = new AtomicReference<>(old);
        AtomicInteger exchanges = new AtomicInteger();
        CountDownLatch ready = new CountDownLatch(3);
        ExecutorService workers = Executors.newFixedThreadPool(3);
        try {
            List<Future<XunleiAuth.Session>> results = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                results.add(workers.submit(() -> {
                    ready.countDown();
                    check(ready.await(5, TimeUnit.SECONDS), "clients did not start");
                    return XunleiAuth.refreshOnce(old, store::get, active -> {
                        exchanges.incrementAndGet();
                        store.set(current);
                        return current;
                    });
                }));
            }
            for (Future<XunleiAuth.Session> result : results)
                check(result.get(5, TimeUnit.SECONDS) == current, "all callers see the renewed session");
            check(exchanges.get() == 1, "only one rotating-token exchange");
        } finally {
            workers.shutdownNow();
        }
        store.set(old);
        check(XunleiAuth.refreshOnce(old, store::get, active -> {
            store.set(current);
            throw new XunleiAuth.LoginExpired();
        }) == current, "QR login wins against a late rejection");
        try {
            XunleiAuth.refreshOnce(current, store::get, active -> { throw new SocketTimeoutException(); });
            throw new AssertionError("timeout was swallowed");
        } catch (SocketTimeoutException expected) { /* temporary failure */ }
        try {
            XunleiAuth.refreshOnce(current, store::get, active -> { throw new XunleiAuth.LoginExpired(); });
            throw new AssertionError("rejected login was swallowed");
        } catch (XunleiAuth.LoginExpired expected) { /* reauthorization required */ }
        store.set(session("another", "new"));
        try {
            XunleiAuth.refreshOnce(current, store::get, active -> { throw new AssertionError("wrong account exchanged"); });
            throw new AssertionError("used another account's login");
        } catch (IOException expected) {
            check(!(expected instanceof XunleiAuth.LoginExpired), "do not invalidate the new account");
        }
        check(XunleiAuth.requiresRefresh(401, 0, "unauthenticated")
                && !XunleiAuth.requiresRefresh(400, 16, "space_token_required")
                && !XunleiAuth.requiresRefresh(403, 10, "")
                && !XunleiAuth.requiresRefresh(503, 4122, "")
                && !XunleiAuth.requiresRefresh(429, 4121, ""), "refresh only on authentication failures");
        System.out.println("PASS Xunlei concurrent refresh, same-account QR race, permissions and service outages");
    }
}

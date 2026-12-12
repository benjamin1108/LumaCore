package dev.luma.tv;

import static org.junit.Assert.*;

import dev.luma.tv.SiteTransfers.Entry;
import dev.luma.tv.drive.DriveTransfer.State;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class SiteTransfersTest {
    private final List<Entry> rows = new ArrayList<>();

    private Entry item(String account) {
        return new Entry("quark", account, "share", "测试资源");
    }

    @Test public void lostResponseStillBlocksDuplicateAfterReload() throws Exception {
        List<State> writes = new ArrayList<>();
        Entry first = SiteTransfers.sendOnce(rows, item("A"), data -> writes.add(data.get(0).state), () -> {
            assertEquals(List.of(State.UNKNOWN), writes);
            throw new IOException("response lost");
        });
        Entry reloaded = new Entry(first.encode());
        rows.set(0, reloaded);
        Entry second = SiteTransfers.sendOnce(rows, item("A"),
                data -> fail("duplicate persisted"), () -> { throw new AssertionError("duplicate submitted"); });
        assertSame(reloaded, second);
        assertEquals(State.UNKNOWN, second.state);
    }

    @Test public void protectsPendingAndCompleteForThisAccountOnly() throws IOException {
        Entry prior = item("A");
        prior.taskId = "task";
        rows.add(prior);
        for (State state : new State[]{State.SUBMITTED, State.COMPLETE}) {
            prior.state = state;
            assertSame(prior, SiteTransfers.sendOnce(rows, item("A"), data -> fail(),
                    () -> { throw new AssertionError("existing task resubmitted"); }));
        }
        Entry other = item("B");
        assertSame(other, SiteTransfers.sendOnce(rows, other, data -> assertEquals(2, data.size()),
                () -> { throw new IOException("response lost"); }));
        prior.state = State.FAILED;
        Entry retry = item("A");
        assertSame(retry, SiteTransfers.sendOnce(rows, retry, data -> assertEquals(2, data.size()),
                () -> { throw new IOException("response lost"); }));
        assertFalse(rows.contains(prior));
    }

    @Test public void storageFailurePreventsSubmission() {
        assertThrows(IOException.class, () -> SiteTransfers.sendOnce(rows, item("A"),
                data -> { throw new IOException("storage full"); },
                () -> { throw new AssertionError("no durable intent"); }));
    }

    @Test public void oneCopyAcrossCurrentlyConnectedDrivesOnly() {
        Entry prior = new Entry("xunlei", "current", "btih:one", "电影");
        rows.add(prior);
        for (State state : new State[]{State.SUBMITTED, State.COMPLETE, State.UNKNOWN}) {
            prior.state = state;
            assertSame(prior, SiteTransfers.otherCopy(rows, "btih:one", "xunlei", "current"));
            assertNull(SiteTransfers.otherCopy(rows, "btih:two", "xunlei", "current"));
            assertNull(SiteTransfers.otherCopy(rows, "btih:one", "xunlei", "different"));
            assertNull(SiteTransfers.otherCopy(rows, "btih:one", "xunlei", ""));
        }
        prior.state = State.FAILED;
        assertNull(SiteTransfers.otherCopy(rows, "btih:one", "xunlei", "current"));
    }
}

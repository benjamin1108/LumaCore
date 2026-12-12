package dev.luma.tv;

import android.content.Context;
import dev.luma.tv.drive.DeviceVault;
import dev.luma.tv.drive.DriveTransfer;
import dev.luma.tv.drive.DriveTransfer.Receipt;
import dev.luma.tv.drive.DriveTransfer.Resource;
import dev.luma.tv.drive.DriveTransfer.State;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** A serial journal keeps an interrupted submission from turning into a second write on retry. */
final class SiteTransfers {
    static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final String HISTORY = "site.transfers.v1";

    static final class Entry {
        final String mode, scope, resourceId, name;
        String taskId;
        State state;

        Entry(String mode, String scope, String resourceId, String name) {
            this.mode = mode;
            this.scope = scope;
            this.resourceId = resourceId;
            this.name = name;
            taskId = "";
            state = State.UNKNOWN;
        }

        Entry(JSONObject data) throws JSONException {
            this(data.getString("drive"), data.getString("scope"), data.getString("resource"), data.getString("name"));
            taskId = data.getString("task");
            state = State.valueOf(data.getString("state"));
        }

        JSONObject encode() throws JSONException {
            return new JSONObject().put("drive", mode).put("scope", scope).put("resource", resourceId)
                    .put("name", name).put("task", taskId).put("state", state.name());
        }

        String driveName() {
            return CoreBridge.DRIVE_XUNLEI.equals(mode) ? "迅雷云盘" : "夸克网盘";
        }

        String status() {
            switch (state) {
                case COMPLETE: return "已存入网盘";
                case SUBMITTED: return "已提交";
                case FAILED: return "任务失败";
                default: return "结果待确认";
            }
        }

        boolean sameResource(Entry other) {
            return scope.equals(other.scope) && mode.equals(other.mode) && resourceId.equals(other.resourceId);
        }

        void update(Receipt receipt) {
            taskId = receipt.id;
            state = receipt.state;
        }
    }

    private final Context context;

    SiteTransfers(Context context) {
        this.context = context.getApplicationContext();
    }

    private List<Entry> read() throws IOException {
        List<Entry> rows = new ArrayList<>();
        String stored = DeviceVault.read(context, HISTORY);
        if (stored == null) return rows;
        try {
            JSONArray array = new JSONArray(stored);
            for (int i = 0; i < array.length(); i++) rows.add(new Entry(array.getJSONObject(i)));
        } catch (JSONException | IllegalArgumentException invalid) {
            throw new IOException("无法读取转存记录");
        }
        return rows;
    }

    private void write(List<Entry> rows) throws IOException {
        JSONArray data = new JSONArray();
        try {
            for (Entry row : rows) data.put(row.encode());
        } catch (JSONException invalid) {
            throw new IOException("无法保存转存记录");
        }
        DeviceVault.write(context, HISTORY, data.toString());
    }

    List<Entry> current() throws IOException {
        String thunder = PosterLibrary.account(context, CoreBridge.DRIVE_XUNLEI);
        String quark = PosterLibrary.account(context, CoreBridge.DRIVE_QUARK);
        List<Entry> entries = read();
        entries.removeIf(row -> !row.scope.equals(CoreBridge.DRIVE_XUNLEI.equals(row.mode) ? thunder : quark));
        return entries;
    }

    Entry submit(Entry entry, Resource resource) throws IOException {
        List<Entry> entries = read();
        boolean thunder = CoreBridge.DRIVE_XUNLEI.equals(entry.mode);
        if ((!thunder && !CoreBridge.DRIVE_QUARK.equals(entry.mode)) || !entry.resourceId.equals(resource.id))
            throw new IOException("转存目标不匹配");
        if (resource.magnet) {
            String other = thunder ? CoreBridge.DRIVE_QUARK : CoreBridge.DRIVE_XUNLEI;
            Entry existing = otherCopy(entries, resource.id, other, PosterLibrary.account(context, other));
            if (existing != null) return existing;
        }
        Entry result = sendOnce(entries, entry, this::write,
                () -> DriveTransfer.connect(context, thunder, entry.scope).submit(resource));
        if (result == entry && result.state == State.COMPLETE) PosterAutoSync.manualSync(context);
        return result;
    }

    /** Avoid a second copy without ever revealing a different user's transfer history. */
    static Entry otherCopy(List<Entry> entries, String resourceId, String drive, String currentAccount) {
        if (currentAccount.isEmpty()) return null;
        for (Entry row : entries) {
            if (row.mode.equals(drive) && row.scope.equals(currentAccount)
                    && row.resourceId.equals(resourceId) && row.state != State.FAILED) return row;
        }
        return null;
    }

    interface Persist { void save(List<Entry> entries) throws IOException; }
    interface Send { Receipt send() throws IOException; }

    static Entry sendOnce(List<Entry> entries, Entry entry, Persist persist, Send send) throws IOException {
        for (Entry prior : entries) {
            if (prior.sameResource(entry) && prior.state != State.FAILED) return prior;
        }
        entries.removeIf(entry::sameResource);
        entries.add(0, entry);
        persist.save(entries);
        try {
            entry.update(send.send());
        } catch (DriveTransfer.Rejected refusal) {
            entries.remove(entry);
            persist.save(entries);
            throw refusal;
        } catch (IOException uncertain) {
            // The durable pre-write record is still authoritative until we have a receipt.
            return entry;
        }
        persist.save(entries);
        return entry;
    }

    Entry check(Entry selected) throws IOException {
        List<Entry> entries = read();
        for (Entry row : entries) {
            if (!row.sameResource(selected) || !row.taskId.equals(selected.taskId)) continue;
            if (row.taskId.isEmpty() || row.state == State.COMPLETE || row.state == State.FAILED) return row;
            DriveTransfer drive = DriveTransfer.connect(context, CoreBridge.DRIVE_XUNLEI.equals(row.mode), row.scope);
            row.update(drive.check(row.taskId));
            write(entries);
            if (row.state == State.COMPLETE) PosterAutoSync.manualSync(context);
            return row;
        }
        throw new IOException("转存记录已更新");
    }

    void forgetUnconfirmed(Entry selected) throws IOException {
        List<Entry> entries = read();
        entries.removeIf(row -> row.sameResource(selected) && row.state == State.UNKNOWN && row.taskId.isEmpty());
        write(entries);
    }
}

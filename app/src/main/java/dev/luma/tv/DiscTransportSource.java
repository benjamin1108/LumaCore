package dev.luma.tv;

import android.content.Context;
import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSpec;
import java.io.EOFException;
import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** A seekable 188-byte TS view of one playlist clip, including clips fragmented inside an ISO. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class DiscTransportSource extends BaseDataSource {
    private final Context context;
    private final String mode;
    private final FolderMediaHelper.SiblingItem file;
    private final long[] offsets, ends;
    private final int packet;
    private final long logicalSize;
    private final byte[] block;
    private int buffered;
    private long blockStart = -1, position, remaining;
    private Uri uri;
    private DiscResource resource;

    DiscTransportSource(Context context, String mode, JSONObject track) throws JSONException {
        super(false);
        this.context = context;
        this.mode = mode;
        file = new FolderMediaHelper.SiblingItem(track.getString("id"), "", track.optString("space"), track.optString("uri"),
                false, track.getLong("resourceSize"));
        long size = track.getLong("size");
        packet = track.getInt("packet");
        if ((packet != 188 && packet != 192) || size <= 0) throw new JSONException("蓝光分段尺寸无效");
        logicalSize = size / packet * 188;
        block = new byte[packet * 512];
        JSONArray ranges = track.getJSONArray("ranges");
        if ((ranges.length() & 1) != 0) throw new JSONException("光盘分段地址无效");
        int count = ranges.length() == 0 ? 1 : ranges.length() / 2;
        offsets = new long[count];
        ends = new long[count];
        long end = 0;
        for (int i = 0; i < count; i++) {
            long start = ranges.length() == 0 ? 0 : ranges.getLong(i * 2);
            long n = ranges.length() == 0 ? size : ranges.getLong(i * 2 + 1);
            if (start < 0 || n <= 0 || start > file.size - n || end > Long.MAX_VALUE - n)
                throw new JSONException("光盘分段超出文件范围");
            offsets[i] = start;
            ends[i] = end += n;
        }
        if (end < size) throw new JSONException("光盘分段不完整");
    }
    @Override public long open(DataSpec spec) throws IOException {
        transferInitializing(spec);
        if (spec.position > logicalSize) throw new EOFException();
        resource = new DiscResource(context, mode, file, null, true);
        uri = spec.uri;
        position = spec.position;
        remaining = logicalSize - position;
        if (spec.length != C.LENGTH_UNSET) remaining = Math.min(spec.length, remaining);
        blockStart = -1;
        transferStarted(spec);
        return remaining;
    }
    @Override public int read(byte[] dest, int offset, int length) throws IOException {
        if (length == 0) return 0;
        if (remaining == 0) return C.RESULT_END_OF_INPUT;
        if (blockStart < 0 || position < blockStart || position >= blockStart + buffered) refill();
        int n = (int) Math.min(Math.min(remaining, length), blockStart + buffered - position);
        System.arraycopy(block, (int)(position - blockStart), dest, offset, n);
        position += n;
        remaining -= n;
        bytesTransferred(n);
        return n;
    }
    private void refill() throws IOException {
        long firstPacket = position / 188;
        int packets = (int) Math.min(512, logicalSize / 188 - firstPacket);
        int rawLength = packets * packet;
        long physical = firstPacket * packet;
        int written = 0;
        int index = java.util.Arrays.binarySearch(ends, physical + 1);
        if (index < 0) index = -index - 1;
        while (written < rawLength) {
            long start = index == 0 ? 0 : ends[index - 1];
            int n = (int) Math.min(rawLength - written, ends[index] - physical);
            resource.readFully(offsets[index] + physical - start, block, written, n);
            written += n;
            physical += n;
            index++;
        }
        if (packet == 192) {
            for (int i = 0; i < packets; i++) System.arraycopy(block, i * 192 + 4, block, i * 188, 188);
        }
        blockStart = firstPacket * 188;
        buffered = packets * 188;
    }
    @Override public Uri getUri() { return uri; }
    @Override public void close() throws IOException {
        if (resource == null) return;
        try { resource.close(); }
        finally { resource = null; uri = null; transferEnded(); }
    }
}

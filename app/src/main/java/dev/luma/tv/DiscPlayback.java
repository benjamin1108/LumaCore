package dev.luma.tv;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.SparseArray;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.TimestampAdjuster;
import androidx.media3.datasource.DataSource;
import androidx.media3.exoplayer.source.ClippingMediaSource;
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.ts.TsExtractor;
import androidx.media3.extractor.ts.TsPayloadReader;
import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class DiscPlayback {
    /** HDMV has its own private PMT stream types. A normal broadcast TS uses a different table. */
    static final class DiscPayloadReaders implements TsPayloadReader.Factory {
        private final DefaultTsPayloadReaderFactory standard = new DefaultTsPayloadReaderFactory();

        @Override public SparseArray<TsPayloadReader> createInitialPayloadReaders() {
            return standard.createInitialPayloadReaders();
        }

        @Override public TsPayloadReader createPayloadReader(int type, TsPayloadReader.EsInfo info) {
            // EsInfo carries the language and audio role from the PMT's ISO 639 descriptor.
            switch (type) {
                case 0x80: // HDMV LPCM has a Blu-ray-specific audio packet header.
                case 0x83: // Combined TrueHD/AC-3 PID needs explicit PES extension demultiplexing.
                case 0xA2: // DTS Express secondary audio.
                    return null;
                case 0x82:
                    return standard.createPayloadReader(TsExtractor.TS_STREAM_TYPE_DTS, info);
                case 0x85: // DTS-HD High Resolution
                case 0x86: // DTS-HD Master Audio
                    return standard.createPayloadReader(TsExtractor.TS_STREAM_TYPE_DTS_HD, info);
                case 0x84:
                case 0xA1: // Secondary Dolby Digital Plus
                    return standard.createPayloadReader(TsExtractor.TS_STREAM_TYPE_E_AC3, info);
                default:
                    return standard.createPayloadReader(type, info);
            }
        }
    }
    static Uri uri(String mode, String id) {
        return new Uri.Builder().scheme("luma-disc").authority("feature").appendPath(mode).appendPath(id).build();
    }
    static boolean isDisc(Uri uri) { return uri != null && "luma-disc".equals(uri.getScheme()); }
    static Intent intent(Context context, PosterLibrary.Item item, long position) {
        return intent(context, item.mode, item.playId, item.name, position);
    }
    static Intent intent(Context context, String mode, String id, String name, long position) {
        return new Intent(context, PlaybackActivity.class).setData(uri(mode, id))
                .putExtra("driveId", mode).putExtra("fileId", id).putExtra("title", name)
                .putExtra("variantLabel", "蓝光原盘").putExtra("positionMs", Math.max(0L, position));
    }

    static MediaSource source(Context context, String mode, String manifest, Uri feature, EmbeddedSubtitleTimeline timeline) throws Exception {
        if (manifest == null || manifest.isEmpty()) throw new IOException("此原盘已不在当前影视库，请重新扫描来源");
        JSONObject info = new JSONObject(manifest);
        JSONObject tracks = info.getJSONObject("tracks");
        JSONArray cuts = info.getJSONArray("cuts");
        ConcatenatingMediaSource2.Builder movie = new ConcatenatingMediaSource2.Builder().setMediaItem(MediaItem.fromUri(feature));
        long elapsed = 0;
        for (int i = 0; i < cuts.length(); i++) {
            JSONArray cut = cuts.getJSONArray(i);
            JSONObject track = tracks.getJSONObject(cut.getString(0));
            long in = cut.getLong(1) * 1000 / 45, out = cut.getLong(2) * 1000 / 45;
            DataSource.Factory data = () -> {
                try { return new DiscTransportSource(context, mode, track); }
                catch (JSONException invalid) { throw new IllegalStateException("光盘索引损坏", invalid); }
            };
            long baseUs = elapsed;
            elapsed += out - in;
            ProgressiveMediaSource.Factory factory = new ProgressiveMediaSource.Factory(data,
                    () -> new Extractor[] {timeline.observe(new TsExtractor(TsExtractor.MODE_SINGLE_PMT,
                            new TimestampAdjuster(0), new DiscPayloadReaders(), 1200 * 188), baseUs, in, out)});
            Uri clip = feature.buildUpon().appendPath(cut.getString(0) + ".ts").build();
            MediaSource segment = factory.createMediaSource(MediaItem.fromUri(clip));
            MediaSource clipped = new ClippingMediaSource.Builder(segment)
                    .setStartPositionUs(in).setEndPositionUs(out).build();
            movie.add(clipped, Math.max(1, (out - in) / 1000));
        }
        return movie.build();
    }
    private DiscPlayback() {}
}

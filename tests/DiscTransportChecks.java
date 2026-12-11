package dev.luma.tv;

import android.net.Uri;
import android.util.Base64;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.TimestampAdjuster;
import androidx.media3.datasource.DataSpec;
import androidx.media3.extractor.DiscardingTrackOutput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.ForwardingTrackOutput;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.ts.TsPayloadReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.Collections;
import java.util.zip.GZIPInputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/** The demuxer seeks in 188-byte coordinates, even when an ISO extent splits one 192-byte packet. */
final class DiscTransportChecks {
    // FFmpeg-generated 48 kHz stereo silence. Each fixture includes complete syncframes.
    private static final String E_AC3 = "H4sIAAAAAAAACuMuZ7A3aT/AoMDAwGDRwMDCwsLIyMjYP9+u5ufn5+fn29X+t9oHZdbUn1sPE2dgYLxnujbbgfHWtQ0MDNbHtq7NYLCOusbAwF5xbetaBvbsqAMMDO+lrm1dwPA2O4KBQfZx1LUtDLJrsxkYmPdkR11rYN66NoGB4eoR7gG2HwDPmV4xAAEAAA==";
    private static final String DTS = "H4sIAAAAAAAACqv/18D4x0b+w1YHRgsG5vf1D9hOysnxbrudwMDAwKAAIhgYGBjf7Xp6errertf3vu/dbBrAwCD3el3MzqLX6/a+r75tHMqABBQcGplYOARgOhmIk2PyVJmkBAFYdSIrVUICniqTkNDE0LBVq1atGDUZZ2gw//+DFpz1o/HPMHJSFmb8AwB03jUaAAQAAA==";

    private static final class Captured implements ExtractorOutput {
        int type = C.TRACK_TYPE_UNKNOWN;
        int samples;
        Format format;
        @Override public TrackOutput track(int id, int type) {
            if (this.type == C.TRACK_TYPE_UNKNOWN) this.type = type;
            return new ForwardingTrackOutput(new DiscardingTrackOutput()) {
                @Override public void format(Format value) { format = value; }
                @Override public void sampleMetadata(long time, int flags, int size, int offset, CryptoData crypto) {
                    samples++;
                }
            };
        }
        @Override public void endTracks() {}
        @Override public void seekMap(SeekMap map) {}
    }

    private static Captured initialize(TsPayloadReader reader) {
        Captured output = new Captured();
        reader.init(new TimestampAdjuster(0), output, new TsPayloadReader.TrackIdGenerator(1, 1));
        return output;
    }

    private static void hdmvAudio() throws Exception {
        TsPayloadReader.EsInfo info = new TsPayloadReader.EsInfo(-1, "jpn", TsPayloadReader.EsInfo.AUDIO_TYPE_UNDEFINED,
                Collections.emptyList(), new byte[0]);
        DiscPlayback.DiscPayloadReaders factory = new DiscPlayback.DiscPayloadReaders();
        for (int type : new int[]{0x80, 0x83, 0xA2}) {
            if (factory.createPayloadReader(type, info) != null) throw new AssertionError("unsupported HDMV type " + type);
        }
        for (int type : new int[]{0x82, 0x85, 0x86, 0x84, 0xA1}) {
            boolean dolby = type == 0x84 || type == 0xA1;
            TsPayloadReader reader = factory.createPayloadReader(type, info);
            Captured output = initialize(reader);
            ByteArrayOutputStream pes = new ByteArrayOutputStream();
            pes.write(new byte[]{0,0,1,(byte)0xbd,0,0,(byte)0x84,(byte)0x80,5,0x21,0,1,0,1});
            byte[] compressed = Base64.decode(dolby ? E_AC3 : DTS, Base64.DEFAULT);
            try (GZIPInputStream audio = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
                byte[] buffer = new byte[256];
                for (int n; (n = audio.read(buffer)) >= 0;) pes.write(buffer, 0, n);
            }
            byte[] packet = pes.toByteArray();
            packet[4] = (byte)((packet.length - 6) >>> 8);
            packet[5] = (byte)(packet.length - 6);
            for (int at = 0; at < packet.length; at += 37) {
                byte[] piece = Arrays.copyOfRange(packet, at, Math.min(at + 37, packet.length));
                reader.consume(new ParsableByteArray(piece), at == 0 ? TsPayloadReader.FLAG_PAYLOAD_UNIT_START_INDICATOR : 0);
            }
            String expected = dolby ? MimeTypes.AUDIO_E_AC3 : MimeTypes.AUDIO_DTS;
            if (output.type != C.TRACK_TYPE_AUDIO || output.samples == 0 || output.format == null
                    || !expected.equals(output.format.sampleMimeType) || output.format.sampleRate != 48000
                    || !("ja".equals(output.format.language) || "jpn".equals(output.format.language))) {
                throw new AssertionError("HDMV audio reader/PMT language for " + type + ": " + output.format);
            }
        }
        DefaultTsPayloadReaderFactory broadcast = new DefaultTsPayloadReaderFactory();
        if (initialize(broadcast.createPayloadReader(0x80, info)).type != C.TRACK_TYPE_VIDEO
                || initialize(broadcast.createPayloadReader(0x86, info)).type != C.TRACK_TYPE_METADATA) {
            throw new AssertionError("non-disc TS retains DCII video and SCTE-35 readers");
        }
        System.out.println("PASS HDMV DTS and DD+ sample extraction, PMT language, and broadcast TS separation");
    }

    static void run(String cache) throws Exception {
        hdmvAudio();
        File folder = new File(cache);
        folder.mkdirs();
        File image = File.createTempFile("disc-map", ".iso", folder);
        try {
            byte[] expected = new byte[188 * 801];
            byte[] raw = new byte[192 * 801];
            for (int i = 0; i < expected.length; i++) {
                expected[i] = (byte)(i * 37 + i / 188);
                raw[i / 188 * 192 + 4 + i % 188] = expected[i];
            }
            int split = 192 * 301 + 11;
            try (RandomAccessFile f = new RandomAccessFile(image, "rw")) {
                f.seek(128);
                f.write(raw, 0, split);
                f.seek(split + 32768);
                f.write(raw, split, raw.length - split);
            }
            JSONArray ranges = new JSONArray().put(128).put(split).put(split + 32768).put(raw.length - split);
            JSONObject track = new JSONObject().put("id", "disc").put("uri", Uri.fromFile(image).toString())
                    .put("resourceSize", image.length()).put("size", raw.length).put("ranges", ranges).put("packet", 192);
            DiscTransportSource source = new DiscTransportSource(null, "local", track);
            for (int start : new int[]{0, 5, 188 * 301 + 6, 188 * 512 - 1, expected.length}) {
                int length = expected.length - start;
                long available = source.open(new DataSpec.Builder().setUri("luma-disc://feature/test").setPosition(start).build());
                try {
                    if (available != length) throw new AssertionError("logical stream length");
                    byte[] result = new byte[length];
                    int n = 0;
                    while (n < length) {
                        int read = source.read(result, n, Math.min(1027, length - n));
                        if (read <= 0) throw new AssertionError("early end of clip");
                        n += read;
                    }
                    if (!Arrays.equals(result, Arrays.copyOfRange(expected, start, expected.length))
                            || source.read(new byte[1], 0, 1) != -1) throw new AssertionError("clip mapping at " + start);
                } finally { source.close(); }
            }
            System.out.println("PASS seekable 192-to-188 transport across fragmented disc extents");
        } finally { image.delete(); }
    }
}

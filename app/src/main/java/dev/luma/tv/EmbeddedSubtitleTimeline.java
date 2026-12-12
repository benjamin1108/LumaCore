package dev.luma.tv;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.ForwardingExtractor;
import androidx.media3.extractor.ForwardingExtractorOutput;
import androidx.media3.extractor.ForwardingTrackOutput;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.text.CueDecoder;
import androidx.media3.extractor.text.CuesWithTiming;
import androidx.media3.extractor.text.SubtitleParser;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Observe demuxed subtitle samples, even if the text renderer is disabled.
 * Never seek, open another video stream, select a track or retain dialogue. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class EmbeddedSubtitleTimeline implements ExtractorsFactory {
    private final DefaultExtractorsFactory delegate = new DefaultExtractorsFactory();
    private final Map<Integer, List<SubtitleTimeline.Point>> tracks = new LinkedHashMap<>();
    private SubtitleTimeline.Reference snapshot;

    synchronized SubtitleTimeline.Reference reference() {
        if (snapshot == null) snapshot = new SubtitleTimeline.Reference(tracks.values());
        return snapshot;
    }

    synchronized boolean sample(int id, long startMs, long endMs) {
        List<SubtitleTimeline.Point> points = tracks.get(id);
        if (points == null) {
            if (tracks.size() >= 64) return true;
            points = new ArrayList<>();
            tracks.put(id, points);
        }
        int previous = points.size();
        if (previous >= SubtitleTimeline.ANCHORS) return true;
        SubtitleTimeline.add(points, startMs, endMs);
        // A faster language can reach eight lines before other tracks finish
        // their first sentence. Each track has its own budget.
        if (points.size() != previous) snapshot = null;
        return points.size() >= SubtitleTimeline.ANCHORS;
    }

    @Override public Extractor[] createExtractors() {
        return createExtractors(Uri.EMPTY, Collections.emptyMap());
    }

    @Override public Extractor[] createExtractors(Uri uri, Map<String, List<String>> headers) {
        Extractor[] result = delegate.createExtractors(uri, headers);
        for (int i = 0; i < result.length; i++) result[i] = observe(result[i], 0, 0, Long.MAX_VALUE);
        return result;
    }

    @Override public ExtractorsFactory setSubtitleParserFactory(SubtitleParser.Factory factory) {
        delegate.setSubtitleParserFactory(factory);
        return this;
    }

    @Override public ExtractorsFactory experimentalSetTextTrackTranscodingEnabled(boolean enabled) {
        delegate.setTextTrackTranscodingEnabled(enabled);
        return this;
    }

    @Override public ExtractorsFactory experimentalSetCodecsToParseWithinGopSampleDependencies(int flags) {
        delegate.experimentalSetCodecsToParseWithinGopSampleDependencies(flags);
        return this;
    }

    Extractor observe(Extractor extractor, long baseUs, long inUs, long outUs) {
        return new ForwardingExtractor(extractor) {
            @Override public void init(ExtractorOutput output) {
                super.init(new ForwardingExtractorOutput(output) {
                    @Override public TrackOutput track(int id, int type) {
                        TrackOutput real = super.track(id, type);
                        if (type != C.TRACK_TYPE_TEXT) return real;
                        return new ForwardingTrackOutput(real) {
                            private boolean cues, skip, complete;
                            private byte[] encoded;
                            @Override public void format(Format format) {
                                cues = MimeTypes.APPLICATION_MEDIA3_CUES.equals(format.sampleMimeType);
                                skip = (format.selectionFlags & C.SELECTION_FLAG_FORCED) != 0
                                        || (format.roleFlags & C.ROLE_FLAG_COMMENTARY) != 0;
                                super.format(format);
                            }
                            @Override public void sampleData(ParsableByteArray data, int length, int part) {
                                capture(data, length);
                                super.sampleData(data, length, part);
                            }
                            @Override public void sampleData(ParsableByteArray data, int length) {
                                capture(data, length);
                                super.sampleData(data, length);
                            }
                            private void capture(ParsableByteArray bytes, int length) {
                                if (!skip && cues && !complete
                                        && length > 0 && length <= 8192 && bytes.bytesLeft() >= length) {
                                    encoded = new byte[length];
                                    System.arraycopy(bytes.getData(), bytes.getPosition(), encoded, 0, length);
                                } else encoded = null;
                            }
                            @Override public void sampleMetadata(long timeUs, int flags, int size, int offset, CryptoData crypto) {
                                super.sampleMetadata(timeUs, flags, size, offset, crypto);
                                byte[] data = encoded;
                                encoded = null;
                                if (skip || complete || crypto != null || size <= 0 || timeUs < inUs || timeUs >= outUs) return;
                                long start = (baseUs + timeUs - inUs) / 1000;
                                long end = -1;
                                if (data != null && data.length == size && offset == 0) {
                                    try {
                                        CuesWithTiming packet = new CueDecoder().decode(timeUs, data, 0, size);
                                        if (packet.cues.isEmpty()) return;
                                        if (packet.durationUs > 0) end = start + packet.durationUs / 1000;
                                    } catch (RuntimeException ignored) {
                                        // Formats without a decoded duration still provide presentation times.
                                    }
                                }
                                complete = sample(id, start, end);
                            }
                        };
                    }
                });
            }
        };
    }
}

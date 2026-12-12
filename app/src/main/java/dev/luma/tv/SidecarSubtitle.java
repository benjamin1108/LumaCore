package dev.luma.tv;

import android.net.Uri;
import android.text.Html;
import android.text.TextUtils;
import androidx.media3.common.C;
import androidx.media3.common.text.Cue;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.extractor.text.ssa.SsaParser;
import androidx.media3.extractor.text.webvtt.WebvttParser;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight zero-reload parser and timeline renderer for SRT, WebVTT, and ASS/SSA sidecar
 * subtitles. Supports UTF-8 / UTF-16 / GB18030 auto-detection and real-time sync offset adjustment.
 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class SidecarSubtitle {
    private static final Pattern SRT_TIME = Pattern.compile(
            "(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})\\s*-->\\s*(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})");
    private static final Pattern VTT_SHORT_TIME = Pattern.compile(
            "(\\d{2}):(\\d{2})\\.(\\d{1,3})\\s*-->\\s*(\\d{2}):(\\d{2})\\.(\\d{1,3})");
    private static final Pattern ASS_TIME = Pattern.compile("(\\d+):(\\d{2}):(\\d{2})\\.(\\d{1,3})");
    private static final Pattern ASS_TAG = Pattern.compile("\\{[^}]*\\}");

    static final class Entry implements Comparable<Entry> {
        final long startMs;
        final long endMs;
        final Cue cue;

        Entry(long startMs, long endMs, Cue cue) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.cue = cue;
        }

        Entry(long startMs, long endMs, CharSequence text) {
            this(startMs, endMs, new Cue.Builder().setText(text).build());
        }

        @Override
        public int compareTo(Entry o) {
            int cmp = Long.compare(this.startMs, o.startMs);
            return cmp != 0 ? cmp : Long.compare(this.endMs, o.endMs);
        }
    }

    private final List<Entry> entries;
    private final long[] latestEndThrough;

    private SidecarSubtitle(List<Entry> entries) {
        this.entries = entries;
        latestEndThrough = new long[entries.size()];
        long latest = 0L;
        for (int i = 0; i < entries.size(); i++) {
            latest = Math.max(latest, entries.get(i).endMs);
            latestEndThrough[i] = latest;
        }
    }

    static SidecarSubtitle loadFromFileUri(String uriString) throws IOException {
        Uri uri = Uri.parse(uriString);
        if (!"file".equalsIgnoreCase(uri.getScheme()) || uri.getPath() == null) {
            throw new IOException("不支持的本地字幕路径。");
        }
        File file = new File(uri.getPath());
        long len = file.length();
        if (len <= 0 || len > 8 * 1024 * 1024) {
            throw new IOException("字幕文件为空或体积超出限制。");
        }
        byte[] bytes = new byte[(int) len];
        try (FileInputStream in = new FileInputStream(file)) {
            int off = 0;
            while (off < bytes.length) {
                int r = in.read(bytes, off, bytes.length - off);
                if (r < 0) break;
                off += r;
            }
        }
        return parse(decodeSmart(bytes));
    }

    private static String decodeSmart(byte[] b) {
        if (b.length >= 2
                && ((b[0] == (byte) 0xff && b[1] == (byte) 0xfe)
                        || (b[0] == (byte) 0xfe && b[1] == (byte) 0xff))) {
            return new String(b, StandardCharsets.UTF_16);
        }
        int start = (b.length >= 3 && b[0] == (byte) 0xef && b[1] == (byte) 0xbb && b[2] == (byte) 0xbf) ? 3 : 0;
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .decode(ByteBuffer.wrap(b, start, b.length - start))
                    .toString();
        } catch (CharacterCodingException e) {
            try {
                return new String(b, Charset.forName("GB18030"));
            } catch (Exception ignored) {
                return new String(b, StandardCharsets.UTF_8);
            }
        }
    }

    static SidecarSubtitle parse(String raw) {
        if (raw == null || raw.isEmpty()) return new SidecarSubtitle(Collections.emptyList());
        String text = raw.charAt(0) == '\uFEFF' ? raw.substring(1) : raw;
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        List<Entry> list;
        if (text.contains("[Events]") && text.contains("Dialogue:")) {
            // Media3 1.8 looks ahead for the next section before processing the current
            // line. A blank separator preserves the last PlayRes/Style in compact ASS files.
            list = parseTimedCues(new SsaParser(), text.replace("\n[", "\n\n["));
            if (list.isEmpty()) list = parseAss(text);
        } else if (text.startsWith("WEBVTT")) {
            list = parseTimedCues(new WebvttParser(), text);
            if (list.isEmpty()) list = parseSrtOrVtt(text);
        } else {
            list = parseSrtOrVtt(text);
            // Sorting would erase the clock restart between two concatenated translations.
            list = BilingualSrt.synchronize(list);
        }
        Collections.sort(list);
        // Stereo tracks may position the same dialogue once per eye. Keep one readable
        // copy per interval, retaining the timing and emphasis of the original cue.
        List<Entry> distinct = new ArrayList<>(list.size());
        HashMap<String, Integer> seenText = new HashMap<>();
        Entry previous = null;
        for (Entry entry : list) {
            if (previous == null || entry.startMs != previous.startMs || entry.endMs != previous.endMs) {
                seenText.clear();
            }
            String words = entry.cue.text.toString();
            Integer found = seenText.get(words);
            if (found == null) {
                seenText.put(words, distinct.size());
                distinct.add(entry);
            } else {
                Entry first = distinct.get(found);
                if (first.cue.position != entry.cue.position || first.cue.line != entry.cue.line) {
                    // An SBS pair shares one centered text plane on a conventional TV.
                    Cue centered = first.cue.buildUpon().setPosition(Cue.DIMEN_UNSET)
                            .setLine(Cue.DIMEN_UNSET, Cue.TYPE_UNSET).setTextAlignment(null).build();
                    distinct.set(found, new Entry(first.startMs, first.endMs, centered));
                }
            }
            previous = entry;
        }
        return new SidecarSubtitle(distinct);
    }

    private static List<Entry> parseTimedCues(SubtitleParser parser, String text) {
        List<Entry> entries = new ArrayList<>();
        try {
            parser.parse(text.getBytes(StandardCharsets.UTF_8), SubtitleParser.OutputOptions.allCues(), sample -> {
                if (sample.startTimeUs == C.TIME_UNSET || sample.durationUs <= 0) return;
                for (Cue cue : sample.cues) {
                    if (!TextUtils.isEmpty(cue.text)) {
                        entries.add(new Entry(sample.startTimeUs / 1000, sample.endTimeUs / 1000, cue));
                    }
                }
            });
        } catch (RuntimeException malformed) {
            entries.clear();
        }
        return entries;
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    List<SubtitleTimeline.Point> timeline() {
        List<SubtitleTimeline.Point> points = new ArrayList<>();
        for (Entry entry : entries) SubtitleTimeline.add(points, entry.startMs, entry.endMs);
        return points;
    }

    List<Cue> cuesAt(long positionMs) {
        return cuesAt(positionMs, 0L);
    }

    /**
     * Evaluates active cues with real-time {@code offsetMs} adjustment:
     * positive offset delays subtitles (appear later); negative offset advances subtitles (appear earlier).
     */
    List<Cue> cuesAt(long positionMs, long offsetMs) {
        long shifted = positionMs - offsetMs;
        if (entries.isEmpty() || shifted < 0) return Collections.emptyList();
        int lo = 0, hi = entries.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (entries.get(mid).startMs <= shifted) lo = mid + 1;
            else hi = mid;
        }
        List<Cue> active = null;
        for (int i = lo - 1; i >= 0 && latestEndThrough[i] > shifted; i--) {
            Entry e = entries.get(i);
            if (shifted >= e.startMs && shifted < e.endMs) {
                if (active == null) active = new ArrayList<>(2);
                active.add(e.cue);
            }
        }
        if (active == null) return Collections.emptyList();
        Collections.reverse(active);
        return active;
    }

    private static List<Entry> parseSrtOrVtt(String text) {
        List<Entry> out = new ArrayList<>();
        String[] lines = text.split("\n");
        int i = 0;
        while (i < lines.length) {
            String line = lines[i].trim();
            Matcher m = SRT_TIME.matcher(line);
            long start = -1, end = -1;
            if (m.find()) {
                start = toMs(m.group(1), m.group(2), m.group(3), m.group(4));
                end = toMs(m.group(5), m.group(6), m.group(7), m.group(8));
            } else {
                Matcher s = VTT_SHORT_TIME.matcher(line);
                if (s.find()) {
                    start = toMs("0", s.group(1), s.group(2), s.group(3));
                    end = toMs("0", s.group(4), s.group(5), s.group(6));
                }
            }
            if (start >= 0 && end > start) {
                i++;
                StringBuilder body = new StringBuilder();
                while (i < lines.length && !lines[i].trim().isEmpty()) {
                    if (body.length() > 0) body.append('\n');
                    body.append(lines[i].trim());
                    i++;
                }
                CharSequence cleaned = cleanSrt(body.toString());
                if (cleaned.length() > 0) out.add(new Entry(start, end, cleaned));
            } else {
                i++;
            }
        }
        return out;
    }

    private static List<Entry> parseAss(String text) {
        List<Entry> out = new ArrayList<>();
        String[] lines = text.split("\n");
        int startIdx = 1, endIdx = 2, textIdx = 9;
        boolean inEvents = false;
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.equalsIgnoreCase("[Events]")) {
                inEvents = true;
                continue;
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                inEvents = false;
                continue;
            }
            if (!inEvents) continue;
            if (line.startsWith("Format:")) {
                String[] cols = line.substring(7).split(",");
                for (int c = 0; c < cols.length; c++) {
                    String col = cols[c].trim().toLowerCase();
                    if ("start".equals(col)) startIdx = c;
                    else if ("end".equals(col)) endIdx = c;
                    else if ("text".equals(col)) textIdx = c;
                }
            } else if (line.startsWith("Dialogue:")) {
                String rest = line.substring(9).trim();
                String[] parts = rest.split(",", textIdx + 1);
                if (parts.length <= Math.max(textIdx, Math.max(startIdx, endIdx))) continue;
                long start = parseAssTime(parts[startIdx].trim());
                long end = parseAssTime(parts[endIdx].trim());
                if (start >= 0 && end > start) {
                    String cleaned = cleanAss(parts[textIdx]);
                    if (!cleaned.isEmpty()) out.add(new Entry(start, end, cleaned));
                }
            }
        }
        return out;
    }

    private static long toMs(String h, String m, String s, String frac) {
        long hours = Long.parseLong(h);
        long mins = Long.parseLong(m);
        long secs = Long.parseLong(s);
        String padded = (frac + "000").substring(0, 3);
        long ms = Long.parseLong(padded);
        return ((hours * 3600L + mins * 60L + secs) * 1000L) + ms;
    }

    private static long parseAssTime(String value) {
        Matcher m = ASS_TIME.matcher(value);
        if (!m.find()) return -1;
        long hours = Long.parseLong(m.group(1));
        long mins = Long.parseLong(m.group(2));
        long secs = Long.parseLong(m.group(3));
        String frac = m.group(4);
        long ms = frac.length() == 2 ? Long.parseLong(frac) * 10L
                : Long.parseLong((frac + "000").substring(0, 3));
        return ((hours * 3600L + mins * 60L + secs) * 1000L) + ms;
    }

    @SuppressWarnings("deprecation")
    private static CharSequence cleanSrt(String s) {
        String cleaned = ASS_TAG.matcher(s).replaceAll("").trim();
        if (cleaned.indexOf('<') < 0 && cleaned.indexOf('&') < 0) return cleaned;
        return Html.fromHtml(cleaned.replace("\n", "<br>"));
    }

    private static String cleanAss(String s) {
        String out = ASS_TAG.matcher(s).replaceAll("");
        out = out.replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ");
        return out.trim();
    }
}

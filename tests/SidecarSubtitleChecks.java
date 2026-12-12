package dev.luma.tv;

import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.LineHeightSpan;
import android.text.style.LocaleSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import androidx.media3.common.text.Cue;
import dev.luma.tv.ui.LumaTheme;
import java.util.Arrays;
import java.util.List;

final class SidecarSubtitleChecks {
    static void run() {
        checkTimelines();
        checkLayout();
        String fixture = "1\n00:00:01,000 --> 00:00:02,000\n{\\pos(98,255)}第一行\n\n"
                + "2\n00:00:01,000 --> 00:00:02,000\nSecond line\n\n"
                + "3\n00:00:01,000 --> 00:00:02,000\n{\\pos(286,255)}第一行\n\n"
                + "4\n00:00:03,000 --> 00:00:04,000\n第一行\n";
        SidecarSubtitle subtitles = SidecarSubtitle.parse(fixture);
        List<Cue> bilingual = subtitles.cuesAt(1500);
        if (bilingual.size() != 2 || !"第一行".contentEquals(bilingual.get(0).text)
                || !"Second line".contentEquals(bilingual.get(1).text)) {
            throw new AssertionError("Expected one copy of each simultaneous line in source order");
        }
        List<Cue> later = subtitles.cuesAt(3500);
        if (later.size() != 1 || !"第一行".contentEquals(later.get(0).text)) {
            throw new AssertionError("A repeated line at a later time must remain visible");
        }
        System.out.println("PASS stereo subtitle duplicate removal and bilingual dialogue");
        checkBilingualRendering();
    }

    private static void checkLayout() {
        check(Math.round(CinemaPrefs.subtitleInset(0, CinemaPrefs.DEFAULT_GAP) * 1080) == 9
                && CinemaPrefs.subtitleInset(0, 0) == 0f
                && CinemaPrefs.subtitleInset(0, 1) < CinemaPrefs.subtitleInset(0, 2),
                "bottom captions can touch the bottom of the viewport with fine steps");
        check(CinemaPrefs.subtitleInset(1, 0) == 0.14f && CinemaPrefs.subtitleInset(2, 0) == 0.76f,
                "fine adjustments do not override other presets");
        check(CinemaPrefs.subtitleBackground(10) == 0 && CinemaPrefs.subtitleBackground(5) == 0x80000000
                && CinemaPrefs.subtitleBackground(0) == 0xff000000
                && !CinemaPrefs.SubtitleStyle.TRANSPARENCY.isCustom(10)
                && !CinemaPrefs.SubtitleStyle.POSITION.isCustom(2), "transparent, translucent and opaque subtitle backgrounds");
        Bitmap bitmap = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888);
        Cue lower = new Cue.Builder().setBitmap(bitmap).setLine(0.8f, Cue.LINE_TYPE_FRACTION)
                .setLineAnchor(Cue.ANCHOR_TYPE_START).setBitmapHeight(0.05f).build();
        Cue upper = lower.buildUpon().setLine(0.15f, Cue.LINE_TYPE_FRACTION).build();
        List<Cue> moved = BilingualSubtitles.placeBitmaps(Arrays.asList(upper, lower), 0.008f);
        check(moved.get(0) == upper && Math.abs(moved.get(1).line + 0.05f - 0.992f) < 0.0001f,
                "move bottom bitmap dialogue without moving a positioned sign");
        System.out.println("PASS subtitle margins, transparency and bitmap placement");
    }

    private static void checkTimelines() {
        long[] times = {5100, 7800, 13600, 15800, 21900, 24900, 33000, 42100, 55100};
        EmbeddedSubtitleTimeline timeline = new EmbeddedSubtitleTimeline();
        timeline.sample(4, 1100, 2100);
        java.util.List<SubtitleTimeline.Point> exact = new java.util.ArrayList<>();
        java.util.List<SubtitleTimeline.Point> delayed = new java.util.ArrayList<>();
        java.util.List<SubtitleTimeline.Point> early = new java.util.ArrayList<>();
        SubtitleTimeline.add(delayed, 900, 2900);
        for (int i = 0; i < times.length; i++) {
            long t = times[i];
            timeline.sample(1, t, t + 1600);
            timeline.sample(1, t, t + 1600);
            SubtitleTimeline.add(exact, t + 36, t + 1620);
            if (i != 3) SubtitleTimeline.add(delayed, t + 2200 + (i % 2 * 20), t + 3800);
            SubtitleTimeline.add(early, t - 3500, t - 1900);
        }
        java.util.List<SubtitleTimeline.Point> first = timeline.anchors();
        check(first.size() == 8 && first.get(0).start == times[0], "separate streams and ignore duplicate cue positions");
        SubtitleTimeline.Match clear = SubtitleTimeline.match(first, exact);
        SubtitleTimeline.Match lag = SubtitleTimeline.match(first, delayed);
        SubtitleTimeline.Match lead = SubtitleTimeline.match(first, early);
        check(clear.exact() && clear.count == 8 && clear.compare(lag) < 0 && clear.compare(lead) < 0,
                "prefer aligned dialogue over translated alternatives");
        check(lag.count == 7 && Math.abs(lag.shift + 2200) <= 20, "skip credits and missing line, correct late captions");
        check(lead.count == 8 && lead.shift == 3500, "delay captions that run early");
        check(SubtitleTimeline.match(java.util.Collections.emptyList(), early).count == 0
                && SubtitleTimeline.match(first.subList(0, 2), early).count == 0,
                "no embedded timeline or insufficient evidence leaves online timings alone");
        SidecarSubtitle translated = SidecarSubtitle.parse(
                "1\n00:00:08,100 --> 00:00:09,700\nA\n\n2\n00:00:10,800 --> 00:00:12,400\nB\n\n"
                + "3\n00:00:16,600 --> 00:00:18,200\nC\n\n4\n00:00:18,800 --> 00:00:20,400\nD\n");
        SubtitleTimeline.Match adjust = SubtitleTimeline.match(first.subList(0, 4), translated.timeline());
        check(adjust.shift == -3000 && translated.cuesAt(5200, adjust.shift).size() == 1
                && translated.cuesAt(5200, 0).isEmpty(), "correct direction at playback without mutating file times");
        check(SubtitleTimeline.match(first, Arrays.asList(new SubtitleTimeline.Point(5100, 5500),
                new SubtitleTimeline.Point(8000, 13000), new SubtitleTimeline.Point(15800, 25000),
                new SubtitleTimeline.Point(36000, 36500))).count == 0, "unrelated cut never gets a speculative offset");
        System.out.println("PASS embedded subtitle anchors, online ranking, signed offset and fallback");
    }

    private static void checkBilingualRendering() {
        String srt = "1\n00:00:01,000 --> 00:00:05,000\n<i>支持 AC/DC 和 Apple TV</i>\nA brand name.\n\n"
                + "2\n00:00:06,000 --> 00:00:08,000\n你好 / Hello!\nEnglish | 中文";
        SidecarSubtitle srtDeck = SidecarSubtitle.parse(srt);
        CharSequence original = srtDeck.cuesAt(2000).get(0).text;
        for (LumaTheme.Kind kind : LumaTheme.Kind.values()) {
            Spanned styled = (Spanned) BilingualSubtitles.themeDefaults(kind).style(original);
            check("支持 AC/DC 和 Apple TV\nA brand name.".contentEquals(styled), "mixed-script brand protection");
            int latin = styled.toString().indexOf("A brand");
            check(color(styled, 0) != color(styled, latin), "distinct language colors in " + kind);
            check(color(styled, 0) != -1 && color(styled, latin) != -1, "no pure white in " + kind);
            check(scale(styled, 0) == 1f && scale(styled, latin) == 0.70f, "70% default English size");
            check("sans-serif-medium".equals(styled.getSpans(0, 1, TypefaceSpan.class)[0].getFamily())
                    && "sans-serif".equals(styled.getSpans(latin, latin + 1, TypefaceSpan.class)[0].getFamily()),
                    "medium Chinese and regular English typefaces");
            check(java.util.Locale.SIMPLIFIED_CHINESE.equals(styled.getSpans(0, 1, LocaleSpan.class)[0].getLocale()),
                    "Chinese glyph locale");
            check(styled.getSpans(0, 1, LineHeightSpan.class).length > 0, "space between translations");
            check(styled.getSpans(0, 1, StyleSpan.class).length == 1, "SRT italic survives styling");
        }
        BilingualSubtitles obsidian = BilingualSubtitles.themeDefaults(LumaTheme.Kind.OBSIDIAN);
        BilingualSubtitles aurora = BilingualSubtitles.themeDefaults(LumaTheme.Kind.AURORA);
        CharSequence split = obsidian.style(srtDeck.cuesAt(6500).get(0).text);
        check("你好\nHello!\nEnglish\n中文".contentEquals(split), "both inline translation directions");
        check("English / English".contentEquals(aurora.style("English / English")),
                "monolingual separators remain text");
        for (float chosen : new float[] {0.60f, 0.90f}) {
            Spanned custom = (Spanned)new BilingualSubtitles(0xfffed092, 0xffaaccef, chosen).style(original);
            int english = custom.toString().indexOf("A brand");
            check(color(custom, 0) == 0xfffed092 && color(custom, english) == 0xffaaccef
                    && scale(custom, english) == chosen, "independent user colors and selected English ratio");
        }
        SpannableString boldLatin = new SpannableString("An important word");
        boldLatin.setSpan(new StyleSpan(Typeface.BOLD_ITALIC), 0, boldLatin.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        boldLatin.setSpan(new StyleSpan(Typeface.BOLD), 3, 12, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        Spanned emphasis = (Spanned)obsidian.style(boldLatin);
        int firstStyle = 0, wordStyle = 0;
        for (StyleSpan s : emphasis.getSpans(0, 1, StyleSpan.class)) firstStyle |= s.getStyle();
        for (StyleSpan s : emphasis.getSpans(3, 4, StyleSpan.class)) wordStyle |= s.getStyle();
        check(firstStyle == Typeface.ITALIC && wordStyle == Typeface.BOLD_ITALIC,
                "blanket English bold softened, local bold and italics preserved");

        String ass = "[Script Info]\nPlayResX: 1920\nPlayResY: 1080\n[V4+ Styles]\n"
                + "Format: Name, Fontsize, PrimaryColour, Bold, Italic, Alignment\n"
                + "Style: Default,48,&H00FFFFFF,-1,0,2\n"
                + "[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
                + "Dialogue: 0,0:00:01.00,0:00:04.00,Default,,0,0,0,,{\\pos(480,270)}第一行\\NFirst line\n"
                + "Dialogue: 0,0:00:01.00,0:00:04.00,Default,,0,0,0,,{\\pos(480,270)}Second line\n";
        List<Cue> simultaneous = SidecarSubtitle.parse(ass).cuesAt(2000);
        check(simultaneous.size() == 2 && BilingualSubtitles.needsCueLayout(simultaneous), "positioned ASS cues");
        List<Cue> display = BilingualSubtitles.themeDefaults(LumaTheme.Kind.MONOLITH).styledCues(simultaneous);
        check(display.size() == 1, "concurrent translations at the same anchor are stacked");
        Cue merged = display.get(0);
        check("第一行\nFirst line\nSecond line".contentEquals(merged.text), "ASS hard break and simultaneous Dialogue");
        check(Math.abs(merged.position - 0.25f) < 0.0001f && Math.abs(merged.line - 0.25f) < 0.0001f,
                "ASS authored placement");
        StyleSpan[] bold = ((Spanned)merged.text).getSpans(0, 1, StyleSpan.class);
        check(bold.length > 0 && (bold[0].getStyle() & Typeface.BOLD) != 0, "ASS style retains bold");

        String vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:03.000 line:20% position:30%\n"
                + "<i>中文</i>\nEnglish";
        Cue vttCue = aurora.styledCues(SidecarSubtitle.parse(vtt).cuesAt(2000)).get(0);
        check(Math.abs(vttCue.line - 0.2f) < 0.0001f && Math.abs(vttCue.position - 0.3f) < 0.0001f,
                "WebVTT placement");
        check(((Spanned)vttCue.text).getSpans(0, 1, StyleSpan.class).length == 1, "WebVTT italics");

        SpannableString embedded = new SpannableString("中文\nEnglish");
        embedded.setSpan(new AbsoluteSizeSpan(88), 0, embedded.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        embedded.setSpan(new ForegroundColorSpan(-1), 0, embedded.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        Cue text = new Cue.Builder().setText(embedded).setLine(0.4f, Cue.LINE_TYPE_FRACTION)
                .setTextSize(80, Cue.TEXT_SIZE_TYPE_ABSOLUTE).build();
        Cue graphic = new Cue.Builder().setBitmap(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)).build();
        List<Cue> embeddedOutput = aurora.styledCues(Arrays.asList(text, graphic));
        Cue out = embeddedOutput.get(0);
        check(out.textSize == Cue.DIMEN_UNSET && out.line == text.line, "embedded size adjustable and position retained");
        check(((Spanned)out.text).getSpans(0, out.text.length(), AbsoluteSizeSpan.class).length == 0,
                "embedded absolute source size cannot mask the viewer setting");
        check(color((Spanned)out.text, 0) != color((Spanned)out.text, 3) && scale((Spanned)out.text, 3) < 1f,
                "embedded text language treatment");
        check(embeddedOutput.get(1) == graphic, "bitmap subtitle pixels and placement remain untouched");
        graphic.bitmap.recycle();
        System.out.println("PASS bilingual SRT, inline translations, ASS timing/styles/placement, WebVTT, embedded text and bitmap");
    }

    private static int color(Spanned s, int at) {
        ForegroundColorSpan[] spans = s.getSpans(at, at + 1, ForegroundColorSpan.class);
        check(spans.length == 1, "one user foreground per character");
        return spans[0].getForegroundColor();
    }

    private static float scale(Spanned s, int at) {
        RelativeSizeSpan[] spans = s.getSpans(at, at + 1, RelativeSizeSpan.class);
        return spans.length == 0 ? 1f : spans[0].getSizeChange();
    }

    private static void check(boolean valid, String scenario) {
        if (!valid) throw new AssertionError(scenario);
    }
}

package dev.luma.tv;

import android.content.Context;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class BilingualSubtitles {
    enum Script { HAN, LATIN, OTHER }
    private static final Pattern SEPARATOR = Pattern.compile("[ \\t　]+[/／][ \\t　]+|[ \\t　]*[|｜][ \\t　]*");
    final int primaryColor;
    final int englishColor;
    final float englishScale;

    BilingualSubtitles(int primaryColor, int englishColor, float englishScale) {
        this.primaryColor = primaryColor;
        this.englishColor = englishColor;
        this.englishScale = englishScale;
    }

    static BilingualSubtitles themeDefaults(LumaTheme.Kind theme) {
        switch (theme) {
            case MONOLITH: return new BilingualSubtitles(0xFFF2E7D1, 0xFFE6BC98, 0.70f);
            case AURORA: return new BilingualSubtitles(0xFFB4F2E6, 0xFFDDCEF7, 0.70f);
            default: return new BilingualSubtitles(0xFFF2E7C7, 0xFFBCD2E8, 0.70f);
        }
    }

    static BilingualSubtitles fromPrefs(Context context, LumaTheme.Kind theme) {
        BilingualSubtitles defaults = themeDefaults(theme);
        return new BilingualSubtitles(CinemaPrefs.subtitleChineseColor(context, defaults.primaryColor),
                CinemaPrefs.subtitleEnglishColor(context, defaults.englishColor), CinemaPrefs.subtitleEnglishScaleRatio(context));
    }

    CharSequence style(CharSequence source) {
        SpannableStringBuilder text = new SpannableStringBuilder(source);
        // The viewer controls size and color. Other spans, including emphasis, stay intact.
        for (ForegroundColorSpan span : text.getSpans(0, text.length(), ForegroundColorSpan.class)) text.removeSpan(span);
        for (AbsoluteSizeSpan span : text.getSpans(0, text.length(), AbsoluteSizeSpan.class)) text.removeSpan(span);
        for (RelativeSizeSpan span : text.getSpans(0, text.length(), RelativeSizeSpan.class)) text.removeSpan(span);
        for (TypefaceSpan span : text.getSpans(0, text.length(), TypefaceSpan.class)) text.removeSpan(span);
        splitTranslations(text);
        String words = text.toString();
        for (int start = 0; start < words.length();) {
            int end = words.indexOf('\n', start);
            if (end < 0) end = words.length();
            if (end > start) {
                // Treat a Chinese sentence containing a Latin brand or name as one Chinese line.
                Script script = script(words, start, end, false);
                boolean latin = script == Script.LATIN;
                text.setSpan(new ForegroundColorSpan(latin ? englishColor : primaryColor),
                        start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (latin) {
                    softenFullLineBold(text, start, end);
                    text.setSpan(new RelativeSizeSpan(englishScale), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                text.setSpan(new TypefaceSpan(script == Script.HAN ? "sans-serif-medium" : "sans-serif"),
                        start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (script == Script.HAN) {
                    text.setSpan(new LocaleSpan(Locale.SIMPLIFIED_CHINESE), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                if (end < words.length()) {
                    // Relative leading follows the chosen TV font size on the canvas and TextView.
                    text.setSpan(new SubtitleLeading(), start, end + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
            start = end + 1;
        }
        return text;
    }

    private static final class SubtitleLeading implements LineHeightSpan {
        @Override public void chooseHeight(CharSequence text, int start, int end, int spanStartV,
                int v, Paint.FontMetricsInt fm) {
            fm.descent += Math.max(1, Math.round((fm.descent - fm.ascent) * 0.08f));
            fm.bottom = Math.max(fm.bottom, fm.descent);
        }
    }

    private static void softenFullLineBold(SpannableStringBuilder text, int start, int end) {
        for (StyleSpan span : text.getSpans(start, end, StyleSpan.class)) {
            int style = span.getStyle();
            int from = text.getSpanStart(span), to = text.getSpanEnd(span);
            if ((style & Typeface.BOLD) == 0 || from > start || to < end) continue;
            // Many ASS releases set bold on the entire track. Use regular Latin text for that
            // default while keeping italics, word-level emphasis and the adjacent Chinese line.
            text.removeSpan(span);
            if (from < start) text.setSpan(new StyleSpan(style), from, start, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if ((style & Typeface.ITALIC) != 0) {
                text.setSpan(new StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (end < to) text.setSpan(new StyleSpan(style), end, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private static void splitTranslations(SpannableStringBuilder text) {
        String words = text.toString();
        Matcher separator = SEPARATOR.matcher(words);
        // Edit from the end so offsets in the original string and its emphasis spans remain valid.
        for (int end = words.length(); end > 0;) {
            int start = words.lastIndexOf('\n', end - 1) + 1;
            separator.region(start, end);
            if (separator.find()) {
                int left = separator.start(), right = separator.end();
                if (!separator.find()) {
                    Script a = script(words, start, left, true);
                    Script b = script(words, right, end, true);
                    if ((a == Script.HAN && b == Script.LATIN) || (a == Script.LATIN && b == Script.HAN)) {
                        text.replace(left, right, "\n");
                    }
                }
            }
            end = start - 1;
        }
    }

    static Script script(CharSequence line) {
        return script(line.toString(), 0, line.length(), true);
    }

    private static Script script(String text, int start, int end, boolean requireMajority) {
        int han = 0, latinWords = 0;
        boolean lastLatin = false, otherLetters = false;
        for (int i = start; i < end;) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            boolean latin = false;
            if (Character.isLetter(cp)) {
                if ((cp >= 0x3400 && cp <= 0x9fff) || (cp >= 0xf900 && cp <= 0xfaff)
                        || (cp >= 0x20000 && cp <= 0x323af)) {
                    han++;
                } else {
                    Character.UnicodeBlock block = Character.UnicodeBlock.of(cp);
                    latin = block == Character.UnicodeBlock.BASIC_LATIN
                            || block == Character.UnicodeBlock.LATIN_1_SUPPLEMENT
                            || block == Character.UnicodeBlock.LATIN_EXTENDED_A
                            || block == Character.UnicodeBlock.LATIN_EXTENDED_B
                            || block == Character.UnicodeBlock.LATIN_EXTENDED_ADDITIONAL;
                    if (!latin) otherLetters = true;
                }
            }
            if (latin && !lastLatin) latinWords++;
            lastLatin = latin;
        }
        if (han > 0 && (!requireMajority || (!otherLetters && han >= latinWords))) return Script.HAN;
        return han == 0 && latinWords > 0 && !otherLetters ? Script.LATIN : Script.OTHER;
    }

    static CharSequence joined(List<Cue> cues) {
        SpannableStringBuilder text = new SpannableStringBuilder();
        for (Cue cue : cues) {
            if (cue.text == null || cue.text.length() == 0) continue;
            if (text.length() > 0) text.append('\n');
            text.append(cue.text);
        }
        return text;
    }

    List<Cue> styledCues(List<Cue> cues) {
        // Embedded and ASS tracks can send the translations as concurrent cues at the same anchor.
        // Keep distinct anchors separate, but stack coincident text so that the lines cannot cover each other.
        List<Cue> result = new ArrayList<>(cues.size());
        for (Cue cue : cues) {
            if (cue.text == null) {
                result.add(cue);
                continue;
            }
            int same = -1;
            for (int i = 0; i < result.size(); i++) {
                if (samePlacement(result.get(i), cue)) {
                    same = i;
                    break;
                }
            }
            if (same >= 0) {
                Cue first = result.get(same);
                CharSequence lines = new SpannableStringBuilder(first.text).append('\n').append(cue.text);
                result.set(same, first.buildUpon().setText(lines).build());
            } else {
                result.add(cue);
            }
        }
        for (int i = 0; i < result.size(); i++) {
            Cue cue = result.get(i);
            if (cue.text != null) result.set(i, cue.buildUpon().setText(style(cue.text))
                    .setTextSize(Cue.DIMEN_UNSET, Cue.TYPE_UNSET).build());
        }
        return result;
    }

    private static boolean samePlacement(Cue a, Cue b) {
        return a.text != null && a.position == b.position && a.line == b.line && a.lineType == b.lineType
                && a.lineAnchor == b.lineAnchor && a.positionAnchor == b.positionAnchor && a.size == b.size
                && a.textAlignment == b.textAlignment && a.multiRowAlignment == b.multiRowAlignment
                && a.verticalType == b.verticalType && a.zIndex == b.zIndex && a.shearDegrees == b.shearDegrees
                && a.windowColorSet == b.windowColorSet && a.windowColor == b.windowColor;
    }

    /** Move a lower PGS/VobSub group together, leaving positioned signs at the top alone. */
    static List<Cue> placeBitmaps(List<Cue> images, float inset) {
        if (images.isEmpty()) return images;
        float lowest = 0;
        for (Cue cue : images) {
            if (cue.lineType != Cue.LINE_TYPE_FRACTION || cue.line < 0.5f || cue.bitmapHeight <= 0) continue;
            float below = cue.lineAnchor == Cue.ANCHOR_TYPE_END ? 0 :
                    cue.lineAnchor == Cue.ANCHOR_TYPE_MIDDLE ? 0.5f : 1;
            lowest = Math.max(lowest, cue.line + cue.bitmapHeight * below);
        }
        if (lowest == 0) return images;
        float delta = 1 - inset - lowest;
        List<Cue> result = new ArrayList<>(images.size());
        for (Cue cue : images) {
            if (cue.lineType == Cue.LINE_TYPE_FRACTION && cue.line >= 0.5f && cue.bitmapHeight > 0)
                cue = cue.buildUpon().setLine(Math.max(0, cue.line + delta), Cue.LINE_TYPE_FRACTION).build();
            result.add(cue);
        }
        return result;
    }

    static boolean needsCueLayout(List<Cue> cues) {
        for (Cue cue : cues) {
            // Default WebVTT captions stack upwards from line -1. Default bottom-centred ASS
            // captions use 95% of the frame height. Both can follow the viewer's position setting.
            boolean normalLine = cue.line == Cue.DIMEN_UNSET || (cue.lineType == Cue.LINE_TYPE_NUMBER && cue.line < 0)
                    || (cue.lineType == Cue.LINE_TYPE_FRACTION && Math.abs(cue.line - 0.95f) < 0.0001f);
            if (!normalLine || (cue.position != Cue.DIMEN_UNSET && cue.position != 0.5f)
                    || cue.verticalType != Cue.TYPE_UNSET || (cue.size != Cue.DIMEN_UNSET && cue.size != 1f)
                    || (cue.textAlignment != null && cue.textAlignment != android.text.Layout.Alignment.ALIGN_CENTER)) return true;
        }
        return false;
    }

    static boolean sameCues(List<Cue> previous, List<Cue> current) {
        if (previous.size() != current.size()) return false;
        for (int i = 0; i < current.size(); i++) if (previous.get(i) != current.get(i)) return false;
        return true;
    }
}

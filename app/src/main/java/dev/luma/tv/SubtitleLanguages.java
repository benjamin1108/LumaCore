package dev.luma.tv;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Language and format preferences shared by cloud, sidecar and embedded subtitle choices. */
public final class SubtitleLanguages {
    private static final Pattern LANGUAGE_SEPARATOR = Pattern.compile("[&＆/／,，、;；|｜+＋]+");
    private static final Pattern SIMPLIFIED = Pattern.compile("简体|簡體|简中|簡中|简英|簡英|简繁|簡繁|"
            + "(?i)(?<![a-z0-9])(?:chs|zhs|chseng|engchs|zh[-_.]?(?:cn|sg|hans)|"
            + "simplified[ ._-]+chinese|chinese[ ._-]+simplified)(?![a-z0-9])");
    private static final Pattern TRADITIONAL = Pattern.compile("繁体|繁體|繁中|繁英|简繁|簡繁|"
            + "(?i)(?<![a-z0-9])(?:cht|zht|chteng|engcht|zh[-_.]?(?:tw|hk|hant)|"
            + "traditional[ ._-]+chinese|chinese[ ._-]+traditional)(?![a-z0-9])");
    private static final Pattern CHINESE = Pattern.compile("中文|国语|國語|汉语|漢語|中英|英中|"
            + "(?i)(?<![a-z0-9])(?:zh|chi|zho)(?![a-z0-9])");
    private static final Pattern ENGLISH = Pattern.compile("英语|英語|英文|英字|中英|英中|简英|簡英|繁英|"
            + "(?i)(?<![a-z0-9])(?:en|eng|chseng|engchs|chteng|engcht)(?![a-z0-9])");
    private static final Pattern ENGLISH_TAG = suffixOrBracketed("english");
    private static final Pattern CHINESE_TAG = suffixOrBracketed("chinese");
    private static final Pattern TRACK_BRACKETS = Pattern.compile("[()\\[\\]（）［］【】]");
    private static final Pattern ENGLISH_CAPTION_FLAG =
            Pattern.compile("(?i)(?<![a-z0-9])english[ ._-]+(?:sdh|cc|forced)(?![a-z0-9])");
    private static final String LANGUAGE_JOINER = "[ ._/&,+-]+(?:and[ ._/&,+-]+)?";
    private static final Pattern CHINESE_ENGLISH_PAIR = Pattern.compile("(?i)(?<![a-z0-9])(?:"
            + "(?:chinese|simplified|traditional|chs|cht)" + LANGUAGE_JOINER + "english|"
            + "english" + LANGUAGE_JOINER + "(?:chinese|simplified|traditional|chs|cht))(?![a-z0-9])");
    private static final Pattern BILINGUAL = Pattern.compile("双语|雙語|(?i)(?<![a-z0-9])bilingual(?![a-z0-9])");
    private final LinkedHashSet<String> labels = new LinkedHashSet<>();
    private boolean bilingual;

    private static Pattern suffixOrBracketed(String word) {
        return Pattern.compile("(?i)(?:(?:^|[._ -])" + word + "(?=\\.(?:srt|vtt|ass|ssa)$)|[\\[(]" + word + "[\\])])");
    }

    public SubtitleLanguages(String name, String provided) {
        String fallback = "";
        for (String raw : LANGUAGE_SEPARATOR.split(provided == null ? "" : provided)) {
            String label = raw.replace('\u3000', ' ').trim();
            if (label.isEmpty()) continue;
            if (label.equals("其他") || label.equals("其它") || label.contains("未知")
                    || label.equalsIgnoreCase("unknown") || label.equalsIgnoreCase("und")) {
                fallback = label.equals("其他") || label.equals("其它") ? "其他" : "语言未知";
                continue;
            }
            if (!readTags(label, false, labels)) labels.add(label);
            bilingual |= BILINGUAL.matcher(label).find();
        }
        if (name != null) {
            LinkedHashSet<String> fileLabels = new LinkedHashSet<>();
            readTags(name, true, fileLabels);
            boolean agrees = (hasChinese(labels) && hasChinese(fileLabels))
                    || (labels.contains("英语") && fileLabels.contains("英语"));
            boolean scriptConflict = (labels.contains("简体") && !labels.contains("繁体")
                    && fileLabels.contains("繁体") && !fileLabels.contains("简体"))
                    || (labels.contains("繁体") && !labels.contains("简体")
                    && fileLabels.contains("简体") && !fileLabels.contains("繁体"));
            if (labels.isEmpty() || (agrees && !scriptConflict)) {
                // An explicit provider script wins over an inconsistent filename script.
                if (labels.contains("简体") && !labels.contains("繁体")) fileLabels.remove("繁体");
                if (labels.contains("繁体") && !labels.contains("简体")) fileLabels.remove("简体");
                labels.addAll(fileLabels);
                bilingual |= BILINGUAL.matcher(name).find();
            }
        }
        if (labels.contains("简体") || labels.contains("繁体")) labels.remove("中文");
        if (labels.isEmpty() && bilingual) labels.add("双语");
        if (labels.isEmpty() && !fallback.isEmpty()) labels.add(fallback);
    }

    private static boolean readTags(String text, boolean filename, LinkedHashSet<String> target) {
        String words = TRACK_BRACKETS.matcher(text).replaceAll(" ").trim();
        boolean simplified = SIMPLIFIED.matcher(words).find() || (!filename && ("简".equals(text)
                || "簡".equals(text) || text.equalsIgnoreCase("simplified")));
        boolean traditional = TRADITIONAL.matcher(words).find() || (!filename && ("繁".equals(text)
                || text.equalsIgnoreCase("traditional")));
        boolean namedPair = CHINESE_ENGLISH_PAIR.matcher(words).find();
        boolean chinese = CHINESE.matcher(text).find() || namedPair || (filename ? CHINESE_TAG.matcher(text).find()
                : "中".equals(text) || text.equalsIgnoreCase("chinese"));
        boolean english = ENGLISH.matcher(text).find() || namedPair || ENGLISH_CAPTION_FLAG.matcher(words).find()
                || (filename ? ENGLISH_TAG.matcher(text).find()
                : "英".equals(text) || text.equalsIgnoreCase("english"));
        if (simplified) target.add("简体");
        if (traditional) target.add("繁体");
        if (chinese && !simplified && !traditional) target.add("中文");
        if (english) target.add("英语");
        return simplified || traditional || chinese || english || BILINGUAL.matcher(text).find();
    }

    private static boolean hasChinese(LinkedHashSet<String> labels) {
        return labels.contains("简体") || labels.contains("繁体") || labels.contains("中文");
    }

    public String displayLabel() {
        LinkedHashSet<String> rest = new LinkedHashSet<>(labels);
        boolean simplified = rest.remove("简体"), traditional = rest.remove("繁体");
        boolean chinese = rest.remove("中文") || simplified || traditional;
        List<String> parts = new ArrayList<>();
        if (chinese) {
            String script = simplified && traditional ? "简繁" : simplified ? "简" : traditional ? "繁" : "中";
            if (rest.remove("英语")) parts.add(script + "英双语");
            else if (bilingual) parts.add(simplified ? "简体双语" : traditional ? "繁体双语" : "中文双语");
            else parts.add(simplified && traditional ? "简繁中文"
                    : simplified ? "简体中文" : traditional ? "繁体中文" : "中文");
        }
        parts.addAll(rest);
        if (parts.isEmpty()) return "语言未知";
        StringBuilder joined = new StringBuilder();
        for (String part : parts) {
            if (joined.length() > 0) joined.append(" / ");
            joined.append(part);
        }
        return joined.toString();
    }

    public int rank(String name, String mime) {
        if (!hasChinese(labels)) return -1;
        int tier = labels.contains("简体") ? 0 : labels.contains("繁体") ? 2 : 4;
        if (!labels.contains("英语")) tier++;
        String type = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        String filename = name == null ? "" : name.toLowerCase(Locale.ROOT);
        boolean styled = type.endsWith("ssa") || type.endsWith("ass")
                || (type.isEmpty() && (filename.endsWith(".ass") || filename.endsWith(".ssa")));
        return tier * 2 + (styled ? 0 : 1);
    }

    public List<String> filterLanguages() {
        return new ArrayList<>(labels);
    }

    public static int preferenceRank(String name, String languages, String formatOrMime) {
        return new SubtitleLanguages(name, languages).rank(name, formatOrMime);
    }
}

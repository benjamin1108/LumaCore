package net.membercrawler;

import java.io.UnsupportedEncodingException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLDecoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Decodes local display fields only. Preserve the original link when sending it to a drive. */
final class MagnetInfo {
    static final Pattern QUALITY = Pattern.compile(
            "(?i)(?<![a-z0-9])(?:[48]K|UHD|(?:4320|2160|1080|720|576|480)[pi])(?![0-9])");
    static final Pattern PRIVATE = Pattern.compile(
            "(?i)://|www\\.|magnet:|\\b(?:xt|dn|tr|pwd|pass(?:word)?|token|secret|auth|key)\\s*[=:：]"
            + "|[a-f0-9]{32,}|@|口令|提取码|密码|访问码|解压码|验证码|%[0-9a-f]{2}|[\\p{Cc}\\p{Cf}]");

    final String name;
    final String size;

    MagnetInfo(String uri) {
        String label = "";
        String length = "";
        if (uri.regionMatches(true, 0, "magnet:?", 0, 8)) {
            for (String part : uri.substring(8).split("&")) {
                if (label.isEmpty() && part.regionMatches(true, 0, "dn=", 0, 3)) {
                    String value = decode(part).trim();
                    if (value.length() <= 320 && !PRIVATE.matcher(value).find() && value.indexOf('\uFFFD') < 0)
                        label = value;
                } else if (length.isEmpty() && part.regionMatches(true, 0, "xl=", 0, 3)) {
                    length = bytes(decode(part));
                }
            }
        }
        name = label;
        size = length;
    }

    String format(String label, String fallback) {
        Matcher quality = QUALITY.matcher(label);
        if ((!name.isEmpty() || fallback.isEmpty()) && quality.find()) return quality.group();
        return fallback;
    }

    private static String decode(String part) {
        try {
            return URLDecoder.decode(part.substring(3), "UTF-8");
        } catch (IllegalArgumentException | UnsupportedEncodingException invalid) {
            return "";
        }
    }

    private static String bytes(String value) {
        if (!value.matches("[0-9]{1,19}")) return "";
        long bytes;
        try { bytes = Long.parseLong(value); } catch (NumberFormatException invalid) { return ""; }
        if (bytes <= 0) return "";
        String[] units = {"B", "KiB", "MiB", "GiB", "TiB"};
        int unit = 0;
        long scale = 1;
        while (unit + 1 < units.length && bytes >= scale * 1024) { scale *= 1024; unit++; }
        return BigDecimal.valueOf(bytes).divide(BigDecimal.valueOf(scale), 2,
                RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + " " + units[unit];
    }
}

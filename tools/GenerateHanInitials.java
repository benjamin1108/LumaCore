import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.zip.ZipFile;

/**
 * java tools/GenerateHanInitials.java build/Unihan-17.zip
 * Source: https://www.unicode.org/Public/17.0.0/ucd/Unihan.zip
 * Unicode License v3, see app/src/main/assets/licenses/Unicode.txt.
 */
public final class GenerateHanInitials {
    public static void main(String[] args) throws Exception {
        int[] masks = new int[0xa000];
        try (ZipFile source = new ZipFile(args[0]);
             BufferedReader in = new BufferedReader(new InputStreamReader(
                     source.getInputStream(source.getEntry("Unihan_Readings.txt")), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null;) {
                if (!line.startsWith("U+")) continue;
                String[] parts = line.split("\\t");
                int ch = Integer.parseInt(parts[0].substring(2), 16);
                if (ch < 0x3400 || ch >= masks.length) continue;
                if (!parts[1].equals("kMandarin") && !parts[1].equals("kXHC1983")
                        && !parts[1].equals("kHanyuPinlu")) continue;
                for (String reading : parts[2].split(" ")) {
                    String sound = reading.substring(reading.lastIndexOf(':') + 1);
                    char letter = Normalizer.normalize(sound, Normalizer.Form.NFD).charAt(0);
                    if (letter >= 'a' && letter <= 'z') masks[ch] |= 1 << (letter - 'a');
                }
            }
        }
        // Primary reading per code point, then any alternative initials for polyphonic characters.
        StringBuilder table = new StringBuilder();
        for (int ch = 0x3400; ch < masks.length; ch++) {
            int bits = masks[ch];
            table.append(bits == 0 ? '-' : (char) ('a' + Integer.numberOfTrailingZeros(bits)));
            if (ch % 128 == 127) table.append('\n');
        }
        for (int ch = 0x3400; ch < masks.length; ch++) {
            if (Integer.bitCount(masks[ch]) < 2) continue;
            table.append((char) ch);
            for (int i = 0; i < 26; i++) if ((masks[ch] & (1 << i)) != 0) table.append((char) ('a' + i));
            table.append('\n');
        }
        Path output = Path.of("app/src/main/resources/dev/luma/tv/han-initials.txt");
        Files.createDirectories(output.getParent());
        Files.writeString(output, table);
    }
}

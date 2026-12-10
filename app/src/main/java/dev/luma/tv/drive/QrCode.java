package dev.luma.tv.drive;

import android.graphics.Bitmap;
import java.nio.charset.StandardCharsets;

/**
 * Minimal ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level M, Versions 1..10).
 * Zero external dependencies so offline Android builds stay self-contained.
 */
public final class QrCode {
    private static final int[] TOTAL_CODEWORDS = {
            0, 26, 44, 70, 100, 134, 172, 196, 242, 292, 346
    };
    private static final int[] ECC_PER_BLOCK_M = {
            0, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26
    };
    private static final int[] NUM_BLOCKS_M = {
            0, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5
    };
    // Byte-mode max payload capacity at ECC level M for Versions 1..10
    private static final int[] MAX_BYTES_M = {
            0, 14, 26, 42, 62, 84, 106, 122, 152, 180, 213
    };
    private static final int[][] ALIGN_POS = {
            {},
            {},
            {6, 18},
            {6, 22},
            {6, 26},
            {6, 30},
            {6, 34},
            {6, 22, 38},
            {6, 24, 42},
            {6, 26, 46},
            {6, 28, 50}
    };

    private QrCode() {}

    public static Bitmap render(String text, int pixelSize) {
        boolean[][] modules = encode(text);
        int n = modules.length;
        int quiet = 4;
        int total = n + quiet * 2;
        int scale = Math.max(1, pixelSize / total);
        int imgSize = total * scale;
        int[] pixels = new int[imgSize * imgSize];
        for (int i = 0; i < pixels.length; i++) pixels[i] = 0xFFFFFFFF;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                if (!modules[y][x]) continue;
                int px = (x + quiet) * scale;
                int py = (y + quiet) * scale;
                for (int dy = 0; dy < scale; dy++) {
                    int row = (py + dy) * imgSize + px;
                    for (int dx = 0; dx < scale; dx++) {
                        pixels[row + dx] = 0xFF000000;
                    }
                }
            }
        }
        Bitmap bmp = Bitmap.createBitmap(imgSize, imgSize, Bitmap.Config.ARGB_8888);
        bmp.setPixels(pixels, 0, imgSize, 0, 0, imgSize, imgSize);
        return bmp;
    }

    public static boolean[][] encode(String text) {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        int version = -1;
        for (int v = 1; v <= 10; v++) {
            if (data.length <= MAX_BYTES_M[v]) {
                version = v;
                break;
            }
        }
        if (version < 0) {
            throw new IllegalArgumentException("QR payload too long: " + data.length);
        }

        int totalCw = TOTAL_CODEWORDS[version];
        int numBlocks = NUM_BLOCKS_M[version];
        int eccPerBlock = ECC_PER_BLOCK_M[version];
        int dataCw = totalCw - numBlocks * eccPerBlock;

        // Build data bit stream (Byte mode = 0100)
        BitBuffer bb = new BitBuffer();
        bb.append(0b0100, 4);
        bb.append(data.length, version <= 9 ? 8 : 16);
        for (byte b : data) bb.append(b & 0xFF, 8);
        int dataBits = dataCw * 8;
        int terminator = Math.min(4, dataBits - bb.length);
        bb.append(0, terminator);
        if (bb.length % 8 != 0) bb.append(0, 8 - (bb.length % 8));
        int padIdx = 0;
        while (bb.length < dataBits) {
            bb.append((padIdx++ & 1) == 0 ? 0xEC : 0x11, 8);
        }
        byte[] rawData = bb.toBytes();

        // Split into blocks, compute Reed-Solomon ECC, and interleave
        int numShortBlocks = numBlocks - (totalCw % numBlocks);
        int shortBlockLen = totalCw / numBlocks;
        int shortDataLen = shortBlockLen - eccPerBlock;
        byte[][] dataBlocks = new byte[numBlocks][];
        byte[][] eccBlocks = new byte[numBlocks][];
        byte[] rsDiv = rsGenerator(eccPerBlock);
        int offset = 0;
        for (int i = 0; i < numBlocks; i++) {
            int len = shortDataLen + (i < numShortBlocks ? 0 : 1);
            byte[] block = new byte[len];
            System.arraycopy(rawData, offset, block, 0, len);
            offset += len;
            dataBlocks[i] = block;
            eccBlocks[i] = rsRemainder(block, rsDiv);
        }

        byte[] interleaved = new byte[totalCw];
        int out = 0;
        int maxDataLen = shortDataLen + (numShortBlocks < numBlocks ? 1 : 0);
        for (int i = 0; i < maxDataLen; i++) {
            for (int b = 0; b < numBlocks; b++) {
                if (i < dataBlocks[b].length) interleaved[out++] = dataBlocks[b][i];
            }
        }
        for (int i = 0; i < eccPerBlock; i++) {
            for (int b = 0; b < numBlocks; b++) {
                interleaved[out++] = eccBlocks[b][i];
            }
        }

        int size = version * 4 + 17;
        boolean[][] isFunction = new boolean[size][size];
        boolean[][] base = new boolean[size][size];
        drawFunctionPatterns(base, isFunction, version, size);
        drawCodewords(base, isFunction, interleaved, size);

        // Pick the best mask (0..7)
        int bestMask = 0;
        int bestPenalty = Integer.MAX_VALUE;
        boolean[][] best = null;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] candidate = copy(base);
            applyMask(candidate, isFunction, mask, size);
            drawFormatBits(candidate, mask, size);
            int penalty = penaltyScore(candidate, size);
            if (penalty < bestPenalty) {
                bestPenalty = penalty;
                bestMask = mask;
                best = candidate;
            }
        }
        return best;
    }

    private static void drawFunctionPatterns(boolean[][] m, boolean[][] fn, int version, int size) {
        // Timing patterns
        for (int i = 0; i < size; i++) {
            setFn(m, fn, 6, i, (i & 1) == 0);
            setFn(m, fn, i, 6, (i & 1) == 0);
        }
        // Finder patterns + separators
        drawFinder(m, fn, 3, 3, size);
        drawFinder(m, fn, size - 4, 3, size);
        drawFinder(m, fn, 3, size - 4, size);
        // Alignment patterns
        int[] align = ALIGN_POS[version];
        for (int i = 0; i < align.length; i++) {
            for (int j = 0; j < align.length; j++) {
                if ((i == 0 && j == 0) || (i == 0 && j == align.length - 1)
                        || (i == align.length - 1 && j == 0)) {
                    continue;
                }
                drawAlignment(m, fn, align[i], align[j]);
            }
        }
        // Reserve format info areas (filled after masking)
        for (int i = 0; i <= 5; i++) {
            setFn(m, fn, 8, i, false);
            setFn(m, fn, i, 8, false);
        }
        setFn(m, fn, 8, 7, false);
        setFn(m, fn, 8, 8, false);
        setFn(m, fn, 7, 8, false);
        for (int i = size - 8; i < size; i++) {
            setFn(m, fn, i, 8, false);
        }
        for (int i = size - 7; i < size; i++) {
            setFn(m, fn, 8, i, false);
        }
        // Dark module
        setFn(m, fn, 8, size - 8, true);

        // Version info (Version >= 7)
        if (version >= 7) {
            int rem = version;
            for (int i = 0; i < 12; i++) {
                rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
            }
            int bits = (version << 12) | rem;
            for (int i = 0; i < 18; i++) {
                boolean bit = ((bits >>> i) & 1) != 0;
                int a = size - 11 + (i % 3);
                int b = i / 3;
                setFn(m, fn, a, b, bit);
                setFn(m, fn, b, a, bit);
            }
        }
    }

    private static void drawFinder(boolean[][] m, boolean[][] fn, int cx, int cy, int size) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int x = cx + dx;
                int y = cy + dy;
                if (x < 0 || x >= size || y < 0 || y >= size) continue;
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFn(m, fn, x, y, dist != 2 && dist != 4);
            }
        }
    }

    private static void drawAlignment(boolean[][] m, boolean[][] fn, int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFn(m, fn, cx + dx, cy + dy, dist != 1);
            }
        }
    }

    private static void setFn(boolean[][] m, boolean[][] fn, int x, int y, boolean dark) {
        m[y][x] = dark;
        fn[y][x] = true;
    }

    private static void drawCodewords(boolean[][] m, boolean[][] fn, byte[] data, int size) {
        int bitIdx = 0;
        int totalBits = data.length * 8;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (!fn[y][x] && bitIdx < totalBits) {
                        m[y][x] = (((data[bitIdx >>> 3] & 0xFF) >>> (7 - (bitIdx & 7))) & 1) != 0;
                        bitIdx++;
                    }
                }
            }
        }
    }

    private static void applyMask(boolean[][] m, boolean[][] fn, int mask, int size) {
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (fn[y][x]) continue;
                boolean invert;
                switch (mask) {
                    case 0: invert = (x + y) % 2 == 0; break;
                    case 1: invert = y % 2 == 0; break;
                    case 2: invert = x % 3 == 0; break;
                    case 3: invert = (x + y) % 3 == 0; break;
                    case 4: invert = (x / 3 + y / 2) % 2 == 0; break;
                    case 5: invert = (x * y) % 2 + (x * y) % 3 == 0; break;
                    case 6: invert = ((x * y) % 2 + (x * y) % 3) % 2 == 0; break;
                    default: invert = ((x + y) % 2 + (x * y) % 3) % 2 == 0; break;
                }
                if (invert) m[y][x] = !m[y][x];
            }
        }
    }

    private static void drawFormatBits(boolean[][] m, int mask, int size) {
        // ECC level M format indicator = 00
        int data = (0b00 << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) {
            rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        }
        int bits = ((data << 10) | rem) ^ 0x5412;

        // First copy
        for (int i = 0; i <= 5; i++) m[i][8] = ((bits >>> i) & 1) != 0;
        m[7][8] = ((bits >>> 6) & 1) != 0;
        m[8][8] = ((bits >>> 7) & 1) != 0;
        m[8][7] = ((bits >>> 8) & 1) != 0;
        for (int i = 9; i < 15; i++) m[8][14 - i] = ((bits >>> i) & 1) != 0;

        // Second copy
        for (int i = 0; i < 8; i++) m[8][size - 1 - i] = ((bits >>> i) & 1) != 0;
        for (int i = 8; i < 15; i++) m[size - 15 + i][8] = ((bits >>> i) & 1) != 0;
        m[size - 8][8] = true;
    }

    private static int penaltyScore(boolean[][] m, int size) {
        int score = 0;
        // Rule 1: adjacent modules in row/column
        for (int y = 0; y < size; y++) {
            int run = 1;
            for (int x = 1; x < size; x++) {
                if (m[y][x] == m[y][x - 1]) {
                    run++;
                } else {
                    if (run >= 5) score += 3 + (run - 5);
                    run = 1;
                }
            }
            if (run >= 5) score += 3 + (run - 5);
        }
        for (int x = 0; x < size; x++) {
            int run = 1;
            for (int y = 1; y < size; y++) {
                if (m[y][x] == m[y - 1][x]) {
                    run++;
                } else {
                    if (run >= 5) score += 3 + (run - 5);
                    run = 1;
                }
            }
            if (run >= 5) score += 3 + (run - 5);
        }
        // Rule 2: 2x2 blocks
        for (int y = 0; y < size - 1; y++) {
            for (int x = 0; x < size - 1; x++) {
                boolean c = m[y][x];
                if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) score += 3;
            }
        }
        // Rule 4: dark ratio balance
        int dark = 0;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (m[y][x]) dark++;
            }
        }
        int total = size * size;
        int k = Math.abs(dark * 20 - total * 10) / total;
        score += k * 10;
        return score;
    }

    private static boolean[][] copy(boolean[][] src) {
        boolean[][] out = new boolean[src.length][src.length];
        for (int i = 0; i < src.length; i++) {
            System.arraycopy(src[i], 0, out[i], 0, src.length);
        }
        return out;
    }

    private static byte[] rsGenerator(int degree) {
        byte[] res = new byte[degree];
        res[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                res[j] = (byte) gfMul(res[j] & 0xFF, root);
                if (j + 1 < degree) res[j] ^= res[j + 1];
            }
            root = gfMul(root, 0x02);
        }
        return res;
    }

    private static byte[] rsRemainder(byte[] data, byte[] divisor) {
        byte[] res = new byte[divisor.length];
        for (byte b : data) {
            int factor = (b ^ res[0]) & 0xFF;
            System.arraycopy(res, 1, res, 0, res.length - 1);
            res[res.length - 1] = 0;
            for (int i = 0; i < divisor.length; i++) {
                res[i] ^= (byte) gfMul(divisor[i] & 0xFF, factor);
            }
        }
        return res;
    }

    private static int gfMul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }

    private static final class BitBuffer {
        private byte[] buf = new byte[512];
        int length;

        void append(int val, int bits) {
            for (int i = bits - 1; i >= 0; i--) {
                if ((length >>> 3) >= buf.length) {
                    byte[] next = new byte[buf.length * 2];
                    System.arraycopy(buf, 0, next, 0, buf.length);
                    buf = next;
                }
                if (((val >>> i) & 1) != 0) {
                    buf[length >>> 3] |= (byte) (1 << (7 - (length & 7)));
                }
                length++;
            }
        }

        byte[] toBytes() {
            int n = (length + 7) >>> 3;
            byte[] out = new byte[n];
            System.arraycopy(buf, 0, out, 0, n);
            return out;
        }
    }
}

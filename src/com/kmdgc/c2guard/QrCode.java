package com.kmdgc.c2guard;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Pure-Java QR Code generator (byte mode, ECC level L, versions 1..6) — zero external dependencies.
 * Supports URLs up to ~132 bytes (far beyond http://ip:port/ LAN links).
 */
final class QrCode {
    private static final int[] TOTAL_CODEWORDS = {0, 26, 44, 70, 100, 134, 172};
    private static final int[] ECC_PER_BLOCK = {0, 7, 10, 15, 20, 26, 18};
    private static final int[] NUM_BLOCKS = {0, 1, 1, 1, 1, 1, 2};

    private static final int[] EXP = new int[512];
    private static final int[] LOG = new int[256];
    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            EXP[i] = x; LOG[x] = i;
            x <<= 1;
            if (x >= 256) x ^= 0x11D;
        }
        for (int i = 255; i < 512; i++) EXP[i] = EXP[i - 255];
    }

    private static int gfMul(int a, int b) {
        return (a == 0 || b == 0) ? 0 : EXP[LOG[a] + LOG[b]];
    }

    private static byte[] rsRemainder(byte[] data, int degree) {
        // Generator polynomial ∏(x + alpha^i), coefficients highest-degree first
        int[] poly = {1};
        int r = 1;
        for (int i = 0; i < degree; i++) {
            int[] next = new int[poly.length + 1];
            for (int j = 0; j < poly.length; j++) {
                next[j] ^= poly[j];
                next[j + 1] ^= gfMul(poly[j], r);
            }
            poly = next;
            r = EXP[i + 1];
        }
        int[] res = new int[degree];
        for (byte b : data) {
            int factor = (b & 0xFF) ^ res[0];
            System.arraycopy(res, 1, res, 0, degree - 1);
            res[degree - 1] = 0;
            if (factor != 0) {
                for (int j = 0; j < degree; j++) res[j] ^= gfMul(poly[j + 1], factor);
            }
        }
        byte[] out = new byte[degree];
        for (int i = 0; i < degree; i++) out[i] = (byte) res[i];
        return out;
    }

    static boolean[][] encode(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        int ver = -1;
        for (int v = 1; v <= 6; v++) {
            int dataCw = TOTAL_CODEWORDS[v] - ECC_PER_BLOCK[v] * NUM_BLOCKS[v];
            if (bytes.length <= dataCw - 2) { ver = v; break; }
        }
        if (ver < 0) throw new IllegalArgumentException("URL too long for QR L v6");
        int numDataCw = TOTAL_CODEWORDS[ver] - ECC_PER_BLOCK[ver] * NUM_BLOCKS[ver];
        int numBlocks = NUM_BLOCKS[ver], eccLen = ECC_PER_BLOCK[ver];

        // Bit buffer (byte mode 0100 + 8-bit char count + bytes)
        ByteArrayOutputStream bitBuf = new ByteArrayOutputStream();
        int[] bits = new int[10000];
        int[] nBits = new int[1];
        appendBits(bits, nBits, 0x4, 4);
        appendBits(bits, nBits, bytes.length, 8);
        for (byte b : bytes) appendBits(bits, nBits, b & 0xFF, 8);
        // Terminator
        int capBits = numDataCw * 8;
        int term = Math.min(4, capBits - nBits[0]);
        appendBits(bits, nBits, 0, term);
        while ((nBits[0] & 7) != 0) appendBits(bits, nBits, 0, 1);
        byte[] dataCw = new byte[numDataCw];
        for (int i = 0; i < nBits[0] / 8; i++) {
            int v = 0;
            for (int j = 0; j < 8; j++) v = (v << 1) | bits[i * 8 + j];
            dataCw[i] = (byte) v;
        }
        for (int i = nBits[0] / 8, pad = 0; i < numDataCw; i++, pad++) dataCw[i] = (byte) (pad % 2 == 0 ? 0xEC : 0x11);

        // Split blocks & RS (all blocks equal size for versions 1..6 ECC-L)
        int blockDataLen = numDataCw / numBlocks;
        byte[][] dataBlocks = new byte[numBlocks][blockDataLen];
        byte[][] eccBlocks = new byte[numBlocks][eccLen];
        for (int b = 0; b < numBlocks; b++) {
            System.arraycopy(dataCw, b * blockDataLen, dataBlocks[b], 0, blockDataLen);
            eccBlocks[b] = rsRemainder(dataBlocks[b], eccLen);
        }
        int totalCw = TOTAL_CODEWORDS[ver];
        byte[] allCw = new byte[totalCw];
        int pos = 0;
        for (int i = 0; i < blockDataLen; i++) for (int b = 0; b < numBlocks; b++) allCw[pos++] = dataBlocks[b][i];
        for (int i = 0; i < eccLen; i++) for (int b = 0; b < numBlocks; b++) allCw[pos++] = eccBlocks[b][i];

        // Matrix construction
        int size = 17 + 4 * ver;
        boolean[][] mod = new boolean[size][size];
        boolean[][] isFunc = new boolean[size][size];
        buildFunctionPatterns(mod, isFunc, ver, size);
        drawFormatBits(mod, isFunc, size, 0); // reserve format modules

        // Place codeword bits zigzag
        int bitIdx = 0, totalBits = allCw.length * 8;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (!isFunc[y][x] && bitIdx < totalBits) {
                        mod[y][x] = getBit(allCw[bitIdx >>> 3], 7 - (bitIdx & 7));
                        bitIdx++;
                    }
                }
            }
        }

        // Pick best mask (try 0..7 with light penalty scoring)
        int bestMask = 0, bestPenalty = Integer.MAX_VALUE;
        for (int m = 0; m < 8; m++) {
            applyMask(mod, isFunc, size, m);
            drawFormatBits(mod, isFunc, size, m);
            int pen = penalty(mod, size);
            applyMask(mod, isFunc, size, m); // unmask (xor twice restores)
            if (pen < bestPenalty) { bestPenalty = pen; bestMask = m; }
        }
        applyMask(mod, isFunc, size, bestMask);
        drawFormatBits(mod, isFunc, size, bestMask);
        return mod;
    }

    private static void appendBits(int[] out, int[] n, int val, int count) {
        for (int i = count - 1; i >= 0; i--) out[n[0]++] = (val >>> i) & 1;
    }

    private static boolean getBit(int x, int i) { return ((x >>> i) & 1) != 0; }

    private static void setFunc(boolean[][] m, boolean[][] f, int x, int y, boolean dark) {
        if (x < 0 || y < 0 || y >= m.length || x >= m.length) return;
        m[y][x] = dark; f[y][x] = true;
    }

    private static void buildFunctionPatterns(boolean[][] m, boolean[][] f, int ver, int size) {
        // Timing patterns first (finders overwrite ends)
        for (int i = 0; i < size; i++) {
            setFunc(m, f, i, 6, (i & 1) == 0);
            setFunc(m, f, 6, i, (i & 1) == 0);
        }
        drawFinder(m, f, 3, 3);
        drawFinder(m, f, size - 4, 3);
        drawFinder(m, f, 3, size - 4);

        // Alignment patterns (v1 none; v2..v6 centers [6, size-7])
        int[][] pos = {{}, {}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34}};
        int[] p = pos[ver];
        for (int px : p) {
            for (int py : p) {
                if ((px == 6 && py == 6) || (px == 6 && py == size - 7) || (px == size - 7 && py == 6)) continue;
                drawAlign(m, f, px, py);
            }
        }
    }

    private static void drawFinder(boolean[][] m, boolean[][] f, int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int d = Math.max(Math.abs(dx), Math.abs(dy));
                setFunc(m, f, cx + dx, cy + dy, d != 2 && d != 4);
            }
        }
    }

    private static void drawAlign(boolean[][] m, boolean[][] f, int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                setFunc(m, f, cx + dx, cy + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
            }
        }
    }

    private static void drawFormatBits(boolean[][] m, boolean[][] f, int size, int mask) {
        int data = (1 << 3) | mask; // ECC-L format indicator = 01
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int bits = ((data << 10) | (rem & 0x3FF)) ^ 0x5412;

        for (int i = 0; i <= 5; i++) setFunc(m, f, 8, i, getBit(bits, i));
        setFunc(m, f, 8, 7, getBit(bits, 6));
        setFunc(m, f, 8, 8, getBit(bits, 7));
        setFunc(m, f, 7, 8, getBit(bits, 8));
        for (int i = 9; i < 15; i++) setFunc(m, f, 14 - i, 8, getBit(bits, i));

        for (int i = 0; i < 8; i++) setFunc(m, f, size - 1 - i, 8, getBit(bits, i));
        for (int i = 8; i < 15; i++) setFunc(m, f, 8, size - 15 + i, getBit(bits, i));
        setFunc(m, f, 8, size - 8, true);
    }

    private static boolean maskBit(int mask, int x, int y) {
        switch (mask) {
            case 0: return (x + y) % 2 == 0;
            case 1: return y % 2 == 0;
            case 2: return x % 3 == 0;
            case 3: return (x + y) % 3 == 0;
            case 4: return (x / 3 + y / 2) % 2 == 0;
            case 5: return (x * y) % 2 + (x * y) % 3 == 0;
            case 6: return ((x * y) % 2 + (x * y) % 3) % 2 == 0;
            default: return ((x + y) % 2 + (x * y) % 3) % 2 == 0;
        }
    }

    private static void applyMask(boolean[][] m, boolean[][] f, int size, int mask) {
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (!f[y][x] && maskBit(mask, x, y)) m[y][x] = !m[y][x];
            }
        }
    }

    private static int penalty(boolean[][] m, int size) {
        int result = 0;
        // Runs in rows & columns
        for (int y = 0; y < size; y++) {
            boolean color = false; int run = 0;
            for (int x = 0; x < size; x++) {
                if (m[y][x] == color) { run++; if (run == 5) result += 3; else if (run > 5) result++; }
                else { color = m[y][x]; run = 1; }
            }
        }
        for (int x = 0; x < size; x++) {
            boolean color = false; int run = 0;
            for (int y = 0; y < size; y++) {
                if (m[y][x] == color) { run++; if (run == 5) result += 3; else if (run > 5) result++; }
                else { color = m[y][x]; run = 1; }
            }
        }
        // 2x2 blocks
        for (int y = 0; y < size - 1; y++) {
            for (int x = 0; x < size - 1; x++) {
                boolean c = m[y][x];
                if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) result += 3;
            }
        }
        // Dark balance
        int dark = 0;
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) if (m[y][x]) dark++;
        int total = size * size;
        int k = Math.abs(dark * 20 - total * 10) / total;
        result += k * 10;
        return result;
    }

    private QrCode() {}
}

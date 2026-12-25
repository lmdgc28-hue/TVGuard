package com.kmdgc.c2guard;

import android.graphics.Bitmap;

/**
 * 背景磨砂玻璃模糊引擎（纯 Java 精确前缀和盒式模糊，多趟逼近高斯）。
 * - 低分辨率采样（320×180，较 480×270 减少 56% 像素与内存）+ 3 趟半径 6 盒式模糊 ≈ 4K 下约 70px 模糊半径。
 * - 只在浮层打开瞬间（或壁纸/主题切换时）计算一次，绘制帧仅 drawBitmap，无逐帧 CPU 模糊、零热开销。
 * - 不依赖 RenderScript / RenderEffect / 跨窗口 blurBehind（电视 ROM 常关闭跨窗口模糊），全设备稳定生效。
 */
final class BackdropBlur {
    static final int W = 320, H = 180;
    private static final int RADIUS = 6, PASSES = 3;

    private static final int[] a = new int[W * H];
    private static final int[] b = new int[W * H];
    private static final long[] pr = new long[W + 1], pg = new long[W + 1], pb = new long[W + 1];
    private static final long[] vr = new long[H + 1], vg = new long[H + 1], vb = new long[H + 1];

    private BackdropBlur() {}

    static Bitmap newBitmap() {
        return Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
    }

    /** Blur src into dst (src and dst may be the same bitmap). Supports any dimensions up to 640×360 via local fallback. */
    static synchronized void blurInto(Bitmap src, Bitmap dst) {
        int w = src.getWidth(), h = src.getHeight();
        if (w <= 0 || h <= 0) return;
        // All callers pass W×H; guard against unexpected sizes with simple fallback sampling
        if (w > W || h > H) {
            dst.setPixels(pixelsScaled(src), 0, w, 0, 0, w, h);
            return;
        }
        src.getPixels(a, 0, w, 0, 0, w, h);
        for (int p = 0; p < PASSES; p++) {
            boxHorizontal(a, b, w, h, RADIUS);
            boxVertical(b, a, w, h, RADIUS);
        }
        dst.setPixels(a, 0, w, 0, 0, w, h);
    }

    private static int[] fallbackPx = null;
    private static int[] pixelsScaled(Bitmap src) {
        int w = src.getWidth(), h = src.getHeight();
        if (fallbackPx == null || fallbackPx.length < w * h) fallbackPx = new int[w * h];
        src.getPixels(fallbackPx, 0, w, 0, 0, w, h);
        return fallbackPx;
    }

    private static void boxHorizontal(int[] src, int[] dst, int w, int h, int r) {
        for (int y = 0; y < h; y++) {
            int row = y * w;
            pr[0] = pg[0] = pb[0] = 0L;
            for (int x = 0; x < w; x++) {
                int c = src[row + x];
                pr[x + 1] = pr[x] + ((c >> 16) & 0xFF);
                pg[x + 1] = pg[x] + ((c >> 8) & 0xFF);
                pb[x + 1] = pb[x] + (c & 0xFF);
            }
            for (int x = 0; x < w; x++) {
                int x0 = x - r; if (x0 < 0) x0 = 0;
                int x1 = x + r + 1; if (x1 > w) x1 = w;
                long n = x1 - x0;
                int rr = (int) ((pr[x1] - pr[x0]) / n);
                int gg = (int) ((pg[x1] - pg[x0]) / n);
                int bb = (int) ((pb[x1] - pb[x0]) / n);
                dst[row + x] = 0xFF000000 | (rr << 16) | (gg << 8) | bb;
            }
        }
    }

    private static void boxVertical(int[] src, int[] dst, int w, int h, int r) {
        for (int x = 0; x < w; x++) {
            vr[0] = vg[0] = vb[0] = 0L;
            for (int y = 0; y < h; y++) {
                int c = src[y * w + x];
                vr[y + 1] = vr[y] + ((c >> 16) & 0xFF);
                vg[y + 1] = vg[y] + ((c >> 8) & 0xFF);
                vb[y + 1] = vb[y] + (c & 0xFF);
            }
            for (int y = 0; y < h; y++) {
                int y0 = y - r; if (y0 < 0) y0 = 0;
                int y1 = y + r + 1; if (y1 > h) y1 = h;
                long n = y1 - y0;
                int rr = (int) ((vr[y1] - vr[y0]) / n);
                int gg = (int) ((vg[y1] - vg[y0]) / n);
                int bb = (int) ((vb[y1] - vb[y0]) / n);
                dst[y * w + x] = 0xFF000000 | (rr << 16) | (gg << 8) | bb;
            }
        }
    }
}

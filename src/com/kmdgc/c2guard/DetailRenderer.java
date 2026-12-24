package com.kmdgc.c2guard;

import android.graphics.Canvas;

/**
 * 详细诊断视图：四栏均衡诊断面板（SHIELD 专版标签）。
 */
final class DetailRenderer {
    void draw(CanvasKit k, Canvas c, ScreenModel m, Palette pal) {
        String[] labels = {"承压提醒线", "交换警戒线", "紧急内存线", "引擎开销"};
        int[] cols = {pal.accent, pal.indigo, pal.orange, pal.green};
        float[] ratio = {0.38f, 0.64f, 0.24f, 0.12f};
        float w = 264f, step = 280f, x0 = 88f, top = 352f, bot = 530f;

        for (int i = 0; i < 4; i++) {
            float l = x0 + i * step, r = l + w;
            if (pal.glass) {
                k.round(c, l, top, r, bot, 24f, pal.light ? 0x2EFFFFFF : 0x2A1E2536);
                k.strokeRound(c, l, top, r, bot, 24f, pal.light ? 0x4DFFFFFF : 0x26FFFFFF, 1f);
            } else {
                k.round(c, l, top, r, bot, 14f, pal.card2);
            }

            k.circle(c, l + 24f, top + 32f, 4f, cols[i]);
            k.txtBoxL(c, labels[i], l + 36f, top + 37f, w - 52f, 14f, pal.label2, 1);

            k.txtBoxL(c, m.diagBig[i], l + 22f, top + 96f, w - 40f, 30f, pal.label, 4);
            k.txtBoxL(c, m.diagSub[i], l + 22f, top + 128f, w - 40f, 12f, pal.label2, 0);

            float bx = l + 22f, bw = w - 44f, by = bot - 24f;
            int trackCol = pal.glass ? (pal.light ? 0x263C3C43 : 0x30FFFFFF) : pal.trackOff;
            k.round(c, bx, by, bx + bw, by + 5f, 2.5f, trackCol);
            k.round(c, bx, by, bx + bw * ratio[i], by + 5f, 2.5f, cols[i]);
        }
    }
}

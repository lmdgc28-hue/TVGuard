package com.kmdgc.c2guard;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

import java.util.Locale;

/**
 * v5.5 主界面：5 个恰到好处的主题分隔模块（4 个指标方块 + 1 个趋势/诊断大方块）+ 底部悬浮液态玻璃 Dock。
 * - 苹果小组件式信息层级：单一色系数值与细滑轨、大量留白、无贴纸彩色图标方块。
 * - 「守护趋势 / 详细诊断」分段开关可直接被遥控器聚焦选中（主界面按上键移焦点上去，高亮蓝框 + OK/左右切换）。
 * - 底部 Dock 选中胶囊使用 dockFocusX 平滑横向滑动（iOS Tab Bar 式连贯运动）。
 */
final class DashboardRenderer {
    private static final String[] SEG_LABELS = {"守护趋势", "详细诊断"};
    private static final int TEAL = 0xFF32ADE6;
    private static final int ICE = 0xFF64D2FF;

    float dockFocusX = 213f; // smooth position driven by DashboardView global animation engine
    float cardFocusX = 200f; // smooth X of top-card focus ring

    private final DetailRenderer detailRenderer = new DetailRenderer();
    private final Path chartPath = new Path();
    private final Path chartA = new Path();
    private final Path chartD = new Path();
    private final Paint dashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path dashPath = new Path();
    private final android.graphics.RectF transLayerRf = new android.graphics.RectF(76f, 298f, 1204f, 568f);
    private final android.graphics.DashPathEffect dashEffect = new android.graphics.DashPathEffect(new float[]{4f, 5f}, 0f);

    static final float[] CARD_XS = {64f, 357f, 650f, 943f};
    static final float CARD_W = 273f, CARD_T = 100f, CARD_H = 164f;

    void draw(CanvasKit k, Canvas c, ScreenModel m, boolean detail, float enterElapsed, float enterSpan, float ambientTime,
              boolean ambientFull, float ringAnim, float stackAnim, float detailAnim, float autoToggleAnim,
              float[] focusAnim, float[] pressAnim, int focus, boolean overlayOpen, boolean pendingCommand,
              boolean segFocused, float segFocusAnim, int topFocus, float topFocusAnim, float topFocusPos) {
        Palette pal = k.pal;
        float driftX = ambientFull && pal.glass ? (float) Math.sin(ambientTime * 0.35) * 4f : 0f;
        float driftY = ambientFull && pal.glass ? (float) Math.cos(ambientTime * 0.28) * 3f : 0f;
        pal.drawBackground(c, driftX, driftY);

        drawHeader(k, c, m, pal);
        drawMetricCards(k, c, m, pal, topFocus >= 0, topFocusPos, topFocusAnim);

        drawTrendBlock(k, c, m, pal, detailAnim, segFocused, segFocusAnim, overlayOpen,
                topFocus >= 0, topFocus == 4);
        drawDock(k, c, m, pal, focusAnim, pressAnim, overlayOpen, Math.max(segFocusAnim, topFocus >= 0 ? topFocusAnim : 0f));
    }

    /** 卡片自定义按钮矩形（供渲染与遥控器焦点共用同一几何常量）。 */
    static float customBtnR(float statusPillLeft) { return statusPillLeft - 14f; }
    static float customBtnL(float r) { return r - 152f; }

    private int c2(Palette pal) { return pal.label2; }

    private void drawHeader(CanvasKit k, Canvas c, ScreenModel m, Palette pal) {
        k.txtBoxL(c, "TV 流畅守护", 64f, 54f, 460f, 30f, pal.label, 4);
        k.txtBoxL(c, m.subtitleText, 64f, 80f, 640f, 13.5f, pal.label2, 1);

        int capBg = pal.glass ? (pal.light ? 0xF2FFFFFF : 0xE6222634) : (pal.light ? 0xFFE8F5EC : pal.card);
        int textCol = m.statusOk ? (pal.light ? 0xFF1A7F37 : pal.green) : (pal.light ? 0xFFC93400 : pal.orange);
        float tw = k.measure(m.statusText, 13f, 4);
        float pillW = Math.min(260f, tw + 44f);
        float x1 = 1216f, x0 = x1 - pillW;

        float br = customBtnR(x0), bl = customBtnL(br);
        if (pal.glass) {
            pal.drawGlassSurface(c, bl, 31f, br, 67f, 18f, 1f);
        } else {
            k.round(c, bl, 31f, br, 67f, 18f, pal.card);
        }
        Icons.glyph(k, c, Icons.SLIDERS, bl + 22f, 49f, 8.5f, pal.accent);
        k.txtBoxL(c, "自定义卡片", bl + 38f, 53.5f, br - bl - 50f, 13f, pal.label, 4);

        k.round(c, x0, 31f, x1, 67f, 18f, capBg);
        if (pal.glass) k.strokeRound(c, x0, 31f, x1, 67f, 18f, pal.light ? 0x1A000000 : 0x1AFFFFFF, 1f);
        k.circle(c, x0 + 18f, 49f, 4.5f, m.statusOk ? pal.green : pal.orange);
        k.txtBoxL(c, m.statusText, x0 + 29f, 53.5f, pillW - 38f, 13f, textCol, 4);
    }

    private void drawMetricCards(CanvasKit k, Canvas c, ScreenModel m, Palette pal, boolean cardFocActive, float topFocusPos, float topFocusAnim) {
        float t = CARD_T, h = CARD_H, w = CARD_W;
        float rad = pal.glass ? 28f : 16f;
        int trackCol = pal.glass ? (pal.light ? 0x2E3C3C43 : 0x38FFFFFF) : pal.trackOff;

        for (int i = 0; i < 4; i++) {
            float x = CARD_XS[i];
            k.card(c, x, t, x + w, t + h, rad);
            ScreenModel.CardData cd = m.cards[i];
            String label = cd.label, val = cd.val, unit = cd.unit, sub = cd.sub, rightTop = cd.rightTop;
            float barRatio = cd.ratio;
            int barCol = cd.barKind == 2 ? pal.orange : pal.accent;

            Icons.glyph(k, c, cd.glyph, x + 28f, t + 29f, 7.2f, barCol);
            k.txtBoxL(c, label, x + 40f, t + 34f, 132f, 14.5f, pal.label2, 2);
            if (rightTop != null && rightTop.length() > 0) {
                k.txtBoxR(c, rightTop, x + w - 22f, t + 33.5f, 96f, 12.5f, pal.label2, 1);
            }
            k.valueUnit(c, val, unit, x + 22f, t + 92f, 44f, 18f, pal.label, pal.label2, x + w - 20f);

            float bx = x + 22f, bw = w - 44f, by = t + 111f;
            k.round(c, bx, by, bx + bw, by + 6f, 3f, trackCol);
            if (barRatio > 0.005f) k.round(c, bx, by, bx + Math.max(4f, bw * barRatio), by + 6f, 3f, barCol);

            k.txtBoxL(c, sub, bx, t + 142f, bw, 13f, pal.label2, 1);
        }

        // Continuous morphing blue focus ring from cards 0..3 to custom button slot 4 (clear at 10-foot distance)
        if (cardFocActive && topFocusAnim > 0.01f) {
            float p = Math.max(0f, Math.min(4f, topFocusPos));
            float cxCard = lerp(CARD_XS[0], CARD_XS[3], p / 3f) + w * 0.5f;
            float tw2 = k.measure(m.statusText, 13f, 4);
            float x0Status = 1216f - Math.min(260f, tw2 + 44f);
            float br = customBtnR(x0Status), bl = customBtnL(br);
            float btnCx = (bl + br) * 0.5f, btnW = br - bl;

            float b = Math.max(0f, Math.min(1f, p - 3f));
            float cx = lerp(cxCard, btnCx, b), ww = lerp(w, btnW, b);
            float tt = lerp(t, 31f, b), hh = lerp(h, 36f, b), rr = lerp(rad, 18f, b) + 5f;
            float a = Colors.clamp01(topFocusAnim);
            k.strokeRound(c, cx - ww / 2f - 6f, tt - 6f, cx + ww / 2f + 6f, tt + hh + 6f, rr + 1f, Colors.withAlpha(pal.accent, (int) (55 * a)), 8f);
            k.strokeRound(c, cx - ww / 2f - 5f, tt - 5f, cx + ww / 2f + 5f, tt + hh + 5f, rr, Colors.withAlpha(pal.accent, (int) (255 * a)), 3.2f);
        }
    }

    private void drawTrendBlock(CanvasKit k, Canvas c, ScreenModel m, Palette pal, float detailAnim,
                                boolean segFocused, float segFocusAnim, boolean overlayOpen,
                                boolean topCardZone, boolean customBtnFoc) {
        k.card(c, 64f, 286f, 1216f, 574f, pal.glass ? 32f : 16f);

        // Content slides with cheap axis-aligned scissor clip (no 4K saveLayerAlpha offscreen FBO)
        int cs = c.save();
        c.clipRect(76f, 294f, 1204f, 568f);
        if (detailAnim < 0.998f) drawLegendAndPlot(k, c, m, pal, detailAnim);
        if (detailAnim > 0.002f) drawDetailContent(k, c, m, pal, detailAnim);
        c.restoreToCount(cs);

        float segPos = Colors.clamp01(detailAnim);
        k.segmented(c, 88f, 304f, 236f, 36f, SEG_LABELS, segPos);
        float sf = Colors.clamp01(segFocusAnim);
        if (sf > 0.01f) {
            int ringA = (int) (sf * 255f);
            k.strokeRound(c, 82f, 298f, 330f, 346f, 25f, Colors.withAlpha(pal.accent, (int) (ringA * 0.25f)), 7f);
            k.strokeRound(c, 82f, 298f, 330f, 346f, 25f, Colors.withAlpha(pal.accent, ringA), 2.8f);
        }

        if (customBtnFoc) {
            k.txtBoxL(c, "按 OK 打开卡片自定义（更换 / 添加指标卡）", 344f, 327f, 490f, 12.5f, pal.label2, 1);
        } else if (topCardZone) {
            k.txtBoxL(c, "OK 自定义更换此卡 · 右键到「自定义卡片」钮 · 下键回分段", 344f, 327f, 500f, 12f, pal.label2, 1);
        } else if (sf >= 0.5f && !overlayOpen) {
            k.txtBoxL(c, "左右键切换视图  ·  上键去自定义卡片  ·  下键回 Dock", 344f, 327f, 500f, 12f, pal.accent, 2);
        } else if (!overlayOpen) {
            k.txtBoxL(c, m.trendMeta, 344f, 327f, 470f, 12.5f, pal.label2, 1);
        }
    }

    private void drawLegendAndPlot(CanvasKit k, Canvas c, ScreenModel m, Palette pal, float t) {
        float dx = -t * 28f;
        c.save();
        c.translate(dx, 0f);
        k.circle(c, 864f, 321.5f, 3.2f, pal.accent);
        k.txtBoxL(c, "可用", 876f, 326f, 34f, 12.5f, c2(pal), 0);
        k.txtBoxL(c, m.availNumText + " GiB", 918f, 326f, 94f, 12.5f, pal.label, 1);

        k.circle(c, 1036f, 321.5f, 3.2f, TEAL);
        k.txtBoxL(c, "Swap", 1042f, 326f, 38f, 12.5f, c2(pal), 0);
        k.txtBoxL(c, m.dmaNumText + " MiB", 1084f, 326f, 110f, 12.5f, pal.label, 1);

        drawTrendPlot(k, c, m, pal);

        k.txtBoxL(c, m.lastActionLine, 88f, 556f, 680f, 12f, c2(pal), 1);
        k.txtBoxR(c, m.scaleShortText, 1184f, 556f, 430f, 12.5f, pal.label2, 1);
        c.restore();
    }

    private void drawDetailContent(CanvasKit k, Canvas c, ScreenModel m, Palette pal, float t) {
        float dx = (1f - t) * 28f;
        c.save();
        c.translate(dx, 0f);
        k.txtBoxR(c, "阈值与引擎开销 · 实时", 1184f, 327f, 360f, 12f, c2(pal), 0);
        detailRenderer.draw(k, c, m, pal);
        k.txtBoxL(c, m.detailLineLeft, 88f, 556f, 680f, 12f, c2(pal), 1);
        k.txtBoxR(c, m.detailLineRight, 1184f, 556f, 390f, 11.5f, c2(pal), 0);
        c.restore();
    }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }

    private void drawTrendPlot(CanvasKit k, Canvas c, ScreenModel m, Palette pal) {
        float left = 96f, right = 1184f;
        float topA = 348f, botA = 426f, topD = 444f, botD = 522f; // two independent dual tracks, 18px clear gap
        int gridCol = pal.glass ? (pal.light ? 0x223C3C43 : 0x24FFFFFF) : pal.sep;
        dashPaint.setStyle(Paint.Style.STROKE); dashPaint.setStrokeWidth(1f); dashPaint.setColor(gridCol);
        dashPaint.setPathEffect(dashEffect);
        dashPath.reset();
        for (int t = 0; t < 2; t++) {
            float t0 = t == 0 ? topA : topD, t1 = t == 0 ? botA : botD;
            for (int i = 0; i < 3; i++) {
                float y = t0 + (t1 - t0) * i / 2f;
                dashPath.moveTo(left, y); dashPath.lineTo(right, y);
            }
        }
        c.drawPath(dashPath, dashPaint);
        dashPaint.setPathEffect(null);

        int n = m.history.size();
        int start = m.windowStart;
        int cnt = n - start;
        if (cnt <= 1) {
            k.txtBoxC(c, "正在积累趋势数据 · 守护每次巡检自动采样", 640f, 448f, 520f, 14f, pal.label2, 1);
            return;
        }
        autoRange(m.history, start, cnt, 0, 65536f, rngA);
        autoRange(m.history, start, cnt, 1, 8192f, rngD);
        float w = right - left;
        buildTrackSmooth(chartA, m.history, start, cnt, 0, left, botA, w, botA - topA, rngA[0], rngA[1]);
        buildTrackSmooth(chartD, m.history, start, cnt, 1, left, botD, w, botD - topD, rngD[0], rngD[1]);

        pal.fillChartArea(c, chartA, left, topA, right, botA, false, chartPath);
        pal.fillChartArea(c, chartD, left, topD, right, botD, true, chartPath);

        k.p.setShader(null); k.p.setStyle(Paint.Style.STROKE);
        k.p.setStrokeCap(Paint.Cap.ROUND); k.p.setStrokeJoin(Paint.Join.ROUND);
        k.p.setStrokeWidth(5.5f); k.p.setColor(pal.glass ? (pal.light ? 0x66FFFFFF : 0x44000000) : 0x55FFFFFF);
        c.drawPath(chartA, k.p);
        k.p.setStrokeWidth(3f); k.p.setColor(pal.accent);
        c.drawPath(chartA, k.p);

        k.p.setStrokeWidth(5f); k.p.setColor(pal.glass ? (pal.light ? 0x55FFFFFF : 0x40000000) : 0x44FFFFFF);
        c.drawPath(chartD, k.p);
        k.p.setStrokeWidth(3f); k.p.setColor(TEAL);
        c.drawPath(chartD, k.p);
        k.p.setStyle(Paint.Style.FILL); k.p.setStrokeCap(Paint.Cap.BUTT); k.p.setStrokeJoin(Paint.Join.MITER);

        float[] last = m.history.get(n - 1);
        float ya = botA - Colors.clamp01((last[0] - rngA[0]) / (rngA[1] - rngA[0])) * (botA - topA);
        float yd = botD - Colors.clamp01((last[1] - rngD[0]) / (rngD[1] - rngD[0])) * (botD - topD);
        k.circle(c, right - 1f, ya, 3.6f, pal.accent);
        k.circle(c, right - 1f, yd, 3.6f, TEAL);
    }

    private final float[] rngA = new float[2], rngD = new float[2];
    private static void autoRange(java.util.List<float[]> hist, int start, int cnt, int series, float minSpan, float[] out) {
        float mn = Float.MAX_VALUE, mx = -Float.MAX_VALUE;
        for (int i = 0; i < cnt; i++) {
            float v = hist.get(start + i)[series];
            if (v < mn) mn = v;
            if (v > mx) mx = v;
        }
        float span = mx - mn;
        if (span < minSpan) span = minSpan;
        float pad = span * 0.20f;
        float lo = mn - pad; if (lo < 0f) lo = 0f;
        out[0] = lo; out[1] = lo + span + 2f * pad;
    }

    private void buildTrackSmooth(Path path, java.util.List<float[]> history, int start, int cnt, int series,
                                  float left, float bottom, float w, float h, float lo, float hi) {
        path.reset();
        if (cnt < 2 || hi <= lo) return;
        float[] first = history.get(start);
        float v0 = series == 0 ? first[0] : first[1];
        float prevY = bottom - Colors.clamp01((v0 - lo) / (hi - lo)) * h, prevX = left;
        path.moveTo(left, prevY);
        for (int i = 1; i < cnt; i++) {
            float[] v = history.get(start + i);
            float value = series == 0 ? v[0] : v[1];
            float x = left + w * i / (cnt - 1);
            float y = bottom - Colors.clamp01((value - lo) / (hi - lo)) * h;
            float mx = (prevX + x) * 0.5f;
            path.cubicTo(mx, prevY, mx, y, x, y);
            prevX = x; prevY = y;
        }
    }

    private void buildSmooth(Path path, java.util.List<float[]> history, int start, int cnt, int series, float left, float bottom, float w, float h, float axis) {
        path.reset();
        if (cnt < 2 || axis <= 0f) return;
        float[] first = history.get(start);
        float prevVal = series == 0 ? first[0] : first[1];
        float prevY = bottom - Colors.clamp01(prevVal / axis) * h;
        float prevX = left;
        path.moveTo(left, prevY);
        for (int i = 1; i < cnt; i++) {
            float[] v = history.get(start + i);
            float value = series == 0 ? v[0] : v[1];
            float x = left + w * i / (cnt - 1);
            float y = bottom - Colors.clamp01(value / axis) * h;
            float mx = (prevX + x) * 0.5f;
            path.cubicTo(mx, prevY, mx, y, x, y);
            prevX = x; prevY = y;
        }
    }

    private void drawDock(CanvasKit k, Canvas c, ScreenModel m, Palette pal, float[] focusAnim, float[] pressAnim,
                          boolean overlayOpen, float segFocusAnim) {
        float l = 152f, t = 594f, r = 1128f, b = 698f; // 976 x 104 floating Dock
        if (pal.glass) {
            pal.drawGlassSurface(c, l, t, r, b, 38f, 1f);
        } else {
            k.round(c, l + 2f, t + 8f, r - 2f, b + 10f, 26f, 0x14000000);
            k.round(c, l, t, r, b, 24f, pal.card);
            k.line(c, l + 24f, t, r - 24f, t, pal.groupSep, 1f);
        }

        // tvOS-style unmistakable systemBlue focus capsule gliding across Dock items
        float dAlpha = overlayOpen ? 0f : (1f - Colors.clamp01(segFocusAnim));
        if (dAlpha > 0.01f) {
            float bx = dockFocusX - 56f, by = 602f, bw = 112f, bh = 88f;
            k.round(c, bx + 1f, by + 4f, bx + bw + 1f, by + bh + 6f, 27f, Colors.withAlpha(pal.accent, (int) (46 * dAlpha)));
            k.round(c, bx, by, bx + bw, by + bh, 26f, Colors.withAlpha(pal.accent, (int) (245 * dAlpha)));
            k.strokeRound(c, bx, by, bx + bw, by + bh, 26f, Colors.withAlpha(0xFFFFFFFF, (int) ((pal.light ? 150 : 80) * dAlpha)), 1.3f);
        }

        int[] glyphs = {Icons.SHIELD, Icons.REFRESH, Icons.SPEAKER, m.paused ? Icons.PLAY : Icons.PAUSE,
                Icons.CLEAN, Icons.SLIDERS, Icons.BT, Icons.PALETTE};
        int normalGlyph = pal.light ? 0xFF2C2C32 : 0xFFECEEF4;

        for (int i = 0; i < 8; i++) {
            float cx = 213f + i * 122f;
            float prox = dAlpha * Colors.clamp01(1f - Math.abs(dockFocusX - cx) / 60f);
            if (pressAnim[i] > 0.01f) k.circle(c, cx, 634f, 17f, Colors.withAlpha(0xFFFFFFFF, (int)(pressAnim[i] * 60)));
            int glyphCol = Colors.blend(normalGlyph, 0xFFFFFFFF, prox);
            Icons.glyph(k, c, glyphs[i], cx, 632f, 10.6f, glyphCol);
            int labelCol = Colors.blend(c2(pal), 0xFFFFFFFF, prox);
            k.txtBoxC(c, m.btnLabel[i], cx, 670f, 106f, 13.5f, labelCol, prox > 0.6f ? 4 : 1);
        }
    }
}

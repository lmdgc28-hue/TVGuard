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

    // 底部 2×2 功能入口卡片：承接趋势长条缩短后空出的区域，遥控器方向键切换、OK 直接打开对应诊断页
    static final int FEATURE_COUNT = 4;
    static final float FEAT_T = 430f, FEAT_H = 68f, FEAT_W = 564f;
    static final float[] FEAT_XS = {64f, 652f};
    static final float[] FEAT_YS = {430f, 506f};
    static final String[] FEAT_TITLES = {"双路径与安全", "清理与体检", "健康与网络", "崩溃与用量"};
    static final int[] FEAT_GLYPHS = {Icons.SHIELD, Icons.CLEAN, Icons.GAUGE, Icons.DOC};
    private final String[] featValues = {"L1 完整 · Root 开", "可清 0M · 0 个", "健康与网络", "记录与导出"};
    private final String[] featSubs = {"只读关 · 熔断 0 · 恢复快照 0", "24h 体检 0 次 · 系统日志归因", "网络 · DNS · 热检查 · AFR", "崩溃记录 · 应用用量 · 导出"};
    void setFeatureData(String[] values, String[] subs) {
        if (values != null) for (int i = 0; i < FEATURE_COUNT && i < values.length; i++) if (values[i] != null && !values[i].isEmpty()) featValues[i] = values[i];
        if (subs != null) for (int i = 0; i < FEATURE_COUNT && i < subs.length; i++) if (subs[i] != null && !subs[i].isEmpty()) featSubs[i] = subs[i];
    }
    // 中间趋势长条：原始 288px 高压缩到 134px，下方 430..574 整块区域交给 2×2 四张功能入口卡
    static final float TREND_TOP = 286f, TREND_BOT = 420f;

    void draw(CanvasKit k, Canvas c, ScreenModel m, boolean detail, float enterElapsed, float enterSpan, float ambientTime,
              boolean ambientFull, float ringAnim, float stackAnim, float detailAnim, float autoToggleAnim,
              float[] focusAnim, float[] pressAnim, int focus, boolean overlayOpen, boolean pendingCommand,
              boolean segFocused, float segFocusAnim, int topFocus, float topFocusAnim, float topFocusPos,
              int featFocus, float featFocusAnim, float[] featPressAnim) {
        Palette pal = k.pal;
        float driftX = ambientFull && pal.glass ? (float) Math.sin(ambientTime * 0.35) * 4f : 0f;
        float driftY = ambientFull && pal.glass ? (float) Math.cos(ambientTime * 0.28) * 3f : 0f;
        pal.drawBackground(c, driftX, driftY);

        drawHeader(k, c, m, pal);
        drawMetricCards(k, c, m, pal, topFocus >= 0, topFocusPos, topFocusAnim);
        drawTrendBlock(k, c, m, pal, detailAnim, segFocused, segFocusAnim, overlayOpen,
                featFocus >= 0 && !overlayOpen, topFocus >= 0, topFocus == 4);
        drawFeatureCards(k, c, pal, overlayOpen, featFocus, featFocusAnim, featPressAnim);
        drawDock(k, c, m, pal, focusAnim, pressAnim, overlayOpen,
                Math.max(segFocusAnim, Math.max(topFocus >= 0 ? topFocusAnim : 0f, featFocus >= 0 ? featFocusAnim : 0f)));
    }

    private void drawFeatureCards(CanvasKit k, Canvas c, Palette pal, boolean overlayOpen, int featFocus,
                                  float featFocusAnim, float[] featPressAnim) {
        float h = FEAT_H, w = FEAT_W;
        float rad = pal.glass ? 22f : 16f;
        for (int i = 0; i < FEATURE_COUNT; i++) {
            float x = FEAT_XS[i % 2], t = FEAT_YS[i / 2];
            k.card(c, x, t, x + w, t + h, rad);
            boolean foc = featFocus == i && !overlayOpen;
            float fa = foc ? Colors.clamp01(featFocusAnim) : 0f;
            float press = featPressAnim != null ? Colors.clamp01(featPressAnim[i]) : 0f;
            if (press > 0.01f) {
                k.round(c, x + 3f, t + 3f, x + w - 3f, t + h - 3f, rad - 2f, Colors.withAlpha(pal.accent, (int) (30 * press)));
            }
            // 圆角图标底 + 细线图标；68px 横向条：标题 + 状态值同一行，说明在第二行
            k.round(c, x + 22f, t + 15f, x + 60f, t + 53f, 12f,
                    pal.glass ? Colors.withAlpha(pal.accent, 38) : Colors.blend(pal.card, pal.accent, 0.14f));
            Icons.glyph(k, c, FEAT_GLYPHS[i], x + 41f, t + 34f, 7.2f, pal.accent);
            k.txtBoxL(c, FEAT_TITLES[i], x + 72f, t + 29f, 210f, 14.5f, pal.label, 4);
            k.txtBoxR(c, featValues[i], x + w - 44f, t + 29f, 228f, 12.5f, pal.accent, 4);
            k.txtBoxL(c, featSubs[i], x + 72f, t + 51f, w - 98f, 11.5f, pal.label2, 1);
            k.txtBoxR(c, "›", x + w - 20f, t + 39f, 24f, 24f, pal.accent, 2);
            if (fa > 0.01f) {
                k.strokeRound(c, x - 5f, t - 5f, x + w + 5f, t + h + 5f, rad + 5f, Colors.withAlpha(pal.accent, (int) (55 * fa)), 7f);
                k.strokeRound(c, x - 4f, t - 4f, x + w + 4f, t + h + 4f, rad + 4f, Colors.withAlpha(pal.accent, (int) (255 * fa)), 3f);
            }
        }
    }

    /** 卡片自定义按钮矩形（供渲染与遥控器焦点共用同一几何常量）。 */
    static float customBtnR(float statusPillLeft) { return statusPillLeft - 14f; }
    static float customBtnL(float r) { return r - 152f; }

    private int c2(Palette pal) { return pal.label2; }

    private void drawHeader(CanvasKit k, Canvas c, ScreenModel m, Palette pal) {
        // 暖沙主题的标题色：浅色用暖炭棕而非纯黑，深色用暖白；副标题同步用暖灰，避免冷黑/荧光绿跳色
        int titleCol = pal.light ? 0xFF2E2823 : 0xFFF7F4EF;
        int subCol = pal.light ? 0xFF6E655C : pal.label2;
        k.txtBoxL(c, "TV 流畅守护", 64f, 54f, 460f, 30f, titleCol, 4);
        k.txtBoxL(c, m.subtitleText, 64f, 80f, 640f, 13.5f, subCol, 1);

        int capBg = pal.glass ? (pal.light ? 0xF2FFFFFF : 0xE6222634) : (pal.light ? 0xFFF3EEE7 : pal.card);
        // 状态胶囊：文字统一用主题中性色，仅靠左侧圆点表达正常/告警（iOS 风格，不再整段绿色文字）
        int textCol = pal.light ? 0xFF3D362F : pal.label;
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
        k.txtBoxL(c, "自定义卡片", bl + 38f, 53.5f, br - bl - 50f, 13f, pal.light ? 0xFF3D362F : pal.label, 4);

        k.round(c, x0, 31f, x1, 67f, 18f, capBg);
        if (pal.glass) k.strokeRound(c, x0, 31f, x1, 67f, 18f, pal.light ? 0x1A000000 : 0x1AFFFFFF, 1f);
        if (!m.statusOk) k.round(c, x0, 31f, x1, 67f, 18f, pal.light ? 0x14FF9500 : 0x26FF9F0A);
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

    // 顶部行：分段控件 + 提示/元信息 + 图例（压缩到 162px 高的紧凑趋势长条：约占原 288px 的 2/3）
    private static final float SEG_L = 86f, SEG_T = TREND_TOP + 8f, SEG_R = 232f, SEG_B = TREND_TOP + 40f;
    private static final float ROW_BASE = TREND_TOP + 30f;
    private static final float PLOT_L = 96f, PLOT_R = 1184f;
    private static final float TRACK_A_T = TREND_TOP + 46f, TRACK_A_B = TREND_TOP + 70f;
    private static final float TRACK_D_T = TREND_TOP + 76f, TRACK_D_B = TREND_TOP + 100f;
    private static final float FOOT_BASE = TREND_TOP + 124f;

    private void drawTrendBlock(CanvasKit k, Canvas c, ScreenModel m, Palette pal, float detailAnim,
                                boolean segFocused, float segFocusAnim, boolean overlayOpen,
                                boolean featFocused, boolean topCardZone, boolean customBtnFoc) {
        k.card(c, 64f, TREND_TOP, 1216f, TREND_BOT, pal.glass ? 30f : 16f);

        // Content slides with cheap axis-aligned scissor clip (no 4K saveLayerAlpha offscreen FBO)
        int cs = c.save();
        c.clipRect(76f, TREND_TOP + 6f, 1204f, TREND_BOT - 6f);
        if (detailAnim < 0.998f) drawLegendAndPlot(k, c, m, pal, detailAnim);
        if (detailAnim > 0.002f) drawDetailContent(k, c, m, pal, detailAnim);
        c.restoreToCount(cs);

        float segPos = Colors.clamp01(detailAnim);
        k.segmented(c, SEG_L, SEG_T, SEG_R - SEG_L, SEG_B - SEG_T, SEG_LABELS, segPos);
        float sf = Colors.clamp01(segFocusAnim);
        if (sf > 0.01f) {
            int ringA = (int) (sf * 255f);
            k.strokeRound(c, SEG_L - 6f, SEG_T - 6f, SEG_R + 6f, SEG_B + 6f, 25f, Colors.withAlpha(pal.accent, (int) (ringA * 0.25f)), 7f);
            k.strokeRound(c, SEG_L - 5f, SEG_T - 5f, SEG_R + 5f, SEG_B + 5f, 24f, Colors.withAlpha(pal.accent, ringA), 2.8f);
        }

        if (featFocused) {
            k.txtBoxL(c, "OK 打开对应页面  ·  方向键切换入口  ·  上键回分段  ·  下键回 Dock", 252f, ROW_BASE, 600f, 12.5f, pal.accent, 2);
        } else if (customBtnFoc) {
            k.txtBoxL(c, "按 OK 打开卡片自定义（更换 / 添加指标卡）", 252f, ROW_BASE, 520f, 12.5f, pal.label2, 1);
        } else if (topCardZone) {
            k.txtBoxL(c, "OK 自定义更换此卡 · 右键到「自定义卡片」钮 · 下键回分段", 252f, ROW_BASE, 540f, 12f, pal.label2, 1);
        } else if (sf >= 0.5f && !overlayOpen) {
            k.txtBoxL(c, "左右键切换视图  ·  上键去自定义卡片  ·  下键去功能入口", 252f, ROW_BASE, 560f, 12f, pal.accent, 2);
        } else if (!overlayOpen) {
            k.txtBoxL(c, m.trendMeta, 252f, ROW_BASE, 540f, 12.5f, pal.label2, 1);
        }
    }

    private void drawLegendAndPlot(CanvasKit k, Canvas c, ScreenModel m, Palette pal, float t) {
        float dx = -t * 24f;
        c.save();
        c.translate(dx, 0f);
        k.circle(c, 898f, ROW_BASE - 4.2f, 3.2f, pal.accent);
        k.txtBoxL(c, "可用", 908f, ROW_BASE, 34f, 12.5f, c2(pal), 0);
        k.txtBoxL(c, m.availNumText + " GiB", 942f, ROW_BASE, 76f, 12.5f, pal.label, 1);

        k.circle(c, 1030f, ROW_BASE - 4.2f, 3.2f, TEAL);
        k.txtBoxL(c, "Swap", 1040f, ROW_BASE, 40f, 12.5f, c2(pal), 0);
        k.txtBoxR(c, m.dmaNumText + " MiB", 1184f, ROW_BASE, 88f, 12.5f, pal.label, 1);

        drawTrendPlot(k, c, m, pal);

        k.txtBoxL(c, m.lastActionLine, 88f, FOOT_BASE, 700f, 12f, c2(pal), 1);
        k.txtBoxR(c, m.scaleShortText, 1184f, FOOT_BASE, 420f, 12.5f, pal.label2, 1);
        c.restore();
    }

    private void drawDetailContent(CanvasKit k, Canvas c, ScreenModel m, Palette pal, float t) {
        float dx = (1f - t) * 24f;
        c.save();
        c.translate(dx, 0f);
        k.txtBoxR(c, "阈值与引擎开销 · 实时", 1184f, ROW_BASE, 360f, 12f, c2(pal), 0);
        detailRenderer.draw(k, c, m, pal);
        k.txtBoxL(c, m.detailLineLeft, 88f, FOOT_BASE, 700f, 12f, c2(pal), 1);
        k.txtBoxR(c, m.detailLineRight, 1184f, FOOT_BASE, 420f, 11.5f, c2(pal), 0);
        c.restore();
    }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }

    private void drawTrendPlot(CanvasKit k, Canvas c, ScreenModel m, Palette pal) {
        float left = PLOT_L, right = PLOT_R;
        float topA = TRACK_A_T, botA = TRACK_A_B, topD = TRACK_D_T, botD = TRACK_D_B; // two independent dual tracks, 8px clear gap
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
            k.txtBoxC(c, "正在积累趋势数据 · 守护每次巡检自动采样", 640f, (topA + botD) * 0.5f + 4f, 520f, 13.5f, pal.label2, 1);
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
        k.circle(c, right - 1f, ya, 3.4f, pal.accent);
        k.circle(c, right - 1f, yd, 3.4f, TEAL);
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

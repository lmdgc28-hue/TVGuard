package com.kmdgc.c2guard;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;

/**
 * 主页静态美学重构（暖沙浅色 + iOS 27 磨砂玻璃 + systemBlue）：
 * 无干扰页头（标题 + 单行副文案 + 右侧状态胶囊）→ 4 张等宽指标卡（图标方块 + 标签 + 状态字 + 大数字 + 细进度轨）
 * → 宽趋势卡（分段控件 + 简短状态 + 图例 + 无冗余操作提示的图表区）
 * → 4 张横向等宽入口卡（与指标卡同列网格对齐，图标 + 标题 + 主值两行结构，不再三行挤小字）
 * → 5 项悬浮 Dock（严格 x=56..1224 与内容左右对齐，滑动胶囊 + 全端唯一 focusRing）。
 */
final class DashboardRenderer {
    private static final String[] SEG_LABELS = {"守护趋势", "详细诊断"};

    float dockFocusX = 172.8f;

    // ---------- Layout grid (1280×720 canvas, 统一 20px 纵向呼吸间距，20px 卡片横向间距) ----------
    static final float SAFE_L = 56f, SAFE_R = 1224f, CONTENT_W = SAFE_R - SAFE_L;
    static final float CARD_GAP = 20f;
    static final float CARD_W = (CONTENT_W - 3f * CARD_GAP) / 4f; // 277f
    static final float[] CARD_XS = {SAFE_L, SAFE_L + (CARD_W + CARD_GAP), SAFE_L + 2f * (CARD_W + CARD_GAP), SAFE_L + 3f * (CARD_W + CARD_GAP)};

    static final float TOP_L = SAFE_L, TOP_T = 22f, TOP_R = SAFE_R;

    static final float CARD_T = 96f, CARD_H = 150f;

    static final float TREND_L = SAFE_L, TREND_T = 266f, TREND_R = SAFE_R, TREND_B = 434f;
    static final float PLOT_L = TREND_L + 28f, PLOT_R = TREND_R - 28f, PLOT_T = TREND_T + 64f, PLOT_B = TREND_B - 42f;
    static final float SEG_W = 196f, SEG_H = 36f, SEG_L = TREND_L + 22f, SEG_R = SEG_L + SEG_W, SEG_T = TREND_T + 16f;

    static final int FEATURE_COUNT = 4;
    static final float FEAT_T = 454f, FEAT_H = 124f, FEAT_W = CARD_W;
    static final float[] FEAT_XS = CARD_XS;

    static final float DOCK_L = SAFE_L, DOCK_T = 598f, DOCK_R = SAFE_R, DOCK_B = 692f;
    static final int DOCK_COUNT = 5;
    static final float DOCK_SLOT = CONTENT_W / DOCK_COUNT;
    static final float DOCK_FIRST_X = DOCK_L + DOCK_SLOT * 0.5f;

    static final String[] FEAT_TITLES = {"双路径与安全", "清理与体检", "健康与网络", "崩溃与用量"};
    static final int[] FEAT_GLYPHS = {Icons.SHIELD, Icons.CLEAN, Icons.GAUGE, Icons.DOC};

    private final String[] featValues = {"L1 完整，Root 开", "可清 0M，0 个", "网络 — ms", "记录与导出"};

    // Reusable render buffers: zero heap allocation per frame during chart animation / focus moves
    private final Path chartAPath = new Path(), chartDPath = new Path(), areaPath = new Path();
    private final float[] rngABuf = new float[2], rngDBuf = new float[2];
    private final android.graphics.Matrix areaMat = new android.graphics.Matrix();
    private LinearGradient areaGrad1, areaGrad2;
    private int areaKey1 = -1, areaKey2 = -1;
    private static final String[] DETAIL_LABELS = {"承压提醒线", "交换警戒线", "紧急内存线", "引擎开销"};
    private static final int[] DOCK_GLYPHS = {Icons.CLEAN, Icons.PAUSE, Icons.GAUGE, Icons.GEAR, Icons.PALETTE};

    void setFeatureData(String[] values) {
        if (values != null) for (int i = 0; i < FEATURE_COUNT && i < values.length; i++) {
            if (values[i] != null && !values[i].isEmpty()) featValues[i] = values[i];
        }
    }

    void draw(CanvasKit k, Canvas c, ScreenModel m, float detailAnim,
              float[] pressAnim, boolean overlayOpen, boolean segFocused, float segFocusAnim,
              int topFocus, float topFocusAnim, float topFocusPos, int featFocus, float featFocusAnim,
              float[] featPressAnim) {
        Palette pal = k.pal;
        final UiTokens.Scheme s = UiTokens.scheme(pal.light);
        // 静态秩序：去掉壁纸 sin/cos 微漂移装饰动效
        pal.drawBackground(c, 0f, 0f);

        drawTopBar(k, c, m, pal, s);
        drawMetricCards(k, c, m, pal, s, overlayOpen, topFocus, topFocusPos, topFocusAnim);
        drawTrendCard(k, c, m, pal, s, detailAnim, segFocused, segFocusAnim, overlayOpen);
        drawFeatureCards(k, c, pal, s, overlayOpen, featFocus, featFocusAnim, featPressAnim);
        drawDock(k, c, m, pal, s, pressAnim, overlayOpen, segFocusAnim);
    }

    // ---------------- TopBar ----------------
    private float statusPillW(CanvasKit k, String statusText) {
        float tw = k.measure(statusText == null ? "" : statusText, UiTokens.FS_BODY, 2);
        return Math.max(128f, Math.min(300f, tw + 52f));
    }

    private void drawTopBar(CanvasKit k, Canvas c, ScreenModel m, Palette pal, UiTokens.Scheme s) {
        k.txtBoxL(c, "TV 流畅守护", TOP_L, TOP_T + 28f, 560f, UiTokens.FS_HEADLINE, s.textPrimary, 2);
        k.txtBoxL(c, m.subtitleText, TOP_L, TOP_T + 54f, 680f, UiTokens.FS_BODY, s.textSecondary, 0);

        float pillW = statusPillW(k, m.statusText);
        float pR = TOP_R, pL = pR - pillW, pT = TOP_T + 12f, pB = pT + 38f, cy = (pT + pB) * 0.5f;
        if (m.statusOk) {
            k.card(c, pL, pT, pR, pB, UiTokens.R_FULL);
        } else {
            k.round(c, pL, pT, pR, pB, UiTokens.R_FULL, s.warningContainer);
            k.strokeRound(c, pL, pT, pR, pB, UiTokens.R_FULL, Colors.withAlpha(s.warning, 120), UiTokens.STROKE_HAIRLINE);
        }
        k.circle(c, pL + 20f, cy, 4.2f, m.statusOk ? s.success : s.warning);
        k.txtBoxL(c, m.statusText, pL + 32f, cy + 4.8f, pillW - 44f, UiTokens.FS_BODY, s.textPrimary, 1);
    }

    // ---------------- Metric cards ----------------
    private void drawMetricCards(CanvasKit k, Canvas c, ScreenModel m, Palette pal, UiTokens.Scheme s,
                                 boolean overlayOpen, int topFocus, float topFocusPos, float topFocusAnim) {
        for (int i = 0; i < 4; i++) {
            float x = CARD_XS[i], t = CARD_T, w = CARD_W, h = CARD_H;
            ScreenModel.CardData cd = m.cards[i];
            k.card(c, x, t, x + w, t + h, UiTokens.R_LG);

            float ratio = Colors.clamp01(cd.ratio);
            int tone = s.primary, textTone = s.textSecondary;
            if (i == 0 || cd.barKind == 0) {
                if (ratio < 0.12f && i == 0) { tone = s.danger; textTone = s.danger; }
                else if (ratio < 0.25f && i == 0) { tone = s.warning; textTone = s.onWarningContainer; }
            }
            if (i >= 2 && cd.barKind == 2) { tone = s.warning; textTone = s.onWarningContainer; }

            // 左侧柔和图标方块（同心圆角 R_SM），标签清晰、右侧纯文字状态不抢焦点
            k.round(c, x + 22f, t + 19f, x + 54f, t + 51f, UiTokens.R_SM, Colors.withAlpha(s.primary, pal.light ? 22 : 46));
            Icons.glyph(k, c, cd.glyph, x + 38f, t + 35f, 6.6f, s.primary);
            String btRaw = cd.rightTop == null ? "" : cd.rightTop;
            float btW = k.measure(btRaw, UiTokens.FS_CAPTION, 0);
            k.txtBoxR(c, btRaw, x + w - 22f, t + 40f, 132f, UiTokens.FS_CAPTION, textTone, 0);
            float labelMax = Math.max(60f, (w - 22f - btW - 12f) - 66f);
            k.txtBoxL(c, cd.label, x + 66f, t + 40f, labelMax, UiTokens.FS_BODY, s.textPrimary, 1);

            // 大数字 + 单位（统一展示字阶、tabular-nums）
            k.valueUnit(c, cd.val, cd.unit, x + 22f, t + 102f, UiTokens.FS_METRIC, UiTokens.FS_METRIC_UNIT,
                    s.textPrimary, s.textSecondary, x + w - 22f);

            // 底部细进度轨（纯色无高光渐变，底部留白与两侧一致）
            progressBar(k, c, x + 22f, t + 122f, x + w - 22f, 5f, ratio, tone, s.track);
        }

        // 指标卡焦点环：4 张卡之间平滑滑行，全端唯一 focusRing 样式
        if (!overlayOpen && topFocus >= 0 && topFocus < 4 && topFocusAnim > 0.01f) {
            float p = Math.max(0f, Math.min(3f, topFocusPos));
            float cx = CARD_XS[0] + CARD_W * 0.5f + p * (CARD_W + CARD_GAP);
            float l = cx - CARD_W * 0.5f;
            k.focusRing(c, l, CARD_T, l + CARD_W, CARD_T + CARD_H, UiTokens.R_LG, topFocusAnim);
        }
    }

    private void progressBar(CanvasKit k, Canvas c, float l, float t, float r, float h, float ratio, int color, int track) {
        float rad = h * 0.5f;
        k.round(c, l, t, r, t + h, rad, track);
        float fillW = (r - l) * Colors.clamp01(ratio);
        if (fillW < 1.5f) return;
        k.round(c, l, t, l + Math.max(fillW, h), t + h, rad, color);
    }

    // ---------------- Trend card ----------------
    private void drawTrendCard(CanvasKit k, Canvas c, ScreenModel m, Palette pal, UiTokens.Scheme s, float detailAnim,
                               boolean segFocused, float segFocusAnim, boolean overlayOpen) {
        k.card(c, TREND_L, TREND_T, TREND_R, TREND_B, UiTokens.R_LG);

        k.segmented(c, SEG_L, SEG_T, SEG_W, SEG_H, SEG_LABELS, Colors.clamp01(detailAnim));
        if (segFocused && !overlayOpen && segFocusAnim > 0.01f) {
            float rad = pal.glass ? SEG_H * 0.5f : 9f;
            k.focusRing(c, SEG_L, SEG_T, SEG_R, SEG_T + SEG_H, rad, segFocusAnim);
        }

        // 内容交叉淡入淡出互不重叠：曲线层在 detailAnim 0..0.38 内淡出完毕，详情层在 0.55..1.0 才淡入
        float easeT = detailAnim * detailAnim * (3f - 2f * detailAnim);
        float tA = Colors.clamp01(1f - easeT / 0.38f);
        float dA = Colors.clamp01((easeT - 0.55f) / 0.45f);

        float legendLeft = TREND_R - 24f;
        if (tA > 0.01f) {
            float right = TREND_R - 24f;
            float fs = UiTokens.FS_CAPTION;
            String swapTxt = k.fit(m.legendDma, 160f, fs, 0);
            float sw = k.measure(swapTxt, fs, 0);
            k.txtBoxR(c, swapTxt, right, SEG_T + 23f, 160f, fs, Colors.withAlpha(s.textSecondary, (int) (255 * tA)), 0);
            k.circle(c, right - sw - 10f, SEG_T + SEG_H * 0.5f, 3.4f, Colors.withAlpha(s.chartSwap, (int) (255 * tA)));
            float availRight = right - sw - 30f;
            String avTxt = k.fit(m.legendAvail, 210f, fs, 0);
            float aw = k.measure(avTxt, fs, 0);
            k.txtBoxR(c, avTxt, availRight, SEG_T + 23f, 210f, fs, Colors.withAlpha(s.textSecondary, (int) (255 * tA)), 0);
            k.circle(c, availRight - aw - 10f, SEG_T + SEG_H * 0.5f, 3.4f, Colors.withAlpha(s.primary, (int) (255 * tA)));
            legendLeft = availRight - aw - 26f;
        }
        float metaMax = Math.max(0f, TREND_R - 24f - (SEG_R + 18f));
        if (metaMax > 80f) {
            if (tA > 0.01f) k.txtBoxL(c, m.trendMeta, SEG_R + 18f, SEG_T + 23f, Math.max(metaMax, legendLeft - (SEG_R + 18f)), UiTokens.FS_CAPTION, Colors.withAlpha(s.textSecondary, (int) (255 * tA)), 0);
            if (dA > 0.01f) k.txtBoxL(c, "保护门限与引擎开销", SEG_R + 18f, SEG_T + 23f, metaMax, UiTokens.FS_CAPTION, Colors.withAlpha(s.textSecondary, (int) (255 * dA)), 0);
        }

        // Plot / detail zone (clipped, mutually exclusive alpha phases -> zero overlap)
        int cs = c.save();
        c.clipRect(TREND_L + 16f, PLOT_T - 8f, TREND_R - 16f, TREND_B - 12f);
        if (tA > 0.004f) drawChart(k, c, m, pal, s, tA);
        if (dA > 0.004f) drawDetail(k, c, m, pal, s, dA);
        c.restoreToCount(cs);

        if (tA > 0.01f) {
            float ay = TREND_B - 14f;
            int win = parseWindowMinutes(m.scaleShortText);
            int tc = Colors.withAlpha(s.textSecondary, (int) (255 * tA));
            k.txtBoxL(c, "−" + win + " 分钟", PLOT_L, ay, 140f, UiTokens.FS_CAPTION, tc, 0);
            k.txtBoxC(c, "−" + (win / 2) + " 分钟", (PLOT_L + PLOT_R) * 0.5f, ay, 140f, UiTokens.FS_CAPTION, tc, 0);
            k.txtBoxR(c, "现在", PLOT_R, ay, 80f, UiTokens.FS_CAPTION, tc, 1);
        }
        if (dA > 0.01f) {
            float ay = TREND_B - 14f;
            k.txtBoxL(c, m.detailLineLeft, TREND_L + 28f, ay, 740f, UiTokens.FS_CAPTION, Colors.withAlpha(s.textSecondary, (int) (255 * dA)), 0);
            k.txtBoxR(c, m.detailLineRight, TREND_R - 28f, ay, 360f, UiTokens.FS_CAPTION, Colors.withAlpha(s.textSecondary, (int) (255 * dA)), 0);
        }
    }

    private void drawChart(CanvasKit k, Canvas c, ScreenModel m, Palette pal, UiTokens.Scheme s, float alpha) {
        Paint p = k.p;
        p.setShader(null); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(UiTokens.STROKE_HAIRLINE);
        p.setColor(Colors.withAlpha(s.grid, (int) (((s.grid >>> 24) & 255) * alpha)));
        for (int i = 0; i < 3; i++) {
            float y = PLOT_T + (PLOT_B - PLOT_T) * i / 2f;
            c.drawLine(PLOT_L, y, PLOT_R, y, p);
        }
        p.setStyle(Paint.Style.FILL);

        int n = m.history.size(), start = m.windowStart, cnt = n - start;
        if (cnt <= 1) {
            drawTrendEmpty(k, c, s, alpha);
            return;
        }
        float topA = PLOT_T + 3f, botA = PLOT_B - 2f;
        float[] rngA = range(m.history, start, cnt, 0, 32768f, rngABuf);
        float[] rngD = range(m.history, start, cnt, 1, 8192f, rngDBuf);
        float w = PLOT_R - PLOT_L;
        Path chartA = chartAPath, chartD = chartDPath;
        buildSmooth(chartA, m.history, start, cnt, 0, PLOT_L, botA, w, botA - topA, rngA[0], rngA[1]);
        buildSmooth(chartD, m.history, start, cnt, 1, PLOT_L, botA, w, botA - topA, rngD[0], rngD[1]);

        drawSeries(k, c, chartD, s.chartSwap, (int) (36 * alpha), PLOT_L, PLOT_R, PLOT_T, PLOT_B, 2.2f, 2, alpha);
        drawSeries(k, c, chartA, s.primary, (int) (50 * alpha), PLOT_L, PLOT_R, PLOT_T, PLOT_B, 2.6f, 1, alpha);

        float[] last = m.history.get(n - 1);
        float ya = botA - Colors.clamp01((last[0] - rngA[0]) / (rngA[1] - rngA[0])) * (botA - topA);
        float yd = botA - Colors.clamp01((last[1] - rngD[0]) / (rngD[1] - rngD[0])) * (botA - topA);
        endpoint(k, c, PLOT_R - 1f, yd, Colors.withAlpha(s.chartSwap, (int) (255 * alpha)), s.surface);
        endpoint(k, c, PLOT_R - 1f, ya, Colors.withAlpha(s.primary, (int) (255 * alpha)), s.surface);
    }

    private void drawTrendEmpty(CanvasKit k, Canvas c, UiTokens.Scheme s, float alpha) {
        float cx = (PLOT_L + PLOT_R) * 0.5f, cy = (PLOT_T + PLOT_B) * 0.5f;
        int col = Colors.withAlpha(s.textSecondary, (int) (255 * alpha));
        Icons.glyph(k, c, Icons.SPEED, cx, cy - 15f, 6.5f, col);
        k.txtBoxC(c, "正在积累趋势样本，巡检后自动绘制曲线", cx, cy + 14f, 480f, UiTokens.FS_BODY, col, 1);
    }

    private void drawSeries(CanvasKit k, Canvas c, Path line, int color, int areaAlpha, float l, float r, float t, float b, float lineW, int slot, float alpha) {
        Path area = areaPath;
        area.reset();
        area.set(line);
        area.lineTo(r, b);
        area.lineTo(l, b);
        area.close();
        Paint p = k.p;
        p.setShader(null); p.setStyle(Paint.Style.FILL);
        LinearGradient grad = areaShader(slot, color, areaAlpha);
        areaMat.reset();
        areaMat.setScale(1f, b - t);
        areaMat.postTranslate(0f, t);
        grad.setLocalMatrix(areaMat);
        p.setShader(grad);
        c.drawPath(area, p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(lineW); p.setColor(Colors.withAlpha(color, (int) (255 * alpha)));
        c.drawPath(line, p);
        p.setStrokeCap(Paint.Cap.BUTT); p.setStrokeJoin(Paint.Join.MITER); p.setStyle(Paint.Style.FILL);
    }

    private void endpoint(CanvasKit k, Canvas c, float x, float y, int color, int core) {
        k.circle(c, x, y, 5.5f, color);
        k.circle(c, x, y, 2.2f, core);
    }

    private void drawDetail(CanvasKit k, Canvas c, ScreenModel m, Palette pal, UiTokens.Scheme s, float alpha) {
        float step = (PLOT_R - PLOT_L) / 4f, pad = 14f;
        for (int i = 0; i < 4; i++) {
            int baseCol = i == 0 ? s.primary : (i == 1 ? s.chartSwap : (i == 2 ? s.warning : s.success));
            int col = Colors.withAlpha(baseCol, (int) (255 * alpha));
            float l = PLOT_L + i * step, r = l + step - pad * 0.5f;
            if (i > 0) l += pad * 0.5f;
            float top = PLOT_T + 2f, bot = PLOT_B - 2f;
            int cardBase = pal.glass ? (pal.light ? 0x62FFFFFF : 0x38FFFFFF) : s.elevated2;
            int cardFill = Colors.withAlpha(cardBase & 0x00FFFFFF, (int) (((cardBase >>> 24) & 255) * alpha));
            k.round(c, l, top, r, bot, UiTokens.R_MD, cardFill);
            k.circle(c, l + 18f, top + 19f, 3.4f, col);
            k.txtBoxL(c, DETAIL_LABELS[i], l + 28f, top + 23f, (r - l) - 38f, UiTokens.FS_CAPTION, Colors.withAlpha(s.textSecondary, (int) (255 * alpha)), 0);
            k.txtBoxL(c, m.diagBig[i], l + 18f, top + 52f, (r - l) - 32f, UiTokens.FS_TITLE, Colors.withAlpha(s.textPrimary, (int) (255 * alpha)), 2);
        }
    }

    private int parseWindowMinutes(String scale) {
        if (scale != null) {
            int i = scale.indexOf("近 ");
            if (i >= 0) {
                int j = i + 2, k = j;
                while (k < scale.length() && Character.isDigit(scale.charAt(k))) k++;
                if (k > j) try { return Integer.parseInt(scale.substring(j, k)); } catch (Exception ignored) {}
            }
        }
        return 80;
    }

    private LinearGradient areaShader(int slot, int color, int alpha) {
        int key = color ^ (alpha * 31);
        if (slot == 1) {
            if (areaGrad1 == null || areaKey1 != key) {
                areaGrad1 = new LinearGradient(0f, 0f, 0f, 1f, Colors.withAlpha(color, alpha), Colors.withAlpha(color, 0), Shader.TileMode.CLAMP);
                areaKey1 = key;
            }
            return areaGrad1;
        }
        if (areaGrad2 == null || areaKey2 != key) {
            areaGrad2 = new LinearGradient(0f, 0f, 0f, 1f, Colors.withAlpha(color, alpha), Colors.withAlpha(color, 0), Shader.TileMode.CLAMP);
            areaKey2 = key;
        }
        return areaGrad2;
    }

    private float[] range(java.util.List<float[]> hist, int start, int cnt, int series, float minSpan, float[] out) {
        float mn = Float.MAX_VALUE, mx = -Float.MAX_VALUE;
        for (int i = 0; i < cnt; i++) {
            float v = hist.get(start + i)[series];
            if (v < mn) mn = v;
            if (v > mx) mx = v;
        }
        float span = Math.max(minSpan, mx - mn);
        float pad = span * 0.20f;
        float lo = Math.max(0f, mn - pad);
        out[0] = lo; out[1] = lo + span + 2f * pad;
        return out;
    }

    private void buildSmooth(Path path, java.util.List<float[]> hist, int start, int cnt, int series,
                             float left, float bottom, float w, float h, float lo, float hi) {
        path.reset();
        if (cnt < 2 || hi <= lo) return;
        float[] first = hist.get(start);
        float v0 = series == 0 ? first[0] : first[1];
        float prevY = bottom - Colors.clamp01((v0 - lo) / (hi - lo)) * h, prevX = left;
        path.moveTo(left, prevY);
        for (int i = 1; i < cnt; i++) {
            float[] v = hist.get(start + i);
            float value = series == 0 ? v[0] : v[1];
            float x = left + w * i / (cnt - 1);
            float y = bottom - Colors.clamp01((value - lo) / (hi - lo)) * h;
            float mx = (prevX + x) * 0.5f;
            path.cubicTo(mx, prevY, mx, y, x, y);
            prevX = x; prevY = y;
        }
    }

    // ---------------- 4 horizontal feature entry cards (aligned with metric columns) ----------------
    private void drawFeatureCards(CanvasKit k, Canvas c, Palette pal, UiTokens.Scheme s, boolean overlayOpen,
                                  int featFocus, float featFocusAnim, float[] featPressAnim) {
        // icon colors computed per index below (zero array allocation)
        for (int i = 0; i < FEATURE_COUNT; i++) {
            float x = FEAT_XS[i], t = FEAT_T, w = FEAT_W, h = FEAT_H;
            k.card(c, x, t, x + w, t + h, UiTokens.R_LG);

            boolean foc = featFocus == i && !overlayOpen;
            float press = featPressAnim != null ? Colors.clamp01(featPressAnim[i]) : 0f;
            if (press > 0.01f) {
                k.round(c, x + 2f, t + 2f, x + w - 2f, t + h - 2f, UiTokens.R_LG - 2f, Colors.withAlpha(s.primary, (int) (24 * press)));
            }

            // 图标方块 + 标题（顶区），主值（底区）——只两行，视觉疏朗、远看清楚
            int ibg, ifg;
            switch (i) {
                case 0: ibg = Colors.withAlpha(s.primary, pal.light ? 26 : 54); ifg = s.primary; break;
                case 1: ibg = Colors.withAlpha(s.success, pal.light ? 30 : 58); ifg = pal.light ? 0xFF1B7A3D : s.success; break;
                case 2: ibg = Colors.withAlpha(s.warning, pal.light ? 34 : 64); ifg = s.onWarningContainer; break;
                default: ibg = Colors.withAlpha(pal.purple, pal.light ? 28 : 58); ifg = pal.purple; break;
            }
            k.round(c, x + 20f, t + 18f, x + 54f, t + 52f, UiTokens.R_SM, ibg);
            Icons.glyph(k, c, FEAT_GLYPHS[i], x + 37f, t + 35f, 6.8f, ifg);
            k.txtBoxL(c, FEAT_TITLES[i], x + 66f, t + 40f, w - 104f, UiTokens.FS_BODY, s.textPrimary, 1);
            k.chevronR(c, x + w - 24f, t + 35f, s.textTertiary);

            String v = featValues[i] == null ? "" : featValues[i];
            int valueCol = s.textPrimary;
            if (i == 0 && (v.contains("只读") || v.contains("受限"))) valueCol = s.onWarningContainer;
            if (i == 3 && v.contains("异常")) valueCol = s.onWarningContainer;
            String vt = k.fit(v, w - 60f, UiTokens.FS_TITLE, 2);
            k.txtBoxL(c, vt, x + 20f, t + 99f, w - 56f, UiTokens.FS_TITLE, valueCol, 2);

            if (foc && featFocusAnim > 0.01f) {
                k.focusRing(c, x, t, x + w, t + h, UiTokens.R_LG, featFocusAnim);
            }
        }
    }

    // ---------------- 5-item floating Dock (strictly 56..1224 aligned with content grid) ----------------
    private void drawDock(CanvasKit k, Canvas c, ScreenModel m, Palette pal, UiTokens.Scheme s,
                          float[] pressAnim, boolean overlayOpen, float segFocusAnim) {
        float l = DOCK_L, t = DOCK_T, r = DOCK_R, b = DOCK_B;
        k.card(c, l, t, r, b, UiTokens.R_XL);

        float dAlpha = overlayOpen ? 0f : (1f - Colors.clamp01(segFocusAnim));
        if (dAlpha > 0.01f) {
            float bw = DOCK_SLOT - 36f, bx = dockFocusX - bw * 0.5f, by = t + 8f, bh = (b - t) - 16f;
            // 同心圆角：外 R_XL=32，内 R_LG=24（32 - 内边距 8 = 24）
            k.round(c, bx, by, bx + bw, by + bh, UiTokens.R_LG,
                    pal.light ? Colors.withAlpha(0xFFFFFFFF, (int) (196 * dAlpha)) : Colors.withAlpha(0xFFFFFFFF, (int) (36 * dAlpha)));
            k.focusRing(c, bx, by, bx + bw, by + bh, UiTokens.R_LG, dAlpha);
        }

        // glyphs from static table
        for (int i = 0; i < DOCK_COUNT; i++) {
            float cx = DOCK_FIRST_X + i * DOCK_SLOT;
            float prox = dAlpha * Colors.clamp01(1f - Math.abs(dockFocusX - cx) / (DOCK_SLOT * 0.5f));
            if (pressAnim != null && pressAnim[i] > 0.01f) {
                k.circle(c, cx, DOCK_T + 33f, 18f, Colors.withAlpha(s.primary, (int) (pressAnim[i] * 26)));
            }
            int iconCol = Colors.blend(s.textSecondary, s.primary, prox);
            int glyph = (i == 1 && m.paused) ? Icons.PLAY : DOCK_GLYPHS[i];
            Icons.glyph(k, c, glyph, cx, DOCK_T + 32f, 9.4f, iconCol);
            int labelCol = Colors.blend(s.textSecondary, s.textPrimary, prox);
            k.txtBoxC(c, m.btnLabel[i], cx, DOCK_T + 67f, DOCK_SLOT - 24f, UiTokens.FS_CAPTION, labelCol, 1);
        }
    }
}

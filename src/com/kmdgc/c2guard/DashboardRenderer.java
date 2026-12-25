package com.kmdgc.c2guard;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;

/**
 * 主页旗舰仪表盘（TVGuard Design System 落地）：
 * TopBar 一体化（标题/状态徽章/自定义按钮）→ 4 张统一结构的指标卡（可用性进度语义明确、tabular-nums）
 * → 守护趋势卡（平滑曲线 + 面积渐变 + 细网格 + 时间轴 + 图例胶囊 + 优雅空状态）
 * → 2×2 功能入口卡（右侧语义徽章 + 弱化箭头）→ 6 项悬浮 Dock（滑动焦点卡片 + 高亮环，禁止巨无霸蓝块）。
 * 所有圆角 / 颜色 / 字号 / 动效节奏来自 UiTokens。
 */
final class DashboardRenderer {
    private static final String[] SEG_LABELS = {"守护趋势", "详细诊断"};

    float dockFocusX = 160f;

    // ---------- Layout tokens (1280×720 design canvas) ----------
    static final float[] CARD_XS = {56f, 352f, 648f, 944f};
    static final float CARD_W = 280f, CARD_T = 104f, CARD_H = 154f;

    static final int FEATURE_COUNT = 4;
    static final float[] FEAT_XS = {56f, 652f};
    static final float[] FEAT_YS = {452f, 524f};
    static final float FEAT_W = 572f, FEAT_H = 64f;

    static final float TOP_L = 56f, TOP_T = 24f, TOP_R = 1224f, TOP_B = 92f;
    static final float TREND_L = 56f, TREND_T = 268f, TREND_R = 1224f, TREND_B = 440f;
    static final float PLOT_L = 84f, PLOT_R = 1196f, PLOT_T = 328f, PLOT_B = 402f;

    static final float DOCK_L = 56f, DOCK_T = 608f, DOCK_R = 1224f, DOCK_B = 692f; // 与 TopBar/卡片同宽 56..1224
    static final float DOCK_FIRST_X = 160f, DOCK_SLOT = 192f;
    static final int DOCK_COUNT = 6;

    static final float SEG_W = 172f, SEG_H = 32f, SEG_L = TREND_L + 28f, SEG_R = SEG_L + SEG_W, SEG_T = TREND_T + 14f;

    static final String[] FEAT_TITLES = {"双路径与安全", "清理与体检", "健康与网络", "崩溃与用量"};
    static final int[] FEAT_GLYPHS = {Icons.SHIELD, Icons.CLEAN, Icons.GAUGE, Icons.DOC};

    private final String[] featValues = {"L1 完整 · Root 开", "可清 0M · 0 个", "网络 — ms", "记录与导出"};
    private final String[] featSubs = {"只读关 · 熔断 0 · 恢复快照 0", "24h 体检 0 次 · 系统日志归因", "网络 · Private DNS · 热检查 · AFR", "崩溃记录 · 应用用量 · 导出诊断包"};

    void setFeatureData(String[] values, String[] subs) {
        if (values != null) for (int i = 0; i < FEATURE_COUNT && i < values.length; i++) if (values[i] != null && !values[i].isEmpty()) featValues[i] = values[i];
        if (subs != null) for (int i = 0; i < FEATURE_COUNT && i < subs.length; i++) if (subs[i] != null && !subs[i].isEmpty()) featSubs[i] = subs[i];
    }

    void draw(CanvasKit k, Canvas c, ScreenModel m, boolean detail, float enterElapsed, float enterSpan, float ambientTime,
              boolean ambientFull, float ringAnim, float stackAnim, float detailAnim, float autoToggleAnim,
              float[] focusAnim, float[] pressAnim, int focus, boolean overlayOpen, boolean pendingCommand,
              boolean segFocused, float segFocusAnim, int topFocus, float topFocusAnim, float topFocusPos,
              int featFocus, float featFocusAnim, float[] featPressAnim) {
        Palette pal = k.pal;
        final UiTokens.Scheme s = UiTokens.scheme(pal.light);
        float driftX = ambientFull && pal.glass ? (float) Math.sin(ambientTime * 0.35) * 4f : 0f;
        float driftY = ambientFull && pal.glass ? (float) Math.cos(ambientTime * 0.28) * 3f : 0f;
        pal.drawBackground(c, driftX, driftY);

        drawTopBar(k, c, m, pal, s, topFocus, overlayOpen);
        drawMetricCards(k, c, m, pal, s, topFocus >= 0 && topFocus <= 3, topFocusPos, topFocusAnim);
        drawTrendCard(k, c, m, pal, s, detailAnim, segFocused, segFocusAnim, overlayOpen,
                featFocus >= 0 && !overlayOpen, topFocus >= 0 && topFocus < 4, topFocus == 4);
        drawFeatureCards(k, c, pal, s, overlayOpen, featFocus, featFocusAnim, featPressAnim);
        drawDock(k, c, m, pal, s, focusAnim, pressAnim, overlayOpen, segFocusAnim);
    }

    // ---------------- TopBar ----------------
    private float statusPillW(CanvasKit k, String statusText) {
        float tw = k.measure(statusText == null ? "" : statusText, 12.5f, 4);
        return Math.max(112f, Math.min(190f, tw + 46f));
    }

    private void drawTopBar(CanvasKit k, Canvas c, ScreenModel m, Palette pal, UiTokens.Scheme s, int topFocus, boolean overlayOpen) {
        // 原版浮动页头：左侧标题/副标题，右侧胶囊按钮与状态胶囊（不铺整条白色容器）
        k.txtBoxL(c, "TV 流畅守护", TOP_L, TOP_T + 30f, 520f, 28f, s.textPrimary, 4);
        k.txtBoxL(c, m.subtitleText, TOP_L, TOP_T + 56f, 620f, 13f, s.textSecondary, 1);

        float pillW = statusPillW(k, m.statusText);
        float pR = TOP_R, pL = pR - pillW, pT = TOP_T + 7f, pB = pT + 36f, cy = (pT + pB) * 0.5f;
        int stBg = m.statusOk ? (pal.glass ? (pal.light ? 0xF2FFFFFF : 0xE6222634) : (pal.light ? 0xFFF3EEE7 : pal.card)) : s.warningContainer;
        int stFg = m.statusOk ? s.textPrimary : s.onWarningContainer;
        int stDot = m.statusOk ? s.success : s.warning;
        k.round(c, pL, pT, pR, pB, UiTokens.R_FULL, stBg);
        k.strokeRound(c, pL + 0.5f, pT + 0.5f, pR - 0.5f, pB - 0.5f, UiTokens.R_FULL,
                m.statusOk ? s.stroke : Colors.withAlpha(s.warning, 110), 1f);
        k.circle(c, pL + 18f, cy, 4f, stDot);
        k.txtBoxL(c, m.statusText, pL + 29f, cy + 4.4f, pillW - 38f, 13f, stFg, 4);

        float bR = pL - 10f, bL = bR - 142f, bT = pT, bB = pB, bcy = cy;
        boolean btnFocus = topFocus == 4 && !overlayOpen;
        int btnBg = btnFocus ? s.primaryContainer : (pal.glass ? (pal.light ? 0xF2FFFFFF : 0xE6222634) : (pal.light ? 0xFFFDFBF7 : pal.card));
        k.round(c, bL, bT, bR, bB, UiTokens.R_MD, btnBg);
        k.strokeRound(c, bL + 0.5f, bT + 0.5f, bR - 0.5f, bB - 0.5f, UiTokens.R_MD, btnFocus ? s.primary : s.stroke, btnFocus ? 2f : 1f);
        Icons.glyph(k, c, Icons.SLIDERS, bL + 24f, bcy, 6.6f, s.primary);
        k.txtBoxL(c, "自定义卡片", bL + 38f, bcy + 4.6f, bR - bL - 46f, 13.5f, s.textPrimary, 4);
    }

    // ---------------- Metric cards ----------------
    private void drawMetricCards(CanvasKit k, Canvas c, ScreenModel m, Palette pal, UiTokens.Scheme s,
                                 boolean cardFocActive, float topFocusPos, float topFocusAnim) {
        for (int i = 0; i < 4; i++) {
            float x = CARD_XS[i], t = CARD_T, w = CARD_W, h = CARD_H;
            ScreenModel.CardData cd = m.cards[i];
            k.card(c, x, t, x + w, t + h, UiTokens.R_LG);
            k.strokeRound(c, x + 0.5f, t + 0.5f, x + w - 0.5f, t + h - 0.5f, UiTokens.R_LG,
                    pal.glass ? (pal.light ? 0x66FFFFFF : 0x24FFFFFF) : s.stroke, 1f);

            float ratio = Colors.clamp01(cd.ratio);
            int tone = s.primary, textTone = s.textSecondary;
            if (i == 0) {
                if (ratio < 0.12f) { tone = s.danger; textTone = s.danger; }
                else if (ratio < 0.25f) { tone = s.warning; textTone = s.warning; }
            } else if (i >= 2 && cd.barKind == 2) {
                tone = s.warning; textTone = s.warning;
            }

            // 原版卡片头：细线图标 + 标签 + 右上角纯文字语义值（不再叠徽章容器）
            Icons.glyph(k, c, cd.glyph, x + 26f, t + 29f, 7.2f, tone);
            k.txtBoxL(c, cd.label, x + 40f, t + 33.5f, w - 128f, UiTokens.T_BODY, s.textSecondary, 1);
            String btRaw = cd.rightTop == null ? "" : cd.rightTop;
            k.txtBoxR(c, btRaw, x + w - 22f, t + 34f, 108f, 12.5f, textTone, 1);

            // 大数字 + 单位（tabular-nums）
            k.valueUnit(c, cd.val, cd.unit, x + 24f, t + 92f, 37f, 17f, s.textPrimary, s.textSecondary, x + w - 20f);

            // 进度条：明确语义由右上角「x% 可用/已用」+ 说明行共同表达
            progressBar(k, c, x + 24f, t + 106f, x + w - 24f, 6.5f, ratio, tone, s.track);

            // 说明行
            k.txtBoxL(c, cd.sub, x + 24f, t + 135f, w - 48f, 12f, s.textSecondary, 1);
        }

        // 连续焦点环：指标卡 0..3 → 页头「自定义卡片」按钮（slot 4）
        if (cardFocActive && topFocusAnim > 0.01f) {
            float p = Math.max(0f, Math.min(4f, topFocusPos));
            float cxCard = CARD_XS[0] + (CARD_XS[3] - CARD_XS[0]) * (Math.min(3f, p) / 3f) + CARD_W * 0.5f;
            float pillW = statusPillW(k, m.statusText);
            float bR = TOP_R - pillW - 10f, bL = bR - 142f;
            float btnCx = (bL + bR) * 0.5f, btnW = 142f, btnH = 36f, btnCy = TOP_T + 25f;
            float bf = Math.max(0f, Math.min(1f, p - 3f));
            float cx = lerp(cxCard, btnCx, bf), cy = lerp(CARD_T + CARD_H * 0.5f, btnCy, bf);
            float ww = lerp(CARD_W, btnW, bf), hh = lerp(CARD_H, btnH, bf), rr = lerp(UiTokens.R_LG, UiTokens.R_MD, bf) + 4f;
            float a = Colors.clamp01(topFocusAnim);
            k.strokeRound(c, cx - ww * 0.5f - 5f, cy - hh * 0.5f - 5f, cx + ww * 0.5f + 5f, cy + hh * 0.5f + 5f,
                    rr, Colors.withAlpha(s.primary, (int) (55 * a)), 9f);
            k.strokeRound(c, cx - ww * 0.5f - 3f, cy - hh * 0.5f - 3f, cx + ww * 0.5f + 3f, cy + hh * 0.5f + 3f,
                    rr - 2f, Colors.withAlpha(s.primary, (int) (240 * a)), 2.6f);
        }
    }

    private void progressBar(CanvasKit k, Canvas c, float l, float t, float r, float h, float ratio, int color, int track) {
        float rad = h * 0.5f;
        k.round(c, l, t, r, t + h, rad, track);
        float fillW = (r - l) * Colors.clamp01(ratio);
        if (fillW < 1.5f) return;
        float rr = l + Math.max(fillW, h);
        Paint p = k.p;
        p.setShader(null); p.setAlpha(255); p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(l, 0f, rr, 0f,
                Colors.blend(color, 0xFFFFFFFF, 0.0f), Colors.blend(color, 0xFFFFFFFF, 0.20f), Shader.TileMode.CLAMP));
        k.rf.set(l, t, rr, t + h);
        c.drawRoundRect(k.rf, rad, rad, p);
        p.setShader(null); p.setAlpha(255);
        k.round(c, l + 1f, t + 1f, rr - 1f, t + h * 0.48f, h * 0.22f, Colors.withAlpha(0xFFFFFFFF, 24));
    }

    // ---------------- Trend card ----------------
    private void drawTrendCard(CanvasKit k, Canvas c, ScreenModel m, Palette pal, UiTokens.Scheme s, float detailAnim,
                               boolean segFocused, float segFocusAnim, boolean overlayOpen,
                               boolean featFocused, boolean topCardZone, boolean customBtnFoc) {
        k.card(c, TREND_L, TREND_T, TREND_R, TREND_B, UiTokens.R_LG);
        k.strokeRound(c, TREND_L + 0.5f, TREND_T + 0.5f, TREND_R - 0.5f, TREND_B - 0.5f, UiTokens.R_LG,
                pal.glass ? (pal.light ? 0x66FFFFFF : 0x24FFFFFF) : s.stroke, 1f);

        // 原版卡头：左「守护趋势 / 详细诊断」分段 + 中趋势元信息 + 右纯文字图例
        k.segmented(c, SEG_L, SEG_T, SEG_W, SEG_H, SEG_LABELS, Colors.clamp01(detailAnim));
        float sf = Colors.clamp01(segFocusAnim);
        if (sf > 0.01f) {
            k.strokeRound(c, SEG_L - 4f, SEG_T - 4f, SEG_R + 4f, SEG_T + SEG_H + 4f, UiTokens.R_FULL,
                    Colors.withAlpha(s.primary, (int) (55 * sf)), 8f);
            k.strokeRound(c, SEG_L - 3f, SEG_T - 3f, SEG_R + 3f, SEG_T + SEG_H + 3f, UiTokens.R_FULL,
                    Colors.withAlpha(s.primary, (int) (235 * sf)), 2.4f);
        }
        String hint = null; int hintCol = s.textSecondary;
        if (!overlayOpen) {
            if (featFocused) { hint = "OK 打开页面 · 方向键切换 · 上键回分段 · 下键回 Dock"; hintCol = s.primary; }
            else if (customBtnFoc) { hint = "OK 打开自定义卡片 · 下键回分段"; hintCol = s.primary; }
            else if (topCardZone) { hint = "OK 更换此卡 · 右键到自定义按钮 · 下键回分段"; hintCol = s.textSecondary; }
            else if (segFocused) { hint = "左右键切换视图 · 上键去自定义卡片 · 下键去功能入口"; hintCol = s.primary; }
        }
        if (hint != null) {
            k.txtBoxL(c, hint, SEG_R + 14f, TREND_T + 35f, 430f, UiTokens.T_CAPTION, hintCol, 1);
        } else if (detailAnim < 0.55f) {
            k.txtBoxL(c, m.trendMeta, SEG_R + 14f, TREND_T + 35f, 330f, UiTokens.T_CAPTION, s.textSecondary, 1);
        } else {
            k.txtBoxL(c, "阈值与引擎开销 · 实时", SEG_R + 14f, TREND_T + 35f, 330f, UiTokens.T_CAPTION, s.textSecondary, 1);
        }
        // 右侧图例：纯文字 + 圆点（原版语言），detail 模式隐藏
        if (detailAnim < 0.55f) {
            float right = TREND_R - 28f;
            String swapTxt = k.fit(m.legendDma, 150f, 12f, 1);
            float sw = k.measure(swapTxt, 12f, 1);
            k.txtBoxR(c, swapTxt, right, TREND_T + 35f, 150f, 12f, s.textSecondary, 1);
            k.circle(c, right - sw - 10f, TREND_T + 30.5f, 3.2f, s.chartSwap);
            float availRight = right - sw - 28f;
            String avTxt = k.fit(m.legendAvail, 230f, 12f, 1);
            float aw = k.measure(avTxt, 12f, 1);
            k.txtBoxR(c, avTxt, availRight, TREND_T + 35f, 230f, 12f, s.textSecondary, 1);
            k.circle(c, availRight - aw - 10f, TREND_T + 30.5f, 3.2f, s.primary);
        }

        // Plot / detail zone (clipped, slides horizontally)
        int cs = c.save();
        c.clipRect(TREND_L + 16f, PLOT_T - 8f, TREND_R - 16f, TREND_T + 160f);
        if (detailAnim < 0.998f) drawChart(k, c, m, pal, s);
        if (detailAnim > 0.002f) {
            float dx = (1f - detailAnim) * 26f;
            c.save();
            c.translate(dx, 0f);
            drawDetail(k, c, m, pal, s);
            c.restore();
        }
        c.restoreToCount(cs);

        // Footer
        if (detailAnim < 0.55f) {
            k.txtBoxL(c, m.lastActionLine, TREND_L + 28f, TREND_T + 164f, 640f, UiTokens.T_CAPTION, s.textSecondary, 1);
            k.txtBoxR(c, m.scaleShortText, TREND_R - 28f, TREND_T + 164f, 440f, UiTokens.T_CAPTION, s.textTertiary, 1);
        } else {
            k.txtBoxL(c, m.detailLineLeft, TREND_L + 28f, TREND_T + 164f, 680f, UiTokens.T_CAPTION, s.textSecondary, 1);
            k.txtBoxR(c, m.detailLineRight, TREND_R - 28f, TREND_T + 164f, 420f, UiTokens.T_CAPTION, s.textTertiary, 1);
        }
    }

    private float legendPill(CanvasKit k, Canvas c, float x, float cy, float maxTextW, int dotColor, String text,
                             Palette pal, UiTokens.Scheme s) {
        String ft = k.fit(text, maxTextW, 11.5f, 1);
        float tw = k.measure(ft, 11.5f, 1);
        float w = tw + 34f, l = x, r = x + w, t = cy - 12f, b = cy + 12f;
        int bg = pal.glass ? (pal.light ? 0x59FFFFFF : 0x26FFFFFF) : s.elevated2;
        k.round(c, l, t, r, b, UiTokens.R_FULL, bg);
        k.strokeRound(c, l + 0.5f, t + 0.5f, r - 0.5f, b - 0.5f, UiTokens.R_FULL, s.stroke, 1f);
        k.circle(c, l + 12f, cy, 3.2f, dotColor);
        k.txtBoxL(c, ft, l + 20f, cy + 4.2f, tw + 1f, 11.5f, s.textSecondary, 1);
        return r;
    }

    private void drawChart(CanvasKit k, Canvas c, ScreenModel m, Palette pal, UiTokens.Scheme s) {
        // Fine grid (3 horizontal + 4 vertical hairlines)
        Paint p = k.p;
        p.setShader(null); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1f); p.setColor(s.grid);
        for (int i = 0; i < 3; i++) {
            float y = PLOT_T + (PLOT_B - PLOT_T) * i / 2f;
            c.drawLine(PLOT_L, y, PLOT_R, y, p);
        }
        p.setColor(Colors.withAlpha(s.grid, 16));
        for (int i = 0; i < 5; i++) {
            float x = PLOT_L + (PLOT_R - PLOT_L) * i / 4f;
            c.drawLine(x, PLOT_T, x, PLOT_B, p);
        }
        p.setStyle(Paint.Style.FILL);

        int n = m.history.size(), start = m.windowStart, cnt = n - start;
        if (cnt <= 1) {
            drawTrendEmpty(k, c, s);
            return;
        }
        float topA = PLOT_T + 2f, botA = PLOT_B - 2f;
        float[] rngA = range(m.history, start, cnt, 0, 32768f), rngD = range(m.history, start, cnt, 1, 8192f);
        float w = PLOT_R - PLOT_L;
        Path chartA = new Path(), chartD = new Path();
        buildSmooth(chartA, m.history, start, cnt, 0, PLOT_L, botA, w, botA - topA, rngA[0], rngA[1]);
        buildSmooth(chartD, m.history, start, cnt, 1, PLOT_L, botA, w, botA - topA, rngD[0], rngD[1]);

        // Swap (secondary) then available (primary): area gradient + soft under-glow + crisp smooth line
        drawSeries(k, c, chartD, s.chartSwap, 46, PLOT_L, PLOT_R, PLOT_T, PLOT_B, 2.2f);
        drawSeries(k, c, chartA, s.primary, 62, PLOT_L, PLOT_R, PLOT_T, PLOT_B, 2.6f);

        // Endpoint dots (latest samples)
        float[] last = m.history.get(n - 1);
        float ya = botA - Colors.clamp01((last[0] - rngA[0]) / (rngA[1] - rngA[0])) * (botA - topA);
        float yd = botA - Colors.clamp01((last[1] - rngD[0]) / (rngD[1] - rngD[0])) * (botA - topA);
        endpoint(k, c, PLOT_R - 1f, yd, s.chartSwap, s.surface);
        endpoint(k, c, PLOT_R - 1f, ya, s.primary, s.surface);

        // Time axis
        int win = parseWindowMinutes(m.scaleShortText);
        float ay = TREND_T + 146f;
        p = k.p; p.setShader(null); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1f); p.setColor(Colors.withAlpha(s.grid, 180));
        for (int i = 0; i < 3; i++) {
            float x = PLOT_L + (PLOT_R - PLOT_L) * i / 2f;
            c.drawLine(x, PLOT_B + 2f, x, PLOT_B + 6f, p);
        }
        p.setStyle(Paint.Style.FILL);
        k.txtBoxL(c, "−" + win + " 分钟", PLOT_L, ay, 140f, 10.5f, s.textTertiary, 1);
        k.txtBoxC(c, "−" + (win / 2) + " 分钟", (PLOT_L + PLOT_R) * 0.5f, ay, 140f, 10.5f, s.textTertiary, 1);
        k.txtBoxR(c, "现在", PLOT_R, ay, 80f, 10.5f, s.textTertiary, 4);
    }

    private void drawTrendEmpty(CanvasKit k, Canvas c, UiTokens.Scheme s) {
        float cx = (PLOT_L + PLOT_R) * 0.5f, cy = (PLOT_T + PLOT_B) * 0.5f;
        Icons.glyph(k, c, Icons.SPEED, cx, cy - 19f, 7f, s.textTertiary);
        k.txtBoxC(c, "正在积累趋势样本", cx, cy + 4f, 360f, 13f, s.textSecondary, 4);
        k.txtBoxC(c, "守护每次巡检自动采样，稍后显示平滑曲线", cx, cy + 21f, 420f, 11.5f, s.textTertiary, 1);
    }

    private void drawSeries(CanvasKit k, Canvas c, Path line, int color, int areaAlpha, float l, float r, float t, float b, float lineW) {
        Path area = new Path();
        area.set(line);
        area.lineTo(r, b);
        area.lineTo(l, b);
        area.close();
        Paint p = k.p;
        p.setShader(null); p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(0f, t, 0f, b, Colors.withAlpha(color, areaAlpha), Colors.withAlpha(color, 0), Shader.TileMode.CLAMP));
        c.drawPath(area, p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(lineW + 5f); p.setColor(Colors.withAlpha(color, 26));
        c.drawPath(line, p);
        p.setStrokeWidth(lineW); p.setColor(color);
        c.drawPath(line, p);
        p.setStrokeCap(Paint.Cap.BUTT); p.setStrokeJoin(Paint.Join.MITER); p.setStyle(Paint.Style.FILL);
    }

    private void endpoint(CanvasKit k, Canvas c, float x, float y, int color, int core) {
        k.circle(c, x, y, 7f, Colors.withAlpha(color, 36));
        k.circle(c, x, y, 3.6f, color);
        k.circle(c, x, y, 1.5f, core);
    }

    private void drawDetail(CanvasKit k, Canvas c, ScreenModel m, Palette pal, UiTokens.Scheme s) {
        String[] labels = {"承压提醒线", "交换警戒线", "紧急内存线", "引擎开销"};
        int[] cols = {s.primary, s.chartSwap, s.warning, s.success};
        float w = 266f, step = 282f, x0 = PLOT_L;
        for (int i = 0; i < 4; i++) {
            float l = x0 + i * step, r = l + w, top = PLOT_T, bot = PLOT_B;
            if (pal.glass) {
                k.round(c, l, top, r, bot, UiTokens.R_MD, pal.light ? 0x38FFFFFF : 0x2A1E2536);
                k.strokeRound(c, l, top, r, bot, UiTokens.R_MD, pal.light ? 0x59FFFFFF : 0x26FFFFFF, 1f);
            } else {
                k.round(c, l, top, r, bot, UiTokens.R_MD, s.elevated2);
                k.strokeRound(c, l, top, r, bot, UiTokens.R_MD, s.stroke, 1f);
            }
            k.circle(c, l + 20f, top + 16f, 3.2f, cols[i]);
            k.txtBoxL(c, labels[i], l + 30f, top + 20f, w - 42f, 12f, s.textSecondary, 1);
            k.txtBoxL(c, m.diagBig[i], l + 20f, top + 46f, w - 36f, 21f, s.textPrimary, 4);
            k.txtBoxL(c, m.diagSub[i], l + 20f, top + 62f, w - 36f, 10.5f, s.textTertiary, 1);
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

    private float[] range(java.util.List<float[]> hist, int start, int cnt, int series, float minSpan) {
        float mn = Float.MAX_VALUE, mx = -Float.MAX_VALUE;
        for (int i = 0; i < cnt; i++) {
            float v = hist.get(start + i)[series];
            if (v < mn) mn = v;
            if (v > mx) mx = v;
        }
        float span = Math.max(minSpan, mx - mn);
        float pad = span * 0.20f;
        float lo = Math.max(0f, mn - pad);
        return new float[]{lo, lo + span + 2f * pad};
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

    // ---------------- 2×2 action cards ----------------
    private void drawFeatureCards(CanvasKit k, Canvas c, Palette pal, UiTokens.Scheme s, boolean overlayOpen,
                                  int featFocus, float featFocusAnim, float[] featPressAnim) {
        for (int i = 0; i < FEATURE_COUNT; i++) {
            float x = FEAT_XS[i % 2], t = FEAT_YS[i / 2], w = FEAT_W, h = FEAT_H;
            k.card(c, x, t, x + w, t + h, UiTokens.R_MD);
            k.strokeRound(c, x + 0.5f, t + 0.5f, x + w - 0.5f, t + h - 0.5f, UiTokens.R_MD,
                    pal.glass ? (pal.light ? 0x59FFFFFF : 0x22FFFFFF) : s.stroke, 1f);

            boolean foc = featFocus == i && !overlayOpen;
            float fa = foc ? Colors.clamp01(featFocusAnim) : 0f;
            float press = featPressAnim != null ? Colors.clamp01(featPressAnim[i]) : 0f;
            if (press > 0.01f) {
                k.round(c, x + 2f, t + 2f, x + w - 2f, t + h - 2f, UiTokens.R_MD - 2f, Colors.withAlpha(s.primary, (int) (30 * press)));
            }

            // 原版入口卡视觉：柔和蓝底图标方块 + 标题 + 蓝色主值 + 灰色说明
            k.round(c, x + 18f, t + 15f, x + 52f, t + 49f, UiTokens.R_SM,
                    pal.glass ? Colors.withAlpha(s.primary, 32) : Colors.blend(pal.card, s.primary, 0.13f));
            Icons.glyph(k, c, FEAT_GLYPHS[i], x + 35f, t + 32f, 6.8f, s.primary);

            String v = featValues[i] == null ? "" : featValues[i];
            // 主值默认深炭文字色（不再满屏蓝字），仅告警状态使用高可读琥珀/语义色
            int valueCol = s.textPrimary;
            if (i == 0 && (v.contains("只读") || v.contains("受限"))) valueCol = s.onWarningContainer;
            if (i == 3 && v.contains("异常")) valueCol = s.onWarningContainer;

            float textMax = w - 64f - 44f;
            k.txtBoxL(c, FEAT_TITLES[i], x + 64f, t + 22f, textMax, UiTokens.FS_CAPTION, s.textSecondary, 1);
            String vt = k.fit(v, 300f, UiTokens.FS_BODY, 2);
            k.txtBoxL(c, vt, x + 64f, t + 41f, textMax, UiTokens.FS_BODY, valueCol, 2);
            k.txtBoxL(c, featSubs[i], x + 64f, t + 58f, textMax, UiTokens.FS_CAPTION, s.textSecondary, 0);
            k.chevronR(c, x + w - 24f, t + 32f, s.textTertiary);

            if (fa > 0.01f) {
                k.strokeRound(c, x - 4f, t - 4f, x + w + 4f, t + h + 4f, UiTokens.R_MD + 4f,
                        Colors.withAlpha(s.primary, (int) (50 * fa)), 8f);
                k.strokeRound(c, x - 2.5f, t - 2.5f, x + w + 2.5f, t + h + 2.5f, UiTokens.R_MD + 2.5f,
                        Colors.withAlpha(s.primary, (int) (235 * fa)), 2.4f);
            }
        }
    }

    // ---------------- 6-item floating Dock ----------------
    private void drawDock(CanvasKit k, Canvas c, ScreenModel m, Palette pal, UiTokens.Scheme s,
                          float[] focusAnim, float[] pressAnim, boolean overlayOpen, float segFocusAnim) {
        float l = DOCK_L, t = DOCK_T, r = DOCK_R, b = DOCK_B;
        if (pal.glass) {
            pal.drawGlassSurface(c, l, t, r, b, UiTokens.R_XL, 1f);
        } else {
            k.round(c, l + 2f, t + 5f, r - 2f, b + 7f, UiTokens.R_XL, 0x12000000);
            k.round(c, l, t, r, b, UiTokens.R_XL, s.surface);
        }
        k.strokeRound(c, l + 0.5f, t + 0.5f, r - 0.5f, b - 0.5f, UiTokens.R_XL,
                pal.glass ? (pal.light ? 0x66FFFFFF : 0x26FFFFFF) : s.stroke, 1f);

        float dAlpha = overlayOpen ? 0f : (1f - Colors.clamp01(segFocusAnim));
        if (dAlpha > 0.01f) {
            float bx = dockFocusX - 66f, by = DOCK_T + 7f, bw = 132f, bh = 70f;
            // soft sliding highlight card + accent ring (never a giant solid blue block)
            k.round(c, bx + 1f, by + 3f, bx + bw + 1f, by + bh + 5f, UiTokens.R_LG + 2f, Colors.withAlpha(0xFF000000, (int) (22 * dAlpha)));
            k.round(c, bx, by, bx + bw, by + bh, UiTokens.R_LG, Colors.withAlpha(Colors.blend(s.elevated2, s.primary, 0.18f), (int) (245 * dAlpha)));
            k.strokeRound(c, bx - 3f, by - 3f, bx + bw + 3f, by + bh + 3f, UiTokens.R_LG + 3f, Colors.withAlpha(s.primary, (int) (48 * dAlpha)), 8f);
            k.strokeRound(c, bx, by, bx + bw, by + bh, UiTokens.R_LG, Colors.withAlpha(s.primary, (int) (235 * dAlpha)), 2.4f);
        }

        int[] glyphs = {Icons.SHIELD, Icons.REFRESH, m.paused ? Icons.PLAY : Icons.PAUSE, Icons.CLEAN, Icons.SLIDERS, Icons.PALETTE};
        for (int i = 0; i < DOCK_COUNT; i++) {
            float cx = DOCK_FIRST_X + i * DOCK_SLOT;
            float prox = dAlpha * Colors.clamp01(1f - Math.abs(dockFocusX - cx) / 92f);
            if (pressAnim != null && pressAnim[i] > 0.01f) {
                k.circle(c, cx, DOCK_T + 29f, 18f, Colors.withAlpha(0xFFFFFFFF, (int) (pressAnim[i] * 46)));
            }
            int iconCol = Colors.blend(s.textSecondary, s.primary, prox);
            Icons.glyph(k, c, glyphs[i], cx, DOCK_T + 29f, 9.6f, iconCol);
            int labelCol = Colors.blend(s.textTertiary, s.textPrimary, prox);
            k.txtBoxC(c, m.btnLabel[i], cx, DOCK_T + 63f, 160f, 12f, labelCol, prox > 0.5f ? 4 : 1);
        }
    }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }
}

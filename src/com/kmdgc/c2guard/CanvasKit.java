package com.kmdgc.c2guard;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

import java.util.ArrayList;

/**
 * iOS 原生绘制原语：精确字重 SF-like（regular/medium/semibold/bold）、限宽防重叠文字、
 * 数值+单位同基线保证间距、原生开关、原生分段控件、蓝色对勾、圆形毛玻璃返回钮。
 */
final class CanvasKit {
    final Palette pal;
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    final RectF rf = new RectF();
    final RectF arcRf = new RectF();
    final Path path = new Path();
    int fontLevel = 1; // 1=主页, 2=二级菜单, 3=三级菜单（供 FontStyle 按层级应用中英文自定义）

    CanvasKit(Palette pal) {
        this.pal = pal;
        resetPaints();
    }

    /** 轻量图标专用构造：不带 Palette（原生列表 IconTile 复用 Icons 矢量图标，不触发调色板/位图分配）。 */
    CanvasKit() {
        this.pal = null;
    }

    void resetPaints() {
        p.setShader(null); p.setAlpha(255); p.setStyle(Paint.Style.FILL);
        p.setStrokeWidth(1f); p.setStrokeCap(Paint.Cap.BUTT); p.setStrokeJoin(Paint.Join.MITER);
        tp.setShader(null); tp.setAlpha(255); tp.setStyle(Paint.Style.FILL);
        tp.setLetterSpacing(0f); tp.setFontFeatureSettings(null); tp.setTextSkewX(0f);
        tp.setTextAlign(Paint.Align.LEFT); tp.setTypeface(pal.tfRegular); tp.setTextSize(14f);
        tp.setColor(0xFF000000);
    }

    void round(Canvas c, float l, float t, float r, float b, float rad, int fill) {
        if ((fill >>> 24) == 0) return;
        rf.set(l, t, r, b);
        p.setShader(null); p.setStyle(Paint.Style.FILL); p.setColor(fill);
        c.drawRoundRect(rf, rad, rad, p);
    }

    void strokeRound(Canvas c, float l, float t, float r, float b, float rad, int color, float sw) {
        if (sw <= 0f || (color >>> 24) == 0) return;
        rf.set(l, t, r, b);
        p.setShader(null); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(sw); p.setColor(color);
        c.drawRoundRect(rf, rad, rad, p);
        p.setStyle(Paint.Style.FILL);
    }

    /** 卡片：iOS 27 液态玻璃磨砂卡；iOS 18 主屏小组件纯平白卡 + 极轻环境投影（设置页仍走纯平无阴影）。 */
    void card(Canvas c, float l, float t, float r, float b, float rad) {
        if (pal.glass) {
            pal.drawGlassSurface(c, l, t, r, b, rad, 1f);
        } else {
            round(c, l + 1f, t + 3f, r - 1f, b + 5f, rad + 1f, 0x0D000000);
            round(c, l, t, r, b, rad, pal.card);
        }
    }

    void circle(Canvas c, float x, float y, float rad, int color) {
        p.setShader(null); p.setStyle(Paint.Style.FILL); p.setColor(color);
        c.drawCircle(x, y, rad, p);
    }

    void ring(Canvas c, float x, float y, float rad, float sw, int color) {
        p.setShader(null); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(sw); p.setColor(color);
        p.setStrokeCap(Paint.Cap.ROUND);
        c.drawCircle(x, y, rad, p);
        p.setStrokeCap(Paint.Cap.BUTT); p.setStyle(Paint.Style.FILL);
    }

    void arc(Canvas c, float x, float y, float rad, float startDeg, float sweepDeg, float sw, int color) {
        if (sweepDeg <= 0.1f) return;
        p.setShader(null); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(sw); p.setColor(color);
        p.setStrokeCap(Paint.Cap.ROUND);
        arcRf.set(x - rad, y - rad, x + rad, y + rad);
        c.drawArc(arcRf, startDeg, sweepDeg, false, p);
        p.setStrokeCap(Paint.Cap.BUTT); p.setStyle(Paint.Style.FILL);
    }

    void line(Canvas c, float x1, float y1, float x2, float y2, int color, float sw) {
        p.setShader(null); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(sw); p.setColor(color);
        p.setStrokeCap(Paint.Cap.BUTT);
        c.drawLine(x1, y1, x2, y2, p);
        p.setStyle(Paint.Style.FILL);
    }

    private void textPaint(float size, int color, int weight, boolean digits) {
        tp.setShader(null); tp.setAlpha(255); tp.setStyle(Paint.Style.FILL);
        tp.setTextSize(size); tp.setColor(color);
        tp.setTypeface(UiTokens.typeface(weight));
        tp.setTextSkewX(0f);
        tp.setFontFeatureSettings(digits ? "tnum" : null);
        tp.setLetterSpacing(digits ? -0.01f : 0f);
    }

    /** 全端唯一焦点环样式：柔和外光晕 + 2.4px 主色实线（外扩 4px，配合同心圆角，不再各处自画不同宽度光环）。 */
    void focusRing(Canvas c, float l, float t, float r, float b, float rad, float alpha) {
        float a = Colors.clamp01(alpha);
        if (a <= 0.01f) return;
        strokeRound(c, l - 4f, t - 4f, r + 4f, b + 4f, rad + 4f, Colors.withAlpha(pal.accent, (int) (44 * a)), 7f);
        strokeRound(c, l - 4f, t - 4f, r + 4f, b + 4f, rad + 4f, Colors.withAlpha(pal.accent, (int) (240 * a)), UiTokens.FOCUS_RING_SW);
    }

    private boolean customFont() {
        return pal.appContext != null && FontStyle.hasOverride(pal.appContext, fontLevel);
    }

    private void runPaint(boolean cjk, float size, int color, int weight) {
        tp.setShader(null); tp.setAlpha(255); tp.setStyle(Paint.Style.FILL);
        float d = FontStyle.sizeDelta(pal.appContext, fontLevel, cjk);
        tp.setTextSize(Math.max(10f, size + d));
        tp.setColor(cjk ? FontStyle.colorValue(pal.appContext, fontLevel, true, color, pal.light)
                        : FontStyle.colorValue(pal.appContext, fontLevel, false, color, pal.light));
        tp.setTypeface(cjk ? FontStyle.cjkTypeface(pal.appContext, fontLevel, weight) : FontStyle.latinTypeface(pal.appContext, fontLevel, weight));
        tp.setTextSkewX(cjk ? FontStyle.cjkSkewX(pal.appContext, fontLevel) : 0f);
        tp.setLetterSpacing(0f);
    }

    private float measureRich(String s, int start, int end, float size, int weight, boolean digits) {
        if (s == null || start >= end) return 0f;
        float total = 0f;
        int i = start;
        while (i < end) {
            boolean cjk = FontStyle.isCjkChar(s.charAt(i));
            int j = i + 1;
            while (j < end && FontStyle.isCjkChar(s.charAt(j)) == cjk) j++;
            runPaint(cjk, size, 0xFF000000, weight);
            tp.setFontFeatureSettings(!cjk && digits ? "tnum" : null);
            total += tp.measureText(s, i, j);
            i = j;
        }
        return total;
    }

    private void drawRich(Canvas c, String s, float x, float y, float size, int color, int weight, Paint.Align align, boolean digits) {
        if (s == null || s.length() == 0) return;
        int n = s.length();
        float sx = x;
        if (align != Paint.Align.LEFT) {
            float total = measureRich(s, 0, n, size, weight, digits);
            sx = align == Paint.Align.RIGHT ? x - total : x - total * 0.5f;
        }
        int i = 0;
        while (i < n) {
            boolean cjk = FontStyle.isCjkChar(s.charAt(i));
            int j = i + 1;
            while (j < n && FontStyle.isCjkChar(s.charAt(j)) == cjk) j++;
            runPaint(cjk, size, color, weight);
            tp.setFontFeatureSettings(!cjk && digits ? "tnum" : null);
            tp.setTextAlign(Paint.Align.LEFT);
            c.drawText(s, i, j, sx, y, tp);
            sx += tp.measureText(s, i, j);
            i = j;
        }
        tp.setFontFeatureSettings(null);
    }

    float measure(String s, float size, int weight) {
        if (s == null || s.length() == 0) return 0f;
        if (customFont()) return measureRich(s, 0, s.length(), size, weight, false);
        textPaint(size, pal.label, weight, false);
        tp.setTextAlign(Paint.Align.LEFT);
        return tp.measureText(s);
    }

    float measureNum(String s, float size, int weight) {
        if (s == null || s.length() == 0) return 0f;
        if (customFont()) return measureRich(s, 0, s.length(), size, weight, true);
        textPaint(size, pal.label, weight, true);
        tp.setTextAlign(Paint.Align.LEFT);
        return tp.measureText(s);
    }

    /** fit 结果缓存：动画期间整页文本每帧重画，命中后省掉逐条 measureText/字体切换（上限 512 条）。 */
    private final java.util.LinkedHashMap<String, String> fitCache = new java.util.LinkedHashMap<String, String>(128, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, String> eldest) { return size() > 512; }
    };

    /** 返回不超过 maxW 的字符串（超出部分以 … 截断），保证有界布局下绝不越界重叠。 */
    String fit(String s, float maxW, float size, int weight) {
        if (s == null || s.length() == 0 || maxW <= 4f) return "";
        boolean cf = customFont();
        final String key = fontLevel + "_" + (cf ? FontStyle.version() : 0) + "_" + Float.floatToIntBits(maxW) + "_"
                + Float.floatToIntBits(size) + "_" + weight + "_" + s;
        synchronized (fitCache) {
            String hit = fitCache.get(key);
            if (hit != null) return hit;
        }
        textPaint(size, pal.label, weight, false);
        tp.setTextAlign(Paint.Align.LEFT);
        float wFull = cf ? measureRich(s, 0, s.length(), size, weight, false) : tp.measureText(s);
        String res;
        if (wFull <= maxW) {
            res = s;
        } else {
            float ellW = cf ? measureRich("…", 0, 1, size, weight, false) : tp.measureText("…");
            float budget = maxW - ellW;
            if (budget <= 0f) {
                res = "…";
            } else {
                int lo = 0, hi = s.length(), best = 0;
                while (lo <= hi) {
                    int mid = (lo + hi) >>> 1;
                    float mw = cf ? measureRich(s, 0, mid, size, weight, false) : tp.measureText(s, 0, mid);
                    if (mw <= budget) { best = mid; lo = mid + 1; }
                    else hi = mid - 1;
                }
                res = best <= 0 ? "…" : s.substring(0, best) + "…";
            }
        }
        synchronized (fitCache) { fitCache.put(key, res); }
        return res;
    }

    void txt(Canvas c, String s, float x, float y, float size, int color, int weight) {
        if (s == null || s.length() == 0) return;
        if (customFont()) { drawRich(c, s, x, y, size, color, weight, Paint.Align.LEFT, false); return; }
        textPaint(size, color, weight, false);
        tp.setTextAlign(Paint.Align.LEFT);
        c.drawText(s, x, y, tp);
    }

    void txtR(Canvas c, String s, float x, float y, float size, int color, int weight) {
        if (s == null || s.length() == 0) return;
        if (customFont()) { drawRich(c, s, x, y, size, color, weight, Paint.Align.RIGHT, false); return; }
        textPaint(size, color, weight, false);
        tp.setTextAlign(Paint.Align.RIGHT);
        c.drawText(s, x, y, tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    void txtC(Canvas c, String s, float x, float y, float size, int color, int weight) {
        if (s == null || s.length() == 0) return;
        if (customFont()) { drawRich(c, s, x, y, size, color, weight, Paint.Align.CENTER, false); return; }
        textPaint(size, color, weight, false);
        tp.setTextAlign(Paint.Align.CENTER);
        c.drawText(s, x, y, tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    void txtNum(Canvas c, String s, float x, float y, float size, int color, int weight) {
        if (s == null || s.length() == 0) return;
        if (customFont()) { drawRich(c, s, x, y, size, color, weight, Paint.Align.LEFT, true); return; }
        textPaint(size, color, weight, true);
        tp.setTextAlign(Paint.Align.LEFT);
        c.drawText(s, x, y, tp);
    }

    // Bounded text helpers (text cannot escape its box)
    void txtBoxL(Canvas c, String s, float left, float y, float maxW, float size, int color, int weight) {
        String t = fit(s, maxW, size, weight);
        txt(c, t, left, y, size, color, weight);
    }

    void txtBoxR(Canvas c, String s, float right, float y, float maxW, float size, int color, int weight) {
        String t = fit(s, maxW, size, weight);
        txtR(c, t, right, y, size, color, weight);
    }

    void txtBoxC(Canvas c, String s, float cx, float y, float maxW, float size, int color, int weight) {
        String t = fit(s, maxW, size, weight);
        txtC(c, t, cx, y, size, color, weight);
    }

    /** 数字 + 单位：同一基线、显式最小间距 14px，并保证右端不超过 maxRight（自动缩号防碰撞）。 */
    float valueUnit(Canvas c, String val, String unit, float x, float baselineY, float numSize, float unitSize,
                    int numColor, int unitColor, float maxRight) {
        float ns = numSize;
        float gap = Math.max(6f, ns * 0.16f);
        float vw = measureNum(val, ns, 4);
        float uw = measure(unit, unitSize, 0);
        while (ns > 28f && x + vw + gap + uw > maxRight) {
            ns -= 2f;
            gap = Math.max(6f, ns * 0.16f);
            vw = measureNum(val, ns, 4);
            uw = measure(unit, unitSize, 0);
        }
        txtNum(c, val, x, baselineY, ns, numColor, 4);
        txt(c, unit, x + vw + gap, baselineY, unitSize, unitColor, 0);
        return x + vw + gap + uw;
    }

    /** 按像素宽度自动折行（保留原换行符，最多 maxLines 行，超出末尾加 …）。 */
    private final java.util.LinkedHashMap<String, String[]> wrapCache = new java.util.LinkedHashMap<String, String[]>(32, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, String[]> eldest) { return size() > 128; }
    };

    String[] wrapLines(String text, float maxW, float size, int weight, int maxLines) {
        if (text == null || text.length() == 0 || maxLines <= 0) return new String[0];
        boolean cf = customFont();
        String ck = ((int) maxW) + "_" + ((int) size) + "_" + weight + "_" + maxLines + (cf ? "_l" + fontLevel + "v" + FontStyle.version() : "") + "_" + text;
        synchronized (wrapCache) {
            String[] hit = wrapCache.get(ck);
            if (hit != null) return hit;
        }
        ArrayList<String> out = new ArrayList<>();
        textPaint(size, pal.label, weight, false);
        String[] paras = text.split("\n", -1);
        for (String para : paras) {
            if (out.size() >= maxLines) break;
            int pos = 0;
            while (pos < para.length() && out.size() < maxLines) {
                int rem = para.length() - pos;
                int lo = 1, hi = rem, n = 1;
                while (lo <= hi) {
                    int mid = (lo + hi) >>> 1;
                    float mw = cf ? measureRich(para, pos, pos + mid, size, weight, false) : tp.measureText(para, pos, pos + mid);
                    if (mw <= maxW) { n = mid; lo = mid + 1; }
                    else hi = mid - 1;
                }
                if (pos + n < para.length() && out.size() + 1 >= maxLines) {
                    String tail = para.substring(pos) + "…";
                    String fitted = fit(tail, maxW, size, weight);
                    if (!fitted.endsWith("…")) fitted = fit(para.substring(pos) + "…", maxW, size, weight);
                    out.add(fitted);
                    pos = para.length();
                } else {
                    out.add(para.substring(pos, pos + n));
                    pos += n;
                }
            }
        }
        String[] res = out.toArray(new String[0]);
        synchronized (wrapCache) { wrapCache.put(ck, res); }
        return res;
    }

    /** iOS 原生开关：52×32 轨道；iOS 27 为玻璃轨道+亮白透镜圆钮，iOS 18 为纯平绿轨白钮。 */
    void toggle(Canvas c, float left, float centerY, boolean on, float anim) {
        float w = 52f, h = 32f, top = centerY - h / 2f;
        float a = Colors.clamp01(anim);
        int trackCol = Colors.blend(pal.glass ? (pal.light ? 0x52FFFFFF : 0x42FFFFFF) : pal.trackOff,
                pal.glass ? (pal.light ? 0xE034C759 : 0xD830D158) : pal.green, a);
        round(c, left, top, left + w, top + h, 16f, trackCol);
        if (pal.glass) {
            strokeRound(c, left, top, left + w, top + h, 16f, Colors.blend(0x38FFFFFF, 0x66FFFFFF, a), 1.2f);
        }
        float kx = left + 16f + (w - 32f) * a;
        circle(c, kx, centerY + 2f, 13.4f, pal.glass ? 0x2E000000 : 0x1E000000);
        circle(c, kx, centerY + 0.8f, 13.2f, 0x1A000000);
        circle(c, kx, centerY, 13f, 0xFFFFFFFF);
        if (pal.glass) {
            circle(c, kx - 3.5f, centerY - 4.5f, 4.2f, 0x99FFFFFF); // glass thumb specular glint
        }
    }

    /** iOS 分段控件：iOS 18 圆角 9px 灰轨白块；iOS 27 胶囊玻璃轨 + 亮白玻璃滑块。 */
    void segmented(Canvas c, float l, float t, float w, float h, String[] labels, float animPos) {
        int n = labels.length;
        float rad = pal.glass ? h / 2f : 9f;
        round(c, l, t, l + w, t + h, rad, pal.segTrack);
        if (pal.glass) strokeRound(c, l, t, l + w, t + h, rad, pal.light ? 0x40FFFFFF : 0x30FFFFFF, 1f);
        float sw = w / n;
        float pos = Math.max(0f, Math.min(n - 1f, animPos));
        float sx = Math.max(l, Math.min(l + w - sw, l + sw * pos));
        round(c, sx + 3f, t + 4f, sx + sw - 3f, t + h, rad - 2f, pal.glass ? 0x24000000 : 0x14000000);
        round(c, sx + 3f, t + 3f, sx + sw - 3f, t + h - 2.5f, rad - 2.5f, pal.segSel);
        if (pal.glass) strokeRound(c, sx + 3f, t + 3f, sx + sw - 3f, t + h - 2.5f, rad - 2.5f, 0x99FFFFFF, 1f);
        for (int i = 0; i < n; i++) {
            float near = Colors.clamp01(1f - Math.abs(pos - i));
            txtBoxC(c, labels[i], l + sw * i + sw / 2f, t + h / 2f + 5f, sw - 14f, UiTokens.FS_BODY,
                    Colors.blend(pal.label2, pal.label, near), 1);
        }
    }

    /** Chevron：右尖在 (x + 4)，整体高 14.4px、宽 8.5px、线宽 2.7px（精确匹配参考图按行高缩放比例）。 */
    void chevronR(Canvas c, float x, float cy, int color) {
        p.setShader(null); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.7f);
        p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND); p.setColor(color);
        path.reset();
        path.moveTo(x - 4.5f, cy - 7.2f); path.lineTo(x + 4f, cy); path.lineTo(x - 4.5f, cy + 7.2f);
        c.drawPath(path, p);
        p.setStrokeCap(Paint.Cap.BUTT); p.setStrokeJoin(Paint.Join.MITER); p.setStyle(Paint.Style.FILL);
    }

    /** 圆形返回按钮：iOS 27 真玻璃透镜圆钮；iOS 18 实心灰白圆 + 细灰环。 */
    void backCircle(Canvas c, float cx, float cy, float r, boolean highlighted) {
        if (pal.glass) {
            pal.drawGlassCircle(c, cx, cy, r);
        } else {
            circle(c, cx, cy, r, highlighted ? (pal.light ? 0xFFEEF3FB : 0xFF323238) : (pal.light ? 0xFFF4F4FA : 0xFF242428));
            ring(c, cx, cy, r, 1.3f, pal.light ? 0xFFADADB3 : 0x2EFFFFFF);
        }
        int col = pal.light ? 0xFF0D0D0E : 0xFFFFFFFF;
        p.setShader(null); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3.4f);
        p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND); p.setColor(col);
        path.reset();
        path.moveTo(cx + 4.4f, cy - 11.4f); path.lineTo(cx - 8.5f, cy); path.lineTo(cx + 4.4f, cy + 11.4f);
        c.drawPath(path, p);
        p.setStrokeCap(Paint.Cap.BUTT); p.setStrokeJoin(Paint.Join.MITER); p.setStyle(Paint.Style.FILL);
    }

    /** iOS 蓝色对勾 ✓ */
    void checkmark(Canvas c, float cx, float cy, int color) {
        p.setShader(null); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.6f);
        p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND); p.setColor(color);
        path.reset();
        path.moveTo(cx - 7f, cy + 0.5f); path.lineTo(cx - 2f, cy + 5.5f); path.lineTo(cx + 7.5f, cy - 5f);
        c.drawPath(path, p);
        p.setStrokeCap(Paint.Cap.BUTT); p.setStrokeJoin(Paint.Join.MITER); p.setStyle(Paint.Style.FILL);
    }
}

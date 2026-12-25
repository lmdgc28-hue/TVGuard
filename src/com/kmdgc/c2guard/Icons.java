package com.kmdgc.c2guard;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

/**
 * iOS SF Symbols 风格线性图标：白色单色 glyph 放在彩色圆角方块内（经典 iOS 设置图标语言）。
 */
final class Icons {
    // Glyph IDs
    static final int SHIELD = 0, REFRESH = 1, SPEAKER = 2, PAUSE = 3, CLEAN = 4, GEAR = 5, BT = 6, PALETTE = 7,
            GAUGE = 8, SPEED = 9, SLIDERS = 10, EYE = 11, LOCK = 12, DOC = 13, PLAY = 14, BOLT = 15, CHIP = 16, CLOCK = 17;

    static void iconSquare(CanvasKit k, Canvas c, float cx, float cy, float size, int bgColor, int glyphId) {
        iconSquare(k, c, cx, cy, size, bgColor, glyphId, false);
    }

    /** jelly=true 时绘制 iOS 27 果冻玻璃感图标方块（顶部柔光层 + 边缘亮线）。 */
    static void iconSquare(CanvasKit k, Canvas c, float cx, float cy, float size, int bgColor, int glyphId, boolean jelly) {
        float half = size / 2f;
        // Delicate ambient elevation shadow under icon tile (soft lift, not heavy border)
        k.round(c, cx - half, cy - half + 2.2f, cx + half, cy + half + 2.2f, size * 0.245f, 0x0D000000);
        k.round(c, cx - half, cy - half, cx + half, cy + half, size * 0.245f, bgColor);
        glyph(k, c, glyphId, cx, cy, size * 0.27f, 0xFFFFFFFF);
        if (jelly) {
            k.round(c, cx - half + 1.2f, cy - half + 1.2f, cx + half - 1.2f, cy + 1f, size * 0.20f, 0x2EFFFFFF);
            k.strokeRound(c, cx - half, cy - half, cx + half, cy + half, size * 0.245f, 0x38FFFFFF, 1f);
        }
    }

    static void glyph(CanvasKit k, Canvas c, int id, float cx, float cy, float s, int color) {
        Paint p = k.p;
        Path path = k.path;
        p.setShader(null); p.setStyle(Paint.Style.STROKE);
        // SF Symbols Regular 比例线宽（大小图标视觉粗细统一、精致不笨重）
        p.setStrokeWidth(Math.max(1.55f, s * 0.165f));
        p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND); p.setColor(color);

        switch (id) {
            case SHIELD:
                path.reset();
                path.moveTo(cx, cy - s);
                path.lineTo(cx + s * 0.85f, cy - s * 0.6f);
                path.lineTo(cx + s * 0.75f, cy + s * 0.2f);
                path.lineTo(cx, cy + s);
                path.lineTo(cx - s * 0.75f, cy + s * 0.2f);
                path.lineTo(cx - s * 0.85f, cy - s * 0.6f);
                path.close();
                c.drawPath(path, p);
                c.drawLine(cx - s * 0.35f, cy, cx - s * 0.08f, cy + s * 0.3f, p);
                c.drawLine(cx - s * 0.08f, cy + s * 0.3f, cx + s * 0.4f, cy - s * 0.25f, p);
                break;
            case REFRESH:
                k.arcRf.set(cx - s * 0.8f, cy - s * 0.8f, cx + s * 0.8f, cy + s * 0.8f);
                c.drawArc(k.arcRf, -55f, 285f, false, p);
                path.reset();
                path.moveTo(cx + s * 0.25f, cy - s * 0.85f);
                path.lineTo(cx + s * 0.88f, cy - s * 0.75f);
                path.lineTo(cx + s * 0.78f, cy - s * 0.12f);
                c.drawPath(path, p);
                break;
            case SPEAKER:
                k.rf.set(cx - s * 0.9f, cy - s * 0.35f, cx - s * 0.45f, cy + s * 0.35f);
                c.drawRoundRect(k.rf, 2f, 2f, p);
                path.reset();
                path.moveTo(cx - s * 0.45f, cy - s * 0.35f);
                path.lineTo(cx + s * 0.1f, cy - s * 0.8f);
                path.lineTo(cx + s * 0.1f, cy + s * 0.8f);
                path.lineTo(cx - s * 0.45f, cy + s * 0.35f);
                c.drawPath(path, p);
                k.arcRf.set(cx - s * 0.05f, cy - s * 0.55f, cx + s * 0.85f, cy + s * 0.55f);
                c.drawArc(k.arcRf, -52f, 104f, false, p);
                break;
            case PAUSE:
                c.drawLine(cx - s * 0.4f, cy - s * 0.7f, cx - s * 0.4f, cy + s * 0.7f, p);
                c.drawLine(cx + s * 0.4f, cy - s * 0.7f, cx + s * 0.4f, cy + s * 0.7f, p);
                break;
            case PLAY:
                path.reset();
                path.moveTo(cx - s * 0.5f, cy - s * 0.8f);
                path.lineTo(cx + s * 0.8f, cy);
                path.lineTo(cx - s * 0.5f, cy + s * 0.8f);
                path.close();
                c.drawPath(path, p);
                break;
            case CLEAN:
                c.drawLine(cx - s * 0.85f, cy - s * 0.6f, cx + s * 0.85f, cy - s * 0.6f, p);
                c.drawLine(cx - s * 0.25f, cy - s * 0.6f, cx - s * 0.25f, cy - s * 0.85f, p);
                c.drawLine(cx + s * 0.25f, cy - s * 0.6f, cx + s * 0.25f, cy - s * 0.85f, p);
                c.drawLine(cx - s * 0.25f, cy - s * 0.85f, cx + s * 0.25f, cy - s * 0.85f, p);
                k.rf.set(cx - s * 0.58f, cy - s * 0.25f, cx + s * 0.58f, cy + s * 0.85f);
                c.drawRoundRect(k.rf, 2f, 2f, p);
                c.drawLine(cx - s * 0.2f, cy, cx - s * 0.2f, cy + s * 0.55f, p);
                c.drawLine(cx + s * 0.2f, cy, cx + s * 0.2f, cy + s * 0.55f, p);
                break;
            case GEAR: {
                path.reset();
                path.setFillType(Path.FillType.EVEN_ODD);
                double da = Math.PI * 2.0 / 8.0;
                float rIn = s * 0.66f, rOut = s * 0.96f;
                for (int i = 0; i < 8; i++) {
                    double a = i * da - Math.PI * 0.5;
                    double p0 = a - da * 0.5, p1 = a - da * 0.17, p2 = a + da * 0.17, p3 = a + da * 0.5;
                    float x0 = (float) (cx + Math.cos(p0) * rIn), y0 = (float) (cy + Math.sin(p0) * rIn);
                    if (i == 0) path.moveTo(x0, y0); else path.lineTo(x0, y0);
                    path.lineTo((float) (cx + Math.cos(p1) * rOut), (float) (cy + Math.sin(p1) * rOut));
                    path.lineTo((float) (cx + Math.cos(p2) * rOut), (float) (cy + Math.sin(p2) * rOut));
                    path.lineTo((float) (cx + Math.cos(p3) * rIn), (float) (cy + Math.sin(p3) * rIn));
                }
                path.close();
                path.addCircle(cx, cy, s * 0.34f, Path.Direction.CW);
                Paint.Style prevStyle = p.getStyle();
                p.setStyle(Paint.Style.FILL);
                c.drawPath(path, p);
                p.setStyle(prevStyle);
                break;
            }
            case BT:
                path.reset();
                path.moveTo(cx - s * 0.45f, cy - s * 0.45f);
                path.lineTo(cx + s * 0.5f, cy + s * 0.4f);
                path.lineTo(cx, cy + s);
                path.lineTo(cx, cy - s);
                path.lineTo(cx + s * 0.5f, cy - s * 0.4f);
                path.lineTo(cx - s * 0.45f, cy + s * 0.45f);
                c.drawPath(path, p);
                break;
            case PALETTE:
                k.arcRf.set(cx - s * 0.85f, cy - s * 0.85f, cx + s * 0.85f, cy + s * 0.85f);
                c.drawArc(k.arcRf, 35f, 290f, false, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx - s * 0.3f, cy - s * 0.3f, s * 0.16f, p);
                c.drawCircle(cx + s * 0.35f, cy - s * 0.3f, s * 0.16f, p);
                c.drawCircle(cx + s * 0.3f, cy + s * 0.4f, s * 0.16f, p);
                break;
            case GAUGE:
                k.arcRf.set(cx - s * 0.9f, cy - s * 0.75f, cx + s * 0.9f, cy + s * 1.05f);
                c.drawArc(k.arcRf, 180f, 180f, false, p);
                c.drawLine(cx, cy + s * 0.15f, cx + s * 0.5f, cy - s * 0.35f, p);
                c.drawLine(cx - s * 0.9f, cy + s * 0.15f, cx + s * 0.9f, cy + s * 0.15f, p);
                break;
            case SPEED:
                c.drawLine(cx - s * 0.85f, cy - s * 0.4f, cx + s * 0.2f, cy - s * 0.4f, p);
                c.drawLine(cx - s * 0.85f, cy + s * 0.1f, cx + s * 0.55f, cy + s * 0.1f, p);
                c.drawLine(cx - s * 0.85f, cy + s * 0.6f, cx - s * 0.1f, cy + s * 0.6f, p);
                path.reset();
                path.moveTo(cx + s * 0.2f, cy - s * 0.6f);
                path.lineTo(cx + s * 0.9f, cy - s * 0.4f);
                path.lineTo(cx + s * 0.3f, cy + s * 0.2f);
                c.drawPath(path, p);
                break;
            case SLIDERS:
                for (int i = 0; i < 3; i++) {
                    float yy = cy - s * 0.6f + i * s * 0.6f;
                    c.drawLine(cx - s * 0.9f, yy, cx + s * 0.9f, yy, p);
                }
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx - s * 0.25f, cy - s * 0.6f, s * 0.24f, p);
                c.drawCircle(cx + s * 0.35f, cy, s * 0.24f, p);
                c.drawCircle(cx - s * 0.35f, cy + s * 0.6f, s * 0.24f, p);
                break;
            case EYE:
                k.arcRf.set(cx - s * 0.9f, cy - s * 0.55f, cx + s * 0.9f, cy + s * 0.55f);
                path.reset();
                path.moveTo(cx - s * 0.9f, cy);
                path.quadTo(cx, cy - s * 0.95f, cx + s * 0.9f, cy);
                path.quadTo(cx, cy + s * 0.95f, cx - s * 0.9f, cy);
                c.drawPath(path, p);
                c.drawCircle(cx, cy, s * 0.28f, p);
                break;
            case LOCK:
                k.rf.set(cx - s * 0.65f, cy - s * 0.1f, cx + s * 0.65f, cy + s * 0.85f);
                c.drawRoundRect(k.rf, 3f, 3f, p);
                k.arcRf.set(cx - s * 0.42f, cy - s * 0.85f, cx + s * 0.42f, cy + s * 0.2f);
                c.drawArc(k.arcRf, 180f, 180f, false, p);
                break;
            case DOC:
                k.rf.set(cx - s * 0.6f, cy - s * 0.9f, cx + s * 0.6f, cy + s * 0.9f);
                c.drawRoundRect(k.rf, 2f, 2f, p);
                c.drawLine(cx - s * 0.3f, cy - s * 0.3f, cx + s * 0.3f, cy - s * 0.3f, p);
                c.drawLine(cx - s * 0.3f, cy + s * 0.15f, cx + s * 0.3f, cy + s * 0.15f, p);
                c.drawLine(cx - s * 0.3f, cy + s * 0.6f, cx + s * 0.1f, cy + s * 0.6f, p);
                break;
            case BOLT:
                path.reset();
                path.moveTo(cx + s * 0.2f, cy - s * 0.95f);
                path.lineTo(cx - s * 0.65f, cy + s * 0.1f);
                path.lineTo(cx + s * 0.05f, cy + s * 0.1f);
                path.lineTo(cx - s * 0.2f, cy + s * 0.95f);
                path.lineTo(cx + s * 0.65f, cy - s * 0.1f);
                path.lineTo(cx - s * 0.05f, cy - s * 0.1f);
                path.close();
                c.drawPath(path, p);
                break;
            case CHIP:
                k.rf.set(cx - s * 0.6f, cy - s * 0.6f, cx + s * 0.6f, cy + s * 0.6f);
                c.drawRoundRect(k.rf, 2f, 2f, p);
                k.rf.set(cx - s * 0.25f, cy - s * 0.25f, cx + s * 0.25f, cy + s * 0.25f);
                c.drawRoundRect(k.rf, 1f, 1f, p);
                c.drawLine(cx - s * 0.35f, cy - s * 0.95f, cx - s * 0.35f, cy - s * 0.6f, p);
                c.drawLine(cx + s * 0.35f, cy - s * 0.95f, cx + s * 0.35f, cy - s * 0.6f, p);
                c.drawLine(cx - s * 0.35f, cy + s * 0.6f, cx - s * 0.35f, cy + s * 0.95f, p);
                c.drawLine(cx + s * 0.35f, cy + s * 0.6f, cx + s * 0.35f, cy + s * 0.95f, p);
                break;
            case CLOCK:
                c.drawCircle(cx, cy, s * 0.88f, p);
                c.drawLine(cx, cy - s * 0.5f, cx, cy, p);
                c.drawLine(cx, cy, cx + s * 0.38f, cy + s * 0.22f, p);
                break;
            default:
                c.drawCircle(cx, cy, s * 0.6f, p);
                break;
        }
        p.setStyle(Paint.Style.FILL);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setStrokeJoin(Paint.Join.MITER);
    }

    private Icons() {}
}

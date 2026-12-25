package com.kmdgc.c2guard;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.View;

/**
 * 原生 View 液态玻璃背景：与主页 Palette.drawGlassSurface 同源渲染管线。
 * - 直接用主页已缓存的模糊壁纸 BitmapShader（按 View 在屏幕上的真实坐标对齐取样），
 *   不是简单画一块半透明白板；叠加浓度 tint、顶部光泽渐变与左上折射高光描边。
 * - 所有 Paint / Shader / Matrix 复用，绘制零对象分配。
 * mode: 0=主页同款玻璃卡片, 1=磨砂玻璃按钮（极浅描边）, 2=状态横幅玻璃, 3=强调胶囊玻璃, 4=内嵌浅层（无描边纯叠色）。
 */
final class GlassDrawable extends Drawable {
    private final View owner;
    private final Palette palette;
    private final DiagTheme theme;
    private final int mode;
    private final float radiusPx;
    private final RectF rf = new RectF();
    private BitmapShader cachedShader = null;
    private Bitmap cachedShaderBmp = null;
    private final int[] loc = new int[2];

    private final Paint blurPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final LinearGradient sheenUnit;
    private final LinearGradient rimUnit;

    GlassDrawable(View owner, Palette palette, DiagTheme theme, int mode, float radiusPx) {
        this.owner = owner;
        this.palette = palette;
        this.theme = theme;
        this.mode = mode;
        this.radiusPx = radiusPx;
        float hf = theme.glass ? 0.7f : 0f;
        sheenUnit = new LinearGradient(0f, 0f, 0f, 1f,
                new int[]{Colors.withAlpha(0xFFFFFFFF, (int) ((0.10f + 0.20f * hf) * 255f)),
                        Colors.withAlpha(0xFFFFFFFF, (int) ((0.03f + 0.05f * hf) * 255f)), 0x00FFFFFF},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
        rimUnit = new LinearGradient(0f, 0f, 1f, 1f,
                new int[]{Colors.withAlpha(0xFFFFFFFF, theme.light ? 0xC4 : 0x80),
                        Colors.withAlpha(0xFFFFFFFF, theme.light ? 0x55 : 0x30),
                        Colors.withAlpha(0xFFFFFFFF, theme.light ? 0x9A : 0x4C)},
                new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.isEmpty()) return;
        float l = b.left, t = b.top, r = b.right, bo = b.bottom;
        rf.set(l, t, r, bo);

        if (!theme.glass || palette == null) {
            tintPaint.setColor(mode == 0 ? theme.card : theme.inset);
            canvas.drawRoundRect(rf, radiusPx, radiusPx, tintPaint);
            return;
        }

        Bitmap blurBmp = palette.glassBlurBitmap();
        float tintA = palette.cardTintAlpha();

        // 柔和环境投影（Apple 式极浅浮起，避免底部灰边带）
        if (mode == 0) {
            shadowPaint.setColor(theme.light ? 0x0D000000 : 0x26000000);
            canvas.drawRoundRect(rf.left + 3f, rf.top + 2f, rf.right - 3f, rf.bottom + 6f, radiusPx, radiusPx, shadowPaint);
        }
        if (mode == 4) {
            // 内嵌浅层：直接叠在父玻璃卡上的极浅 tonal 层，不再重复采样模糊壁纸、不加描边与投影
            tintPaint.setColor(theme.light ? 0x2BFFFFFF : 0x1AFFFFFF);
            canvas.drawRoundRect(rf, radiusPx, radiusPx, tintPaint);
            return;
        }

        // 1. 对齐屏幕坐标的模糊壁纸底（与主页 drawBackground 的 [-18, -18, 1298, 738] 逻辑映射一致）
        if (blurBmp != null && !blurBmp.isRecycled()) {
            owner.getLocationOnScreen(loc);
            float swPx = Math.max(1, getScreenWidthApprox());
            float shPx = Math.max(1, getScreenHeightApprox());
            float spanW = swPx * (1280f + 36f) / 1280f;
            float spanH = shPx * (720f + 36f) / 720f;
            float originX = -swPx * 18f / 1280f;
            float originY = -shPx * 18f / 720f;
            float sx = spanW / blurBmp.getWidth(), sy = spanH / blurBmp.getHeight();
            float tx = originX - loc[0] + l, ty = originY - loc[1] + t;
            if (cachedShader == null || cachedShaderBmp != blurBmp) {
                cachedShaderBmp = blurBmp;
                cachedShader = new BitmapShader(blurBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            }
            workMat.reset();
            workMat.postScale(sx, sy);
            workMat.postTranslate(tx, ty);
            cachedShader.setLocalMatrix(workMat);
            blurPaint.setShader(cachedShader);
            canvas.drawRoundRect(rf, radiusPx, radiusPx, blurPaint);
            blurPaint.setShader(null);
        } else {
            tintPaint.setColor(theme.light ? 0xD8F2EDE4 : 0xE0222834);
            canvas.drawRoundRect(rf, radiusPx, radiusPx, tintPaint);
        }

        // 2. 浓度 / 模式叠色
        if (mode == 0) {
            tintPaint.setColor(Colors.withAlpha(theme.light ? 0xFFFFFF : 0x1A1E2B, alphaByte(tintA)));
        } else if (mode == 1) {
            tintPaint.setColor(theme.light ? 0x66FFFFFF : 0x3DFFFFFF);
        } else if (mode == 2) {
            tintPaint.setColor(Colors.withAlpha(theme.accent, theme.light ? 28 : 48));
        } else {
            tintPaint.setColor(Colors.withAlpha(theme.accent, theme.light ? 36 : 50));
        }
        canvas.drawRoundRect(rf, radiusPx, radiusPx, tintPaint);

        // 3. 顶部折射高光 sheen
        sheenUnit.setLocalMatrix(buildMatrix(r - l, bo - t, l, t));
        sheenPaint.setShader(sheenUnit);
        canvas.drawRoundRect(rf, radiusPx, radiusPx, sheenPaint);
        sheenPaint.setShader(null);

        // 4. 高光边缘描边
        float density = owner.getResources() != null ? owner.getResources().getDisplayMetrics().density : 3f;
        rimPaint.setStyle(Paint.Style.STROKE);
        if (mode == 3) {
            rimPaint.setShader(null);
            rimPaint.setColor(Colors.withAlpha(theme.accent, 220));
            rimPaint.setStrokeWidth(1.6f * density);
        } else if (mode == 2) {
            rimPaint.setShader(null);
            rimPaint.setColor(Colors.withAlpha(theme.accent, 70));
            rimPaint.setStrokeWidth(1f * density);
        } else if (mode == 1) {
            // 按钮极浅高光细边（不用深灰/蓝色描边，消除满屏框线感）
            rimPaint.setShader(null);
            rimPaint.setColor(Colors.withAlpha(0xFFFFFFFF, theme.light ? 0x8C : 0x2A));
            rimPaint.setStrokeWidth(1f * density);
        } else {
            rimUnit.setLocalMatrix(buildMatrix(r - l, bo - t, l, t));
            rimPaint.setShader(rimUnit);
            rimPaint.setStrokeWidth(1.3f * density);
        }
        canvas.drawRoundRect(rf, radiusPx, radiusPx, rimPaint);
        rimPaint.setShader(null);
        rimPaint.setStyle(Paint.Style.FILL);
    }

    private static int alphaByte(float a) {
        int v = Math.round(a * 255f);
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    private final Matrix workMat = new Matrix();
    private Matrix buildMatrix(float sx, float sy, float tx, float ty) {
        workMat.reset();
        workMat.postScale(sx, sy);
        workMat.postTranslate(tx, ty);
        return workMat;
    }

    private int getScreenWidthApprox() {
        android.content.res.Resources r = owner.getResources();
        return r != null ? r.getDisplayMetrics().widthPixels : 1280;
    }

    private int getScreenHeightApprox() {
        android.content.res.Resources r = owner.getResources();
        return r != null ? r.getDisplayMetrics().heightPixels : 720;
    }

    @Override public void setAlpha(int alpha) { tintPaint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter colorFilter) { }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}

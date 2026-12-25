package com.kmdgc.c2guard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

/**
 * 固定高度骨架屏：与结果列表/空状态共用同一槽位高度，异步数据到达仅替换槽位内容，不改变容器尺寸（零布局跳动）。
 * 圆角 R-XS / R-SM Token，柔和呼吸透明度，不阻塞焦点。
 */
final class SkeletonView extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rf = new RectF();
    private final DiagTheme theme;
    private final int rows;
    private final float dp;
    private boolean animating;

    SkeletonView(Context context, DiagTheme theme, int rows) {
        super(context);
        this.theme = theme;
        this.rows = Math.max(2, rows);
        this.dp = context.getResources().getDisplayMetrics().density;
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        setFocusable(false);
        setClickable(false);
        setBackgroundColor(android.graphics.Color.TRANSPARENT);
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); animating = true; postInvalidateOnAnimation(); }
    @Override protected void onDetachedFromWindow() { animating = false; super.onDetachedFromWindow(); }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        float w = getWidth(), h = getHeight();
        if (w <= 0f || h <= 0f) return;
        float phase = (SystemClock.uptimeMillis() % 1400L) / 1400f;
        float pulse = 0.55f + 0.45f * (float) Math.sin(phase * Math.PI);
        int base = theme.light ? 0x142B2118 : 0x22FFFFFF;
        int alpha = Math.max(10, Math.min(90, (int) ((base >>> 24) * pulse)));
        int col = Colors.withAlpha(base, alpha);
        float pad = 14f * dp;
        float rowH = Math.max(10f * dp, Math.min(16f * dp, (h - pad * 2f) / rows * 0.52f));
        float gap = rows > 1 ? Math.max(6f * dp, Math.min(14f * dp, (h - pad * 2f - rows * rowH) / (rows - 1))) : 0f;
        p.setShader(null); p.setStyle(Paint.Style.FILL); p.setColor(col);
        float y = pad;
        for (int i = 0; i < rows && y + rowH <= h - pad * 0.2f; i++) {
            float frac = i == 0 ? 0.42f : (i % 3 == 1 ? 0.92f : 0.72f);
            float l = pad, r = pad + (w - pad * 2f) * frac;
            float rad = 6f * dp; // 约 R-XS 8 的柔和骨架圆角
            rf.set(l, y, r, y + rowH);
            c.drawRoundRect(rf, rad, rad, p);
            y += rowH + gap;
        }
        if (animating && isShown()) postInvalidateOnAnimation();
    }
}

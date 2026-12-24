package com.kmdgc.c2guard;

import android.graphics.Color;

/**
 * 纯颜色与数值数学工具（无状态、无副作用）。
 */
final class Colors {
    static int blend(int a, int b, float t) {
        t = clamp01(t);
        int r = Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t);
        int g = Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t);
        int bl = Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t);
        int al = Math.round(Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t);
        return Color.argb(al, r, g, bl);
    }

    static int tint(int base, int accent, float t) {
        int r = Math.round(Color.red(base) + (Color.red(accent) - Color.red(base)) * t);
        int g = Math.round(Color.green(base) + (Color.green(accent) - Color.green(base)) * t);
        int bl = Math.round(Color.blue(base) + (Color.blue(accent) - Color.blue(base)) * t);
        return Color.argb(Color.alpha(base), r, g, bl);
    }

    /** Blend including alpha channel (keeps glass translucent; Color.rgb alone would force alpha=255). */
    static int blendAlpha(int a, int b, float t) {
        t = clamp01(t);
        int r = Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t);
        int g = Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t);
        int bl = Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t);
        int al = Math.round(Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t);
        return Color.argb(al, r, g, bl);
    }

    static int withAlpha(int color, int alpha) {
        if (alpha < 0) alpha = 0;
        else if (alpha > 255) alpha = 255;
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    static int lighten(int c, float t) { return blend(c, 0xFFFFFFFF, t); }
    static int darken(int c, float t) { return blend(c, 0xFF000000, t); }

    static float clamp01(float v) {
        return v < 0f ? 0f : v > 1f ? 1f : v;
    }

    static float easeOutBack(float x) {
        x = clamp01(x);
        float c1 = 1.70158f;
        float c3 = c1 + 1f;
        float t = x - 1f;
        return 1f + c3 * t * t * t + c1 * t * t;
    }

    private Colors() {}
}

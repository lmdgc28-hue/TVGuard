package com.kmdgc.c2guard;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;

/**
 * 中英文分层字号 / 颜色 / 英文家族自定义引擎：
 * - 按三级界面独立设置：1=主页（仪表盘与主页浮层）、2=二级菜单（设置分类列表与壁纸中心）、
 *   3=三级菜单（参数编辑详情、白名单/报告页与安全诊断面板/确认弹窗）。
 * - 中文与英文/数字独立调整字号偏移、字体颜色；英文另可选字体家族（默认粗黑 / 系统原生 / 等宽代码）。
 * - 颜色提供 10 档且浅深双主题自动映射高对比色阶，未选色（def）保留原语义色。
 */
final class FontStyle {
    static final String[] COLOR_VALUES = {"def", "ink", "navy", "teal", "green", "amber", "orange", "red", "purple", "brown"};
    static final String[] COLOR_LABELS = {"跟随主题默认", "墨黑", "藏青", "青碧", "森林绿", "暖琥珀", "暖橙红", "朱红", "紫罗兰", "摩卡棕"};
    private static final int[] COLOR_LIGHT = {0, 0xFF111114, 0xFF0F3D6E, 0xFF0E7490, 0xFF15803D, 0xFF92400E, 0xFFC2410C, 0xFFB91C1C, 0xFF6D28D9, 0xFF5C4033};
    private static final int[] COLOR_DARK = {0, 0xFFFFFFFF, 0xFF7CC4FF, 0xFF67E8F9, 0xFF86EFAC, 0xFFFCD34D, 0xFFFDBA74, 0xFFFCA5A5, 0xFFC4B5FD, 0xFFD6C7B2};

    static final String[] SIZE_VALUES = {"p0", "m2", "p2", "p4"};
    static final String[] SIZE_LABELS = {"标准（默认大小）", "紧凑（小 2 号）", "放大（大 2 号）", "特大（大 4 号）"};

    static final String[] LATIN_FONT_VALUES = {"tv_sans", "system_sans", "mono"};
    static final String[] LATIN_FONT_LABELS = {"粗黑体（默认）", "系统原生黑体", "等宽代码字"};

    private static volatile int VERSION = 1;
    private static boolean listenerInit = false;
    private static int cachedVer = -1;

    // SharedPreferences 对监听器只持弱引用，必须用静态强引用字段持有，否则 GC 后监听器失效
    private static SharedPreferences.OnSharedPreferenceChangeListener prefListener;

    static synchronized void init(Context ctx) {
        if (listenerInit || ctx == null) return;
        listenerInit = true;
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(UiConfig.PREFS_NAME, Context.MODE_PRIVATE);
        prefListener = (s, key) -> { if (key != null && key.startsWith("fs_")) VERSION++; };
        sp.registerOnSharedPreferenceChangeListener(prefListener);
    }

    private static String lightCacheMode = "";
    private static long lightCacheHour = -1L;
    private static boolean lightCacheVal = true;

    static boolean isLight(Context ctx) {
        String m = sp(ctx).getString("appearance_mode", "light");
        long hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        long h = "auto".equals(m) ? hour : -1L;
        if (m.equals(lightCacheMode) && h == lightCacheHour) return lightCacheVal;
        boolean light = !"dark".equals(m) && ("light".equals(m) || (hour >= 7 && hour < 19));
        lightCacheMode = m; lightCacheHour = h; lightCacheVal = light;
        return light;
    }

    static int version() { return VERSION; }

    private static String k(int level, String part) {
        return "fs_l" + level + "_" + part;
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(UiConfig.PREFS_NAME, Context.MODE_PRIVATE);
    }

    static boolean hasOverride(Context ctx, int level) {
        if (ctx == null || level < 1 || level > 3) return false;
        SharedPreferences s = sp(ctx); // SharedPreferences 读内存 HashMap，直接实时读取无任何缓存过期风险
        return !"p0".equals(s.getString(k(level, "cjk_size"), "p0"))
                || !"p0".equals(s.getString(k(level, "lat_size"), "p0"))
                || !"def".equals(s.getString(k(level, "cjk_color"), "def"))
                || !"def".equals(s.getString(k(level, "lat_color"), "def"))
                || !"tv_sans".equals(s.getString(k(level, "lat_font"), "tv_sans"));
    }

    static float sizeDelta(Context ctx, int level, boolean cjk) {
        String v = sp(ctx).getString(k(level, cjk ? "cjk_size" : "lat_size"), "p0");
        if ("m2".equals(v)) return -2f;
        if ("p2".equals(v)) return 2f;
        if ("p4".equals(v)) return 4f;
        return 0f;
    }

    static float deltaForSizeValue(String v) {
        if ("m2".equals(v)) return -2f;
        if ("p2".equals(v)) return 2f;
        if ("p4".equals(v)) return 4f;
        return 0f;
    }

    static int colorValue(Context ctx, int level, boolean cjk, int fallback, boolean light) {
        String key = sp(ctx).getString(k(level, cjk ? "cjk_color" : "lat_color"), "def");
        for (int i = 1; i < COLOR_VALUES.length; i++) {
            if (COLOR_VALUES[i].equals(key)) return light ? COLOR_LIGHT[i] : COLOR_DARK[i];
        }
        return fallback;
    }

    /** 解析颜色选择器的真实色块颜色（def 返回 0 表示跟随当前主题色） */
    static int swatchColor(String value, boolean light) {
        for (int i = 1; i < COLOR_VALUES.length; i++) {
            if (COLOR_VALUES[i].equals(value)) return light ? COLOR_LIGHT[i] : COLOR_DARK[i];
        }
        return 0;
    }

    static Typeface latinTypeface(Context ctx, int level, int weight) {
        String v = sp(ctx).getString(k(level, "lat_font"), "tv_sans");
        if ("system_sans".equals(v)) return Typeface.create("sans-serif", weight >= 1 ? Typeface.BOLD : Typeface.NORMAL);
        if ("mono".equals(v)) return Typeface.create("monospace", weight >= 1 ? Typeface.BOLD : Typeface.NORMAL);
        return UiTokens.typeface(weight);
    }

    /** 中英文分段判定：汉字、中文全角标点与弯引号归中文，ASCII 字母数字与单位符号归英文 */
    static boolean isCjkChar(char c) {
        if (c < 0x80) return false;
        if (c >= 0x2E80 && c <= 0x9FFF) return true;
        if (c >= 0x3000 && c <= 0x303F) return true;
        if (c >= 0xFF00 && c <= 0xFFEF) return true;
        if (c == 0x201C || c == 0x201D || c == 0x2018 || c == 0x2019 || c == 0x2025) return true;
        return false;
    }

    /** 原生 TextView/Button：用 Spannable 给中文与英文分别叠加字号、颜色（未覆盖的 span 不添加，保留默认样式） */
    static CharSequence spannableFor(Context ctx, CharSequence text, int level, float canvasSize, boolean light) {
        if (text == null || text.length() == 0 || !hasOverride(ctx, level)) return text;
        String s = text.toString();
        SpannableString sp = new SpannableString(s);
        int n = s.length(), i = 0;
        float density = ctx.getResources().getDisplayMetrics().scaledDensity;
        while (i < n) {
            boolean cjk = isCjkChar(s.charAt(i));
            int j = i + 1;
            while (j < n && isCjkChar(s.charAt(j)) == cjk) j++;
            float d = sizeDelta(ctx, level, cjk);
            if (d != 0f) {
                float spVal = UiTokens.textSizeSp(ctx, canvasSize + d);
                int px = Math.round(spVal * density);
                sp.setSpan(new AbsoluteSizeSpan(px, false), i, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            String ck = sp(ctx).getString(k(level, cjk ? "cjk_color" : "lat_color"), "def");
            for (int ci = 1; ci < COLOR_VALUES.length; ci++) {
                if (COLOR_VALUES[ci].equals(ck)) {
                    sp.setSpan(new ForegroundColorSpan(light ? COLOR_LIGHT[ci] : COLOR_DARK[ci]), i, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    break;
                }
            }
            i = j;
        }
        return sp;
    }

    private FontStyle() {}
}

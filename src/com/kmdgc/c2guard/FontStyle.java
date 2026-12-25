package com.kmdgc.c2guard;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.MetricAffectingSpan;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 中英文分层字号 / 颜色 / 字体样式自定义引擎（第 5 项增强版）：
 * - 按三级界面独立设置：1=主页, 2=二级菜单, 3=三级菜单与诊断面板。
 * - 字号：连续滑条偏移 -4..+8（兼容旧 p0/m2/p2/p4 字符串）；颜色：主题默认、旧预设名或 #RRGGBB 调色盘自定义色。
 * - 调色盘/字号编辑器实时预览：previewMap 内存覆盖表，预览只改内存并 VERSION++，OK 才写盘，BACK 一键清空还原。
 * - 深色模式自定义 hex 颜色自动做低明度提亮保护，保证文字对比清晰。
 */
final class FontStyle {
    static final String[] COLOR_VALUES = {"def", "ink", "navy", "teal", "green", "amber", "orange", "red", "purple", "brown"};
    static final String[] COLOR_LABELS = {"跟随主题默认", "墨黑", "藏青", "青碧", "森林绿", "暖琥珀", "暖橙红", "朱红", "紫罗兰", "摩卡棕"};
    private static final int[] COLOR_LIGHT = {0, 0xFF111114, 0xFF0F3D6E, 0xFF0E7490, 0xFF15803D, 0xFF92400E, 0xFFC2410C, 0xFFB91C1C, 0xFF6D28D9, 0xFF5C4033};
    private static final int[] COLOR_DARK = {0, 0xFFFFFFFF, 0xFF7CC4FF, 0xFF67E8F9, 0xFF86EFAC, 0xFFFCD34D, 0xFFFDBA74, 0xFFFCA5A5, 0xFFC4B5FD, 0xFFD6C7B2};

    static final String[] SIZE_VALUES = {"p0", "m2", "p2", "p4"};
    static final String[] SIZE_LABELS = {"标准（默认大小）", "紧凑（小 2 号）", "放大（大 2 号）", "特大（大 4 号）"};

    static final String[] LATIN_FONT_VALUES = {"tv_sans", "system_sans", "mono", "serif", "serif_mono", "condensed"};
    static final String[] LATIN_FONT_LABELS = {"电视粗黑体（默认）", "系统原生黑体", "等宽代码字", "衬线罗马体", "等宽衬线体", "窄体黑体"};

    static final String[] CJK_STYLE_VALUES = {"default", "medium", "bold", "italic"};
    static final String[] CJK_STYLE_LABELS = {"跟随界面字重（默认）", "柔和半粗体", "醒目加粗体", "斜体黑体"};

    static final String[] LAT_STYLE_VALUES = {"normal", "italic", "bold", "bold_italic"};
    static final String[] LAT_STYLE_LABELS = {"常规字重（默认）", "斜体", "加粗体", "加粗斜体"};

    /** 调色盘 4×4 预设：第 0 个为主题默认（def），其余 15 个精选高辨识度色 */
    static final String[] PALETTE_PRESETS = {
            "def",
            "#111114", "#0F3D6E", "#0E7490", "#15803D",
            "#B45309", "#C2410C", "#B91C1C", "#BE185D",
            "#6D28D9", "#4338CA", "#0369A1", "#0F766E",
            "#5C4033", "#475569", "#DB2777"
    };

    private static final Map<String, String> previewMap = new HashMap<>();
    private static volatile int VERSION = 1;
    // 全量 fs_* 偏好内存快照：Canvas 每帧几十次文字测量/绘制，不再反复走 SharedPreferences 跨进程读取
    private static final Map<String, String> fsCache = new HashMap<>();
    private static final boolean[] overrideCache = new boolean[4];
    private static int fsCacheVersion = -1;
    private static final String[] PART_NAMES = {"cjk_size", "lat_size", "cjk_color", "lat_color", "lat_font", "cjk_style", "lat_style"};
    private static final String[] PART_DEFS = {"0", "0", "def", "def", "tv_sans", "default", "normal"};
    private static final Map<String, String> fsDefaults = new HashMap<>();
    static {
        for (int lv = 1; lv <= 3; lv++) for (int i = 0; i < PART_NAMES.length; i++) fsDefaults.put(k(lv, PART_NAMES[i]), PART_DEFS[i]);
    }

    private static void ensureCache(Context ctx) {
        if (ctx == null) return;
        if (fsCacheVersion == VERSION && !fsCache.isEmpty()) return;
        SharedPreferences s = sp(ctx);
        synchronized (previewMap) {
            fsCache.clear();
            for (int lv = 1; lv <= 3; lv++) {
                boolean over = false;
                for (int i = 0; i < PART_NAMES.length; i++) {
                    String key = k(lv, PART_NAMES[i]);
                    String pv = previewMap.get(key);
                    String v = pv != null ? pv : s.getString(key, PART_DEFS[i]);
                    fsCache.put(key, v);
                    if (i < 2) { if (deltaForSizeValue(v) != 0f) over = true; }
                    else if (!PART_DEFS[i].equals(v)) over = true;
                }
                overrideCache[lv] = over;
            }
        }
        fsCacheVersion = VERSION;
    }
    private static boolean listenerInit = false;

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

    static void setPreviewValue(String key, String value) {
        synchronized (previewMap) { previewMap.put(key, value); }
        VERSION++;
    }

    static void clearPreviewValues() {
        synchronized (previewMap) { previewMap.clear(); }
        VERSION++;
    }

    /** 统一读取入口：优先内存预览值，其次 SharedPreferences 持久化值（内存 HashMap 读取微秒级）。 */
    private static String val(Context ctx, String key, String def) {
        if (ctx == null) return def;
        ensureCache(ctx);
        String v = fsCache.get(key);
        return v != null ? v : def;
    }

    static String valOf(Context ctx, String key, String def) { return val(ctx, key, def); }

    private static String k(int level, String part) { return "fs_l" + level + "_" + part; }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(UiConfig.PREFS_NAME, Context.MODE_PRIVATE);
    }

    static boolean hasOverride(Context ctx, int level) {
        if (level < 1 || level > 3 || ctx == null) return false;
        ensureCache(ctx);
        return overrideCache[level];
    }

    static float sizeDelta(Context ctx, int level, boolean cjk) {
        return deltaForSizeValue(val(ctx, k(level, cjk ? "cjk_size" : "lat_size"), "0"));
    }

    static float deltaForSizeValue(String v) {
        if (v == null) return 0f;
        if ("m2".equals(v)) return -2f;
        if ("p2".equals(v)) return 2f;
        if ("p4".equals(v)) return 4f;
        if ("m4".equals(v)) return -4f;
        if ("p0".equals(v) || "def".equals(v)) return 0f;
        try { return Float.parseFloat(v); } catch (Exception e) { return 0f; }
    }

    /** 深色模式自定义 hex 亮度保护：明度过暗时提亮到可读区间并略降饱和，返回实际使用的 ARGB。 */
    private static int applyReadabilityGuard(int argb, boolean light) {
        if (light) return argb;
        float[] hsv = new float[3];
        Color.colorToHSV(argb, hsv);
        boolean changed = false;
        if (hsv[2] < 0.62f) { hsv[2] = 0.72f; hsv[1] *= 0.8f; changed = true; }
        if (changed) {
            hsv[1] = Math.max(0f, Math.min(1f, hsv[1]));
            return Color.HSVToColor(hsv) | 0xFF000000;
        }
        return argb | 0xFF000000;
    }

    private static int parseHex(String hex) {
        try {
            return Color.parseColor(hex) | 0xFF000000;
        } catch (Throwable t) {
            return 0xFF007AFF;
        }
    }

    /** 色板圆点 / 预览色块解析：def 返回 0 表示跟随主题色，支持旧预设名与 #RRGGBB。 */
    static int swatchColor(String value, boolean light) {
        if (value == null) return 0;
        for (int i = 1; i < COLOR_VALUES.length; i++) {
            if (COLOR_VALUES[i].equals(value)) return light ? COLOR_LIGHT[i] : COLOR_DARK[i];
        }
        if (value.startsWith("#")) return applyReadabilityGuard(parseHex(value), light);
        return 0;
    }

    /** 非默认自定义文字色（def 时返回 0，供原生 Spannable 判断是否需要叠加颜色 Span）。 */
    static int customColorOrZero(Context ctx, int level, boolean cjk, boolean light) {
        String cv = val(ctx, k(level, cjk ? "cjk_color" : "lat_color"), "def");
        int sw = swatchColor(cv, light);
        return sw != 0 ? sw : 0;
    }

    static int colorValue(Context ctx, int level, boolean cjk, int fallback, boolean light) {
        String key = val(ctx, k(level, cjk ? "cjk_color" : "lat_color"), "def");
        if (key == null || "def".equals(key)) return fallback;
        int sw = swatchColor(key, light);
        return sw != 0 ? sw : fallback;
    }

    static Typeface latinTypeface(Context ctx, int level, int weight) {
        String v = val(ctx, k(level, "lat_font"), "tv_sans");
        String latStyle = val(ctx, k(level, "lat_style"), "normal");
        int st = styleFlag(latStyle, weight);
        if ("system_sans".equals(v)) return Typeface.create("sans-serif", st);
        if ("mono".equals(v)) return Typeface.create("monospace", st);
        if ("serif".equals(v)) return Typeface.create("serif", st);
        if ("serif_mono".equals(v)) return Typeface.create("serif-monospace", st);
        if ("condensed".equals(v)) return Typeface.create("sans-serif-condensed", st);
        // 默认电视粗黑体：非斜体走内置字重文件；斜体/加粗斜体基于内置字重叠加倾斜样式
        if ("italic".equals(latStyle) || "bold_italic".equals(latStyle)) {
            return Typeface.create(UiTokens.typeface(2), Typeface.ITALIC);
        }
        return UiTokens.typeface(weight);
    }

    private static int styleFlag(String latStyle, int weight) {
        if ("italic".equals(latStyle)) return Typeface.ITALIC;
        if ("bold".equals(latStyle)) return Typeface.BOLD;
        if ("bold_italic".equals(latStyle)) return Typeface.BOLD_ITALIC;
        return weight >= 1 ? Typeface.BOLD : Typeface.NORMAL;
    }

    static Typeface cjkTypeface(Context ctx, int level, int weight) {
        String cs = val(ctx, k(level, "cjk_style"), "default");
        if ("medium".equals(cs)) return UiTokens.typeface(0);
        if ("bold".equals(cs) || "italic".equals(cs)) return UiTokens.typeface(2);
        return UiTokens.typeface(weight);
    }

    static float cjkSkewX(Context ctx, int level) {
        return "italic".equals(val(ctx, k(level, "cjk_style"), "default")) ? -0.22f : 0f;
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

    private static final class FontRunSpan extends MetricAffectingSpan {
        private final Typeface tf;
        private final float skew;
        FontRunSpan(Typeface tf, float skew) { this.tf = tf; this.skew = skew; }
        @Override public void updateDrawState(android.text.TextPaint ds) { apply(ds); }
        @Override public void updateMeasureState(android.text.TextPaint ds) { apply(ds); }
        private void apply(android.text.TextPaint ds) {
            if (tf != null) ds.setTypeface(tf);
            ds.setTextSkewX(skew);
        }
    }

    /** 原生 TextView/Button：Spannable 叠加中英文独立字号、颜色、字体家族与斜体（skew）。 */
    static CharSequence spannableFor(Context ctx, CharSequence text, int level, float canvasSize, boolean light) {
        return spannableFor(ctx, text, level, canvasSize, 0, light);
    }

    /** 与 CanvasKit.runPaint 完全一致的 FontStyle 覆盖逻辑：按传入 weight 选字重（0=SemiBold 正文，1/2=Bold 强调），不再硬编码 weight=1。 */
    static CharSequence spannableFor(Context ctx, CharSequence text, int level, float canvasSize, int weight, boolean light) {
        if (text == null || text.length() == 0 || !hasOverride(ctx, level)) return text;
        String s = text.toString();
        SpannableString sp = new SpannableString(s);
        int n = s.length(), i = 0;
        float density = ctx.getResources().getDisplayMetrics().scaledDensity;
        String latFont = val(ctx, k(level, "lat_font"), "tv_sans");
        String latStyle = val(ctx, k(level, "lat_style"), "normal");
        String cjkStyle = val(ctx, k(level, "cjk_style"), "default");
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
            int cc = customColorOrZero(ctx, level, cjk, light);
            if (cc != 0) {
                sp.setSpan(new ForegroundColorSpan(cc), i, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            Typeface runTf = null;
            float runSkew = 0f;
            if (cjk) {
                if (!"default".equals(cjkStyle)) runTf = cjkTypeface(ctx, level, weight);
                runSkew = cjkSkewX(ctx, level);
            } else {
                if (!"tv_sans".equals(latFont) || !"normal".equals(latStyle)) runTf = latinTypeface(ctx, level, weight);
                runSkew = 0f;
            }
            if (runTf != null || runSkew != 0f) {
                sp.setSpan(new FontRunSpan(runTf, runSkew), i, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            i = j;
        }
        return sp;
    }

    static void resetToDefaults(SharedPreferences sp) {
        if (sp == null) return;
        SharedPreferences.Editor ed = sp.edit();
        for (int lv = 1; lv <= 3; lv++) {
            String pk = "fs_l" + lv + "_";
            ed.putString(pk + "cjk_size", "0").putString(pk + "lat_size", "0")
              .putString(pk + "cjk_color", "def").putString(pk + "lat_color", "def")
              .putString(pk + "lat_font", "tv_sans").putString(pk + "cjk_style", "default")
              .putString(pk + "lat_style", "normal");
        }
        ed.apply();
        clearPreviewValues();
    }

    /** 在预设色板数组中定位 hex / def 的下标（找不到返回 -1，用于滑条与色板网格双向同步）。 */
    static int paletteIndexOf(String value) {
        if (value == null) return -1;
        String u = value.toUpperCase(Locale.ROOT);
        for (int i = 0; i < PALETTE_PRESETS.length; i++) {
            if (PALETTE_PRESETS[i].equalsIgnoreCase(u) || PALETTE_PRESETS[i].equals(value)) return i;
        }
        return -1;
    }

    /** 把存储值（def / #hex / 旧预设名）解析成 HSV，供打开调色盘时初始化滑条与 2D 色板游标。 */
    static float[] initialHsv(String value, boolean light) {
        int rgb = 0;
        if (value != null && value.startsWith("#")) rgb = parseHex(value);
        else if (value != null && !"def".equals(value)) {
            int sw = swatchColor(value, light);
            if (sw != 0) rgb = sw;
        }
        if (rgb == 0) return new float[]{205f, 70f, 65f}; // 默认未选色时给一个清亮蓝起始 HSV 方便微调
        float[] hsv = new float[3];
        Color.colorToHSV(rgb, hsv);
        hsv[0] = Math.round(hsv[0]);
        hsv[1] = Math.round(hsv[1] * 100f);
        hsv[2] = Math.round(hsv[2] * 100f);
        if (hsv[2] < 20f) hsv[2] = 20f;
        return hsv;
    }

    private FontStyle() {}
}

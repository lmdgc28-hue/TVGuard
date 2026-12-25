package com.kmdgc.c2guard;

import android.graphics.Typeface;
import android.util.TypedValue;
import android.widget.TextView;

/**
 * TVGuard 唯一设计 Token 源（颜色 / 圆角 / 间距 / 字体与字号分档 / 动效曲线）。
 * 设计基准画布 1280×720（真机 3840×2160 时 1 画布单位 = 3 物理像素）。
 * - 圆角：R_XS 小徽标、R_SM 按钮/输入/图标块、R_MD 入口卡/子卡、R_LG 主卡片、R_XL 面板/大弹窗/Dock、R_FULL 胶囊/轨道。
 * - 字号：正文 4 档 FS_CAPTION(12) / FS_BODY(14) / FS_TITLE(18) / FS_HEADLINE(24)，最小 12；大数值另设 FS_METRIC 展示档。
 * - 字体：TV 观看距离（2~3 米）粗体优化，内置 Noto Sans SC SemiBold(600) / Bold(700) 真字重字形，
 *   weight 0/3 → SemiBold 正文，weight 1/2/4 → Bold 强调，数字开启 tabular-nums，彻底告别细字与假粗体。
 * - 动效：Canvas 与 View 动效统一使用 easeOut / easeIn 曲线、同一组时长与指数衰减速率。
 */
final class UiTokens {
    // ---------- Radius ----------
    static final int R_XS = 8, R_SM = 12, R_MD = 16, R_LG = 24, R_XL = 32, R_FULL = 999;

    // ---------- Spacing ----------
    static final int SP1 = 4, SP2 = 8, SP3 = 12, SP4 = 16, SP5 = 24, SP6 = 32, SP7 = 40, SP8 = 48;
    static final int SAFE_X = 56, SAFE_TOP = 24, SAFE_BOTTOM = 24;

    // ---------- Typography: 4 core tiers (canvas units, min 12) ----------
    static final float FS_CAPTION = 12f, FS_BODY = 14f, FS_TITLE = 18f, FS_HEADLINE = 24f;
    // Numeric display tiers (large hero numbers only, not body copy)
    static final float FS_METRIC = 36f, FS_METRIC_UNIT = 16f, FS_METRIC_XL = 52f;

    // Legacy aliases (all map onto the core tiers above so incremental migration compiles)
    static final float T_CAPTION = FS_CAPTION, T_SMALL = FS_CAPTION, T_BODY = FS_BODY,
            T_TITLE = FS_TITLE, T_METRIC = FS_METRIC, T_TOPBAR = FS_HEADLINE;
    static final float OVERLAY_TITLE_SP = 22f, OVERLAY_BODY_SP = 16f, OVERLAY_BUTTON_SP = 16f;

    // Stroke widths (canvas units)
    static final float STROKE_HAIRLINE = 1f, FOCUS_RING_SW = 2.4f;

    // ---------- Font family & weights (TV Bold Optimization) ----------
    // TV 系统字体常只有 Regular 一档中文，sans-serif-medium / BOLD 会退化或假粗体糊笔画。
    // 内置 Noto Sans SC 600/700 真实粗体字形（子集覆盖 GB2312 全部汉字 + 全部源码文案字符）。
    private static final Typeface TF_MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final Typeface TF_BOLD = Typeface.create("sans-serif", Typeface.BOLD);
    private static volatile Typeface TF_TV_SEMIBOLD = null;
    private static volatile Typeface TF_TV_BOLD = null;
    private static boolean fontInitAttempted = false;

    /** Load bundled real-weight CJK typefaces once per process (call from Application / Activity / lazy TextView). */
    static synchronized void initTypefaces(android.content.Context context) {
        if (fontInitAttempted || context == null) return;
        fontInitAttempted = true;
        android.content.Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        try {
            TF_TV_SEMIBOLD = Typeface.createFromAsset(app.getAssets(), "fonts/NotoSansSC-SemiBold.ttf");
        } catch (Throwable ignored) { TF_TV_SEMIBOLD = null; }
        try {
            TF_TV_BOLD = Typeface.createFromAsset(app.getAssets(), "fonts/NotoSansSC-Bold.ttf");
        } catch (Throwable ignored) { TF_TV_BOLD = null; }
    }

    /**
     * Unified TV typeface lookup (shared by Canvas and TextView):
     * weight 0/3 (body) → SemiBold 600；weight 1/2/4 (label/title/value emphasis) → Bold 700。
     * 直接加载字重文件本身，glyph 已是粗体轮廓，不再触发 Paint 二次假粗体描边。
     */
    static Typeface typeface(int weight) {
        if (weight == 1 || weight == 2 || weight == 4) {
            return TF_TV_BOLD != null ? TF_TV_BOLD : TF_BOLD;
        }
        return TF_TV_SEMIBOLD != null ? TF_TV_SEMIBOLD : TF_MEDIUM;
    }

    /**
     * Convert a 1280×720 canvas font size to equivalent sp on the current physical screen.
     * Why: on 3840×2160 @ 280dpi, density is 1.75 while canvas scale is 3.0; raw 16sp renders at only
     * 9.3 canvas units (tiny compared with Canvas text). Using this helper keeps native overlays and
     * home canvas glyphs the exact same physical size.
     */
    static float textSizeSp(android.content.Context ctx, float canvasSize) {
        android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        float physicalScale = dm.widthPixels / UiConfig.W;
        if (physicalScale <= 0f) physicalScale = 1f;
        return canvasSize * physicalScale / Math.max(1f, dm.scaledDensity);
    }

    /** Apply unified font family, size (canvas units) and color to a native TextView/Button. */
    static void applyText(android.content.Context ctx, TextView tv, float canvasSize, int color, int weight) {
        if (TF_TV_BOLD == null && !fontInitAttempted && ctx != null) initTypefaces(ctx);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp(ctx, canvasSize));
        tv.setTextColor(color);
        tv.setTypeface(typeface(weight));
    }

    /** Convert a 1280×720 canvas length (e.g. button height) to dp on the current physical screen. */
    static int canvasDp(android.content.Context ctx, float canvasUnits) {
        android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        float physicalScale = dm.widthPixels / UiConfig.W;
        if (physicalScale <= 0f) physicalScale = dm.density;
        return Math.round(canvasUnits * physicalScale / Math.max(1f, dm.density));
    }

    /** Enable tabular figures on numeric TextViews so values do not jitter horizontally. */
    static void tabularNums(TextView tv) {
        tv.setFontFeatureSettings("tnum");
    }

    // ---------- Motion (single timing & curve source) ----------
    static final long MOTION_IN_MS = 220L, MOTION_OUT_MS = 160L, MOTION_FOCUS_MS = 140L,
            MOTION_PRESS_MS = 100L, MOTION_SLIDE_MS = 240L;
    /** Exponential approach rates matching the motion tokens above for Choreographer loops. */
    static final float RATE_FOCUS = 24f, RATE_OVERLAY = 18f;
    static final float OVERLAY_FROM_SCALE = 0.98f, OVERLAY_FROM_TRANSLATE_DP = 8f;
    static final float FOCUS_SCALE = 1.0f, PRESS_SCALE = 0.98f;

    private static final android.view.animation.PathInterpolator EASE_OUT =
            new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f);
    private static final android.view.animation.PathInterpolator EASE_IN =
            new android.view.animation.PathInterpolator(0.4f, 0f, 1f, 1f);

    /** Standard enter / emphasis easing (cubic-bezier 0.2,0,0,1). */
    static android.view.animation.Interpolator easeOut() { return EASE_OUT; }
    /** Standard exit easing. */
    static android.view.animation.Interpolator easeIn() { return EASE_IN; }

    static final class Scheme {
        final boolean light;
        final int canvas, surface, elevated, elevated2, stroke, highlight;
        final int primary, onPrimary, primaryContainer, onPrimaryContainer, primarySoft;
        final int success, successContainer, onSuccessContainer;
        final int warning, warningContainer, onWarningContainer;
        final int danger, dangerContainer, onDangerContainer;
        final int info, infoContainer, onInfoContainer;
        final int textPrimary, textSecondary, textTertiary;
        final int grid, track, neutralContainer, onNeutralContainer;
        final int scrim, chartSwap, focusHalo;

        Scheme(boolean light,
               int canvas, int surface, int elevated, int elevated2, int stroke, int highlight,
               int primary, int onPrimary, int primaryContainer, int onPrimaryContainer, int primarySoft,
               int success, int successContainer, int onSuccessContainer,
               int warning, int warningContainer, int onWarningContainer,
               int danger, int dangerContainer, int onDangerContainer,
               int info, int infoContainer, int onInfoContainer,
               int textPrimary, int textSecondary, int textTertiary,
               int grid, int track, int neutralContainer, int onNeutralContainer,
               int scrim, int chartSwap, int focusHalo) {
            this.light = light;
            this.canvas = canvas; this.surface = surface; this.elevated = elevated; this.elevated2 = elevated2;
            this.stroke = stroke; this.highlight = highlight;
            this.primary = primary; this.onPrimary = onPrimary; this.primaryContainer = primaryContainer;
            this.onPrimaryContainer = onPrimaryContainer; this.primarySoft = primarySoft;
            this.success = success; this.successContainer = successContainer; this.onSuccessContainer = onSuccessContainer;
            this.warning = warning; this.warningContainer = warningContainer; this.onWarningContainer = onWarningContainer;
            this.danger = danger; this.dangerContainer = dangerContainer; this.onDangerContainer = onDangerContainer;
            this.info = info; this.infoContainer = infoContainer; this.onInfoContainer = onInfoContainer;
            this.textPrimary = textPrimary; this.textSecondary = textSecondary; this.textTertiary = textTertiary;
            this.grid = grid; this.track = track; this.neutralContainer = neutralContainer; this.onNeutralContainer = onNeutralContainer;
            this.scrim = scrim; this.chartSwap = chartSwap; this.focusHalo = focusHalo;
        }
    }

    /**
     * 暖沙浅色：systemBlue #007AFF；文字三级色阶加深（#1C1C1E / #4A4A52 / #5F6068），
     * 在磨砂玻璃与彩色壁纸背景上对比度 ≥ 5.5:1，副文案不再灰淡难读。
     */
    static final Scheme LIGHT = new Scheme(true,
            0xFFF8F2E9, 0xFFFFFFFF, 0xFFFFFFFF, 0xFFF4F1EC, 0x1A3C3C43, 0x80FFFFFF,
            0xFF007AFF, 0xFFFFFFFF, 0xFFE8F1FF, 0xFF0B4A9E, 0x1F007AFF,
            0xFF34C759, 0xFFE7F7EC, 0xFF1B7A3D,
            0xFFFF9500, 0xFFFFF1DE, 0xFF8A4E00,
            0xFFFF3B30, 0xFFFFE9E7, 0xFFB3261E,
            0xFF32ADE6, 0xFFE4F5FC, 0xFF0A6A94,
            0xFF1C1C1E, 0xFF4A4A52, 0xFF5F6068,
            0x143C3C43, 0x293C3C43, 0xFFF2EFEA, 0xFF3C3C43,
            0x8C000000, 0xFF32ADE6, 0x55007AFF);

    /** 暖炭深色：同步提亮次级/三级文字色阶。 */
    static final Scheme DARK = new Scheme(false,
            0xFF141821, 0xFF222733, 0xFF2A2F3A, 0xFF232936, 0x26FFFFFF, 0x14FFFFFF,
            0xFF0A84FF, 0xFFFFFFFF, 0xFF163A64, 0xFFBBDCFF, 0x380A84FF,
            0xFF30D158, 0xFF143D28, 0xFF9FF0B8,
            0xFFFF9F0A, 0xFF3F2C12, 0xFFFFD08A,
            0xFFFF453A, 0xFF3F1A1A, 0xFFFFA59F,
            0xFF64D2FF, 0xFF123847, 0xFFABE7FF,
            0xFFF5F6FA, 0xFFB4B9C6, 0xFF949AA8,
            0x24FFFFFF, 0x33FFFFFF, 0xFF2A3140, 0xFFD0D5DF,
            0x99000000, 0xFF64D2FF, 0x550A84FF);

    static Scheme scheme(android.content.Context context) {
        AppSettings prefs = new AppSettings(context);
        boolean light;
        if ("light".equals(prefs.appearanceMode)) light = true;
        else if ("dark".equals(prefs.appearanceMode)) light = false;
        else {
            int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
            light = hour >= 7 && hour < 19;
        }
        return light ? LIGHT : DARK;
    }

    static Scheme scheme(boolean light) { return light ? LIGHT : DARK; }

    private UiTokens() {}
}

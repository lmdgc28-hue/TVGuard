package com.kmdgc.c2guard;

/**
 * TVGuard Design System · 单一 Token 源（颜色 / 圆角 / 间距 / 字阶 / 动效）。
 * - 深色旗舰主题为默认（深海青黛蓝 + 三层表面），暖沙浅色为可选外观主题。
 * - 圆角严格分层：R_XS 徽章/标签、R_SM 小控件/输入/紧凑按钮、R_MD 子卡/列表项、
 *   R_LG 主卡片、R_XL 模态大容器、R_FULL 仅状态胶囊/筛选 Chip/进度轨道。
 * - 所有新 UI 必须引用此表，不允许在绘制代码散落魔法数。
 */
final class UiTokens {
    // ---------- Radius ----------
    static final int R_XS = 8, R_SM = 12, R_MD = 16, R_LG = 24, R_XL = 32, R_FULL = 999;

    // ---------- Spacing (8dp 栅格) ----------
    static final int SP1 = 4, SP2 = 8, SP3 = 12, SP4 = 16, SP5 = 24, SP6 = 32, SP7 = 40, SP8 = 48;
    static final int SAFE_X = 56, SAFE_TOP = 24, SAFE_BOTTOM = 24;

    // ---------- Typography (1280×720 设计画布单位; overlay 中为 sp) ----------
    static final float T_CAPTION = 11.5f, T_SMALL = 12.5f, T_BODY = 14.5f, T_TITLE = 16f,
            T_METRIC = 34f, T_TOPBAR = 24f;
    static final float OVERLAY_TITLE_SP = 22f, OVERLAY_BODY_SP = 16f, OVERLAY_BUTTON_SP = 16f;

    // ---------- Motion ----------
    static final long MOTION_IN_MS = 240L, MOTION_OUT_MS = 180L, MOTION_FOCUS_MS = 140L, MOTION_PRESS_MS = 110L;
    static final float OVERLAY_FROM_SCALE = 0.98f, OVERLAY_FROM_TRANSLATE_DP = 8f;
    static final float FOCUS_SCALE = 1.02f, PRESS_SCALE = 0.98f;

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

    /** 原版暖沙浅色（跟随主界面暖沙壁纸 + 白色玻璃卡片 + iOS systemBlue）——恢复最初主题设计。 */
    static final Scheme LIGHT = new Scheme(true,
            0xFFF8F2E9, 0xFFFFFFFF, 0xFFFFFFFF, 0xFFF4F1EC, 0x1A3C3C43, 0x80FFFFFF,
            0xFF007AFF, 0xFFFFFFFF, 0xFFE8F1FF, 0xFF0B4A9E, 0x1F007AFF,
            0xFF34C759, 0xFFE7F7EC, 0xFF1B7A3D,
            0xFFFF9500, 0xFFFFF1DE, 0xFF9A5B00,
            0xFFFF3B30, 0xFFFFE9E7, 0xFFB3261E,
            0xFF32ADE6, 0xFFE4F5FC, 0xFF0A6A94,
            0xFF1C1C1E, 0xFF6E6E73, 0xFF8E8E93,
            0x143C3C43, 0x293C3C43, 0xFFF2EFEA, 0xFF515158,
            0x8C000000, 0xFF32ADE6, 0x55007AFF);

    /** 原版深色（暖炭玻璃 + iOS systemBlue，供外观模式深色/自动切换使用）。 */
    static final Scheme DARK = new Scheme(false,
            0xFF141821, 0xFF222733, 0xFF2A2F3A, 0xFF232936, 0x26FFFFFF, 0x14FFFFFF,
            0xFF0A84FF, 0xFFFFFFFF, 0xFF163A64, 0xFFBBDCFF, 0x380A84FF,
            0xFF30D158, 0xFF143D28, 0xFF9FF0B8,
            0xFFFF9F0A, 0xFF3F2C12, 0xFFFFD08A,
            0xFFFF453A, 0xFF3F1A1A, 0xFFFFA59F,
            0xFF64D2FF, 0xFF123847, 0xFFABE7FF,
            0xFFF5F6FA, 0xFFA4A9B6, 0xFF7C8290,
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

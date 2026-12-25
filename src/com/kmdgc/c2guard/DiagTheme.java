package com.kmdgc.c2guard;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;

import java.util.Calendar;

/**
 * 「诊断与日志」面板统一视觉令牌：跟随主界面当前外观（浅色 / 深色 / 自动 + 玻璃 / 扁平），
 * 采用与主界面一致的暖色渐变底、白色圆角卡片、iOS systemBlue 蓝色强调与分组长列表，不再使用独立深蓝皮肤。
 */
final class DiagTheme {
    final boolean light, glass;
    final int pageTop, pageBottom, card, cardSoft, cardStroke, inset, sep;
    final int text, text2, text3, accent, accentSoft, accentPress, accentStroke;
    final int green, greenSoft, orange, orangeSoft, red, redSoft, track, navSelText, navText, white;

    static DiagTheme resolve(Context context) {
        AppSettings prefs = new AppSettings(context);
        boolean light;
        if ("light".equals(prefs.appearanceMode)) light = true;
        else if ("dark".equals(prefs.appearanceMode)) light = false;
        else {
            int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
            light = hour >= 7 && hour < 19;
        }
        return new DiagTheme(light, Themes.IOS27.equals(prefs.uiStyle));
    }

    private DiagTheme(boolean light, boolean glass) {
        this.light = light;
        this.glass = glass;
        white = 0xFFFFFFFF;
        if (light) {
            pageTop = 0xFFF8F2E9;
            pageBottom = 0xFFEADFD0;
            card = 0xF2FFFFFF;
            cardSoft = 0xCCFFFFFF;
            cardStroke = 0x66FFFFFF;
            inset = 0xFFF4F1EC;
            sep = 0x1A3C3C43;
            text = 0xFF1C1C1E;
            text2 = 0xFF6E6E73;
            text3 = 0xFF9C9CA3;
            accent = 0xFF007AFF;
            accentSoft = 0x1F007AFF;
            accentPress = 0x33007AFF;
            accentStroke = 0x55007AFF;
            green = 0xFF248A3D;
            greenSoft = 0x1F34C759;
            orange = 0xFFC93400;
            orangeSoft = 0x1FFF9500;
            red = 0xFFD70015;
            redSoft = 0x1FFF3B30;
            track = 0x24767680;
            navSelText = 0xFFFFFFFF;
            navText = 0xFF3C3C43;
        } else {
            pageTop = 0xFF222733;
            pageBottom = 0xFF141821;
            card = 0xE6292E3A;
            cardSoft = 0xCC2E3340;
            cardStroke = 0x26FFFFFF;
            inset = 0xFF1B1F29;
            sep = 0x24FFFFFF;
            text = 0xFFF5F6FA;
            text2 = 0xFFA4A9B6;
            text3 = 0xFF7C8290;
            accent = 0xFF0A84FF;
            accentSoft = 0x330A84FF;
            accentPress = 0x550A84FF;
            accentStroke = 0x770A84FF;
            green = 0xFF30D158;
            greenSoft = 0x3030D158;
            orange = 0xFFFF9F0A;
            orangeSoft = 0x30FF9F0A;
            red = 0xFFFF453A;
            redSoft = 0x30FF453A;
            track = 0x33FFFFFF;
            navSelText = 0xFFFFFFFF;
            navText = 0xFFCFD3DD;
        }
    }

    /** 面板整页背景：R-XL 圆角大卡片（32dp），与主界面暖沙壁纸同调。 */
    GradientDrawable pageBackground(Context ctx) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{pageTop, pageBottom});
        d.setCornerRadius(DesignTokens.dp(ctx, UiTokens.R_XL));
        d.setStroke(DesignTokens.dp(ctx, 1), light ? 0x80FFFFFF : 0x22FFFFFF);
        return d;
    }

    /** OverlayScaffold 统一容器背景：panel=R-XL 整页渐变；modal=R-XL 表面卡片（玻璃/扁平主题一致）。 */
    GradientDrawable modalBackground(Context ctx, boolean panel) {
        if (panel) return pageBackground(ctx);
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{glass ? card : (light ? 0xFFFFFDF9 : 0xFF161E2B), glass ? cardBottom() : (light ? 0xFFF8F1E7 : 0xFF101722)});
        d.setCornerRadius(DesignTokens.dp(ctx, UiTokens.R_XL));
        d.setStroke(DesignTokens.dp(ctx, 1), light ? 0x66FFFFFF : 0x26FFFFFF);
        return d;
    }

    private int cardBottom() { return light ? 0xF2FFFBF5 : 0xE6141B28; }
}

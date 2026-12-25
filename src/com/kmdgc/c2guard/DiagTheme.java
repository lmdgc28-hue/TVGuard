package com.kmdgc.c2guard;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;

/**
 * 原生弹层面板视觉令牌：直接映射 UiTokens.Scheme，与主界面共用同一色板、圆角与表面语言。
 * 不再单独维护深棕渐变底或偏离 UiTokens 的文字/状态色，保证从主页进入面板画风一致。
 */
final class DiagTheme {
    final boolean light, glass;
    final int pageTop, pageBottom, card, cardSoft, cardStroke, inset, sep;
    final int text, text2, text3, accent, accentSoft, accentPress, accentStroke, onPrimaryContainer;
    final int green, greenSoft, orange, orangeSoft, red, redSoft, track, navSelText, navText, white;
    private final int canvas, surface;

    static DiagTheme resolve(Context context) {
        UiTokens.Scheme s = UiTokens.scheme(context);
        AppSettings prefs = new AppSettings(context);
        return new DiagTheme(s.light, Themes.IOS27.equals(prefs.uiStyle), s);
    }

    private DiagTheme(boolean light, boolean glass, UiTokens.Scheme s) {
        this.light = light;
        this.glass = glass;
        this.canvas = s.canvas;
        this.surface = s.surface;
        white = 0xFFFFFFFF;
        pageTop = s.canvas;
        pageBottom = s.canvas;
        card = glass ? (light ? 0x7AFFFFFF : 0x59222834) : s.surface;
        cardSoft = glass ? (light ? 0x66FFFFFF : 0x4D2B313D) : s.elevated2;
        cardStroke = glass ? (light ? 0x9EFFFFFF : 0x33FFFFFF) : s.stroke;
        inset = glass ? (light ? 0x8CF5F1E8 : 0x4D2B3242) : s.elevated2;
        sep = s.stroke;
        text = s.textPrimary;
        text2 = s.textSecondary;
        text3 = s.textTertiary;
        accent = s.primary;
        accentSoft = s.primarySoft;
        accentPress = s.primaryContainer;
        accentStroke = s.primary;
        onPrimaryContainer = s.onPrimaryContainer;
        // Text-safe status colors use on-container tones in light mode so small labels stay legible
        green = light ? s.onSuccessContainer : s.success;
        greenSoft = s.successContainer;
        orange = light ? s.onWarningContainer : s.warning;
        orangeSoft = s.warningContainer;
        red = s.danger;
        redSoft = s.dangerContainer;
        track = s.track;
        navSelText = s.primary;
        navText = s.textPrimary;
    }

    /** 面板整页背景：纯色 UiTokens.canvas + R-XL 圆角 + 细描边，与主界面暖沙底色一致。 */
    GradientDrawable pageBackground(Context ctx) {
        GradientDrawable d = new GradientDrawable();
        // 半透明暖沙玻璃底：OverlayScaffold 下层已是磨砂模糊页面，透出柔光与色彩渐变
        // 浅色更接近设置中心一级页的明亮通透玻璃底（原来偏灰暗）；深色保持沉稳炭蓝
        d.setColor(glass ? (light ? 0xB8F8F6FC : 0x731E2430) : canvas);
        d.setCornerRadius(DesignTokens.dp(ctx, UiTokens.R_XL));
        d.setStroke(DesignTokens.dp(ctx, 1), light ? 0x66FFFFFF : 0x2EFFFFFF);
        return d;
    }

    /** OverlayScaffold 容器背景：panel 与 modal 均为半透明玻璃材质（iOS 27 vibrancy），iOS 18 保持纯平。 */
    GradientDrawable modalBackground(Context ctx, boolean panel) {
        if (panel) return pageBackground(ctx);
        GradientDrawable d = new GradientDrawable();
        d.setColor(glass ? (light ? 0x8CFFFFFF : 0x99222834) : surface);
        d.setCornerRadius(DesignTokens.dp(ctx, UiTokens.R_XL));
        d.setStroke(DesignTokens.dp(ctx, 1), light ? 0x99FFFFFF : 0x2EFFFFFF);
        return d;
    }
}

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
    final int text, text2, text3, accent, accentSoft, accentPress, accentStroke;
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
        card = glass ? (light ? 0xF7FFFFFF : 0xF2232833) : s.surface;
        cardSoft = glass ? (light ? 0xE6FFFFFF : 0xD92B313D) : s.elevated2;
        cardStroke = s.stroke;
        inset = s.elevated2;
        sep = s.stroke;
        text = s.textPrimary;
        text2 = s.textSecondary;
        text3 = s.textTertiary;
        accent = s.primary;
        accentSoft = s.primarySoft;
        accentPress = s.primaryContainer;
        accentStroke = s.primary;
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
        d.setColor(canvas);
        d.setCornerRadius(DesignTokens.dp(ctx, UiTokens.R_XL));
        d.setStroke(DesignTokens.dp(ctx, 1), light ? 0x40FFFFFF : 0x22FFFFFF);
        return d;
    }

    /** OverlayScaffold 容器背景：panel 用 canvas，modal 用 surface/card 纯色（去掉不匹配的渐变）。 */
    GradientDrawable modalBackground(Context ctx, boolean panel) {
        if (panel) return pageBackground(ctx);
        GradientDrawable d = new GradientDrawable();
        d.setColor(glass ? card : surface);
        d.setCornerRadius(DesignTokens.dp(ctx, UiTokens.R_XL));
        d.setStroke(DesignTokens.dp(ctx, 1), cardStroke);
        return d;
    }
}

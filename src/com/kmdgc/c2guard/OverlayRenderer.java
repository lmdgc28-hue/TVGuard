package com.kmdgc.c2guard;

import android.graphics.Canvas;

/**
 * 苹果原生风格浮层：UIAlertController 样式（毛玻璃圆角卡 + 分隔线双按钮 + 蓝色动作字）、
 * 外观快捷设置面板、顶部居中胶囊提示（严格限制在中间宽度带，不压标题或状态胶囊）。
 */
final class OverlayRenderer {

    void drawModal(CanvasKit k, Canvas c, int confirmKind, int confirmBtn, float modalAnim, float modalBtnAnim,
                   String title, String desc, String okLabel) {
        float a = Colors.clamp01(modalAnim);
        if (a <= 0.004f) return;
        Palette pal = k.pal;
        k.p.setShader(null); k.p.setStyle(android.graphics.Paint.Style.FILL);
        // 底层已由 DashboardView 绘制磨砂模糊背景，这里只叠一层轻薄 veil（不覆盖模糊质感）
        k.p.setColor(Colors.withAlpha(pal.light ? 0x1C1C1E : 0x141821, (int) (pal.light ? 36 * a : 70 * a)));
        c.drawRect(0f, 0f, 1280f, 720f, k.p);

        float ease = 1f - (1f - a) * (1f - a) * (1f - a);
        float sc = 0.95f + 0.05f * ease;
        c.save();
        c.translate(640f, 355f); c.scale(sc, sc); c.translate(-640f, -355f);

        float l = 400f, t = 196f, r = 880f, b = 514f;
        // Soft shadow under sheet (for flat iOS 18 as well)
        k.round(c, l + 2f, t + 12f, r - 2f, b + 18f, 30f, 0x22000000);
        k.card(c, l, t, r, b, UiTokens.R_LG + 8f);
        if (pal.glass) {
            k.round(c, l, t, r, b, UiTokens.R_LG + 8f, pal.light ? 0xD8FFFFFF : 0xD81C1E26);
        }

        int accent = (confirmKind == 4 || confirmKind == 9) ? pal.red : pal.accent;
        int soft = (confirmKind == 4 || confirmKind == 9) ? pal.redSoft : pal.accentSoft;
        k.circle(c, 640f, 250f, 24f, soft);
        Icons.glyph(k, c, confirmKind == 0 ? Icons.SHIELD : confirmKind == 4 ? Icons.CLEAN : Icons.REFRESH, 640f, 250f, 12f, accent);

        k.txtBoxC(c, title, 640f, 312f, 424f, UiTokens.FS_TITLE, pal.label, 2);
        String[] dl = k.wrapLines(desc, 420f, UiTokens.FS_BODY, 0, 2);
        for (int i = 0; i < dl.length && i < 2; i++) {
            k.txtBoxC(c, dl[i], 640f, 348f + i * 26f, 420f, UiTokens.FS_BODY, pal.label2, 0);
        }

        // Classic iOS Alert separated button bar
        float by = 424f;
        k.line(c, l, by, r, by, pal.groupSep, UiTokens.STROKE_HAIRLINE);
        k.line(c, 640f, by, 640f, b, pal.groupSep, UiTokens.STROKE_HAIRLINE);

        // One shared sliding selection capsule across 取消 / 确认
        float bx0 = (l + 10f) + Colors.clamp01(modalBtnAnim) * ((640f + 8f) - (l + 10f));
        float bw0 = 632f - (l + 10f);
        k.round(c, bx0, by + 9f, bx0 + bw0, b - 9f, UiTokens.R_MD, pal.light ? 0x14000000 : 0x26FFFFFF);
        k.focusRing(c, bx0, by + 9f, bx0 + bw0, b - 9f, UiTokens.R_MD, Colors.clamp01(0.35f + 0.65f * a));

        // Text color blends smoothly with sliding button pill (no font-weight jump)
        float cNear = Colors.clamp01(1f - modalBtnAnim), oNear = Colors.clamp01(modalBtnAnim);
        k.txtBoxC(c, "取消", 520f, by + 52f, 190f, UiTokens.FS_BODY, Colors.blend(pal.label2, pal.label, cNear), 2);
        k.txtBoxC(c, okLabel, 760f, by + 52f, 190f, UiTokens.FS_BODY, Colors.blend(pal.label2, accent, oNear), 2);

        c.restore();
    }

    private static final String[] MODE_LABELS = {"浅色", "深色", "自动"};
    private static final String[] STYLE_LABELS = {"iOS 18 扁平", "iOS 27 玻璃"};

    void drawStylePanel(CanvasKit k, Canvas c, float panelAnim, int row, float modeAnim, float themeAnim,
                        float styleRowAnim, String summaryText) {
        float a = Colors.clamp01(panelAnim);
        if (a <= 0.004f) return;
        Palette pal = k.pal;
        k.p.setShader(null); k.p.setStyle(android.graphics.Paint.Style.FILL);
        k.p.setColor(Colors.withAlpha(pal.light ? 0x1C1C1E : 0x141821, (int) (pal.light ? 36 * a : 70 * a)));
        c.drawRect(0f, 0f, 1280f, 720f, k.p);

        float ease = 1f - (1f - a) * (1f - a) * (1f - a);
        float sc = 0.96f + 0.04f * ease;
        c.save();
        c.translate(640f, 362f); c.scale(sc, sc); c.translate(-640f, -362f);

        float l = 306f, t = 86f, r = 974f, b = 604f;
        k.round(c, l + 2f, t + 12f, r - 2f, b + 16f, UiTokens.R_XL, 0x22000000);
        k.card(c, l, t, r, b, UiTokens.R_XL);
        if (pal.glass) k.round(c, l, t, r, b, UiTokens.R_XL, pal.light ? 0xD8FFFFFF : 0xDC1C1E26);

        k.txtBoxL(c, "外观与壁纸", 350f, 136f, 584f, UiTokens.FS_HEADLINE, pal.label, 2);
        k.txtBoxL(c, "苹果官方浅色 / 深色 / 自动，iOS 18 与 iOS 27 双风格", 350f, 166f, 584f, UiTokens.FS_BODY, pal.label2, 0);

        // Single inset group list (Apple Settings style): 4 rows sharing one calm surface
        float gl = 350f, gr = 930f, gt = 188f, rh = 68f;
        int groupBg = pal.glass ? (pal.light ? 0xB0FFFFFF : 0xB022242E) : (pal.light ? 0xFFF6F6F8 : 0xFF2A2A2E);
        k.round(c, gl, gt, gr, gt + 4f * rh, 22f, groupBg);

        // ONE smooth focus indicator gliding across all 4 rows (soft tint + crisp neutral outline, zero blue)
        float cyFocus = gt + rh * 0.5f + Colors.clamp01(styleRowAnim / 3f) * (3f * rh);
        k.round(c, gl + 5f, cyFocus - 30f, gr - 5f, cyFocus + 30f, 16f,
                pal.light ? 0xCCFFFFFF : 0x26FFFFFF);
        k.strokeRound(c, gl + 5f, cyFocus - 30f, gr - 5f, cyFocus + 30f, 16f, pal.focusRing, 2.2f);

        // Row 0 & Row 1: label left, segmented control right (label contrast always >= 10:1)
        float row0Cy = gt + rh * 0.5f, row1Cy = gt + rh * 1.5f;
        k.txtBoxL(c, "外观模式", gl + 22f, row0Cy + 6f, 220f, UiTokens.FS_BODY, pal.label, 1);
        k.segmented(c, gr - 274f, row0Cy - 18f, 250f, 36f, MODE_LABELS, modeAnim);
        k.txtBoxL(c, "主题风格", gl + 22f, row1Cy + 6f, 220f, UiTokens.FS_BODY, pal.label, 1);
        k.segmented(c, gr - 274f, row1Cy - 18f, 250f, 36f, STYLE_LABELS, themeAnim);

        // Row 2 & Row 3: Apple Settings navigation rows (colored icon tile + dark title + value + crisp chevron)
        float row2Cy = gt + rh * 2.5f, row3Cy = gt + rh * 3.5f;
        Icons.iconSquare(k, c, gl + 40f, row2Cy, 32f, 0xFF5E5CE6, Icons.PALETTE);
        k.txtBoxL(c, "壁纸中心", gl + 66f, row2Cy + 6f, 320f, UiTokens.FS_BODY, pal.label, 1);
        k.txtBoxR(c, "进入画廊", gr - 34f, row2Cy + 5f, 120f, UiTokens.FS_CAPTION, pal.valueLabel, 0);
        k.chevronR(c, gr - 24f, row2Cy, pal.chevron);

        Icons.iconSquare(k, c, gl + 40f, row3Cy, 32f, 0xFFFF9F0A, Icons.SLIDERS);
        k.txtBoxL(c, "自定义主页卡片", gl + 66f, row3Cy + 6f, 320f, UiTokens.FS_BODY, pal.label, 1);
        k.txtBoxR(c, "去定制", gr - 34f, row3Cy + 5f, 120f, UiTokens.FS_CAPTION, pal.valueLabel, 0);
        k.chevronR(c, gr - 24f, row3Cy, pal.chevron);

        k.txtBoxL(c, summaryText, 350f, 504f, 580f, UiTokens.FS_CAPTION, pal.label2, 0);
        String hint = row >= 2 ? "↑↓ 选择设置项    OK 键进入    返回键关闭面板"
                : "↑↓ 选择设置项    ←→ 或 OK 切换选项    返回键关闭面板";
        k.txtBoxL(c, hint, 350f, 552f, 580f, UiTokens.FS_CAPTION, pal.label, 1);

        c.restore();
    }

    void drawSnackbar(CanvasKit k, Canvas c, String text, float snackbarAnim) {
        if (snackbarAnim <= 0.004f || text == null || text.length() == 0) return;
        Palette pal = k.pal;
        float a = Colors.clamp01(snackbarAnim);
        float ea = 1f - (1f - a) * (1f - a);
        // Width <= 450 centered at 640 stays strictly inside x=415..865, clear of title and header buttons
        float w = Math.min(450f, k.measure(text, 13.5f, 1) + 56f);
        float x0 = 640f - w / 2f, x1 = 640f + w / 2f;
        float y = 14f - (1f - ea) * 6f;

        k.round(c, x0 + 2f, y + 4f, x1 + 2f, y + 44f, 22f, 0x24000000);
        k.round(c, x0, y, x1, y + 40f, 20f, pal.light ? 0xFAFFFFFF : 0xFA242428);
        k.strokeRound(c, x0, y, x1, y + 40f, 20f, Colors.withAlpha(pal.accent, 150), 1.2f);
        k.circle(c, x0 + 21f, y + 20f, 4.2f, pal.accent);
        k.txtBoxL(c, text, x0 + 33f, y + 25.5f, w - 50f, 13.5f, pal.label, 1);
    }
}

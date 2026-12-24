package com.kmdgc.c2guard;

/**
 * 苹果官方设计令牌与 iOS 27 液态玻璃壁纸预设（不含彩色皮肤主题）。
 * iOS 18：systemGroupedBackground #F2F2F7、白卡 #FFFFFF、10pt 圆角、systemBlue #007AFF。
 * iOS 27：实测自参考截图 iOS 27 通用设置页（背景 #F2F2F6、左右 20pt=60px 边距、发丝分隔线 #E7E7E8、圆角 ~27pt、Chevron 浅灰）。
 */
final class Themes {
    static final String IOS18 = "ios18";
    static final String IOS27 = "ios27";

    // iOS 18 grouped backgrounds & surfaces (HIG exact tokens)
    static final int L_GROUPED_BG = 0xFFF2F2F7;
    static final int L_CARD = 0xFFFFFFFF;
    static final int L_CARD2 = 0xFFF2F2F7;
    static final int L_SEG_TRACK = 0xFFE9E9EB;
    static final int L_SEG_SEL = 0xFFFFFFFF;
    static final int L_SEP = 0x1F3C3C43;
    static final int L_LABEL = 0xFF000000;
    static final int L_LABEL2 = 0xFF6C6C70;
    static final int L_LABEL3 = 0xFFAEAEB2;

    // iOS 27 General Settings measured tokens (from user's iPhone screenshot)
    static final int L_GROUPED_BG_27 = 0xFFF2F2F6;
    static final int L_CARD_27 = 0xFFFFFFFF;
    static final int L_SEP_27 = 0xFFE7E7E8;

    static final int D_GROUPED_BG = 0xFF000000;
    static final int D_CARD = 0xFF1C1C1E;
    static final int D_CARD2 = 0xFF2C2C2E;
    static final int D_SEG_TRACK = 0xFF1C1C1E;
    static final int D_SEG_SEL = 0xFF636366;
    static final int D_SEP = 0x2A545458;
    static final int D_LABEL = 0xFFFFFFFF;
    static final int D_LABEL2 = 0xFF98989F;
    static final int D_LABEL3 = 0xFF636366;

    static int sysBlue(boolean light) { return light ? 0xFF007AFF : 0xFF0A84FF; }
    static int sysGreen(boolean light) { return light ? 0xFF34C759 : 0xFF30D158; }
    static int sysOrange(boolean light) { return light ? 0xFFFF9500 : 0xFFFF9F0A; }
    static int sysRed(boolean light) { return light ? 0xFFFF3B30 : 0xFFFF453A; }
    static int sysPurple(boolean light) { return light ? 0xFFAF52DE : 0xFFBF5AF2; }
    static int sysPink(boolean light) { return light ? 0xFFFF2D55 : 0xFFFF375F; }
    static int sysTeal(boolean light) { return light ? 0xFF30B0C7 : 0xFF40CBE0; }
    static int sysIndigo(boolean light) { return light ? 0xFF5856D6 : 0xFF5E5CE6; }
    static int sysYellow(boolean light) { return light ? 0xFFFFCC00 : 0xFFFFD60A; }

    // 10 official Apple-inspired wallpaper presets (muted natural mesh light; ordered for gallery switching)
    static final String[] WP_IDS = {"sunrise", "aurora", "skyblue", "lavender", "ocean", "mint", "rose", "deepsea", "graphite", "mono"};
    static final String[] WP_NAMES = {"暖沙琥珀", "静谧蓝紫", "原生晴空蓝", "薰衣草紫", "青雾湖蓝", "薄荷晨光", "蜜桃粉霞", "深海蓝屿", "暮色烟粉", "钛金属灰"};

    static int[] wpGradient(String id, boolean light) {
        if ("aurora".equals(id)) return light ? new int[]{0xFFB9CBEB, 0xFFACB7E2, 0xFFA2C3DF, 0xFFBFB8E4} : new int[]{0xFF1E2A42, 0xFF2B2948, 0xFF1D344A, 0xFF262B48};
        if ("skyblue".equals(id)) return light ? new int[]{0xFFA9CFF5, 0xFF8FBFF0, 0xFF9CD2F2, 0xFF8AB4EC} : new int[]{0xFF1C283E, 0xFF253852, 0xFF1B354D, 0xFF24324C};
        if ("lavender".equals(id)) return light ? new int[]{0xFFD5C8F0, 0xFFC4B5EC, 0xFFD3C2EF, 0xFFBEC5EE} : new int[]{0xFF2B2248, 0xFF372B5E, 0xFF2A254B, 0xFF2B3358};
        if ("ocean".equals(id)) return light ? new int[]{0xFFB8DCD4, 0xFFAAD2E4, 0xFFB4DCCB, 0xFFA9CCE6} : new int[]{0xFF18353B, 0xFF1B3549, 0xFF1C3D3A, 0xFF1E2F47};
        if ("mint".equals(id)) return light ? new int[]{0xFFBFE8D6, 0xFFA9DFC8, 0xFFC9EBD6, 0xFFA5DAD2} : new int[]{0xFF183B31, 0xFF1E4A3B, 0xFF1B3B38, 0xFF1C4444};
        if ("rose".equals(id)) return light ? new int[]{0xFFF2CDD3, 0xFFF0C0C8, 0xFFEECBC9, 0xFFE7C2D9} : new int[]{0xFF43232E, 0xFF4E2B33, 0xFF3E2530, 0xFF38243D};
        if ("deepsea".equals(id)) return light ? new int[]{0xFF8DB6D9, 0xFF769EC8, 0xFF7FB6C8, 0xFF6E93C2} : new int[]{0xFF0E223B, 0xFF14324F, 0xFF103B4D, 0xFF10243E};
        if ("graphite".equals(id)) return light ? new int[]{0xFFD6C5E0, 0xFFE4C9C2, 0xFFBBBFD9, 0xFFCDB7D8} : new int[]{0xFF2C253B, 0xFF3B283A, 0xFF23293E, 0xFF2E2538};
        if ("mono".equals(id)) return light ? new int[]{0xFFDCD9D4, 0xFFCFCBC4, 0xFFD8D3C8, 0xFFC4C4C6} : new int[]{0xFF2C2C2E, 0xFF3A3836, 0xFF25272B, 0xFF353433};
        // default sunrise (暖沙琥珀) — luminous warm sand with cream highlights for crisp glass rim separation
        return light ? new int[]{0xFFE9D8C2, 0xFFD7BE9F, 0xFFC7B4A2, 0xFFE4D2BB} : new int[]{0xFF352B24, 0xFF48372B, 0xFF2B2728, 0xFF3E312A};
    }

    static int[] wpOrbs(String id, boolean light) {
        float a1 = light ? 0.58f : 0.64f; // richer ambient glow in dark mode so glass picks up depth instead of dead black
        if ("aurora".equals(id)) return new int[]{Colors.withAlpha(0xFF5B8DEF, (int)(255*a1)), Colors.withAlpha(0xFF8B72E8, (int)(255*a1)), Colors.withAlpha(0xFF4FB3D9, (int)(255*a1)), Colors.withAlpha(0xFF9D8DF1, (int)(255*a1))};
        if ("skyblue".equals(id)) return new int[]{Colors.withAlpha(0xFF4A90E2, (int)(255*a1)), Colors.withAlpha(0xFF38B6E8, (int)(255*a1)), Colors.withAlpha(0xFF7AB8F5, (int)(255*a1)), Colors.withAlpha(0xFF4A7BE0, (int)(255*a1))};
        if ("lavender".equals(id)) return new int[]{Colors.withAlpha(0xFFA88BEB, (int)(255*a1)), Colors.withAlpha(0xFFC38DE6, (int)(255*a1)), Colors.withAlpha(0xFF8FA8F0, (int)(255*a1)), Colors.withAlpha(0xFFB994F2, (int)(255*a1))};
        if ("ocean".equals(id)) return new int[]{Colors.withAlpha(0xFF4EC5AE, (int)(255*a1)), Colors.withAlpha(0xFF56B4E6, (int)(255*a1)), Colors.withAlpha(0xFF78CFA8, (int)(255*a1)), Colors.withAlpha(0xFF6C9EE8, (int)(255*a1))};
        if ("mint".equals(id)) return new int[]{Colors.withAlpha(0xFF58CFA0, (int)(255*a1)), Colors.withAlpha(0xFF5DC6BE, (int)(255*a1)), Colors.withAlpha(0xFF95DDA8, (int)(255*a1)), Colors.withAlpha(0xFF64C4D8, (int)(255*a1))};
        if ("rose".equals(id)) return new int[]{Colors.withAlpha(0xFFEB98B4, (int)(255*a1)), Colors.withAlpha(0xFFF2A88C, (int)(255*a1)), Colors.withAlpha(0xFFD990B8, (int)(255*a1)), Colors.withAlpha(0xFFF6C2B0, (int)(255*a1))};
        if ("deepsea".equals(id)) return new int[]{Colors.withAlpha(0xFF3A82C4, (int)(255*a1)), Colors.withAlpha(0xFF2C9BB5, (int)(255*a1)), Colors.withAlpha(0xFF466BB8, (int)(255*a1)), Colors.withAlpha(0xFF62B8CE, (int)(255*a1))};
        if ("graphite".equals(id)) return new int[]{Colors.withAlpha(0xFF9A7BE0, (int)(255*a1)), Colors.withAlpha(0xFFE8977B, (int)(255*a1)), Colors.withAlpha(0xFF7B95E0, (int)(255*a1)), Colors.withAlpha(0xFFB48AD6, (int)(255*a1))};
        if ("mono".equals(id)) return new int[]{Colors.withAlpha(0xFFBDB6AA, (int)(255*a1)), Colors.withAlpha(0xFF9FA3AA, (int)(255*a1)), Colors.withAlpha(0xFFE0D6C2, (int)(255*a1)), Colors.withAlpha(0xFFB2ACA4, (int)(255*a1))};
        return new int[]{Colors.withAlpha(0xFFDDA45B, (int)(255*a1)), Colors.withAlpha(0xFFB97A4E, (int)(255*a1)), Colors.withAlpha(0xFF8C6E58, (int)(255*a1)), Colors.withAlpha(0xFFEBCFA3, (int)(255*a1))};
    }

    private Themes() {}
}

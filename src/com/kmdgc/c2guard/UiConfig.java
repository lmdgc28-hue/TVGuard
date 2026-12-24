package com.kmdgc.c2guard;

/**
 * 全局布局与配置常量：主界面 2×4 遥控器焦点语义（底部 Dock 8 项）、版本号。
 * 通用版：自适应各类 Android TV / 电视盒子的物理内存与芯片性能档位。
 */
final class UiConfig {
    static final String VERSION_TEXT = "v6.1 通用版";
    static final String APP_NAME = "TV 流畅守护";
    static final String PREFS_NAME = "c2guard_ui";
    static final String PREF_THEME = "theme";

    static final float W = 1280f;
    static final float H = 720f;

    static final float[] btnX = new float[8];
    static final float[] btnY = new float[8];
    static final float[] btnW = new float[8];
    static final float[] btnH = new float[8];

    static final String[] OWNER_NAME = {"屏保进程", "后台缓存", "可用内存", "ZRAM 交换"};

    static {
        for (int i = 0; i < 8; i++) {
            btnX[i] = 152f + i * 122f;
            btnY[i] = 602f;
            btnW[i] = 122f;
            btnH[i] = 98f;
        }
    }

    private UiConfig() {}
}

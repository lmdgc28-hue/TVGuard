package com.kmdgc.c2guard;

import android.content.Context;

/** Shared dimensions, colors and motion tokens. New or modified UI uses these tokens. */
final class DesignTokens {
    static final int XS = 4, SM = 8, MD = 12, LG = 16, XL = 24, XXL = 32;
    static final int CARD_RADIUS = 12, PILL_RADIUS = 20, PRESS_SCALE_MILLI = 980;
    static final int TITLE_SP = 28, BODY_SP = 18, SMALL_SP = 14;
    static final int BACKGROUND = 0xff111923, CARD = 0xff202c39, CARD_RAISED = 0xff293849, TEXT = 0xfff2f6fb;
    static final int MUTED = 0xffb3c1d1, ACCENT = 0xff69d7ff, FOCUS = 0xff36576e, FOCUS_PRESSED = 0xff286482;
    static final int OK = 0xff67e2a8, WARN = 0xffffc466, DANGER = 0xffff6f7d, GLOW_ALPHA = 90;
    static final float FOCUS_SCALE = 1.05f, PRESS_SCALE = 0.98f;
    static final int MOTION_FOCUS_MS = 110, MOTION_MAX_FUNCTIONAL_MS = 150;
    static final int MIN_TOUCH_DP = 46, FOCUS_RING_DP = 2, HALO_RING_DP = 5;

    static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
    private DesignTokens() {}
}

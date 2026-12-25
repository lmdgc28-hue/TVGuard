package com.kmdgc.c2guard;

/** Pure TV rendering/motion policy. Rules also documented in docs/TV_RENDER_FOCUS_RULES.md. */
final class RenderPolicy {
    /** Low/perf-saving mode disables decorative motion; functional focus/state feedback stays <=150ms. */
    static boolean animationAllowed(boolean reducedOrPerfLow, boolean decorative) {
        return !reducedOrPerfLow;
    }

    static long durationMs(boolean reducedOrPerfLow, boolean decorative) {
        if (reducedOrPerfLow) return decorative ? 0L : UiTokens.MOTION_PRESS_MS;
        return decorative ? UiTokens.MOTION_FOCUS_MS : UiTokens.MOTION_PRESS_MS;
    }

    private RenderPolicy() {}
}

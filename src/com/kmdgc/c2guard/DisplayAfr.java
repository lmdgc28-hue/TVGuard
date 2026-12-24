package com.kmdgc.c2guard;

/** Pure AFR / refresh-rate matching math. */
final class DisplayAfr {
    static String assess(double contentFps, double screenFps) {
        if (Double.isNaN(contentFps) || contentFps <= 1.0) return "NO_CONTENT_FPS";
        if (Double.isNaN(screenFps) || screenFps <= 1.0) return "SCREEN_FPS_UNKNOWN";
        double ratio = screenFps / contentFps;
        double nearestInt = Math.rint(ratio);
        if (nearestInt >= 1.0 && Math.abs(ratio - nearestInt) < 0.01) return "MATCH";
        if (Math.abs(screenFps - contentFps) < 0.6) return "MATCH";
        return "MISMATCH";
    }

    private DisplayAfr() {}
}

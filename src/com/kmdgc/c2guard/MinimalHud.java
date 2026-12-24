package com.kmdgc.c2guard;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Default-off in-app HUD. Non-focusable and non-touchable so it never steals remote focus or keys.
 * Probes run on a worker thread; the UI thread only binds precomputed strings and drawables.
 */
final class MinimalHud {
    private final MainActivity activity;
    private final TextView view;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "minimal-hud-io"); t.setDaemon(true); return t;
    });
    private boolean shown, disposed, probing;

    MinimalHud(MainActivity activity) {
        this.activity = activity;
        view = new TextView(activity);
        view.setTextSize(DesignTokens.BODY_SP);
        view.setTextColor(DesignTokens.TEXT);
        view.setFocusable(false); view.setFocusableInTouchMode(false); view.setClickable(false);
        view.setLongClickable(false);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.setFocusable(false);
        int p = DesignTokens.dp(activity, DesignTokens.MD);
        view.setPadding(p * 2, p, p * 2, p);
        attachIfNeeded();
    }

    private void attachIfNeeded() {
        if (view.getParent() != null || disposed) return;
        FrameLayout container = activity.hudContainer();
        if (container != null) {
            // 顶部居中：落在左上标题与右上「自定义卡片 / 守护中」按钮之间的留白带，绝不遮挡标题或按钮
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.setMargins(0, DesignTokens.dp(activity, DesignTokens.SM), 0, 0);
            container.addView(view, lp);
        }
    }

    void setShown(boolean on) {
        shown = on && !disposed;
        main.removeCallbacks(refresh);
        if (shown) {
            attachIfNeeded();
            view.setVisibility(View.VISIBLE);
            scheduleUpdate();
        } else if (!disposed) {
            view.setVisibility(View.GONE);
        }
    }

    boolean isShown() { return shown; }

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (!shown || disposed) return;
            scheduleUpdate();
        }
    };

    private void scheduleUpdate() {
        update();
        main.removeCallbacks(refresh);
        main.postDelayed(refresh, 5000L);
    }

    private void update() {
        if (probing) return;
        probing = true;
        io.execute(() -> {
            float availMb = Float.NaN;
            String level = "L3";
            try {
                ActivityManager am = (ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) { ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo(); am.getMemoryInfo(mi); availMb = mi.availMem / 1048576f; }
            } catch (Throwable ignored) {}
            try {
                java.io.File sf = new java.io.File(activity.getFilesDir(), "diagnostics/ui/status.json");
                if (sf.isFile() && System.currentTimeMillis() - sf.lastModified() < 120000L) {
                    byte[] b = new byte[(int) Math.min(65536L, sf.length())];
                    try (java.io.FileInputStream in = new java.io.FileInputStream(sf)) {
                        int n = in.read(b);
                        if (n > 0) {
                            String j = new String(b, 0, n, java.nio.charset.StandardCharsets.UTF_8);
                            String lv = new org.json.JSONObject(j).optString("level", "");
                            if (lv.startsWith("L")) level = lv.substring(0, 2);
                        }
                    }
                }
            } catch (Throwable ignored) {}
            CleanReportStore.Entry last = null;
            try { last = BackendCoordinator.get(activity).cleanReports.latest(); } catch (Throwable ignored) {}
            final long agoSec = last == null ? -1L : Math.max(0L, (System.currentTimeMillis() - last.ts) / 1000L);
            final float fAvail = availMb; final String fLevel = level;
            main.post(() -> {
                probing = false;
                if (!shown || disposed) return;
                DiagTheme t = DiagTheme.resolve(activity);
                String ago = agoSec < 0 ? activity.getString(R.string.diag_hud_never) : String.format(Locale.US, activity.getString(R.string.diag_hud_ago_sec), agoSec);
                String availText = Float.isNaN(fAvail) ? "?" : String.format(Locale.US, "%.0f", fAvail);
                String line = String.format(Locale.US, activity.getString(R.string.diag_hud_fmt), availText, fLevel, ago);
                // 主题化胶囊：浅色=暖白磨砂，深色=暖深灰；文字用主题文字色，仅圆点按压力等级着色（不再整段亮绿文字配深蓝底）
                int dotCol = Float.isNaN(fAvail) ? t.text3 : (fAvail < 350f ? t.red : (fAvail < 700f ? t.orange : t.green));
                SpannableString ss = new SpannableString("● " + line);
                ss.setSpan(new ForegroundColorSpan(dotCol), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                view.setText(ss);
                view.setTextColor(t.text);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(t.light ? 0xF2FFFFFF : 0xE6292E3A);
                bg.setCornerRadius(DesignTokens.dp(activity, DesignTokens.PILL_RADIUS));
                bg.setStroke(DesignTokens.dp(activity, 1), t.light ? 0x1F000000 : 0x26FFFFFF);
                view.setBackground(bg);
            });
        });
    }

    void dispose() {
        shown = false; disposed = true;
        main.removeCallbacks(refresh);
        io.shutdownNow();
        if (view.getParent() instanceof FrameLayout) ((FrameLayout) view.getParent()).removeView(view);
    }
}

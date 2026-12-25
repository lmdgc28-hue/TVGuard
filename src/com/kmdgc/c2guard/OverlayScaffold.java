package com.kmdgc.c2guard;

import android.app.Activity;
import android.app.Dialog;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.util.ArrayList;

/**
 * 统一 OverlayScaffold：磨砂玻璃模糊底层页面背景 + 居中固定尺寸 R-XL 卡片。
 * - 底层页面背景通过应用内快照模糊（BackdropBlur）实现，不依赖系统跨窗口模糊开关；遮罩仅保留轻薄色调 veil。
 * - 若已有下层弹窗（如诊断面板上的确认弹窗），会把下层弹窗卡片一并合成后模糊，保证多层模态真实景深。
 * - 彻底废弃系统 Dialog 默认动画/尺寸动画：窗口为全屏透明 MATCH_PARENT，无 FLAG_DIM_BEHIND、无 WindowAnimations。
 * - show 前完成 measure/layout：卡片尺寸（面板固定 92%×88%；确认/详情弹层按内容预测量并锁定高度）在首帧前确定，
 *   之后绝不 resize / wrap_content / 重新居中，因此无“弹一下”。
 * - 动效：scrim alpha 0→1、卡片 alpha 0→1 + scale .98→1 + translateY 8dp→0，240ms decelerate；
 *   退出 180ms accelerate（alpha→0 + scale→.98 + translateY→8dp）。
 * - 焦点：show 前阻断子节点抢占默认焦点；动画启动后的下一帧再放开并把焦点定位到预先算好的目标。
 */
final class OverlayScaffold {
    interface OnDismissed { void run(); }

    private final Activity activity;
    private final Dialog dialog;
    private final FrameLayout windowRoot;
    private final ImageView backdropView;
    private final Bitmap backdropBitmap;
    private final Canvas backdropCanvas;
    private final View scrim;
    private final FrameLayout card;
    private final FrameLayout contentHost;
    private final int cardW, cardH;
    private final float fromScale, fromTranslatePx;
    private View focusTarget;
    private Runnable afterAction;
    private boolean closing, dismissed;
    private boolean isPanel;
    /** 手动逐帧驱动的入场/退场动画（按真实纳秒计时）：不随系统 animator_duration_scale 缩放，与设置中心 240ms 转场观感一致。 */
    private Runnable openRunner, closeRunner;
    /** 返回键拦截（返回 true = 已消费，不关闭弹窗）：用于面板内二级页 BACK 先回到诊断中心。 */
    interface BackInterceptor { boolean intercept(); }
    private BackInterceptor backInterceptor;
    void setBackInterceptor(BackInterceptor b) { this.backInterceptor = b; }

    private static final ArrayList<OverlayScaffold> ACTIVE = new ArrayList<>();
    private static final android.os.Handler UI_HANDLER = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final java.util.concurrent.ExecutorService BLUR_EXEC = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "overlay-scaffold-blur") { public void run() { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); super.run(); } }; t.setDaemon(true); return t;
    });

    private OverlayScaffold(Activity activity, android.graphics.drawable.Drawable cardBg, int cardW, int cardH, boolean panel) {
        this.activity = activity;
        this.cardW = cardW; this.cardH = cardH; this.isPanel = panel;
        fromScale = UiTokens.OVERLAY_FROM_SCALE;
        fromTranslatePx = DesignTokens.dp(activity, (int) UiTokens.OVERLAY_FROM_TRANSLATE_DP);
        UiTokens.Scheme scheme = UiTokens.scheme(activity);

        dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setCancelable(true);
        dialog.setOnDismissListener(d -> cleanupResources());
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    if (backInterceptor != null && backInterceptor.intercept()) return true;
                    dismiss();
                }
                return true;
            }
            return false;
        });
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0f);
            w.setWindowAnimations(0);
            w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        }

        windowRoot = new FrameLayout(activity);
        windowRoot.setBackgroundColor(Color.TRANSPARENT);
        backdropBitmap = BackdropBlur.newBitmap();
        backdropCanvas = new Canvas(backdropBitmap);
        backdropView = new ImageView(activity);
        backdropView.setScaleType(ImageView.ScaleType.FIT_XY);
        backdropView.setClickable(false);
        backdropView.setFocusable(false);
        backdropView.setImageBitmap(backdropBitmap);
        windowRoot.addView(backdropView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scrim = new View(activity);
        // 遮罩色调已烘焙进 backdrop 模糊图：scrim 只保留全屏触摸拦截，不再每帧叠一层全屏半透明纯色。
        scrim.setBackground(null);
        scrim.setClickable(true);
        scrim.setFocusable(false);
        windowRoot.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        card = new FrameLayout(activity);
        card.setBackground(cardBg);
        card.setElevation(0f); // 半透明玻璃容器不用系统黑色阴影光晕，避免边缘灰框
        card.setPivotX(cardW / 2f);
        card.setPivotY(cardH / 2f);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(cardW, cardH, Gravity.CENTER);
        windowRoot.addView(card, clp);

        contentHost = new FrameLayout(activity);
        contentHost.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        card.addView(contentHost, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dialog.setContentView(windowRoot);
    }

    /** 二级/三级诊断主面板：固定 92% × 88% 屏尺寸，R-XL 主题渐变容器。 */
    static OverlayScaffold panel(Activity activity, DiagTheme theme, View content) {
        android.util.DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        int w = Math.round(dm.widthPixels * 0.92f), h = Math.round(dm.heightPixels * 0.88f);
        OverlayScaffold s = new OverlayScaffold(activity, theme.modalBackground(activity, true), w, h, true);
        s.setContent(content);
        return s;
    }

    /** 确认 / 输入 / 详情 / 搜索等模态：宽度固定比例，高度首帧前按内容测量并锁定（不 wrap_content 窗口、不 post 调整）。 */
    static OverlayScaffold modal(Activity activity, DiagTheme theme, View content, float widthRatio, float maxHeightRatio) {
        android.util.DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        int w = Math.round(dm.widthPixels * widthRatio);
        int maxH = Math.round(dm.heightPixels * maxHeightRatio);
        int minH = DesignTokens.dp(activity, 140);
        // 预测量：以最终卡片宽度 + 最大高度为界，measure 后得到稳定高度，show 前锁定
        content.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST));
        int measured = content.getMeasuredHeight();
        if (measured <= 0) measured = minH;
        int h = Math.max(minH, Math.min(maxH, measured));
        OverlayScaffold s = new OverlayScaffold(activity, theme.modalBackground(activity, false), w, h, false);
        s.setContent(content);
        return s;
    }

    private void setContent(View content) {
        contentHost.removeAllViews();
        contentHost.addView(content, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    Dialog getDialog() { return dialog; }
    boolean isPanel() { return isPanel; }
    boolean isShowing() { return dialog.isShowing() && !closing; }

    void show(View target) {
        this.focusTarget = target;
        // 首帧前完成整棵树 measure/layout（卡片固定尺寸 + 居中位置一次确定）
        Window w = dialog.getWindow();
        if (w != null) w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        int sw = activity.getResources().getDisplayMetrics().widthPixels;
        int sh = activity.getResources().getDisplayMetrics().heightPixels;
        windowRoot.measure(View.MeasureSpec.makeMeasureSpec(sw, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(sh, View.MeasureSpec.EXACTLY));
        windowRoot.layout(0, 0, sw, sh);
        captureBackdrop(UiTokens.scheme(activity), sw, sh);
        backdropView.setAlpha(0f);
        scrim.setAlpha(0f);
        card.setAlpha(0f);
        card.setScaleX(fromScale);
        card.setScaleY(fromScale);
        card.setTranslationY(fromTranslatePx);
        contentHost.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);

        if (!ACTIVE.contains(this)) ACTIVE.add(this);
        dialog.show();
        // 首帧绘制仍为 alpha=0（无闪白）；下一帧启动动画，再下一帧才交付焦点（不先聚焦默认项再跳）
        card.post(() -> {
            if (closing || dismissed) return;
            startOpenAnim();
            card.postDelayed(this::deliverFocus, 16L);
        });
    }

    private void startOpenAnim() {
        if (openRunner != null) return;
        final long durNs = UiTokens.MOTION_IN_MS * 1000000L;
        final long startNs = System.nanoTime();
        final android.view.animation.Interpolator ease = UiTokens.easeOut();
        final Runnable r = new Runnable() {
            @Override public void run() {
                if (openRunner != this) return;
                if (closing || dismissed) { openRunner = null; return; }
                float t = Math.min(1f, (System.nanoTime() - startNs) / (float) durNs);
                float e = ease.getInterpolation(t);
                card.setAlpha(e);
                float sc = fromScale + (1f - fromScale) * e;
                card.setScaleX(sc);
                card.setScaleY(sc);
                card.setTranslationY(fromTranslatePx * (1f - e));
                scrim.setAlpha(e);
                backdropView.setAlpha(e);
                if (t < 1f) card.postOnAnimation(this);
                else openRunner = null;
            }
        };
        openRunner = r;
        card.postOnAnimation(r);
    }

    private static int frostedVeilColor(UiTokens.Scheme scheme) {
        // 轻薄 veil 保留磨砂模糊底色的通透感（原 0x8C000000 55% 深黑会盖掉模糊细节）
        return scheme.light ? 0x1C1C1C1E : 0x4A141821;
    }

    /** Snapshot underlying Activity page on UI thread; run pixel blur on worker thread to keep open animation 60fps. */
    private void captureBackdrop(UiTokens.Scheme scheme, int sw, int sh) {
        try {
            backdropView.setVisibility(View.VISIBLE);
            android.graphics.Bitmap rawSnap = BackdropBlur.newBitmap();
            android.graphics.Canvas rc = new android.graphics.Canvas(rawSnap);
            rc.save();
            rc.scale(BackdropBlur.W / (float) Math.max(1, sw), BackdropBlur.H / (float) Math.max(1, sh));
            View decor = activity.getWindow().getDecorView();
            if (decor != null) decor.draw(rc);
            for (int i = 0; i < ACTIVE.size(); i++) {
                OverlayScaffold s = ACTIVE.get(i);
                if (s == this || !s.dialog.isShowing() || s.dismissed) continue;
                View cv = s.card;
                rc.save();
                rc.translate(cv.getLeft() + cv.getTranslationX(), cv.getTop() + cv.getTranslationY());
                rc.scale(cv.getScaleX(), cv.getScaleY(), cv.getPivotX(), cv.getPivotY());
                cv.draw(rc);
                rc.restore();
            }
            rc.restore();
            // 把着色 veil 直接拌进 320×180 模糊采样源（线性模糊与叠加纯色可交换）：最终观感等价，
            // 但每个动画帧少一次全屏半透明混合层，4K 屏 GPU 合成负担更小。
            rc.drawColor(frostedVeilColor(scheme));
            final android.graphics.Bitmap rawRef = rawSnap;
            BLUR_EXEC.execute(() -> {
                synchronized (this) {
                    if (!dismissed && !backdropBitmap.isRecycled()) {
                        BackdropBlur.blurInto(rawRef, backdropBitmap);
                    }
                    if (!rawRef.isRecycled()) rawRef.recycle();
                }
                UI_HANDLER.post(() -> { if (!dismissed) backdropView.invalidate(); });
            });
        } catch (Throwable t) {
            backdropView.setVisibility(View.GONE);
            scrim.setBackgroundColor(scheme.scrim);
        }
    }

    private void deliverFocus() {
        if (closing || dismissed || !dialog.isShowing()) return;
        contentHost.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        View target = focusTarget;
        if (target == null || target.getParent() == null || !target.isFocusable()) target = firstFocusable(contentHost);
        if (target != null) target.requestFocus();
    }

    private View firstFocusable(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View c = group.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) continue;
            if (c instanceof ViewGroup) {
                View inner = firstFocusable((ViewGroup) c);
                if (inner != null) return inner;
                if (c.isFocusable() && c.isClickable()) return c;
            } else if (c.isFocusable() && c.isClickable()) return c;
        }
        return null;
    }

    void dismiss() { dismiss(null); }

    void dismiss(Runnable after) {
        if (after != null) {
            final Runnable prev = afterAction;
            afterAction = prev == null ? after : () -> { prev.run(); after.run(); };
        }
        if (dismissed) { runAfter(); return; }
        if (closing) return;
        if (!dialog.isShowing()) { dismissed = true; runAfter(); return; }
        closing = true;
        openRunner = null;
        contentHost.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        startCloseAnim();
    }

    private void startCloseAnim() {
        final long durNs = UiTokens.MOTION_OUT_MS * 1000000L;
        final long startNs = System.nanoTime();
        final android.view.animation.Interpolator ease = UiTokens.easeIn();
        final float a0 = card.getAlpha(), sx0 = card.getScaleX(), sy0 = card.getScaleY(), ty0 = card.getTranslationY();
        final float s0 = scrim.getAlpha(), b0 = backdropView.getAlpha();
        final Runnable r = new Runnable() {
            @Override public void run() {
                if (closeRunner != this) return;
                float t = Math.min(1f, (System.nanoTime() - startNs) / (float) durNs);
                float e = ease.getInterpolation(t);
                float k = 1f - e;
                card.setAlpha(a0 * k);
                card.setScaleX(sx0 + (fromScale - sx0) * e);
                card.setScaleY(sy0 + (fromScale - sy0) * e);
                card.setTranslationY(ty0 + (fromTranslatePx - ty0) * e);
                scrim.setAlpha(s0 * k);
                backdropView.setAlpha(b0 * k);
                if (t < 1f) card.postOnAnimation(this);
                else { closeRunner = null; finishDismiss(); }
            }
        };
        closeRunner = r;
        card.postOnAnimation(r);
    }

    private void finishDismiss() {
        if (dismissed) return;
        dismissed = true;
        cleanupResources();
        try { dialog.dismiss(); } catch (Throwable ignored) {}
        runAfter();
    }

    private void cleanupResources() {
        openRunner = null;
        closeRunner = null;
        ACTIVE.remove(this);
        synchronized (this) {
            try {
                backdropView.setImageDrawable(null);
                if (!backdropBitmap.isRecycled()) backdropBitmap.recycle();
            } catch (Throwable ignored) {}
        }
    }

    private void runAfter() {
        Runnable r = afterAction;
        afterAction = null;
        if (r != null) r.run();
    }

    void setOnDismissed(OnDismissed listener) {
        // 只在真正关闭后回调（用于 DiagnosticPanel 收尾）
        if (listener == null) return;
        afterAction = listener::run;
    }
}

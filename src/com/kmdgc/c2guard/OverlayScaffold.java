package com.kmdgc.c2guard;

import android.app.Activity;
import android.app.Dialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;

/**
 * 统一 OverlayScaffold：全屏自定义遮罩 + 居中固定尺寸 R-XL 卡片。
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
    private final View scrim;
    private final FrameLayout card;
    private final FrameLayout contentHost;
    private final int cardW, cardH;
    private final float fromScale, fromTranslatePx;
    private View focusTarget;
    private Runnable afterAction;
    private boolean closing, dismissed;
    private boolean isPanel;

    private OverlayScaffold(Activity activity, GradientDrawable cardBg, int cardW, int cardH, boolean panel) {
        this.activity = activity;
        this.cardW = cardW; this.cardH = cardH; this.isPanel = panel;
        fromScale = UiTokens.OVERLAY_FROM_SCALE;
        fromTranslatePx = DesignTokens.dp(activity, (int) UiTokens.OVERLAY_FROM_TRANSLATE_DP);
        UiTokens.Scheme scheme = UiTokens.scheme(activity);

        dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setCancelable(true);
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (event.getAction() == KeyEvent.ACTION_UP) dismiss();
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
        scrim = new View(activity);
        scrim.setBackgroundColor(scheme.scrim);
        scrim.setClickable(true);
        scrim.setFocusable(false);
        windowRoot.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        card = new FrameLayout(activity);
        card.setBackground(cardBg);
        card.setElevation(DesignTokens.dp(activity, 18));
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
        scrim.setAlpha(0f);
        card.setAlpha(0f);
        card.setScaleX(fromScale);
        card.setScaleY(fromScale);
        card.setTranslationY(fromTranslatePx);
        contentHost.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);

        dialog.show();
        // 首帧绘制仍为 alpha=0（无闪白）；下一帧启动动画，再下一帧才交付焦点（不先聚焦默认项再跳）
        card.post(() -> {
            if (closing || dismissed) return;
            long dur = UiTokens.MOTION_IN_MS;
            DecelerateInterpolator ease = new DecelerateInterpolator(1.6f);
            card.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                    .setDuration(dur).setInterpolator(ease).start();
            scrim.animate().alpha(1f).setDuration(dur).setInterpolator(ease).start();
            card.postDelayed(this::deliverFocus, 16L);
        });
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
            if ((c instanceof android.widget.Button || c instanceof android.widget.EditText) && c.isFocusable()) return c;
            if (c instanceof ViewGroup) {
                View inner = firstFocusable((ViewGroup) c);
                if (inner != null) return inner;
            }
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
        contentHost.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        card.animate().cancel();
        scrim.animate().cancel();
        long dur = UiTokens.MOTION_OUT_MS;
        AccelerateInterpolator ease = new AccelerateInterpolator(1.4f);
        card.animate().alpha(0f).scaleX(fromScale).scaleY(fromScale).translationY(fromTranslatePx)
                .setDuration(dur).setInterpolator(ease).withEndAction(this::finishDismiss).start();
        scrim.animate().alpha(0f).setDuration(dur).setInterpolator(ease).start();
    }

    private void finishDismiss() {
        if (dismissed) return;
        dismissed = true;
        try { dialog.dismiss(); } catch (Throwable ignored) {}
        runAfter();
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

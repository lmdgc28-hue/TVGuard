package com.kmdgc.c2guard;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 统一的确认 / 输入 / 详情 / 导出结果模态：一律走 OverlayScaffold（预测量固定高度、R-XL、同一遮罩与 240/180ms 动效）。
 * 按钮语义：取消=次级描边按钮（默认聚焦仅以 2dp 焦点环+微放大表达）；确认=主色实心（危险动作用危险色）。
 * 不再使用亮蓝“取消”配隐形“确认”的胶囊混乱，也不再调用 setLayout 在 show 后改尺寸。
 */
final class IosDialog {
    private IosDialog() {}

    static OverlayScaffold show(Activity activity, String title, String msg, View content,
                                String okLabel, String cancelLabel, Runnable onOk, Runnable onCancel) {
        return show(activity, title, msg, content, okLabel, cancelLabel, onOk, onCancel, null);
    }

    static OverlayScaffold show(Activity activity, String title, String msg, View content,
                                String okLabel, String cancelLabel, Runnable onOk, Runnable onCancel, View preferFocus) {
        final DiagTheme theme = DiagTheme.resolve(activity);
        final UiTokens.Scheme sc = UiTokens.scheme(activity);
        final LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, UiTokens.SP5), dp(activity, 20), dp(activity, UiTokens.SP5), dp(activity, 18));

        if (title != null && !title.isEmpty()) {
            TextView t = new TextView(activity);
            t.setText(title);
            t.setTextSize(21);
            t.setTextColor(sc.textPrimary);
            t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            t.setPadding(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 6));
            box.addView(t);
        }
        if (msg != null && !msg.isEmpty()) {
            TextView m = new TextView(activity);
            m.setText(msg);
            m.setTextSize(UiTokens.OVERLAY_BODY_SP);
            m.setTextColor(sc.textSecondary);
            m.setLineSpacing(dp(activity, 2), 1.12f);
            m.setPadding(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 12));
            box.addView(m);
        }
        if (content != null) {
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
            clp.setMargins(0, dp(activity, 4), 0, dp(activity, 12));
            box.addView(content, clp);
        }

        final OverlayScaffold[] ref = new OverlayScaffold[1];
        LinearLayout btns = new LinearLayout(activity);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        btns.setPadding(0, dp(activity, 10), 0, 0);
        final Button cancelBtn, okBtn;
        if (cancelLabel != null) {
            cancelBtn = actionButton(activity, theme, sc, cancelLabel, false, false, v -> {
                if (ref[0] != null) ref[0].dismiss(() -> { if (onCancel != null) onCancel.run(); });
                else if (onCancel != null) onCancel.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(0, 0, dp(activity, 6), 0);
            btns.addView(cancelBtn, lp);
        } else cancelBtn = null;
        if (okLabel != null) {
            final boolean danger = isDanger(okLabel);
            okBtn = actionButton(activity, theme, sc, okLabel, true, danger, v -> {
                if (ref[0] != null) ref[0].dismiss(() -> { if (onOk != null) onOk.run(); });
                else if (onOk != null) onOk.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(cancelBtn != null ? dp(activity, 6) : 0, 0, 0, 0);
            btns.addView(okBtn, lp);
        } else okBtn = null;
        if (cancelBtn != null || okBtn != null) box.addView(btns);

        OverlayScaffold scaffold = OverlayScaffold.modal(activity, theme, box, 0.54f, 0.82f);
        ref[0] = scaffold;
        View focus = preferFocus != null ? preferFocus : (cancelBtn != null ? cancelBtn : okBtn);
        scaffold.show(focus);
        return scaffold;
    }

    private static boolean isDanger(String okLabel) {
        if (okLabel == null) return false;
        return okLabel.contains("停用") || okLabel.contains("清除") || okLabel.contains("紧急")
                || okLabel.contains("退出只读") || okLabel.contains("全部恢复");
    }

    private static Button actionButton(Activity activity, DiagTheme theme, UiTokens.Scheme sc, String text,
                                       boolean primary, boolean danger, View.OnClickListener click) {
        Button b = new Button(activity);
        b.setText(text);
        b.setTextSize(UiTokens.OVERLAY_BUTTON_SP);
        b.setAllCaps(false);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setFocusable(true);
        b.setClickable(true);
        b.setMinHeight(dp(activity, 48));
        if (Build.VERSION.SDK_INT >= 26) b.setDefaultFocusHighlightEnabled(false);
        b.setPadding(dp(activity, DesignTokens.MD), dp(activity, DesignTokens.SM), dp(activity, DesignTokens.MD), dp(activity, DesignTokens.SM));
        b.setStateListAnimator(null);

        final Drawable idle, focused;
        final int idleText, focusText;
        if (!primary) {
            idle = boxBg(activity, theme.inset, sc.stroke, UiTokens.R_SM, 1);
            focused = boxBg(activity, Colors.blend(theme.inset, sc.primary, 0.10f), sc.primary, UiTokens.R_SM, 2);
            idleText = sc.textPrimary; focusText = sc.primary;
        } else {
            int base = danger ? sc.danger : sc.primary;
            idle = boxBg(activity, base, base, UiTokens.R_SM, 1);
            focused = boxBg(activity, base, sc.light ? 0xFFFFFFFF : 0xB3FFFFFF, UiTokens.R_SM, 3);
            idleText = sc.onPrimary; focusText = sc.onPrimary;
        }
        b.setTextColor(new android.content.res.ColorStateList(new int[][]{
                new int[]{android.R.attr.state_focused}, new int[]{android.R.attr.state_pressed}, new int[]{}
        }, new int[]{focusText, focusText, idleText}));
        b.setBackground(idle);
        b.setOnFocusChangeListener((v, f) -> {
            v.setBackground(f ? focused : idle);
            v.animate().cancel();
            float s = f ? UiTokens.FOCUS_SCALE : 1f;
            v.animate().scaleX(s).scaleY(s).setDuration(UiTokens.MOTION_FOCUS_MS)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
            if (f) v.setElevation(dp(activity, 6)); else v.setElevation(0f);
        });
        b.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                v.animate().cancel();
                v.animate().scaleX(UiTokens.PRESS_SCALE).scaleY(UiTokens.PRESS_SCALE).setDuration(UiTokens.MOTION_PRESS_MS).start();
            } else if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                v.animate().cancel();
                boolean f = v.isFocused();
                float s = f ? UiTokens.FOCUS_SCALE : 1f;
                v.animate().scaleX(s).scaleY(s).setDuration(UiTokens.MOTION_FOCUS_MS).start();
            }
            return false;
        });
        b.setOnClickListener(click);
        return b;
    }

    private static int dp(Activity a, int n) { return DesignTokens.dp(a, n); }

    private static GradientDrawable boxBg(Activity a, int fill, int stroke, int radiusDp, int strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(a, radiusDp));
        d.setStroke(dp(a, strokeDp), stroke);
        return d;
    }
}

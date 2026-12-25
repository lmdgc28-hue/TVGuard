package com.kmdgc.c2guard;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 统一的 iOS / iOS 27 风格圆角确认与结果弹窗：面板内确认/结果、输入、详情和系统诊断导出完成都复用同一套
 * 视觉与焦点规则（白/深色圆角卡片 + 胶囊按钮 + 取消键默认聚焦），避免系统 AlertDialog 样式割裂。
 */
final class IosDialog {
    private IosDialog() {}

    static Dialog show(Activity activity, String title, String msg, View content,
                       String okLabel, String cancelLabel, Runnable onOk, Runnable onCancel) {
        return show(activity, title, msg, content, okLabel, cancelLabel, onOk, onCancel, null);
    }

    static Dialog show(Activity activity, String title, String msg, View content,
                       String okLabel, String cancelLabel, Runnable onOk, Runnable onCancel, View preferFocus) {
        final Dialog d = new Dialog(activity);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        final DiagTheme theme = DiagTheme.resolve(activity);
        final LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 24), dp(activity, 20), dp(activity, 24), dp(activity, 18));
        box.setBackground(boxBg(activity, theme, theme.card, theme.cardStroke, 26, 1));

        if (title != null && !title.isEmpty()) {
            TextView t = new TextView(activity);
            t.setText(title);
            t.setTextSize(21);
            t.setTextColor(theme.text);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setPadding(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 6));
            box.addView(t);
        }
        if (msg != null && !msg.isEmpty()) {
            TextView m = new TextView(activity);
            m.setText(msg);
            m.setTextSize(16);
            m.setTextColor(theme.text2);
            m.setLineSpacing(dp(activity, 2), 1f);
            m.setPadding(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 12));
            box.addView(m);
        }
        if (content != null) {
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
            clp.setMargins(0, dp(activity, 4), 0, dp(activity, 12));
            box.addView(content, clp);
        }
        LinearLayout btns = new LinearLayout(activity);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        btns.setPadding(0, dp(activity, 8), 0, 0);
        final Button cancelBtn;
        if (cancelLabel != null) {
            cancelBtn = capsule(activity, theme, cancelLabel, v -> { d.dismiss(); if (onCancel != null) onCancel.run(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(0, 0, dp(activity, 5), 0);
            btns.addView(cancelBtn, lp);
        } else {
            cancelBtn = null;
        }
        if (okLabel != null) {
            Button okBtn = capsule(activity, theme, okLabel, v -> { d.dismiss(); if (onOk != null) onOk.run(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(dp(activity, 5), 0, 0, 0);
            btns.addView(okBtn, lp);
        }
        box.addView(btns);
        d.setContentView(box);
        Window dw = d.getWindow();
        if (dw != null) {
            dw.setBackgroundDrawable(new ColorDrawable(android.graphics.Color.TRANSPARENT));
            dw.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            dw.setDimAmount(0.55f);
        }
        d.setOnShowListener(x -> activity.getWindow().getDecorView().post(() -> {
            if (preferFocus != null) preferFocus.requestFocus();
            else if (cancelBtn != null) cancelBtn.requestFocus();
        }));
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            android.util.DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            w.setLayout((int) (dm.widthPixels * 0.56f), -2);
        }
        return d;
    }

    private static Button capsule(Activity activity, DiagTheme theme, String text, View.OnClickListener click) {
        Button b = new Button(activity);
        b.setText(text);
        b.setTextSize(DesignTokens.BODY_SP);
        b.setAllCaps(false);
        b.setFocusable(true);
        b.setClickable(true);
        b.setMinHeight(dp(activity, DesignTokens.MIN_TOUCH_DP));
        if (Build.VERSION.SDK_INT >= 26) b.setDefaultFocusHighlightEnabled(false);
        b.setPadding(dp(activity, DesignTokens.MD), dp(activity, DesignTokens.SM), dp(activity, DesignTokens.MD), dp(activity, DesignTokens.SM));
        b.setStateListAnimator(null);
        b.setTextColor(new android.content.res.ColorStateList(new int[][]{
                new int[]{android.R.attr.state_focused}, new int[]{android.R.attr.state_pressed}, new int[]{}
        }, new int[]{0xFFFFFFFF, 0xFFFFFFFF, theme.text}));
        final Drawable idle = boxBg(activity, theme, theme.inset, theme.glass ? theme.cardStroke : theme.sep, DesignTokens.PILL_RADIUS, 1);
        final Drawable focus = boxBg(activity, theme, theme.accent, theme.light ? 0x66FFFFFF : 0x33FFFFFF, DesignTokens.PILL_RADIUS, 2);
        b.setBackground(idle);
        b.setOnFocusChangeListener((v, f) -> v.setBackground(f ? focus : idle));
        b.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { v.animate().cancel(); v.animate().scaleX(DesignTokens.PRESS_SCALE).scaleY(DesignTokens.PRESS_SCALE).setDuration(110).start(); }
            else if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) { v.animate().cancel(); v.animate().scaleX(1f).scaleY(1f).setDuration(140).start(); }
            return false;
        });
        b.setOnClickListener(click);
        return b;
    }

    private static int dp(Activity a, int n) { return DesignTokens.dp(a, n); }

    private static GradientDrawable boxBg(Activity a, DiagTheme t, int fill, int stroke, int radiusDp, int strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(a, radiusDp));
        d.setStroke(dp(a, strokeDp), stroke);
        return d;
    }
}

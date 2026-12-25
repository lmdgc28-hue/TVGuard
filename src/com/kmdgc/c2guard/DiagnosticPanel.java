package com.kmdgc.c2guard;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * TV-focusable diagnostics, dual-path (ADB primary / Root opt-in) console and local settings.
 * Backend actions are dispatched to the main process engine via UiBridgeService and their
 * structured JSON results are read back from files/diagnostics/ui/. Never touches su from :ui.
 */
final class DiagnosticPanel {
    static final int INTRO = -1, OVERVIEW = 0, CRASHES = 1, USAGE = 2, SETTINGS = 3,
            QUICK = 4, PATHS = 5, DEBLOAT = 6, PROFILE = 7, HEALTH = 8;
    private static final String[] FLAG_GROUPS = {
            FeatureFlags.ROOT_ENABLED, FeatureFlags.ROOT_FALLBACK,
            FeatureFlags.STAGE_C_TRIM, FeatureFlags.SCHED_MAINT, FeatureFlags.MAINT_DEEP,
            FeatureFlags.STANDBY_MAINT, FeatureFlags.WATCHDOG_RESTART,
            FeatureFlags.DEBLOAT_REVIEW, FeatureFlags.APP_PROFILES, FeatureFlags.BG_LIMIT_ADVICE, FeatureFlags.STORAGE_SCAN,
            FeatureFlags.NETWORK_HEALTH, FeatureFlags.THERMAL_FALLBACK, FeatureFlags.LOG_ATTRIBUTION, FeatureFlags.AFR_ASSIST,
            FeatureFlags.HUD, FeatureFlags.REMOTE_SHORTCUTS, FeatureFlags.FOCUS_GLOW
    };

    private final MainActivity activity;
    private final boolean reducedMotion;
    private final Dialog dialog;
    private static final int CARD_R = 18;
    private DiagTheme theme;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final DiagnosticMetrics.History history = new DiagnosticMetrics.History();
    private final TextView[] metricValues = new TextView[4];
    private final Sparkline[] charts = new Sparkline[4];
    private final Set<String> collapsed = new HashSet<>();

    private static final int[] NAV_PAGES = {OVERVIEW, QUICK, PATHS, DEBLOAT, PROFILE, HEALTH, CRASHES, USAGE};
    private static final int[] NAV_LABELS = {
            R.string.diag_nav_overview, R.string.diag_nav_quick, R.string.diag_nav_paths, R.string.diag_nav_debloat,
            R.string.diag_nav_profile, R.string.diag_nav_health, R.string.diag_nav_crashes, R.string.diag_nav_usage
    };
    private static final int BANNER_INFO = 0, BANNER_LOADING = 1, BANNER_SUCCESS = 2, BANNER_ERROR = 3;
    private int bannerMode = BANNER_INFO, opSeq = 0;
    private long bannerHoldUntil = 0L;

    private LinearLayout root, nav, content, groups, usageArea;
    private ScrollView scroll;
    private TextView headerTitle;
    private TextView thermal, statusBanner, statusBox, lastCleanBox, trendBox, capsBox, circuitBox, watchBox, auditBox;
    private TextView debloatSummary, dnsLabel, afrLabel, thermalLabel, netLabel, syslogLabel, gateBox;
    private TextView gateSummaryBox, watchSummaryBox;
    private LinearLayout debloatExtra, profilesArea, storageArea, sysLogsArea;
    private ScheduledFuture<?> sampling;
    private int page, step = 1, generation;
    private boolean active = true, closed, introPending, monitorExpanded = true, introExpanded = true;
    private String query = "";
    private volatile JSONObject lastStatus;
    private boolean glowEnabled = true;
    private Button rootMasterBtn, rootFallbackBtn, readOnlyBtn;

    interface JsonCallback { void onResult(JSONObject obj); }
    interface ConfirmCallback { void onConfirm(); }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("diagnostic_display", Context.MODE_PRIVATE);
    }

    DiagnosticPanel(MainActivity activity, int initialPage, boolean reducedMotion) {
        this.activity = activity; this.page = initialPage; this.reducedMotion = reducedMotion;
        this.theme = DiagTheme.resolve(activity);
        introPending = initialPage == INTRO;
        dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setOnDismissListener(d -> {
            closed = true; stopSampling(); worker.shutdownNow();
            activity.onDiagnosticsClosed(this);
            completeIntro();
        });
    }

    void show() {
        root = column();
        theme = DiagTheme.resolve(activity);
        root.setPadding(dp(DesignTokens.XL), dp(DesignTokens.LG), dp(DesignTokens.XL), dp(DesignTokens.LG));
        root.setBackground(theme.pageBackground(activity));
        LinearLayout header = row();
        headerTitle = label(pageTitle(page), DesignTokens.TITLE_SP, theme.text);
        headerTitle.setTypeface(Typeface.DEFAULT_BOLD);
        headerTitle.setPadding(dp(DesignTokens.XS), dp(DesignTokens.XS), dp(DesignTokens.XS), dp(DesignTokens.XS));
        header.addView(headerTitle, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(button(R.string.diag_close, v -> dialog.dismiss()));
        root.addView(header);
        nav = column();
        root.addView(nav, new LinearLayout.LayoutParams(-1, -2));
        statusBanner = label(pageBanner(page), DesignTokens.SMALL_SP, theme.accent);
        statusBanner.setTag("statusBanner");
        statusBanner.setPadding(dp(DesignTokens.MD), dp(DesignTokens.SM), dp(DesignTokens.MD), dp(DesignTokens.SM));
        statusBanner.setBackground(boxBg(theme.accentSoft, theme.accentSoft, 14, 1));
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(-1, -2);
        blp2.setMargins(0, 0, 0, dp(DesignTokens.SM));
        root.addView(statusBanner, blp2);
        renderNav();
        scroll = new FocusFollowScrollView(activity, this);
        scroll.setFillViewport(false);
        scroll.setSmoothScrollingEnabled(false);
        content = column();
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        dialog.setContentView(root);
        renderPage();
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(android.graphics.Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.65f);
        }
        dialog.setOnShowListener(d -> main.postDelayed(() -> {
            if (!closed && page != INTRO && content != null) {
                View v = firstFocusableIn(content);
                if (v != null) v.requestFocus();
            }
        }, 150L));
        dialog.show();
        if (w != null) {
            android.util.DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            w.setLayout((int) (dm.widthPixels * 0.92f), (int) (dm.heightPixels * 0.88f));
        }
        // 内容自适应高度：短页面收成贴近内容的圆角卡片，长页面最高 90% 屏高再滚动，避免底部大片空白
        content.getViewTreeObserver().addOnGlobalLayoutListener(this::fitWindowToContent);
        content.postDelayed(this::fitWindowToContent, 80L);
        scheduleSample(0);
    }

    private int lastFittedH = -1;

    private void fitWindowToContent() {
        if (closed || dialog == null || !dialog.isShowing() || content == null || root == null) return;
        Window w = dialog.getWindow();
        if (w == null) return;
        int contentH = content.getHeight();
        if (contentH <= 0) return;
        android.util.DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        int maxH = (int) (dm.heightPixels * 0.90f), minH = dp(170);
        int extra = 0;
        for (int i = 0; i < root.getChildCount(); i++) {
            View c = root.getChildAt(i);
            if (c == scroll || c.getVisibility() != View.VISIBLE) continue;
            int mt = 0, mb = 0;
            ViewGroup.LayoutParams lp = c.getLayoutParams();
            if (lp instanceof LinearLayout.LayoutParams) { mt = ((LinearLayout.LayoutParams) lp).topMargin; mb = ((LinearLayout.LayoutParams) lp).bottomMargin; }
            extra += c.getHeight() + mt + mb;
        }
        int desired = Math.max(minH, Math.min(maxH, extra + root.getPaddingTop() + root.getPaddingBottom() + contentH + dp(26)));
        if (Math.abs(desired - lastFittedH) < dp(2)) return;
        lastFittedH = desired;
        w.setLayout((int) (dm.widthPixels * 0.92f), desired);
    }

    void pause() { active = false; stopSampling(); }
    void resume() { if (!closed) { active = true; scheduleSample(0); } }
    void dismiss() { if (!closed) dialog.dismiss(); }

    private void go(int next) {
        if (page == INTRO) completeIntro();
        bannerMode = BANNER_INFO; bannerHoldUntil = 0L;
        stopSampling(); page = next; query = ""; renderPage(); scheduleSample(0);
        postFocusContentFirst();
    }

    private void postFocusContentFirst() {
        content.post(() -> {
            View v = firstFocusableIn(content);
            if (v != null) v.requestFocus();
        });
    }

    private View firstFocusableIn(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View c = group.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) continue;
            if ((c instanceof Button || c instanceof EditText) && c.isFocusable()) return c;
            if (c instanceof ViewGroup) {
                View inner = firstFocusableIn((ViewGroup) c);
                if (inner != null) return inner;
            }
        }
        return null;
    }

    private void completeIntro() {
        if (!introPending) return;
        introPending = false;
        preferences(activity).edit().putBoolean("intro", false).apply();
        CrashJournal.event(CrashJournal.Event.INTRO_COMPLETE);
    }

    private void renderPage() {
        if (usageArea != null && usageArea.getParent() != null) {
            ((ViewGroup) usageArea.getParent()).removeView(usageArea);
        }
        usageArea = null;
        if (scroll != null) scroll.setVisibility(View.VISIBLE);
        theme = DiagTheme.resolve(activity);
        statusBanner.setVisibility(page == INTRO ? View.GONE : View.VISIBLE);
        if (statusBanner != null && (bannerMode == BANNER_INFO || System.currentTimeMillis() > bannerHoldUntil)) {
            setBannerStyled(activity.getString(pageBanner(page)), BANNER_INFO, 0L);
        }
        if (headerTitle != null) headerTitle.setText(pageTitle(page));
        content.removeAllViews();
        renderNav();
        if (scroll != null) scroll.scrollTo(0, 0);
        resetPageRefs();
        glowEnabled = FeatureFlags.get(activity, FeatureFlags.FOCUS_GLOW);
        if (page == INTRO) renderIntro();
        else if (page == OVERVIEW) renderOverview();
        else if (page == QUICK) renderQuick();
        else if (page == PATHS) renderPaths();
        else if (page == DEBLOAT) renderDebloat();
        else if (page == PROFILE) renderProfile();
        else if (page == HEALTH) renderHealth();
        else if (page == CRASHES) renderCrashes();
        else if (page == USAGE) renderUsage();
        else renderSettings();
        lastFittedH = -1;
        if (content != null) content.postDelayed(this::fitWindowToContent, 90L);
    }

    private int pageTitle(int p) {
        switch (p) {
            case OVERVIEW: return R.string.diag_l2_overview_title;
            case QUICK: return R.string.diag_l2_quick_title;
            case PATHS: return R.string.diag_l2_paths_title;
            case DEBLOAT: return R.string.diag_l2_debloat_title;
            case PROFILE: return R.string.diag_l2_profile_title;
            case HEALTH: return R.string.diag_l2_health_title;
            case CRASHES: return R.string.diag_l2_crashes_title;
            case USAGE: return R.string.diag_l2_usage_title;
            default: return R.string.diag_title;
        }
    }

    /** 每个二级页自己的说明条（替代原先所有页面都显示同一句总副标题）。 */
    private int pageBanner(int p) {
        switch (p) {
            case QUICK: return R.string.diag_l2_quick_sub;
            case PATHS: return R.string.diag_l2_paths_sub;
            case DEBLOAT: return R.string.diag_l2_debloat_sub;
            case PROFILE: return R.string.diag_l2_profile_sub;
            case HEALTH: return R.string.diag_l2_health_sub;
            case CRASHES: return R.string.diag_l2_crashes_sub;
            case USAGE: return R.string.diag_l2_usage_sub;
            default: return R.string.diag_overview_hint;
        }
    }

    /** 二级导航胶囊条：所有 8 个诊断页面共用同一入口与高亮态，设置中心 / 主页卡片 / 面板内切换完全一致。 */
    private void renderNav() {
        if (nav == null) return;
        nav.removeAllViews();
        boolean show = page == OVERVIEW || page == QUICK || page == PATHS || page == DEBLOAT
                || page == PROFILE || page == HEALTH || page == CRASHES || page == USAGE;
        nav.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) return;
        LinearLayout r = row();
        r.setPadding(0, dp(1), 0, dp(4));
        for (int i = 0; i < NAV_PAGES.length; i++) {
            final int p = NAV_PAGES[i];
            boolean selected = p == page;
            Button chip = navChip(activity.getString(NAV_LABELS[i]), selected, v -> {
                if (page == p) return;
                go(p);
                content.post(() -> postFocusByTag("nav_" + p));
            });
            chip.setTag("nav_" + p);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(dp(3), dp(2), dp(3), dp(2));
            r.addView(chip, lp);
        }
        nav.addView(r);
    }

    private Button navChip(String text, boolean selected, View.OnClickListener listener) {
        Button b = new Button(activity);
        b.setText(text);
        b.setTextSize(14f);
        b.setAllCaps(false);
        b.setFocusable(true);
        b.setClickable(true);
        b.setMinHeight(dp(42));
        if (android.os.Build.VERSION.SDK_INT >= 26) b.setDefaultFocusHighlightEnabled(false);
        b.setPadding(dp(6), dp(DesignTokens.SM), dp(6), dp(DesignTokens.SM));
        b.setStateListAnimator(null);
        final Drawable normalBg = selected ? selectedDrawable() : idleButtonBg();
        final int normalText = selected ? theme.accent : theme.text;
        b.setTextColor(new android.content.res.ColorStateList(new int[][]{
                new int[]{android.R.attr.state_focused},
                new int[]{android.R.attr.state_pressed},
                new int[]{}
        }, new int[]{0xFFFFFFFF, 0xFFFFFFFF, normalText}));
        if (selected) b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(normalBg);
        b.setOnFocusChangeListener((v, focus) -> {
            v.setBackground(focus ? focusDrawable() : normalBg);
            if (focus) scrollIntoView(v);
        });
        b.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) scaleButton(v, DesignTokens.PRESS_SCALE);
            else if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) scaleButton(v, 1f);
            return false;
        });
        b.setOnKeyListener((v, key, e) -> {
            if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) scaleButton(v, DesignTokens.PRESS_SCALE);
                else if (e.getAction() == KeyEvent.ACTION_UP) scaleButton(v, 1f);
            }
            return false;
        });
        b.setOnClickListener(listener);
        return b;
    }

    private void resetPageRefs() {
        statusBox = null; lastCleanBox = null; trendBox = null; capsBox = null; circuitBox = null;
        watchBox = null; auditBox = null; debloatSummary = null; dnsLabel = null; afrLabel = null;
        rootMasterBtn = rootFallbackBtn = readOnlyBtn = null;
        thermalLabel = null; netLabel = null; syslogLabel = null; gateBox = null;
        debloatExtra = null; profilesArea = null; storageArea = null; sysLogsArea = null;
        gateSummaryBox = null; watchSummaryBox = null;
        for (int i = 0; i < 4; i++) { metricValues[i] = null; charts[i] = null; }
    }

    private boolean isZh() { return activity.getResources().getConfiguration().locale.getLanguage().startsWith("zh"); }

    // ---------------- OVERVIEW (简约总览：状态摘要 + 4 指标 + 快捷操作；细分功能已拆成独立二级入口) ----------------
    private void renderOverview() {
        statusBox = label("", DesignTokens.BODY_SP, theme.text);
        statusBox.setPadding(dp(DesignTokens.MD), dp(10), dp(DesignTokens.MD), dp(10));
        statusBox.setLineSpacing(dp(2), 1.05f);
        statusBox.setBackground(boxBg(theme.inset, theme.glass ? theme.cardStroke : theme.sep, 16, 1));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(-1, -2);
        sLp.setMargins(0, dp(2), 0, dp(DesignTokens.XS));
        content.addView(statusBox, sLp);

        // 4 个实时指标小卡（含迷你趋势）
        int[] names = { R.string.diag_memory, R.string.diag_swap, R.string.diag_temperature, R.string.diag_net_latency };
        boolean trends = preferences(activity).getBoolean("trends", true);
        LinearLayout metricRow = row();
        for (int i = 0; i < 4; i++) {
            LinearLayout card = column();
            card.setPadding(dp(DesignTokens.SM), dp(DesignTokens.SM), dp(DesignTokens.SM), dp(DesignTokens.XS));
            card.setBackground(boxBg(theme.card, theme.cardStroke, 20, 1));
            card.addView(label(names[i], DesignTokens.SMALL_SP, theme.text2));
            metricValues[i] = label(R.string.diag_unavailable, DesignTokens.BODY_SP, theme.text);
            metricValues[i].setTypeface(Typeface.DEFAULT_BOLD);
            card.addView(metricValues[i]);
            charts[i] = new Sparkline(activity, i, activity.getString(R.string.diag_sparkline_empty), theme.accent, theme.text2);
            if (trends) card.addView(charts[i], new LinearLayout.LayoutParams(-1, dp(56)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(dp(3), dp(2), dp(3), dp(2));
            metricRow.addView(card, lp);
        }
        content.addView(metricRow);

        // 快捷操作：只放最常用的体检 / 清理 / 导出；其余细分能力在各二级入口里独立成页
        LinearLayout secQuick = sectionCard(R.string.diag_overview_quick_title);
        cardRow(secQuick,
                button(R.string.diag_checkup, v -> runRemote("panel_do_checkup", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); })),
                button(R.string.diag_clean_a, v -> confirm(activity.getString(R.string.diag_clean_a), cleanConfirmText(false), activity.getString(R.string.diag_confirm),
                        () -> runRemote("panel_clean_a", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); refreshCleanLabels(obj); }))));
        cardRow(secQuick,
                button(R.string.diag_clean_ab, v -> confirm(activity.getString(R.string.diag_clean_ab), cleanConfirmText(true), activity.getString(R.string.diag_confirm),
                        () -> runRemote("panel_clean_ab", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); refreshCleanLabels(obj); }))),
                button(R.string.diag_stage_c, v -> confirm(activity.getString(R.string.diag_stage_c), activity.getString(R.string.diag_ff_high_risk_confirm, activity.getString(R.string.diag_stage_c)),
                        activity.getString(R.string.diag_confirm), () -> runRemote("panel_do_stage_c", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); refreshCleanLabels(obj); }))));
        cardRow(secQuick,
                button(R.string.diag_export_private, v -> activity.exportDiagnosticsToPrivate()),
                button(R.string.diag_export_saf, v -> export()));
        cardRow(secQuick,
                button(R.string.diag_selftest, v -> runRemote("panel_do_selftest", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); })),
                button(R.string.diag_open_emergency, v -> confirmEmergency()));
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(-1, -2);
        qlp.setMargins(0, dp(DesignTokens.XS), 0, dp(DesignTokens.SM));
        content.addView(secQuick, qlp);

        // 状态摘要：把安全门/看门狗/最近清理/趋势合并进一张紧凑卡片，简约但不空
        LinearLayout secStatus = sectionCard(R.string.diag_overview_status_title);
        LinearLayout statRow = row();
        statRow.setGravity(Gravity.TOP);
        LinearLayout c1 = column();
        c1.addView(label(R.string.diag_overview_gate_title, DesignTokens.SMALL_SP, theme.text2));
        gateSummaryBox = label(R.string.diag_unavailable, DesignTokens.BODY_SP, theme.text);
        gateSummaryBox.setTypeface(Typeface.DEFAULT_BOLD);
        c1.addView(gateSummaryBox);
        LinearLayout c2 = column();
        c2.addView(label(R.string.diag_overview_watch_title, DesignTokens.SMALL_SP, theme.text2));
        watchSummaryBox = label(R.string.diag_unavailable, DesignTokens.BODY_SP, theme.text);
        watchSummaryBox.setTypeface(Typeface.DEFAULT_BOLD);
        c2.addView(watchSummaryBox);
        LinearLayout.LayoutParams clp1 = new LinearLayout.LayoutParams(0, -2, 1);
        clp1.setMargins(0, 0, dp(5), 0);
        LinearLayout.LayoutParams clp2 = new LinearLayout.LayoutParams(0, -2, 1);
        clp2.setMargins(dp(5), 0, 0, 0);
        statRow.addView(c1, clp1);
        statRow.addView(c2, clp2);
        secStatus.addView(statRow);
        lastCleanBox = label(R.string.diag_empty, DesignTokens.SMALL_SP, theme.text);
        lastCleanBox.setPadding(dp(8), dp(4), dp(8), dp(4));
        lastCleanBox.setLineSpacing(dp(2), 1.04f);
        secStatus.addView(lastCleanBox);
        trendBox = label("", DesignTokens.SMALL_SP, theme.text2);
        trendBox.setPadding(dp(8), dp(4), dp(8), dp(4));
        trendBox.setLineSpacing(dp(2), 1.04f);
        secStatus.addView(trendBox);
        LinearLayout.LayoutParams slp2 = new LinearLayout.LayoutParams(-1, -2);
        slp2.setMargins(0, 0, 0, dp(DesignTokens.SM));
        content.addView(secStatus, slp2);

        updateMetrics();
        requestStatusRefresh(json -> refreshCleanLabels(json));
        refreshCleanLabels(null);
    }

    private GradientDrawable boxBg(int fill, int stroke, int radiusDp, int strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(dp(strokeDp), stroke);
        return d;
    }

    private LinearLayout sectionCard(int titleRes) {
        LinearLayout card = column();
        card.setPadding(dp(14), dp(10), dp(14), dp(10));
        card.setBackground(boxBg(theme.card, theme.cardStroke, 22, 1));
        LinearLayout head = row();
        View bar = new View(activity);
        bar.setBackground(round(theme.accent, 3));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(4), dp(15));
        blp.setMargins(dp(2), dp(4), dp(DesignTokens.SM), dp(4));
        head.addView(bar, blp);
        TextView title = label(titleRes, 18, theme.text);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(DesignTokens.XS), dp(2), dp(DesignTokens.XS), dp(2));
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(head);
        View div = new View(activity);
        div.setBackgroundColor(theme.sep);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, dp(1));
        dlp.setMargins(dp(2), dp(6), dp(2), dp(8));
        card.addView(div, dlp);
        return card;
    }

    private void cardRow(LinearLayout card, View a, View b) {
        LinearLayout r = row();
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, -2, 1);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, -2, 1);
        lp1.setMargins(0, dp(4), dp(5), dp(4));
        lp2.setMargins(dp(5), dp(4), 0, dp(4));
        r.addView(a, lp1);
        r.addView(b, lp2);
        card.addView(r, new LinearLayout.LayoutParams(-1, -2));
    }

    /** 信息卡统一样式：圆角 18dp 白卡 + 舒适内边距，避免长文本贴边显得像旧控件。 */
    private void cardify(TextView v) {
        v.setPadding(dp(14), dp(10), dp(14), dp(10));
        v.setLineSpacing(dp(2), 1.06f);
        v.setBackground(boxBg(theme.card, theme.glass ? theme.cardStroke : theme.sep, 18, 1));
    }

    /** 内嵌信息条（能力探测 / 审计 / 熔断等原始文本块）：浅底圆角 inset，嵌在分区卡内部。 */
    private void insetify(TextView v) {
        v.setPadding(dp(12), dp(8), dp(12), dp(8));
        v.setLineSpacing(dp(2), 1.04f);
        v.setBackground(boxBg(theme.inset, theme.glass ? theme.cardStroke : theme.sep, 12, 1));
    }

    /** 统一空状态卡片：居中浅底提示（暂无记录 / 尚未扫描 / 未启用），不再是一行裸文本。 */
    private TextView emptyCard(int textRes) {
        TextView v = label(textRes, DesignTokens.SMALL_SP, theme.text2);
        v.setGravity(Gravity.CENTER);
        v.setPadding(dp(12), dp(16), dp(12), dp(16));
        v.setBackground(boxBg(theme.inset, theme.glass ? theme.cardStroke : theme.sep, 12, 1));
        return v;
    }

    private void inCard(LinearLayout card, View v, int topDp, int botDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(topDp), 0, dp(botDp));
        card.addView(v, lp);
    }

    private void addActionRowTo(LinearLayout parent, View a, View b) {
        LinearLayout r = row();
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, -2, 1);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, -2, 1);
        lp1.setMargins(0, dp(4), dp(5), dp(4)); lp2.setMargins(dp(5), dp(4), 0, dp(4));
        r.addView(a, lp1); r.addView(b, lp2);
        parent.addView(r);
    }

    private void cardPair(LinearLayout left, LinearLayout right) {
        LinearLayout r = row();
        r.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, -2, 1);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, -2, 1);
        lp1.setMargins(0, dp(DesignTokens.XS), dp(5), dp(DesignTokens.XS));
        lp2.setMargins(dp(5), dp(DesignTokens.XS), 0, dp(DesignTokens.XS));
        r.addView(left, lp1);
        r.addView(right, lp2);
        content.addView(r);
    }

    private void addActionRow(View a, View b) {
        addActionRowTo(content, a, b);
    }

    private void confirmEmergency() {
        confirm(activity.getString(R.string.diag_open_emergency),
                activity.getString(R.string.diag_emergency_confirm_msg),
                activity.getString(R.string.diag_confirm), () -> runRemote("panel_do_emergency", "action.json", obj -> {
                    showActionToast(obj); requestStatusRefresh(null);
                }));
    }

    private void confirmExitReadOnly() {
        confirm(activity.getString(R.string.diag_exit_read_only),
                activity.getString(R.string.diag_exit_ro_confirm_msg),
                activity.getString(R.string.diag_confirm), () -> runRemote("panel_do_exit_ro", "action.json", obj -> {
                    showActionToast(obj); requestStatusRefresh(null);
                }));
    }

    // ---------------- QUICK (Remote shortcuts & clean honesty) ----------------
    private void renderQuick() {
        content.addView(label(R.string.diag_quick_intro, DesignTokens.SMALL_SP, theme.text2));
        if (!FeatureFlags.get(activity, FeatureFlags.REMOTE_SHORTCUTS)) {
            content.addView(label(R.string.diag_quick_flags_off, DesignTokens.BODY_SP, theme.orange));
        }
        LinearLayout secAct = sectionCard(R.string.diag_overview_quick_title);
        cardRow(secAct, button(R.string.diag_checkup, v -> runRemote("panel_do_checkup", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); })),
                button(R.string.diag_clean_a, v -> confirm(activity.getString(R.string.diag_clean_a), cleanConfirmText(false), activity.getString(R.string.diag_confirm),
                        () -> runRemote("panel_clean_a", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); refreshCleanLabels(obj); }))));
        cardRow(secAct, button(R.string.diag_clean_ab, v -> confirm(activity.getString(R.string.diag_clean_ab), cleanConfirmText(true), activity.getString(R.string.diag_confirm),
                        () -> runRemote("panel_clean_ab", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); refreshCleanLabels(obj); }))),
                button(R.string.diag_stage_c, v -> confirm(activity.getString(R.string.diag_stage_c), activity.getString(R.string.diag_ff_high_risk_confirm, activity.getString(R.string.diag_stage_c)),
                        activity.getString(R.string.diag_confirm), () -> runRemote("panel_do_stage_c", "action.json", obj -> {
                            if (!FeatureFlags.get(activity, FeatureFlags.STAGE_C_TRIM)) toast(R.string.diag_quick_flags_off);
                            showActionToast(obj); requestStatusRefresh(null);
                        }))));
        cardRow(secAct, button(R.string.diag_selftest, v -> runRemote("panel_do_selftest", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); })),
                button(R.string.diag_export_private, v -> activity.exportDiagnosticsToPrivate()));
        cardRow(secAct, button(R.string.diag_open_emergency, v -> confirmEmergency()),
                button(R.string.diag_exit_read_only, v -> confirmExitReadOnly()));
        inCard(content, secAct, 4, 12);

        LinearLayout secRec = sectionCard(R.string.diag_sec_clean_records);
        lastCleanBox = label(R.string.diag_unavailable, DesignTokens.SMALL_SP, theme.text);
        insetify(lastCleanBox);
        inCard(secRec, lastCleanBox, 2, 6);
        inCard(content, secRec, 0, 12);

        LinearLayout secTrend = sectionCard(R.string.diag_sec_trend_records);
        trendBox = label("", DesignTokens.SMALL_SP, theme.text);
        insetify(trendBox);
        inCard(secTrend, trendBox, 2, 6);
        inCard(content, secTrend, 0, 12);

        content.addView(label(R.string.diag_honesty_explain, DesignTokens.SMALL_SP, theme.text2));
        requestStatusRefresh(json -> refreshCleanLabels(json));
    }

    private String cleanConfirmText(boolean deep) {
        return deep ? activity.getString(R.string.diag_clean_ab_confirm_msg)
                : activity.getString(R.string.diag_clean_a_confirm_msg);
    }

    private void refreshCleanLabels(JSONObject status) {
        if (status != null) lastStatus = status;
        JSONObject s = lastStatus;
        if (s == null) return;
        if (lastCleanBox != null) {
            JSONObject lc = s.optJSONObject("lastClean");
            if (lc == null) lastCleanBox.setText(R.string.diag_empty);
            else lastCleanBox.setText(activity.getString(R.string.diag_last_clean_fmt,
                    lc.optString("stage"), lc.optInt("targets"), lc.optInt("cleanedPackages"),
                    lc.optInt("failedCommands"), lc.optInt("expectedReleaseMiB"), lc.optInt("freedPssMiB"),
                    lc.optInt("availDeltaMiB"), lc.optString("honestyCode")));
        }
        if (trendBox != null) {
            JSONObject t24 = s.optJSONObject("trend24h"), t7 = s.optJSONObject("trend7d");
            String a = t24 == null ? "" : trendLine(t24);
            String b = t7 == null ? "" : trendLine(t7);
            trendBox.setText(activity.getString(R.string.diag_two_lines, activity.getString(R.string.diag_trend_24h_fmt, a), activity.getString(R.string.diag_trend_7d_fmt, b)));
        }
    }

    private String trendLine(JSONObject t) {
        return activity.getString(R.string.diag_trend_json_fmt, t.optInt("runs"), t.optInt("avgExpectedMiB"),
                t.optInt("avgFreedPssMiB"), t.optInt("avgAvailDeltaMiB"), t.optInt("runsBelowExpectedOrLimited"),
                t.optInt("failedCommands"));
    }

    // ---------------- PATHS (ADB / Root / L1-L3 / Audit) ----------------
    private void renderPaths() {
        // 当前状态
        statusBox = label("", DesignTokens.BODY_SP, theme.text);
        cardify(statusBox);
        content.addView(statusBox, new LinearLayout.LayoutParams(-1, -2));

        // 双路径开关
        LinearLayout secSw = sectionCard(R.string.diag_sec_paths_switch);
        rootMasterBtn = buttonText(onOffText(R.string.diag_root_master, FeatureFlags.get(activity, FeatureFlags.ROOT_ENABLED)), null);
        rootMasterBtn.setTag("root_master_btn");
        rootMasterBtn.setOnClickListener(v -> {
            boolean cur = FeatureFlags.get(activity, FeatureFlags.ROOT_ENABLED);
            if (!cur) {
                confirm(activity.getString(R.string.diag_root_master), activity.getString(R.string.diag_root_confirm_msg),
                        activity.getString(R.string.diag_confirm), () -> runRemote("panel_root_on", "status.json",
                                obj -> requestStatusRefresh(json -> feedback(activity.getString(R.string.diag_applied_fmt,
                                        activity.getString(R.string.diag_root_master), yesNo(true))))));
            } else {
                // Turning Root OFF takes effect immediately and cancels active Root processes.
                FeatureFlags.set(activity, FeatureFlags.ROOT_ENABLED, false);
                activity.sendCommandFromPanel("sync_backend");
                runRemote("panel_root_off", "status.json",
                        obj -> requestStatusRefresh(json -> feedback(activity.getString(R.string.diag_applied_fmt,
                                activity.getString(R.string.diag_root_master), yesNo(false))))); 
            }
        });
        inCard(secSw, rootMasterBtn, 2, 4);
        rootFallbackBtn = buttonText(onOffText(R.string.diag_root_fallback, FeatureFlags.get(activity, FeatureFlags.ROOT_FALLBACK)), v -> {
            boolean on = !FeatureFlags.get(activity, FeatureFlags.ROOT_FALLBACK);
            FeatureFlags.set(activity, FeatureFlags.ROOT_FALLBACK, on);
            activity.sendCommandFromPanel("sync_backend");
            requestStatusRefresh(json -> feedback(activity.getString(R.string.diag_applied_fmt,
                    activity.getString(R.string.diag_root_fallback), yesNo(on))));
        });
        inCard(secSw, rootFallbackBtn, 2, 4);
        readOnlyBtn = buttonText(onOffText(R.string.diag_read_only_sw, FeatureFlags.get(activity, FeatureFlags.READ_ONLY_KEY)), v -> {
            boolean on = !FeatureFlags.get(activity, FeatureFlags.READ_ONLY_KEY);
            String cmd = on ? "panel_readonly_on" : "panel_readonly_off";
            Runnable done = () -> requestStatusRefresh(json -> feedback(activity.getString(R.string.diag_applied_fmt,
                    activity.getString(R.string.diag_read_only_sw), yesNo(on))));
            if (on) confirm(activity.getString(R.string.diag_read_only_sw), activity.getString(R.string.diag_confirm_generic),
                    activity.getString(R.string.diag_confirm), () -> runRemote(cmd, "status.json", obj -> done.run()));
            else runRemote(cmd, "status.json", obj -> done.run());
        });
        inCard(secSw, readOnlyBtn, 2, 4);
        TextView safeNote = label(R.string.diag_root_off_safe, DesignTokens.SMALL_SP, theme.text2);
        safeNote.setPadding(dp(4), dp(4), dp(4), dp(4));
        inCard(secSw, safeNote, 2, 2);
        cardRow(secSw, button(R.string.diag_exit_read_only, v -> confirmExitReadOnly()),
                button(R.string.diag_clear_fallback, v -> runRemote("panel_clear_fallback", "status.json", obj -> requestStatusRefresh(null))));
        inCard(content, secSw, 0, 12);

        // 能力探测（L1/L2/L3 能力位）
        LinearLayout secCaps = sectionCard(R.string.diag_sec_caps);
        capsBox = label("", DesignTokens.SMALL_SP, theme.text2);
        insetify(capsBox);
        inCard(secCaps, capsBox, 2, 4);
        inCard(content, secCaps, 0, 12);

        // 模拟与熔断
        LinearLayout secSim = sectionCard(R.string.diag_sec_paths_sim);
        TextView simNote = label(R.string.diag_sim_section, DesignTokens.SMALL_SP, theme.orange);
        simNote.setPadding(dp(4), dp(2), dp(4), dp(2));
        inCard(secSim, simNote, 0, 2);
        addActionRowTo(secSim,
                button(R.string.diag_sim_l2, v -> runRemote("panel_do_sim_l2", "status.json", obj -> requestStatusRefresh(this::renderPathsStatus))),
                button(R.string.diag_l2_policy_probe, v -> runRemote("panel_l2_probe", "action.json", obj -> showActionDialog(obj))));
        addActionRowTo(secSim,
                button(R.string.diag_sim_l3, v -> runRemote("panel_do_sim_l3", "status.json", obj -> requestStatusRefresh(this::renderPathsStatus))),
                button(R.string.diag_sim_recover, v -> runRemote("panel_do_sim_clear", "status.json", obj -> requestStatusRefresh(this::renderPathsStatus))));
        circuitBox = label("", DesignTokens.SMALL_SP, theme.text);
        insetify(circuitBox);
        inCard(secSim, circuitBox, 6, 4);
        watchBox = label("", DesignTokens.SMALL_SP, theme.text);
        insetify(watchBox);
        inCard(secSim, watchBox, 4, 4);
        inCard(content, secSim, 0, 12);

        // 审计记录
        LinearLayout secAudit = sectionCard(R.string.diag_sec_audit);
        auditBox = label("", DesignTokens.SMALL_SP, theme.text2);
        insetify(auditBox);
        inCard(secAudit, auditBox, 2, 4);
        inCard(content, secAudit, 0, 12);

        requestStatusRefresh(json -> renderPathsStatus(json));
    }

    private String onOffText(int title, boolean on) {
        return onOffText(activity.getString(title), on);
    }

    private String onOffText(String title, boolean on) {
        return activity.getString(R.string.diag_on_off_fmt, title, yesNo(on));
    }

    private void renderPathsStatus(JSONObject s) {
        lastStatus = s;
        if (rootMasterBtn != null) rootMasterBtn.setText(onOffText(R.string.diag_root_master, s.optBoolean("rootEnabled")));
        if (rootFallbackBtn != null) rootFallbackBtn.setText(onOffText(R.string.diag_root_fallback, s.optBoolean("rootFallback")));
        if (readOnlyBtn != null) readOnlyBtn.setText(onOffText(R.string.diag_read_only_sw, s.optBoolean("readOnly")));
        if (statusBox != null) {
            String banner = s.optString("fallbackBanner", "");
            StringBuilder sb = new StringBuilder();
            sb.append(activity.getString(R.string.diag_adb_level_fmt, s.optString("level"),
                    yesNo(s.optBoolean("readOnly")), yesNo(s.optBoolean("rootEnabled"))));
            if (!banner.isEmpty()) sb.append('\n').append(activity.getString(R.string.diag_fallback_banner_fmt, banner));
            if (s.optInt("simulatedL3Sec") > 0) sb.append('\n').append(activity.getString(R.string.diag_sim_active_fmt, s.optInt("simulatedL3Sec")));
            if (s.optBoolean("readOnly")) sb.append('\n').append(activity.getString(R.string.diag_read_only_on_hint));
            statusBox.setText(sb.toString());
            statusBox.setTextColor(s.optBoolean("readOnly") || s.optString("level").startsWith("L3") ? theme.orange : theme.green);
        }
        if (capsBox != null) {
            capsBox.setText(activity.getString(R.string.diag_level_caps_fmt, s.optString("level"), s.optInt("uid"),
                    yesNo(s.optBoolean("am")), yesNo(s.optBoolean("pm")), yesNo(s.optBoolean("dumpsys")),
                    yesNo(s.optBoolean("ping")), yesNo(s.optBoolean("logcat")), yesNo(s.optBoolean("settings")),
                    s.optString("detail") + " | " + activity.getString(R.string.diag_transport_fmt, s.optString("transport"))));
        }
        if (gateSummaryBox != null) {
            gateSummaryBox.setText(activity.getString(R.string.diag_gate_summary_fmt, s.optInt("circuitOpen", 0), s.optInt("restorableCount", 0)));
        }
        if (watchSummaryBox != null) {
            watchSummaryBox.setText(activity.getString(R.string.diag_watch_summary_fmt, s.optLong("heartbeatAgeSec", -1L),
                    s.optInt("watchdogRestarts1h", 0), yesNo(s.optBoolean("watchdogAuto"))));
        }
        if (circuitBox != null) {
            StringBuilder cb = new StringBuilder(activity.getString(R.string.diag_circuit_fmt, s.optInt("circuitOpen")));
            JSONArray ci = s.optJSONArray("circuitItems");
            if (ci != null) for (int i = 0; i < ci.length(); i++) cb.append('\n').append(ci.optString(i));
            circuitBox.setText(cb.toString());
        }
        if (watchBox != null) {
            watchBox.setText(activity.getString(R.string.diag_watchdog_fmt, s.optLong("heartbeatAgeSec", -1L),
                    s.optInt("watchdogRestarts1h"), yesNo(s.optBoolean("watchdogAuto"))));
        }
        if (auditBox != null) {
            JSONArray a = s.optJSONArray("audit");
            StringBuilder ab = new StringBuilder();
            if (a != null) {
                for (int i = a.length() - 1; i >= 0 && i >= a.length() - 20; i--) {
                    JSONObject e = a.optJSONObject(i);
                    if (e == null) continue;
                    if (ab.length() > 0) ab.append('\n');
                    ab.append(activity.getString(R.string.diag_audit_row_fmt, e.optString("capability"),
                            e.optString("errorClass"), e.optInt("exitCode"), e.optString("cmd"), e.optString("backend")));
                }
            }
            auditBox.setText(ab.length() == 0 ? activity.getString(R.string.diag_empty_audit) : ab.toString());
        }
    }

    private void postFocusByTag(String tag) {
        View v = root != null ? root.findViewWithTag(tag) : null;
        if (v != null) v.requestFocus();
    }

    private String yesNo(boolean v) { return activity.getString(v ? R.string.diag_on : R.string.diag_off); }

    // ---------------- DEBLOAT ----------------
    private void renderDebloat() {
        content.addView(label(R.string.diag_debloat_intro, DesignTokens.SMALL_SP, theme.text2));
        LinearLayout sec = sectionCard(R.string.diag_sec_debloat);
        inCard(sec, buttonText(onOffText(R.string.diag_tab_debloat, FeatureFlags.get(activity, FeatureFlags.DEBLOAT_REVIEW)), v -> {
            boolean on = !FeatureFlags.get(activity, FeatureFlags.DEBLOAT_REVIEW);
            if (on) confirm(activity.getString(R.string.diag_ff_group_govern),
                    activity.getString(R.string.diag_ff_high_risk_confirm, activity.getString(R.string.diag_tab_debloat)),
                    activity.getString(R.string.diag_on), () -> {
                        FeatureFlags.set(activity, FeatureFlags.DEBLOAT_REVIEW, true);
                        activity.sendCommandFromPanel("sync_backend");
                        runRemote("panel_debloat_scan", "debloat.json", obj -> renderPage());
                    });
            else {
                FeatureFlags.set(activity, FeatureFlags.DEBLOAT_REVIEW, false);
                activity.sendCommandFromPanel("sync_backend");
                runRemote("panel_debloat_scan", "debloat.json", obj -> renderPage());
            }
        }), 2, 4);
        addActionRowTo(sec, button(R.string.diag_debloat_scan, v -> runRemote("panel_debloat_scan", "debloat.json", obj -> renderDebloatResults(obj))),
                button(R.string.diag_gate_selfcheck, v -> runRemote("panel_debloat_gates", "gates.json", obj -> renderGateResults(obj))));
        addActionRowTo(sec, button(R.string.diag_debloat_deny, v -> showDenyEditor()),
                button(R.string.diag_debloat_restore_all, v -> confirm(activity.getString(R.string.diag_debloat_restore_all),
                        activity.getString(R.string.diag_restore_all_confirm_msg),
                        activity.getString(R.string.diag_confirm), () -> runRemote("panel_debloat_restore_all", "action.json", obj -> {
                            showActionDialog(obj); runRemote("panel_debloat_scan", "debloat.json", d -> renderDebloatResults(d));
                        }))));
        debloatSummary = label(R.string.diag_debloat_flag_off_hint, DesignTokens.SMALL_SP, theme.orange);
        insetify(debloatSummary);
        inCard(sec, debloatSummary, 4, 4);
        gateBox = label("", DesignTokens.SMALL_SP, theme.text);
        insetify(gateBox);
        gateBox.setVisibility(View.GONE);
        inCard(sec, gateBox, 2, 4);
        debloatExtra = column();
        inCard(sec, debloatExtra, 2, 2);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(0, dp(4), 0, dp(8));
        content.addView(sec, slp);
        runRemote("panel_debloat_scan", "debloat.json", obj -> renderDebloatResults(obj));
    }

    private void renderGateResults(JSONObject obj) {
        gateBox.setVisibility(View.VISIBLE);
        StringBuilder sb = new StringBuilder();
        JSONArray arr = obj.optJSONArray("items");
        if (arr != null) for (int i = 0; i < arr.length(); i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it == null) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(activity.getString(R.string.diag_gate_row_fmt, it.optString("pkg"),
                    activity.getString(it.optBoolean("allowed") ? R.string.diag_gate_pass : R.string.diag_gate_block), it.optString("code")));
        }
        gateBox.setText(sb.toString());
    }

    private void renderDebloatResults(JSONObject obj) {
        if (closed || debloatSummary == null) return;
        boolean enabledFlag = obj.optBoolean("enabled");
        String flagHint = enabledFlag ? "" : "\n" + activity.getString(R.string.diag_debloat_flag_off_hint);
        String sumLine = activity.getString(R.string.diag_scan_summary_fmt, obj.optJSONArray("items") != null ? obj.optJSONArray("items").length() : 0,
                obj.optInt("passCount"), obj.optInt("blockedCount"), obj.optInt("restorableCount"));
        debloatSummary.setText(activity.getString(R.string.diag_debloat_summary_full, sumLine, flagHint,
                activity.getString(R.string.diag_debloat_deny), obj.optString("customDeny", "")));
        debloatExtra.removeAllViews();
        JSONArray snaps = obj.optJSONArray("snapshots");
        if (snaps != null) {
            for (int i = 0; i < Math.min(12, snaps.length()); i++) {
                JSONObject s = snaps.optJSONObject(i);
                if (s == null) continue;
                final String id = s.optString("id");
                Button rb = buttonText(activity.getString(R.string.diag_debloat_restore_one_fmt,
                        s.optString("kind") + ":" + s.optString("target")), v -> runRemote("panel_debloat_restore_snap:" + id, "action.json", o -> {
                    showActionToast(o); runRemote("panel_debloat_scan", "debloat.json", this::renderDebloatResults);
                }));
                rb.setTag("snap_" + id);
                debloatExtra.addView(rb);
            }
        }
        JSONArray items = obj.optJSONArray("items");
        List<DebItem> list = new ArrayList<>();
        if (items != null) {
            for (int i = 0; i < items.length(); i++) {
                JSONObject j = items.optJSONObject(i);
                if (j != null) list.add(new DebItem(j));
            }
        }
        if (list.isEmpty()) {
            inCard(debloatExtra, emptyCard(R.string.diag_empty_debloat), 4, 4);
            return;
        }
        ListView lv = buildRowList(list.size(), new RowBinder() {
            @Override public String bind(int position) {
                DebItem d = list.get(position);
                String state = activity.getString(d.enabled ? R.string.diag_state_enabled : R.string.diag_state_disabled)
                        + " · " + (d.gateOk ? activity.getString(R.string.diag_gate_pass) : d.gate);
                String last = d.lastUsed > 0 ? DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(d.lastUsed))
                        : activity.getString(R.string.diag_never_used);
                return activity.getString(R.string.diag_item_state_fmt, d.label, d.pkg, state, last);
            }
        }, position -> showDebItemDetail(list.get(position), enabledFlag));
        debloatExtra.addView(lv, new LinearLayout.LayoutParams(-1, dp(320)));
    }

    private static final class DebItem {
        final String pkg, label, gate; final boolean ok, enabled, gateOk; final long lastUsed;
        DebItem(JSONObject j) {
            pkg = j.optString("pkg"); label = j.optString("label"); gate = j.optString("gate");
            ok = j.optBoolean("ok"); enabled = j.optBoolean("enabled"); gateOk = ok; lastUsed = j.optLong("lastUsed");
        }
    }

    private void showDebItemDetail(DebItem d, boolean flagOn) {
        final String state = activity.getString(R.string.diag_item_state_fmt, d.label, d.pkg,
                d.gateOk ? activity.getString(R.string.diag_gate_pass) : activity.getString(R.string.diag_gate_block) + ":" + d.gate,
                d.lastUsed > 0 ? String.valueOf(d.lastUsed) : activity.getString(R.string.diag_never_used));
        boolean canDisable = d.enabled && d.gateOk && flagOn;
        IosDialog.show(activity, d.label, state, null,
                canDisable ? activity.getString(R.string.diag_debloat_disable_entry) : null,
                activity.getString(R.string.diag_cancel),
                canDisable ? () -> confirm(d.pkg,
                        activity.getString(R.string.diag_debloat_confirm_msg, d.pkg),
                        activity.getString(R.string.diag_confirm), () -> runRemote("panel_debloat_disable:" + d.pkg, "action.json", o -> {
                            showActionDialog(o); runRemote("panel_debloat_scan", "debloat.json", this::renderDebloatResults);
                        })) : null,
                null);
    }

    private void showDenyEditor() {
        final EditText et = new EditText(activity);
        et.setSingleLine(false); et.setMinLines(2);
        inputBox(et);
        et.setHint(R.string.diag_debloat_deny_hint);
        runRemote("panel_debloat_scan", "debloat.json", obj -> main.post(() -> {
            et.setText(obj.optString("customDeny", "")); et.setSelection(et.getText().length());
        }));
        IosDialog.show(activity, activity.getString(R.string.diag_debloat_deny),
                activity.getString(R.string.diag_debloat_deny_hint), et,
                activity.getString(R.string.diag_confirm), activity.getString(R.string.diag_cancel),
                () -> {
                    String b64 = android.util.Base64.encodeToString(et.getText().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
                    runRemote("panel_debloat_deny:" + b64, "action.json", o -> {
                        toast(R.string.diag_debloat_deny_saved); runRemote("panel_debloat_scan", "debloat.json", this::renderDebloatResults);
                    });
                }, null, et);
    }

    // ---------------- PROFILE & STORAGE ----------------
    private void renderProfile() {
        content.addView(label(R.string.diag_profile_intro, DesignTokens.SMALL_SP, theme.text2));
        LinearLayout secProf = sectionCard(R.string.diag_sec_profile);
        inCard(secProf, button(R.string.diag_profile_scan, v -> {
            if (!FeatureFlags.get(activity, FeatureFlags.APP_PROFILES)) {
                confirm(activity.getString(R.string.diag_tab_profile),
                        activity.getString(R.string.diag_ff_high_risk_confirm, activity.getString(R.string.diag_profile_scan)),
                        activity.getString(R.string.diag_on), () -> {
                            FeatureFlags.set(activity, FeatureFlags.APP_PROFILES, true);
                            activity.sendCommandFromPanel("sync_backend");
                            runRemote("panel_profiles", "profiles.json", obj -> renderProfileResults(obj, null));
                        });
            } else runRemote("panel_profiles", "profiles.json", obj -> renderProfileResults(obj, null));
        }), 2, 4);
        profilesArea = column();
        inCard(secProf, profilesArea, 2, 2);
        TextView idleP = label(R.string.diag_scan_idle, DesignTokens.SMALL_SP, theme.text2);
        insetify(idleP);
        inCard(profilesArea, idleP, 4, 4);
        inCard(content, secProf, 4, 12);

        LinearLayout secSt = sectionCard(R.string.diag_sec_storage);
        inCard(secSt, button(R.string.diag_storage_scan, v -> {
            if (!FeatureFlags.get(activity, FeatureFlags.STORAGE_SCAN)) {
                FeatureFlags.set(activity, FeatureFlags.STORAGE_SCAN, true);
                activity.sendCommandFromPanel("sync_backend");
            }
            runRemote("panel_storage", "storage.json", obj -> renderProfileResults(null, obj));
        }), 2, 4);
        storageArea = column();
        inCard(secSt, storageArea, 2, 2);
        TextView idleS = label(R.string.diag_scan_idle, DesignTokens.SMALL_SP, theme.text2);
        insetify(idleS);
        inCard(storageArea, idleS, 4, 4);
        inCard(content, secSt, 0, 12);
    }

    private void renderProfileResults(JSONObject prof, JSONObject st) {
        if (prof != null && profilesArea != null) {
            profilesArea.removeAllViews();
            final JSONArray arr = prof.optJSONArray("items");
            final int n = arr == null ? 0 : arr.length();
            if (!prof.optBoolean("enabled") || n == 0) {
                inCard(profilesArea, emptyCard(prof.optString("note", "").equals("feature_flag_off")
                        ? R.string.diag_quick_flags_off : R.string.diag_empty_profiles), 4, 4);
            } else {
                ListView lv = buildRowList(n, position -> {
                    JSONObject p = arr.optJSONObject(position);
                    JSONArray tags = p.optJSONArray("tags");
                    StringBuilder tb = new StringBuilder();
                    if (tags != null) for (int k = 0; k < tags.length(); k++) { if (tb.length() > 0) tb.append(','); tb.append(tags.optString(k)); }
                    return activity.getString(R.string.diag_profile_row_fmt, p.optString("label"), tb.toString(),
                            p.optString("action"), p.optInt("procs"), p.optInt("fgSvc"), p.optInt("cacheMiB"));
                }, position -> {
                    JSONObject p = arr.optJSONObject(position);
                    final String pkg = p.optString("pkg");
                    String msg = activity.getString(R.string.diag_profile_row_fmt, pkg, p.optString("tags"),
                            p.optString("action"), p.optInt("procs"), p.optInt("fgSvc"), p.optInt("cacheMiB"));
                    boolean canLimit = FeatureFlags.get(activity, FeatureFlags.BG_LIMIT_ADVICE);
                    IosDialog.show(activity, p.optString("label"), msg, null,
                            canLimit ? activity.getString(R.string.diag_bg_limit_action) : null,
                            activity.getString(R.string.diag_cancel),
                            canLimit ? () -> confirm(activity.getString(R.string.diag_bg_limit_action),
                                    activity.getString(R.string.diag_bg_limit_confirm, pkg), activity.getString(R.string.diag_confirm),
                                    () -> runRemote("panel_bg_limit:" + pkg, "action.json", o -> showActionDialog(o))) : null,
                            null);
                });
                profilesArea.addView(lv, new LinearLayout.LayoutParams(-1, dp(300)));
            }
        }
        if (st != null && storageArea != null) {
            storageArea.removeAllViews();
            TextView sum = label(activity.getString(R.string.diag_storage_summary_fmt,
                    st.optLong("freeMiB"), st.optLong("totalMiB"), st.optLong("cacheSumMiB"),
                    st.optInt("residueCount"), st.optInt("denied")), DesignTokens.SMALL_SP, theme.text);
            insetify(sum);
            inCard(storageArea, sum, 4, 6);
            final JSONArray arr = st.optJSONArray("items");
            final int n = arr == null ? 0 : arr.length();
            if (n == 0) {
                inCard(storageArea, emptyCard(R.string.diag_empty_storage), 4, 4);
            } else {
                ListView lv = buildRowList(n, position -> {
                    JSONObject it = arr.optJSONObject(position);
                    return activity.getString(R.string.diag_storage_row_fmt, it.optString("label"),
                            it.optLong("cacheMiB"), it.optLong("dataMiB"), it.optLong("apkMiB"));
                }, position -> { });
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-1, dp(260));
                llp.setMargins(0, 4, 0, 4);
                storageArea.addView(lv, llp);
            }
        }
    }

    // ---------------- HEALTH ----------------
    private void renderHealth() {
        content.addView(label(R.string.diag_health_intro, DesignTokens.SMALL_SP, theme.text2));

        LinearLayout secNet = sectionCard(R.string.diag_sec_network);
        netLabel = label(R.string.diag_unavailable, DesignTokens.BODY_SP, theme.text);
        insetify(netLabel);
        inCard(secNet, netLabel, 2, 4);
        dnsLabel = label(R.string.diag_unavailable, DesignTokens.BODY_SP, theme.text2);
        insetify(dnsLabel);
        inCard(secNet, dnsLabel, 2, 4);
        cardRow(secNet,
                button(R.string.diag_net_probe, v -> runRemote("panel_network", "network.json", obj -> renderNetwork(obj))),
                button(R.string.diag_dns_set_btn, v -> showDnsEditor()));
        inCard(content, secNet, 0, 12);

        LinearLayout secTherm = sectionCard(R.string.diag_sec_thermal);
        thermalLabel = label(R.string.diag_scan_idle, DesignTokens.SMALL_SP, theme.text);
        insetify(thermalLabel);
        inCard(secTherm, thermalLabel, 2, 4);
        inCard(secTherm, button(R.string.diag_thermal_btn, v -> runRemote("panel_thermal", "action.json", obj -> {
            String extra = obj.optString("extra", "");
            int patrol = 60;
            try { if (extra.startsWith("patrolSec=")) patrol = Integer.parseInt(extra.substring(9).trim()); } catch (Exception ignored) {}
            String tmsg = obj.optString("message", "").trim();
            if (tmsg.isEmpty()) tmsg = activity.getString(R.string.diag_unavailable);
            thermalLabel.setText(activity.getString(R.string.diag_two_lines, tmsg, activity.getString(R.string.diag_thermal_patrol_fmt, 0, patrol)));
            showActionToast(obj);
        })), 2, 4);
        inCard(content, secTherm, 0, 12);

        LinearLayout secLog = sectionCard(R.string.diag_sec_syslog);
        inCard(secLog, button(R.string.diag_syslog_btn, v -> runRemote("panel_syslogs", "syslogs.json", obj -> renderSyslogs(obj))), 2, 4);
        syslogLabel = label(R.string.diag_syslog_note, DesignTokens.SMALL_SP, theme.text2);
        insetify(syslogLabel);
        inCard(secLog, syslogLabel, 2, 4);
        sysLogsArea = column(); inCard(secLog, sysLogsArea, 2, 2);
        inCard(content, secLog, 0, 12);

        LinearLayout secAfr = sectionCard(R.string.diag_sec_afr);
        afrLabel = label(R.string.diag_scan_idle, DesignTokens.SMALL_SP, theme.text);
        insetify(afrLabel);
        inCard(secAfr, afrLabel, 2, 4);
        cardRow(secAfr,
                button(R.string.diag_afr_detect, v -> runRemote("panel_afr", "afr.json", obj -> renderAfr(obj))),
                button(R.string.diag_afr_set_entry, v -> showAfrChooser()));
        inCard(content, secAfr, 0, 12);
    }

    private void renderNetwork(JSONObject obj) {
        if (netLabel == null) return;
        JSONObject s = obj.optJSONObject("summary");
        if (s == null) { netLabel.setText(activity.getString(R.string.diag_unavailable_note, activity.getString(R.string.diag_unavailable), obj.optString("note"))); return; }
        double gw = num(s, "gatewayMs"), dns = num(s, "dnsMs"), jit = num(s, "jitterMs"), loss = num(s, "lossPct"), res = num(s, "dnsResolveMs");
        String verdictCode = s.optString("verdict");
        String vText;
        if ("4K_READY".equals(verdictCode)) vText = activity.getString(R.string.diag_net_verdict_4k);
        else if ("HD_1080".equals(verdictCode)) vText = activity.getString(R.string.diag_net_verdict_hd);
        else if ("OFFLINE".equals(verdictCode)) vText = activity.getString(R.string.diag_net_verdict_offline);
        else vText = activity.getString(R.string.diag_net_verdict_bad);
        netLabel.setText(activity.getString(R.string.diag_net_fmt, fmtNum(gw, 1), fmtNum(dns, 1), fmtNum(jit, 1),
                fmtNum(loss, 0), fmtNum(res, 0), vText + " (" + verdictCode + ")"));
        if (dnsLabel != null) dnsLabel.setText(activity.getString(R.string.diag_dns_label_fmt, obj.optString("privateDns")));
        // Feed the network sparkline on the overview page with real measured gateway latency.
        if (!Double.isNaN(gw)) {
            DiagnosticMetrics.Sample[] snap = history.snapshot();
            DiagnosticMetrics.Sample l = snap.length > 0 ? snap[snap.length - 1] : null;
            history.add(new DiagnosticMetrics.Sample(System.currentTimeMillis(),
                    l != null ? l.memoryMiB : Float.NaN, l != null ? l.swapMiB : Float.NaN,
                    l != null ? l.temperatureC : Float.NaN, l != null ? l.thermal : -1, (float) gw));
        }
    }

    private void showDnsEditor() {
        final EditText et = new EditText(activity);
        et.setSingleLine(true); inputBox(et);
        et.setHint(R.string.diag_dns_dialog_hint);
        et.setText(R.string.diag_dns_off_value); et.setSelection(et.getText().length());
        IosDialog.show(activity, activity.getString(R.string.diag_dns_set_btn),
                activity.getString(R.string.diag_dns_dialog_hint), et,
                activity.getString(R.string.diag_confirm), activity.getString(R.string.diag_cancel),
                () -> {
                    String v = et.getText().toString().trim();
                    confirm(activity.getString(R.string.diag_dns_set_btn), activity.getString(R.string.diag_dns_confirm_fmt, v),
                            activity.getString(R.string.diag_confirm), () -> {
                                String b64 = android.util.Base64.encodeToString(v.getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
                                runRemote("panel_dns_set:" + b64, "action.json", o -> { showActionDialog(o); runRemote("panel_network", "network.json", this::renderNetwork); });
                            });
                }, null, et);
    }

    private void renderSyslogs(JSONObject obj) {
        if (syslogLabel == null || sysLogsArea == null) return;
        syslogLabel.setText(activity.getString(R.string.diag_syslog_fmt, obj.optInt("fatal"), obj.optInt("anr"),
                obj.optInt("lmk"), obj.optInt("amKill"), obj.optInt("tvguardTag"), obj.optInt("afterClean")));
        sysLogsArea.removeAllViews();
        JSONArray lines = obj.optJSONArray("lines");
        final int n = lines == null ? 0 : lines.length();
        if (n == 0) {
            LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(-1, -2);
            ep.setMargins(0, dp(4), 0, dp(4));
            sysLogsArea.addView(emptyCard(R.string.diag_empty_syslog), ep);
            return;
        }
        final JSONArray finalLines = lines;
        ListView lv = buildRowList(n, position -> {
            JSONObject l = finalLines.optJSONObject(position);
            return activity.getString(R.string.diag_syslog_row_fmt,
                    l.optBoolean("within2m") ? activity.getString(R.string.diag_tag_after_clean) : "", l.optString("line"));
        }, position -> { });
        sysLogsArea.addView(lv, new LinearLayout.LayoutParams(-1, dp(260)));
    }

    private void renderAfr(JSONObject obj) {
        if (afrLabel == null) return;
        afrLabel.setText(activity.getString(R.string.diag_afr_fmt, fmtNum(num(obj, "screenFps"), 2),
                fmtNum(num(obj, "contentFps"), 2), obj.optString("afrMode"), obj.optString("verdict")));
    }

    private void showAfrChooser() {
        runRemote("panel_afr", "afr.json", info -> {
            String cur = info.optString("afrMode", "0");
            LinearLayout box = column();
            box.addView(label(R.string.diag_afr_choose, DesignTokens.SMALL_SP, theme.text2));
            final Dialog[] holder = new Dialog[1];
            final Button[] first = new Button[1];
            for (int m = 0; m <= 2; m++) {
                final int mode = m;
                Button b = buttonText(activity.getString(R.string.diag_afr_mode_btn_fmt, m), v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    confirm(activity.getString(R.string.diag_afr_set_entry),
                            activity.getString(R.string.diag_afr_set_confirm, mode, cur),
                            activity.getString(R.string.diag_confirm), () -> runRemote("panel_afr_set:" + mode, "action.json", o -> {
                                showActionDialog(o); runRemote("panel_afr", "afr.json", this::renderAfr);
                            }));
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.setMargins(0, dp(4), 0, dp(4));
                box.addView(b, lp);
                if (m == 0) first[0] = b;
            }
            holder[0] = IosDialog.show(activity, activity.getString(R.string.diag_afr_set_entry), null, box,
                    null, activity.getString(R.string.diag_cancel), null, null, first[0]);
        });
    }

    // ---------------- CRASHES / USAGE / INTRO (preserved & restyled) ----------------
    private void renderCrashes() {
        content.addView(label(R.string.diag_crash_vs_syslog, DesignTokens.SMALL_SP, theme.text2));
        LinearLayout sec = sectionCard(R.string.diag_sec_crash_records);
        TextView desc = label(R.string.diag_export_desc, DesignTokens.SMALL_SP, theme.text2);
        desc.setPadding(dp(4), dp(2), dp(4), dp(2));
        inCard(sec, desc, 0, 2);
        addActionRowTo(sec, button(R.string.diag_export_saf, v -> export()),
                button(R.string.diag_export_private, v -> activity.exportDiagnosticsToPrivate()));
        inCard(sec, button(R.string.diag_clear, v -> confirm(activity.getString(R.string.diag_clear),
                activity.getString(R.string.diag_clear_confirm), activity.getString(R.string.diag_confirm),
                () -> worker.execute(() -> {
                    boolean cleared = CrashJournal.clear(activity.getApplicationContext());
                    main.post(() -> {
                        if (closed) return;
                        feedback((cleared ? "✓ " : "✗ ") + activity.getString(cleared ? R.string.diag_clear_done : R.string.diag_action_error));
                        if (page == CRASHES) renderPage();
                    });
                }))), 2, 4);
        LinearLayout list = column();
        inCard(sec, list, 2, 2);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(0, dp(4), 0, dp(4));
        content.addView(sec, slp);
        worker.execute(() -> {
            List<File> files = CrashJournal.records(activity.getApplicationContext());
            if (!files.isEmpty()) CrashJournal.markSeen(activity.getApplicationContext(), files.get(files.size() - 1).getName());
            main.post(() -> {
                if (closed || page != CRASHES) return;
                if (files.isEmpty()) {
                    inCard(list, emptyCard(R.string.diag_empty_crashes), 4, 4);
                }
                for (int i = files.size() - 1; i >= 0; i--) {
                    final File f = files.get(i);
                    Button b = buttonText(activity.getString(R.string.diag_pair, activity.getString(R.string.diag_record),
                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(new Date(recordTime(f)))), v -> showRecord(f));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.setMargins(0, dp(3), 0, dp(3));
                    list.addView(b, lp);
                }
            });
        });
    }

    private long recordTime(File f) {
        try { return Long.parseLong(f.getName().substring(6, 19)); }
        catch (RuntimeException ignored) { return 0L; }
    }

    private void showRecord(File file) {
        worker.execute(() -> {
            try {
                String text = CrashJournal.read(file);
                main.post(() -> {
                    if (closed) return;
                    ScrollView scroller = new ScrollView(activity);
                    TextView body = label(text, DesignTokens.SMALL_SP, theme.text);
                    body.setTypeface(Typeface.MONOSPACE); body.setTextIsSelectable(true);
                    body.setPadding(dp(DesignTokens.MD), dp(DesignTokens.MD), dp(DesignTokens.MD), dp(DesignTokens.MD));
                    body.setBackground(boxBg(theme.inset, theme.glass ? theme.cardStroke : theme.sep, 12, 1));
                    scroller.addView(body);
                    IosDialog.show(activity, activity.getString(R.string.diag_crashes), null, scroller,
                            activity.getString(R.string.diag_copy_id), activity.getString(R.string.diag_close),
                            () -> {
                                String name = file.getName();
                                if (name.length() > 24) {
                                    ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                                    if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("TVGuard event", name.substring(20, name.length() - 4)));
                                    feedback("✓ " + activity.getString(R.string.diag_copied_id));
                                }
                            }, null);
                });
            } catch (Exception ignored) { main.post(() -> { if (!closed) feedback("✗ " + activity.getString(R.string.diag_action_error)); }); }
        });
    }

    private void renderUsage() {
        if (!preferences(activity).getBoolean("usage", false)) {
            LinearLayout sec = sectionCard(R.string.diag_sec_usage);
            inCard(sec, emptyCard(R.string.diag_usage_disabled), 2, 4);
            Button enable = button(R.string.diag_usage_enable, v -> {
                preferences(activity).edit().putBoolean("usage", true).apply();
                bannerMode = BANNER_INFO; bannerHoldUntil = 0L;
                feedback("✓ " + activity.getString(R.string.diag_op_done_fmt, activity.getString(R.string.diag_usage_enable)));
                renderPage();
                content.post(() -> postFocusByTag("nav_" + USAGE));
            });
            enable.setTag("usage_toggle");
            inCard(sec, enable, 2, 4);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
            slp.setMargins(0, dp(4), 0, dp(4));
            content.addView(sec, slp);
            return;
        }
        content.addView(label(R.string.diag_usage_loading, DesignTokens.BODY_SP, theme.text2));
        final int token = generation;
        worker.execute(() -> {
            AppUsageReader.Result result = AppUsageReader.read(activity.getApplicationContext());
            main.post(() -> {
                if (closed || page != USAGE || generation != token) return;
                content.removeAllViews();
                if (!result.available || result.items.isEmpty()) {
                    content.addView(emptyCard(result.available ? R.string.diag_empty_usage : R.string.diag_usage_unavailable));
                    Button off = button(R.string.diag_usage_disable, v -> {
                        preferences(activity).edit().putBoolean("usage", false).apply();
                        bannerMode = BANNER_INFO; bannerHoldUntil = 0L;
                        renderPage();
                        content.post(() -> postFocusByTag("usage_toggle"));
                    });
                    off.setTag("usage_toggle");
                    LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(-1, -2);
                    olp.setMargins(0, dp(8), 0, dp(2));
                    content.addView(off, olp);
                    off.post(off::requestFocus);
                    return;
                }
                content.addView(label(R.string.diag_usage_note, DesignTokens.SMALL_SP, theme.text2));
                ListView list = buildRowList(result.items.size(), position -> {
                    AppUsageReader.Item item = result.items.get(position);
                    String date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(item.lastUsed));
                    String detail = activity.getString(R.string.diag_usage_last, date, Math.max(0L, item.foregroundMs / 60000L));
                    boolean review = System.currentTimeMillis() - item.lastUsed >= 7 * AppUsageReader.DAY;
                    return activity.getString(review ? R.string.diag_usage_row_review : R.string.diag_usage_row,
                            review ? new Object[]{item.label, detail, activity.getString(R.string.diag_usage_review)} : new Object[]{item.label, detail});
                }, position -> { });
                content.addView(list, new LinearLayout.LayoutParams(-1, dp(420)));
                Button off = button(R.string.diag_usage_disable, v -> {
                    preferences(activity).edit().putBoolean("usage", false).apply();
                    bannerMode = BANNER_INFO; bannerHoldUntil = 0L;
                    feedback("✓ " + activity.getString(R.string.diag_op_done_fmt, activity.getString(R.string.diag_usage_disable)));
                    renderPage();
                    content.post(() -> postFocusByTag("usage_toggle"));
                });
                off.setTag("usage_toggle");
                LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(-1, -2);
                olp.setMargins(0, dp(8), 0, dp(2));
                content.addView(off, olp);
                list.requestFocus();
            });
        });
    }

    private void renderIntro() {
        int[] titles = { R.string.diag_intro_title1, R.string.diag_intro_title2, R.string.diag_intro_title3 };
        int[] bodies = { R.string.diag_intro_body1, R.string.diag_intro_body2, R.string.diag_intro_body3 };
        content.addView(label(activity.getString(R.string.diag_step, step), DesignTokens.SMALL_SP, theme.text2));
        content.addView(label(titles[step - 1], DesignTokens.TITLE_SP, theme.text));
        content.addView(label(bodies[step - 1], DesignTokens.BODY_SP, theme.text2));
        Button next = button(step == 3 ? R.string.diag_start : R.string.diag_next, v -> {
            if (step < 3) { step++; renderPage(); postFocusContentFirst(); } else go(OVERVIEW);
        });
        content.addView(next);
        next.post(next::requestFocus);
        content.addView(button(R.string.diag_skip, v -> dialog.dismiss()));
    }

    // ---------------- SETTINGS (grouped collapsible flags + local prefs + search) ----------------
    private void renderSettings() {
        EditText search = new EditText(activity);
        search.setSingleLine(true); search.setTextSize(DesignTokens.BODY_SP);
        search.setTextColor(theme.text); search.setHintTextColor(theme.text2);
        search.setHint(R.string.diag_search); search.setText(query); search.setSelection(search.getText().length());
        search.setPadding(dp(14), dp(10), dp(14), dp(10));
        search.setBackground(boxBg(theme.card, theme.sep, 14, 1));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(0, 0, 0, dp(DesignTokens.SM));
        content.addView(search, slp);
        groups = column(); content.addView(groups); renderGroups();
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                query = s.toString().trim().toLowerCase(Locale.ROOT); renderGroups();
            }
            @Override public void afterTextChanged(Editable e) {}
        });
    }

    private void renderGroups() {
        groups.removeAllViews();
        final java.util.Map<String, Boolean> flagStates = FeatureFlags.readAllFlags(activity);
        String[] groupKeys = {
                activity.getString(R.string.diag_ff_group_backend), activity.getString(R.string.diag_ff_group_clean),
                activity.getString(R.string.diag_ff_group_govern), activity.getString(R.string.diag_ff_group_health),
                activity.getString(R.string.diag_ff_group_ui)
        };
        boolean any = false;
        for (int g = 0; g < groupKeys.length; g++) {
            List<FeatureFlags.Flag> matched = new ArrayList<>();
            for (String k : flagsInGroup(g)) {
                FeatureFlags.Flag f = findFlag(k);
                if (f == null) continue;
                String hay = (f.zh + " " + f.en + " " + f.descZh + " " + f.descEn).toLowerCase(Locale.ROOT);
                if (query.isEmpty() || hay.contains(query)) matched.add(f);
            }
            if (matched.isEmpty()) continue;
            any = true;
            final String tag = "ffg_" + g;
            boolean expanded = !query.isEmpty() || !collapsed.contains(tag);
            Button header = buttonText(activity.getString(R.string.diag_on_off_fmt, groupKeys[g], activity.getString(expanded ? R.string.diag_on : R.string.diag_off)), null);
            header.setTag(tag);
            final int gg = g;
            header.setOnClickListener(v -> {
                if (collapsed.contains(tag)) collapsed.remove(tag); else collapsed.add(tag);
                renderGroups(); postFocusByTag(tag);
            });
            groups.addView(header);
            if (expanded) for (FeatureFlags.Flag f : matched) addFeatureFlagRow(f, Boolean.TRUE.equals(flagStates.get(f.key)));
        }
        boolean monitor = query.isEmpty() || activity.getString(R.string.diag_trends).toLowerCase(Locale.ROOT).contains(query)
                || activity.getString(R.string.diag_usage_flag).toLowerCase(Locale.ROOT).contains(query);
        boolean intro = query.isEmpty() || activity.getString(R.string.diag_intro_flag).toLowerCase(Locale.ROOT).contains(query);
        if (monitor || intro) {
            any = true;
            boolean expanded = !query.isEmpty() || monitorExpanded;
            Button group = buttonText(activity.getString(R.string.diag_on_off_fmt, activity.getString(R.string.diag_local_group),
                    activity.getString(expanded ? R.string.diag_on : R.string.diag_off)), v -> {
                monitorExpanded = !monitorExpanded; renderGroups(); postFocusByTag("monitorGroup");
            });
            group.setTag("monitorGroup"); groups.addView(group);
            if (expanded) {
                if (monitor) {
                    if (matchesText(R.string.diag_trends, R.string.diag_trends_desc)) addLocalFlag("trends", R.string.diag_trends, R.string.diag_trends_desc, true);
                    if (matchesText(R.string.diag_usage_flag, R.string.diag_usage_desc)) addLocalFlag("usage", R.string.diag_usage_flag, R.string.diag_usage_desc, false);
                }
                if (intro && matchesText(R.string.diag_intro_flag, R.string.diag_intro_flag_desc)) addLocalFlag("intro", R.string.diag_intro_flag, R.string.diag_intro_flag_desc, false);
            }
        }
        if (!any) groups.addView(label(R.string.diag_no_match, DesignTokens.BODY_SP, theme.text2));
    }

    private boolean matchesText(int title, int desc) {
        if (query.isEmpty()) return true;
        return (activity.getString(title) + " " + activity.getString(desc)).toLowerCase(Locale.ROOT).contains(query);
    }

    private void addLocalFlag(String key, int title, int desc, boolean def) {
        SharedPreferences prefs = preferences(activity);
        boolean on = prefs.getBoolean(key, def);
        Button b = buttonText(onOffText(title, on), v -> {
            prefs.edit().putBoolean(key, !prefs.getBoolean(key, def)).apply(); renderGroups(); postFocusByTag("local_" + key);
        });
        b.setTag("local_" + key);
        groups.addView(b);
        groups.addView(label(desc, DesignTokens.SMALL_SP, theme.text2));
    }

    private String[] flagsInGroup(int g) {
        switch (g) {
            case 0: return new String[]{FeatureFlags.ROOT_ENABLED, FeatureFlags.ROOT_FALLBACK};
            case 1: return new String[]{FeatureFlags.STAGE_C_TRIM, FeatureFlags.SCHED_MAINT, FeatureFlags.MAINT_DEEP, FeatureFlags.STANDBY_MAINT, FeatureFlags.WATCHDOG_RESTART};
            case 2: return new String[]{FeatureFlags.DEBLOAT_REVIEW, FeatureFlags.APP_PROFILES, FeatureFlags.BG_LIMIT_ADVICE, FeatureFlags.STORAGE_SCAN};
            case 3: return new String[]{FeatureFlags.NETWORK_HEALTH, FeatureFlags.THERMAL_FALLBACK, FeatureFlags.LOG_ATTRIBUTION, FeatureFlags.AFR_ASSIST};
            default: return new String[]{FeatureFlags.REMOTE_SHORTCUTS, FeatureFlags.FOCUS_GLOW};
        }
    }

    private FeatureFlags.Flag findFlag(String key) {
        for (FeatureFlags.Flag f : FeatureFlags.ALL) if (f.key.equals(key)) return f;
        return null;
    }

    private void addFeatureFlagRow(FeatureFlags.Flag f, boolean on) {
        String title = isZh() ? f.zh : f.en;
        Button b = buttonText(onOffText(title, on), v -> toggleFeatureFlag(f));
        b.setTag("ff_" + f.key);
        groups.addView(b);
        groups.addView(label(isZh() ? f.descZh : f.descEn, DesignTokens.SMALL_SP, theme.text2));
    }

    private void toggleFeatureFlag(FeatureFlags.Flag f) {
        boolean cur = FeatureFlags.get(activity, f.key);
        if (!cur && isHighRiskFlag(f.key)) {
            String title = isZh() ? f.zh : f.en;
            confirm(title, activity.getString(R.string.diag_ff_high_risk_confirm, title), activity.getString(R.string.diag_on), () -> {
                FeatureFlags.set(activity, f.key, true);
                afterFlagChanged(f.key);
            });
            return;
        }
        FeatureFlags.set(activity, f.key, cur ? false : true);
        afterFlagChanged(f.key);
    }

    private void afterFlagChanged(String key) {
        glowEnabled = FeatureFlags.get(activity, FeatureFlags.FOCUS_GLOW);
        activity.sendCommandFromPanel("sync_backend");
        if (page == SETTINGS) { renderGroups(); postFocusByTag("ff_" + key); }
        requestStatusRefresh(null);
    }

    private boolean isHighRiskFlag(String key) {
        return FeatureFlags.ROOT_ENABLED.equals(key) || FeatureFlags.SCHED_MAINT.equals(key)
                || FeatureFlags.STANDBY_MAINT.equals(key) || FeatureFlags.DEBLOAT_REVIEW.equals(key)
                || FeatureFlags.STAGE_C_TRIM.equals(key) || FeatureFlags.WATCHDOG_RESTART.equals(key);
    }

    // ---------------- Shared helpers: status fetch, remote dispatch, confirm dialog, widgets ----------------
    private void requestStatusRefresh(JsonCallback cb) {
        runRemote("panel_status", "status.json", obj -> {
            lastStatus = obj;
            applyGlobalStatus(obj);
            if (cb != null) cb.onResult(obj);
        });
    }

    private void applyGlobalStatus(JSONObject s) {
        if (statusBanner == null || closed) return;
        // 仅在顶栏处于中性说明态时展示只读保护提示；加载/成功/失败提示保留到其展示期结束
        if (bannerMode == BANNER_INFO && System.currentTimeMillis() > bannerHoldUntil && s.optBoolean("readOnly")) {
            setBannerStyled(activity.getString(R.string.diag_read_only_on_hint), BANNER_INFO, 0L);
        }
        // Keep every toggle/label in sync no matter which page the action was triggered from:
        // previously a Root / Read-only switch on page 1 or Paths only updated the banner, so the
        // button caption and status cards looked frozen (apparent "no feedback").
        renderPathsStatus(s);
    }

    /** 统一内联状态条：信息 / 加载 / 成功 / 失败四种语义色，避免只靠一句文字让人看不出结果。 */
    private void setBannerStyled(CharSequence text, int mode, long holdMs) {
        if (statusBanner == null) return;
        bannerMode = mode;
        bannerHoldUntil = holdMs > 0L ? System.currentTimeMillis() + holdMs : 0L;
        statusBanner.setText(text);
        int fill, stroke, fg;
        if (mode == BANNER_SUCCESS) {
            fill = theme.greenSoft; stroke = theme.light ? 0x5534C759 : 0x5530D158; fg = theme.green;
        } else if (mode == BANNER_ERROR) {
            fill = theme.redSoft; stroke = theme.light ? 0x55FF3B30 : 0x55FF453A; fg = theme.red;
        } else {
            fill = theme.accentSoft; stroke = mode == BANNER_LOADING ? theme.accentStroke : theme.accentSoft; fg = theme.accent;
        }
        statusBanner.setTextColor(fg);
        statusBanner.setBackground(boxBg(fill, stroke, 14, 1));
    }

    /** 统一的一行内联反馈：顶部提示条 + 短暂 toast，任何功能触发后都不会“静默”。 */
    private void feedback(String msg) {
        if (msg == null || msg.isEmpty()) return;
        int mode = msg.startsWith("✗") ? BANNER_ERROR : (msg.startsWith("✓") ? BANNER_SUCCESS : BANNER_INFO);
        setBannerStyled(msg, mode, mode == BANNER_INFO ? 0L : 6000L);
        toast(msg);
    }

    /** 命令的中文动作名（用于加载中 / 完成 / 失败反馈，避免只显示面板内部命令名）。 */
    private String cmdLabel(String cmd) {
        String c = cmd == null ? "" : cmd;
        if (c.equals("panel_status")) return activity.getString(R.string.diag_op_status);
        if (c.equals("panel_do_checkup")) return activity.getString(R.string.diag_checkup);
        if (c.equals("panel_clean_a")) return activity.getString(R.string.diag_clean_a);
        if (c.equals("panel_clean_ab")) return activity.getString(R.string.diag_clean_ab);
        if (c.equals("panel_do_stage_c")) return activity.getString(R.string.diag_stage_c);
        if (c.equals("panel_do_selftest")) return activity.getString(R.string.diag_selftest);
        if (c.equals("panel_do_emergency")) return activity.getString(R.string.diag_open_emergency);
        if (c.equals("panel_do_exit_ro")) return activity.getString(R.string.diag_exit_read_only);
        if (c.startsWith("panel_root_")) return activity.getString(R.string.diag_root_master);
        if (c.startsWith("panel_readonly_")) return activity.getString(R.string.diag_read_only_sw);
        if (c.equals("panel_clear_fallback")) return activity.getString(R.string.diag_clear_fallback);
        if (c.equals("panel_do_sim_l2")) return activity.getString(R.string.diag_sim_l2);
        if (c.equals("panel_do_sim_l3")) return activity.getString(R.string.diag_sim_l3);
        if (c.equals("panel_do_sim_clear")) return activity.getString(R.string.diag_sim_recover);
        if (c.equals("panel_l2_probe")) return activity.getString(R.string.diag_l2_policy_probe);
        if (c.equals("panel_debloat_scan")) return activity.getString(R.string.diag_debloat_scan);
        if (c.equals("panel_debloat_gates")) return activity.getString(R.string.diag_gate_selfcheck);
        if (c.equals("panel_debloat_restore_all")) return activity.getString(R.string.diag_debloat_restore_all);
        if (c.startsWith("panel_debloat_restore_snap")) return activity.getString(R.string.diag_op_restore);
        if (c.startsWith("panel_debloat_deny")) return activity.getString(R.string.diag_op_save);
        if (c.startsWith("panel_debloat_disable")) return activity.getString(R.string.diag_op_disable);
        if (c.equals("panel_profiles")) return activity.getString(R.string.diag_profile_scan);
        if (c.equals("panel_storage")) return activity.getString(R.string.diag_storage_scan);
        if (c.equals("panel_network")) return activity.getString(R.string.diag_net_probe);
        if (c.equals("panel_thermal")) return activity.getString(R.string.diag_thermal_btn);
        if (c.equals("panel_syslogs")) return activity.getString(R.string.diag_syslog_btn);
        if (c.equals("panel_afr")) return activity.getString(R.string.diag_afr_detect);
        if (c.equals("panel_afr_set") || c.startsWith("panel_afr_set:")) return activity.getString(R.string.diag_afr_set_entry);
        if (c.startsWith("panel_bg_limit")) return activity.getString(R.string.diag_bg_limit_action);
        if (c.startsWith("panel_dns_set")) return activity.getString(R.string.diag_dns_set_btn);
        return activity.getString(R.string.diag_op_load);
    }

    private void runRemote(String cmd, String resultFile, JsonCallback cb) {
        final int pageAt = page;
        final String label = cmdLabel(cmd);
        final int opToken = ++opSeq;
        // 动作完成后的状态刷新不覆盖刚展示的成功提示（保留 6 秒内的高优先级反馈）
        final boolean quietStatus = "panel_status".equals(cmd) && bannerMode != BANNER_INFO
                && System.currentTimeMillis() < bannerHoldUntil;
        if (!quietStatus) setBannerStyled(activity.getString(R.string.diag_op_loading_fmt, label), BANNER_LOADING, 0L);
        final long since = System.currentTimeMillis() - 300L;
        activity.sendCommandFromPanel(cmd);
        worker.execute(() -> {
            long deadline = System.currentTimeMillis() + 25000L;
            long lastFbAt = activity.lastFeedbackElapsed();
            File f = new File(activity.getFilesDir(), "diagnostics/ui/" + resultFile);
            while (!closed && System.currentTimeMillis() < deadline) {
                try {
                    long fbAt = activity.lastFeedbackElapsed();
                    if (fbAt != lastFbAt) {
                        lastFbAt = fbAt;
                        final String fb = activity.lastFeedbackMessage();
                        main.post(() -> { if (!closed && opToken == opSeq) setBannerStyled(fb, BANNER_LOADING, 0L); });
                    }
                    if (f.isFile()) {
                        String text = readFileText(f);
                        if (text != null && text.length() > 2) {
                            JSONObject o = new JSONObject(text);
                            if (o.optLong("ts", 0L) >= since) {
                                main.post(() -> {
                                    if (closed) return;
                                    boolean ok = o.optBoolean("ok", true);
                                    cb.onResult(o);
                                    if (opToken == opSeq && bannerMode == BANNER_LOADING && opToken == opSeq) {
                                        if (ok) {
                                            setBannerStyled(activity.getString(R.string.diag_op_done_fmt, label), BANNER_SUCCESS, 4000L);
                                        } else {
                                            String m = o.optString("message", "").trim();
                                            String code = o.optString("code", "").trim();
                                            String detail = m.isEmpty() ? (code.isEmpty() ? activity.getString(R.string.diag_unavailable) : code) : m;
                                            setBannerStyled(activity.getString(R.string.diag_op_failed_fmt, label, detail), BANNER_ERROR, 6000L);
                                        }
                                    }
                                });
                                return;
                            }
                        }
                    }
                    Thread.sleep(350L);
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                catch (Throwable ignored) {}
            }
            main.post(() -> {
                if (closed || page != pageAt) return;
                if (opToken != opSeq) return;
                String msg = activity.getString(R.string.diag_timeout_final);
                setBannerStyled("✗ " + msg, BANNER_ERROR, 7000L);
                toast(msg);
            });
        });
    }

    private static String readFileText(File f) {
        try {
            long len = f.length(); if (len <= 0 || len > 4 * 1024 * 1024L) return null;
            byte[] b = new byte[(int) len];
            try (FileInputStream in = new FileInputStream(f)) {
                int off = 0;
                while (off < b.length) { int r = in.read(b, off, b.length - off); if (r < 0) break; off += r; }
            }
            return new String(b, 0, b.length, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable ignored) { return null; }
    }

    /** 把 action.json 的真实结果转成清晰可读的反馈：成功打 ✓ 并显示 engine 原文；失败打 ✗ 并附错误码/错误类。 */
    private void showActionToast(JSONObject obj) {
        boolean ok = obj.optBoolean("ok", false);
        String msg = obj.optString("message", "").trim();
        String code = obj.optString("code", "").trim();
        if (msg.isEmpty()) {
            msg = ok ? activity.getString(R.string.diag_action_done)
                    : activity.getString(R.string.diag_action_failed_fmt, code.isEmpty() ? "—" : code);
        }
        if (!ok) {
            String ec = obj.optString("errorClass", "").trim();
            if (!ec.isEmpty() && !msg.contains(ec)) msg = msg + " · " + ec;
        }
        feedback((ok ? "✓ " : "✗ ") + msg);
    }

    private void showActionDialog(JSONObject obj) {
        boolean ok = obj.optBoolean("ok", false);
        String extra = obj.optString("extra", "");
        String msg = obj.optString("message", "");
        String ec = obj.optString("errorClass", "");
        StringBuilder sb = new StringBuilder();
        if (msg.isEmpty()) sb.append(activity.getString(ok ? R.string.diag_action_done : R.string.diag_action_failed_fmt, obj.optString("code", "—")));
        else sb.append(msg);
        if (!ec.isEmpty()) sb.append("\n").append(activity.getString(R.string.diag_error_class_fmt, ec));
        String extraText = extra.replace(";", "\n").trim();
        TextView body = label(sb.toString(), DesignTokens.BODY_SP, ok ? theme.text : theme.orange);
        body.setLineSpacing(dp(2), 1f);
        ScrollView sv = new ScrollView(activity);
        sv.addView(body);
        if (!extraText.isEmpty()) {
            TextView ex = label(extraText, DesignTokens.SMALL_SP, theme.text2);
            ex.setTypeface(Typeface.MONOSPACE);
            ex.setPadding(dp(DesignTokens.SM), dp(DesignTokens.SM), dp(DesignTokens.SM), dp(DesignTokens.SM));
            ex.setBackground(boxBg(theme.inset, theme.sep, 12, 1));
            LinearLayout wrap = column();
            wrap.addView(sv);
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-1, -2);
            elp.setMargins(0, dp(DesignTokens.SM), 0, 0);
            wrap.addView(ex, elp);
            buildDialog(activity.getString(ok ? R.string.diag_result_ok : R.string.diag_result_failed), null, wrap,
                    activity.getString(R.string.diag_close), null, null, null);
            return;
        }
        buildDialog(activity.getString(ok ? R.string.diag_result_ok : R.string.diag_result_failed), null, sv,
                activity.getString(R.string.diag_close), null, null, null);
    }

    private void confirm(String title, String msg, String okLabel, ConfirmCallback cb) {
        // 自定义 iOS 风格确认弹窗（与主界面确认框一致）：取消键默认聚焦，防止遥控器连按误触高风险操作。
        buildDialog(title, msg, null, okLabel, activity.getString(R.string.diag_cancel), cb::onConfirm, null);
    }

    /**
     * 统一样式的 iOS 确认 / 结果弹窗：委托 IosDialog，面板内确认、输入、详情与导出完成共用同一视觉。
     */
    private Dialog buildDialog(String title, String msg, View content, String okLabel, String cancelLabel, Runnable onOk, Runnable onCancel) {
        return IosDialog.show(activity, title, msg, content, okLabel, cancelLabel, onOk, onCancel);
    }

    private Dialog buildDialog(String title, String msg, View content, String okLabel, String cancelLabel, Runnable onOk, Runnable onCancel, View focusTarget) {
        return IosDialog.show(activity, title, msg, content, okLabel, cancelLabel, onOk, onCancel, focusTarget);
    }

    private interface RowBinder { String bind(int position); }
    private interface RowClick { void click(int position); }

    private ListView buildRowList(int count, RowBinder binder, RowClick click) {
        ListView lv = new ListView(activity);
        lv.setDivider(new ColorDrawable(theme.sep)); lv.setDividerHeight(dp(1));
        lv.setBackground(boxBg(theme.inset, theme.sep, 16, 1));
        lv.setPadding(dp(4), dp(4), dp(4), dp(4));
        lv.setClipToPadding(false);
        lv.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return count; }
            @Override public Object getItem(int position) { return position; }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView row = convertView instanceof TextView ? (TextView) convertView : createRowView();
                row.setText(binder.bind(position));
                final int boundPos = position;
                // Rows are Button-like clickable views: attach click directly to row so both touch tap
                // and TV D-pad center click fire even though the child consumes click events (not ListView).
                row.setClickable(true);
                row.setFocusable(true);
                row.setOnClickListener(v -> click.click(boundPos));
                return row;
            }
        });
        lv.setOnItemClickListener((p, v, pos, id) -> click.click(pos));
        return lv;
    }

    private TextView createRowView() {
        TextView row = new TextView(activity);
        row.setTextSize(DesignTokens.BODY_SP); row.setTextColor(stateTextColors());
        row.setPadding(dp(DesignTokens.MD), dp(DesignTokens.SM), dp(DesignTokens.MD), dp(DesignTokens.SM));
        row.setFocusable(true); row.setClickable(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) row.setDefaultFocusHighlightEnabled(false);
        row.setBackground(rowBackground());
        row.setOnFocusChangeListener((v, f) -> { scrollIntoView(v); if (f) { v.setBackground(focusDrawable()); } else { v.setBackground(rowBackground()); } });
        return row;
    }

    private void scrollIntoView(View v) {
        if (scroll == null) return;
        v.post(() -> {
            try {
                android.graphics.Rect r = new android.graphics.Rect();
                v.getDrawingRect(r);
                scroll.offsetDescendantRectToMyCoords(v, r);
                scroll.requestChildRectangleOnScreen(v, r, false);
            } catch (Throwable ignored) {}
        });
    }

    private void stopSampling() {
        generation++;
        if (sampling != null) { sampling.cancel(false); sampling = null; }
    }

    private void scheduleSample(long delay) {
        if (!active || closed || page != OVERVIEW) return;
        final int token = generation;
        sampling = worker.schedule(() -> {
            DiagnosticMetrics.Sample sample = DiagnosticMetrics.sample(activity.getApplicationContext());
            main.post(() -> {
                if (closed || !active || page != OVERVIEW || generation != token) return;
                history.add(sample); updateMetrics();
                // Reduce polling while the platform reports severe thermal pressure.
                scheduleSample(WatchdogPolicy.stretchedIntervalSec(sample.thermal >= 3 ? 60L : 15L, sample.thermal) * 1000L);
            });
        }, delay, TimeUnit.MILLISECONDS);
    }

    private void updateMetrics() {
        DiagnosticMetrics.Sample[] samples = history.snapshot();
        if (samples.length == 0 || page != OVERVIEW) return;
        DiagnosticMetrics.Sample last = samples[samples.length - 1];
        for (int i = 0; i < 4; i++) {
            if (metricValues[i] == null || charts[i] == null) continue;
            float value = last.value(i);
            metricValues[i].setText(Float.isNaN(value) ? activity.getString(R.string.diag_unavailable) :
                    activity.getString(i == DiagnosticMetrics.TEMPERATURE ? R.string.diag_sample_temp
                            : (i == DiagnosticMetrics.NETWORK ? R.string.diag_ms_fmt : R.string.diag_sample_mib), value));
            charts[i].setSamples(samples);
        }
        int[] levels = { R.string.diag_thermal_normal, R.string.diag_thermal_light, R.string.diag_thermal_moderate,
                R.string.diag_thermal_severe, R.string.diag_thermal_critical, R.string.diag_thermal_emergency,
                R.string.diag_thermal_shutdown };
        String status = last.thermal >= 0 && last.thermal < levels.length ? activity.getString(levels[last.thermal]) :
                activity.getString(R.string.diag_thermal_unknown);
        if (thermal != null) thermal.setText(activity.getString(R.string.diag_pair, activity.getString(R.string.diag_thermal), status));
    }

    private void export() {
        CrashJournal.event(CrashJournal.Event.EXPORT_REQUESTED);
        activity.requestDiagnosticExport();
    }

    private void toast(int text) { Toast.makeText(activity, text, Toast.LENGTH_SHORT).show(); }
    private void toast(String text) {
        if (text == null || text.isEmpty()) return;
        Toast.makeText(activity, text, text.length() > 22 ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
    }
    private int dp(int n) { return DesignTokens.dp(activity, n); }
    private boolean motionReduced() {
        GuardState st = activity.currentGuardState();
        boolean lowTier = st != null && st.num("eff_tier", 1) == 0;
        return reducedMotion || lowTier || !RenderPolicy.animationAllowed(reducedMotion, true);
    }
    private LinearLayout column() { LinearLayout l = new LinearLayout(activity); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private LinearLayout row() { LinearLayout l = new LinearLayout(activity); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    private TextView label(int text, int size, int color) { return label(activity.getString(text), size, color); }
    private TextView label(String text, int size, int color) {
        TextView v = new TextView(activity); v.setText(text); v.setTextSize(size); v.setTextColor(color);
        v.setPadding(dp(DesignTokens.XS), dp(DesignTokens.SM), dp(DesignTokens.XS), dp(DesignTokens.SM)); return v;
    }
    private GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius)); return d;
    }

    /** 与主界面一致的状态色：默认主题文字色，聚焦/按下/选中时为白色（落在 systemBlue 胶囊上）。 */
    private android.content.res.ColorStateList stateTextColors() {
        return new android.content.res.ColorStateList(new int[][]{
                new int[]{android.R.attr.state_focused},
                new int[]{android.R.attr.state_pressed},
                new int[]{android.R.attr.state_selected},
                new int[]{}
        }, new int[]{0xFFFFFFFF, 0xFFFFFFFF, theme.accent, theme.text});
    }

    private StateListDrawable rowBackground() {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, round(theme.accentPress, CARD_R));
        states.addState(new int[]{android.R.attr.state_focused}, focusDrawable());
        states.addState(new int[]{}, round(theme.card, CARD_R));
        return states;
    }

    /** tvOS / iOS systemBlue 焦点胶囊：实心强调色 + 细高光描边（单层 GradientDrawable，避免 LayerDrawable 在 Button 背景上丢失圆角）。 */
    private android.graphics.drawable.Drawable focusDrawable() {
        return boxBg(theme.accent, theme.light ? 0x66FFFFFF : 0x33FFFFFF, DesignTokens.PILL_RADIUS, glowEnabled ? 2 : 1);
    }

    /** 非聚焦态胶囊背景（与 focusDrawable 成对切换，保证两种状态圆角一致）。 */
    private GradientDrawable idleButtonBg() {
        return boxBg(theme.inset, theme.glass ? theme.cardStroke : theme.sep, DesignTokens.PILL_RADIUS, 1);
    }

    /** 选中态胶囊（页签/开关）：跟随主题的浅蓝填充 + 蓝色描边。 */
    private GradientDrawable selectedDrawable() {
        GradientDrawable sel = round(theme.accentSoft, DesignTokens.PILL_RADIUS);
        sel.setStroke(dp(1), theme.accent);
        return sel;
    }

    /** 弹窗内输入框：与卡片一致的圆角浅底 + 主题文字/占位色。 */
    private void inputBox(EditText et) {
        et.setTextColor(theme.text);
        et.setHintTextColor(theme.text2);
        et.setTextSize(DesignTokens.BODY_SP);
        et.setPadding(dp(14), dp(10), dp(14), dp(10));
        et.setBackground(boxBg(theme.inset, theme.glass ? theme.cardStroke : theme.sep, 14, 1));
    }

    private Button button(int text, View.OnClickListener listener) { return buttonText(activity.getString(text), listener); }

    private Button buttonText(String text, View.OnClickListener listener) {
        Button b = new Button(activity);
        b.setText(text); b.setTextSize(DesignTokens.BODY_SP);
        b.setTextColor(stateTextColors());
        b.setAllCaps(false); b.setMinHeight(dp(DesignTokens.MIN_TOUCH_DP)); b.setFocusable(true); b.setClickable(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) b.setDefaultFocusHighlightEnabled(false);
        b.setPadding(dp(DesignTokens.MD), dp(DesignTokens.SM), dp(DesignTokens.MD), dp(DesignTokens.SM));
        b.setStateListAnimator(null);
        b.setBackground(idleButtonBg());
        b.setOnFocusChangeListener((v, focus) -> {
            v.setBackground(focus ? focusDrawable() : idleButtonBg());
            // 面板按钮不做聚焦放大：父容器裁剪会切掉胶囊圆角；聚焦态以整颗 systemBlue 胶囊表达
            v.setScaleX(1f); v.setScaleY(1f);
            if (focus) scrollIntoView(v);
        });
        b.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) scaleButton(v, DesignTokens.PRESS_SCALE);
            else if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL)
                scaleButton(v, 1f);
            return false;
        });
        b.setOnKeyListener((v, key, e) -> {
            if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) scaleButton(v, DesignTokens.PRESS_SCALE);
                else if (e.getAction() == KeyEvent.ACTION_UP) scaleButton(v, 1f);
            }
            return false;
        });
        if (listener != null) b.setOnClickListener(listener);
        return b;
    }

    private void scaleButton(View v, float scale) {
        v.animate().cancel();
        v.animate().scaleX(scale).scaleY(scale).setDuration(RenderPolicy.durationMs(motionReduced(), false)).start();
    }

    private static String fmtNum(double v, int digits) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return "—";
        return String.format(Locale.ROOT, digits == 0 ? "%.0f" : (digits == 1 ? "%.1f" : "%.2f"), v);
    }

    private static double num(JSONObject o, String key) {
        Object v = o == null ? null : o.opt(key);
        return v instanceof Number ? ((Number) v).doubleValue() : Double.NaN;
    }

    /** ScrollView that keeps focused children visible immediately (no >150ms smooth-scroll lag). */
    private static final class FocusFollowScrollView extends ScrollView {
        private final DiagnosticPanel panel;
        FocusFollowScrollView(Context c, DiagnosticPanel panel) { super(c); this.panel = panel; }
        @Override public void requestChildFocus(View child, View focused) {
            super.requestChildFocus(child, focused);
            if (focused != null) post(() -> scrollIntoViewNow(focused));
        }
        @Override public boolean requestChildRectangleOnScreen(View child, android.graphics.Rect rectangle, boolean immediate) {
            return super.requestChildRectangleOnScreen(child, rectangle, true);
        }
        private void scrollIntoViewNow(View child) {
            try {
                android.graphics.Rect r = new android.graphics.Rect();
                child.getDrawingRect(r);
                offsetDescendantRectToMyCoords(child, r);
                int pad = child.getHeight() / 2;
                r.top -= pad; r.bottom += pad;
                requestChildRectangleOnScreen(child, r, true);
            } catch (Throwable ignored) {}
        }
    }

    /** Reuses Paint, Path, String and text paint; performs zero Java allocations in onDraw. */
    private static final class Sparkline extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint placeholderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final int kind;
        private final String placeholder;
        private final int accentColor;
        private DiagnosticMetrics.Sample[] samples = new DiagnosticMetrics.Sample[0];
        Sparkline(Context c, int kind, String placeholder, int accentColor, int mutedColor) {
            super(c); this.kind = kind; this.placeholder = placeholder == null ? "" : placeholder;
            this.accentColor = accentColor;
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            placeholderPaint.setColor(mutedColor);
            placeholderPaint.setTextSize(getResources().getDisplayMetrics().scaledDensity * 12f);
        }
        void setSamples(DiagnosticMetrics.Sample[] samples) { this.samples = samples; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            float min = Float.POSITIVE_INFINITY, max = Float.NEGATIVE_INFINITY;
            for (DiagnosticMetrics.Sample s : samples) {
                float value = s.value(kind);
                if (!Float.isNaN(value)) { min = Math.min(min, value); max = Math.max(max, value); }
            }
            if (min == Float.POSITIVE_INFINITY) {
                c.drawText(placeholder, dpLocal(8), getHeight() * 0.6f, placeholderPaint);
                return;
            }
            float span = Math.max(1f, max - min), w = getWidth(), h = getHeight();
            boolean connected = false;
            path.reset();
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2f); paint.setColor(accentColor);
            for (int i = 0; i < samples.length; i++) {
                float value = samples[i].value(kind);
                if (Float.isNaN(value)) { connected = false; continue; }
                float x = 3 + (w - 6) * i / Math.max(1, samples.length - 1);
                float y = h - 4 - (h - 8) * (value - min) / span;
                if (connected) path.lineTo(x, y); else path.moveTo(x, y);
                connected = true;
            }
            c.drawPath(path, paint);
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < samples.length; i++) {
                float value = samples[i].value(kind);
                if (Float.isNaN(value)) continue;
                float x = 3 + (w - 6) * i / Math.max(1, samples.length - 1);
                float y = h - 4 - (h - 8) * (value - min) / span;
                c.drawCircle(x, y, 2f, paint);
            }
        }
        private float dpLocal(float v) { return v * getResources().getDisplayMetrics().density; }
    }
}

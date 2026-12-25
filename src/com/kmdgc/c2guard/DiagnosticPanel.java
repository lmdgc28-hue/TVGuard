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
import android.widget.FrameLayout;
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
    private static final int CARD_R = UiTokens.R_MD;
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

    /** 字体自定义层级：与设置中心列表页一致统一用二级（level=2），不再全部写死 3 导致中英文字号/颜色/字体与设置不一致。 */
    private static final int DIAG_FONT_LEVEL = 2;
    private FrameLayout root, pageHost;
    private View currentPageView;
    private Runnable pageAnimRunner, pageAnimCleanup, openAnimRunner, closeAnimRunner, prewarmRunner;
    private boolean closing;
    private android.graphics.drawable.BitmapDrawable backdropDrawable;
    private static final int PAGE_CACHE_MAX = 24;
    /** 已构建页面缓存：切换二三级菜单时直接复用视图树，不在动画起点临时 inflate 整页导致等待/掉帧。 */
    private static final class PageEntry {
        String route;
        View view, backBtn;
        LinearLayout content, headerBar;
        TextView headerTitle, headerMeta, statusBanner;
        ScrollView scroll;
        int titleRes, count;
        java.util.List<Runnable> updaters;
        TextView statusBox, lastCleanBox, trendBox, capsBox, circuitBox, watchBox, auditBox;
        TextView debloatSummary, dnsLabel, afrLabel, thermalLabel, netLabel, syslogLabel, gateBox, gateSummaryBox, watchSummaryBox, thermal;
        LinearLayout groups, usageArea, debloatExtra, profilesArea, storageArea, sysLogsArea;
        Button rootMasterBtn, rootFallbackBtn, readOnlyBtn;
        TextView[] metricValues;
        Sparkline[] charts;
    }
    private final java.util.LinkedHashMap<String, PageEntry> pageCache = new java.util.LinkedHashMap<>(16, 0.75f, true);
    private PageEntry activeEntry;
    private LinearLayout content, groups, usageArea;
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
    // Redesigned settings-style "诊断中心": nested route stack (Hub → 分类 → 详情/操作) + header back button + live row values
    private LinearLayout headerBar;
    private View backBtn;
    private TextView headerMeta;
    private final java.util.ArrayDeque<String> backStack = new java.util.ArrayDeque<>();
    private java.util.List<Runnable> routeStatusUpdaters = new java.util.ArrayList<>();
    private String route = "hub";
    private int currentTitleRes, currentCount;

    interface JsonCallback { void onResult(JSONObject obj); }
    interface ConfirmCallback { void onConfirm(); }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("diagnostic_display", Context.MODE_PRIVATE);
    }

    DiagnosticPanel(MainActivity activity, int initialPage, boolean reducedMotion) {
        this.activity = activity;
        // 旧版隐藏设置页已废弃入口：任何误传的 SETTINGS 一律回到「诊断总览」，保证顶栏/导航/返回逻辑一致
        int p0 = initialPage == SETTINGS || initialPage == USAGE ? OVERVIEW : initialPage;
        this.page = p0;
        this.route = routeForPage(p0);
        this.reducedMotion = reducedMotion;
        this.theme = DiagTheme.resolve(activity);
        introPending = initialPage == INTRO;
    }

    void show() {
        theme = DiagTheme.resolve(activity);
        buildBackdrop();
        root = new FrameLayout(activity);
        root.setBackground(backdropDrawable);
        pageHost = new FrameLayout(activity);
        root.addView(pageHost, new FrameLayout.LayoutParams(-1, -1));
        // 首帧前先用上次落盘的状态填充各行/脚注：进入诊断中心时页面已是完整内容
        if (lastStatus == null) lastStatus = readCachedStatus();
        PageEntry first = buildEntry(route);
        pageCache.put(route, first);
        activateEntry(first);
        pageHost.addView(first.view, new FrameLayout.LayoutParams(-1, -1));
        // 与设置中心一致：直接作为全屏页面挂在 Activity 内容容器上（非模态小卡片、无半透明遮罩缩放淡入）
        activity.attachFullScreenView(root);
        active = true;
        startEntryTransition();
    }

    /** 全屏背景：壁纸背景 + 与设置中心二三级页一致的磨砂 veil，烘焙成不透明位图供每页作背景（切页滑入时两页不叠影、纯 GPU 平移）。 */
    private void buildBackdrop() {
        android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(1280, 720, android.graphics.Bitmap.Config.ARGB_8888);
        bmp.setHasAlpha(false);
        Canvas bc = new Canvas(bmp);
        bc.drawColor(theme.light ? 0xFFF4F5F8 : 0xFF161B24);
        try {
            activity.paletteInstance().drawBackground(bc, 0f, 0f);
        } catch (Throwable ignored) {}
        bc.drawColor(theme.glass ? (theme.light ? 0x66F8F6FC : 0x60141821) : (theme.light ? 0xC8F2F2F7 : 0xC8141821));
        backdropDrawable = new android.graphics.drawable.BitmapDrawable(activity.getResources(), bmp);
        backdropDrawable.setTargetDensity(activity.getResources().getDisplayMetrics().densityDpi);
    }

    private void startEntryTransition() {
        final View home = activity.dashboardContentView();
        final int sw = activity.getResources().getDisplayMetrics().widthPixels;
        View initial = firstFocusableIn(content);
        if (!motionReduced() && home != null && sw > 0) {
            final float parallax = sw * (340f / 1280f);
            home.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            root.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            home.setTranslationX(0f);
            root.setTranslationX(sw);
            final long startNs = System.nanoTime();
            final Runnable runner = new Runnable() {
                @Override public void run() {
                    if (openAnimRunner != this) return;
                    if (closed) { openAnimRunner = null; return; }
                    float t = Math.min(1f, (System.nanoTime() - startNs) / 1000000f / (float) UiTokens.MOTION_SLIDE_MS);
                    float ease = 1f - (1f - t) * (1f - t) * (1f - t);
                    home.setTranslationX(-parallax * ease);
                    root.setTranslationX((1f - ease) * sw);
                    if (t < 1f) root.postOnAnimation(this);
                    else {
                        openAnimRunner = null;
                        home.setTranslationX(-parallax);
                        home.setLayerType(View.LAYER_TYPE_NONE, null);
                        root.setTranslationX(0f);
                        root.setLayerType(View.LAYER_TYPE_NONE, null);
                        deliverInitialFocus();
                        prewarmHubPages();
                    }
                }
            };
            openAnimRunner = runner;
            root.postOnAnimation(runner);
        } else {
            if (home != null) home.setTranslationX(0f);
            root.setTranslationX(0f);
            deliverInitialFocus();
            prewarmHubPages();
        }
    }

    private void deliverInitialFocus() {
        if (closed || closing) return;
        root.post(() -> {
            if (closed || closing || root.isInTouchMode()) return;
            View v = activeEntry != null ? firstFocusableIn(activeEntry.content) : null;
            if (v != null) v.requestFocus();
        });
    }

    /** 首屏入场结束后按帧预热 Hub 的 6 个二级页到缓存（每次只建一页、不改当前页面视图），之后进入二三级不再等待构建。 */
    private void prewarmHubPages() {
        final String[] routes = {
                R_QUICK, R_PATHS, R_HEALTH, R_CRASH, R_APPS, R_DEBLOAT,
                R_QUICK_REC, R_PATHS_CAPS, R_HEALTH_NET, R_HEALTH_THERM, R_HEALTH_AFR,
                R_CRASH_LIST, R_APPS_PROFILES, R_APPS_STORAGE, R_DEBLOAT_LIST
        };
        prewarmRunner = new Runnable() {
            int idx = 0;
            @Override public void run() {
                if (closed || closing || prewarmRunner != this) return;
                while (idx < routes.length && pageCache.containsKey(routes[idx])) idx++;
                if (idx >= routes.length) { prewarmRunner = null; return; }
                String r = routes[idx++];
                PageEntry keep = activeEntry;
                PageEntry built = buildEntry(r);
                pageCache.put(r, built);
                if (keep != null) activateEntry(keep);
                trimCache();
                main.postDelayed(this, 120L);
            }
        };
        main.postDelayed(prewarmRunner, 120L);
    }
    /** 每页自带顶栏 / 提示条 / 滚动区，切页时旧页与新页可同时参与同一套推入滑出过渡（与设置中心一致）。 */
    private View createPageView() {
        headerBar = row();
        headerBar.setPadding(0, 0, 0, dp(UiTokens.SP2));
        // 固定最小高度 = 返回钮高度 + 顶栏下边距，避免切到二/三级页时动态 addView 改变顶栏高度、
        // 把标题与下方内容整体挤动（高密度手机屏上 dp(42) 返回钮明显高于标题行高，表现最明显）。
        headerBar.setMinimumHeight(px(54f));
        // 返回钮常驻布局：所有层级恒显（Hub 上点击/按返回直接 Pop 回主页），尺寸用 canvas 尺度保证全屏下比例正常。
        backBtn = backCircleButton(v -> { clickSound(); goBack(); });
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(px(46f), px(46f));
        backLp.setMargins(0, 0, px(10f), 0);
        backBtn.setVisibility(View.VISIBLE);
        headerBar.addView(backBtn, backLp);
        headerTitle = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_TITLE, theme.text, 2);
        headerTitle.setIncludeFontPadding(false);
        headerTitle.setPadding(dp(DesignTokens.XS), dp(DesignTokens.XS), dp(DesignTokens.XS), dp(DesignTokens.XS));
        headerBar.addView(headerTitle, new LinearLayout.LayoutParams(0, -2, 1));
        headerMeta = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_CAPTION, theme.text2, 0);
        headerMeta.setPadding(0, 0, dp(12), 0);
        headerBar.addView(headerMeta);
        headerBar.addView(closeButton());

        statusBanner = label(R.string.diag_hub_banner, DesignTokens.SMALL_SP, theme.text2);
        statusBanner.setTag("statusBanner");
        statusBanner.setSingleLine(true);
        statusBanner.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statusBanner.setPadding(dp(DesignTokens.XS), dp(DesignTokens.SM), dp(DesignTokens.XS), dp(DesignTokens.SM));
        statusBanner.setBackground(new android.graphics.drawable.ColorDrawable(0));
        statusBanner.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(-1, -2);
        blp2.setMargins(0, 0, 0, dp(DesignTokens.XS));

        scroll = new FocusFollowScrollView(activity, this);
        scroll.setFillViewport(true);
        scroll.setSmoothScrollingEnabled(false);
        scroll.setVerticalScrollBarEnabled(false);
        content = column();
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));

        LinearLayout page = column();
        page.setBackground(backdropDrawable);
        int padX = px(theme.glass ? 84f : 60f);
        page.setPadding(padX, dp(UiTokens.SP2), padX, dp(UiTokens.SP2));
        page.addView(headerBar, new LinearLayout.LayoutParams(-1, -2));
        page.addView(statusBanner, blp2);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        return page;
    }

    private static String pageTitle(String r) { return r == null ? "" : r; }

    private void clickSound() { if (prefs().soundOn) activity.getWindow().getDecorView().playSoundEffect(android.view.SoundEffectConstants.CLICK); }
    private AppSettings prefs() { return new AppSettings(activity); }

    /** 用户在根页按返回或点「关闭」：与设置中心一致的 Pop 全屏推回主页动画（240ms 真实计时），结束后清理。 */
    private void closePanel() {
        if (closed || closing) return;
        closing = true;
        openAnimRunner = null;
        prewarmRunner = null;
        cancelPageAnimator();
        stopSampling();
        final View home = activity.dashboardContentView();
        final int sw = activity.getResources().getDisplayMetrics().widthPixels;
        if (motionReduced() || sw <= 0 || root == null || !root.isAttachedToWindow()) {
            finishClose();
            return;
        }
        final float parallax = sw * (340f / 1280f);
        home.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        root.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        home.setTranslationX(-parallax);
        root.setTranslationX(0f);
        final long startNs = System.nanoTime();
        final Runnable runner = new Runnable() {
            @Override public void run() {
                if (closeAnimRunner != this) return;
                float t = Math.min(1f, (System.nanoTime() - startNs) / 1000000f / (float) UiTokens.MOTION_SLIDE_MS);
                float ease = 1f - (1f - t) * (1f - t) * (1f - t);
                home.setTranslationX(-parallax * (1f - ease));
                root.setTranslationX(ease * sw);
                if (t < 1f) root.postOnAnimation(this);
                else { closeAnimRunner = null; finishClose(); }
            }
        };
        closeAnimRunner = runner;
        root.postOnAnimation(runner);
    }

    private void finishClose() {
        if (closed) return;
        closed = true;
        closing = true;
        openAnimRunner = null;
        closeAnimRunner = null;
        prewarmRunner = null;
        pageAnimRunner = null;
        pageAnimCleanup = null;
        main.removeCallbacks(prewarmRunner);
        View home = activity.dashboardContentView();
        if (home != null) {
            home.setLayerType(View.LAYER_TYPE_NONE, null);
            home.setTranslationX(0f);
        }
        if (root != null) {
            root.setLayerType(View.LAYER_TYPE_NONE, null);
            root.setTranslationX(0f);
        }
        if (pageHost != null) pageHost.removeAllViews();
        pageCache.clear();
        activity.detachFullScreenView(root);
        stopSampling();
        try { worker.shutdownNow(); } catch (Throwable ignored) {}
        activity.onDiagnosticsClosed(this);
        completeIntro();
    }

    void pause() { active = false; stopSampling(); }
    void resume() { if (!closed && !closing) { active = true; requestStatusRefresh(null); } }
    void dismiss() { finishClose(); }

    /** MainActivity 接管系统返回键：先弹栈回上级诊断页，已在 Hub 则 Pop 回主页。 */
    boolean handleBackPressed() {
        if (closed) return false;
        if (closing) return true;
        return goBack();
    }

    private void postFocusContentFirst() {
        // 触屏手机（touch mode）不需要程序性抢焦点；否则 ScrollView 会为聚焦首个可点行二次滚动，切页看起来跳一下。
        // 遥控/键盘（非 touch mode）仍自动聚焦首行，保持 TV 遥控操作路径不变。
        if (content == null || content.isInTouchMode()) return;
        content.post(() -> {
            View v = firstFocusableIn(content);
            if (v != null) v.requestFocus();
        });
    }

    private View firstFocusableIn(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View c = group.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) continue;
            if (c instanceof ViewGroup) {
                View inner = firstFocusableIn((ViewGroup) c);
                if (inner != null) return inner;
                if (c.isFocusable() && c.isClickable()) return c;
            } else if (c.isFocusable() && c.isClickable()) return c;
        }
        return null;
    }

    private void completeIntro() {
        if (!introPending) return;
        introPending = false;
        preferences(activity).edit().putBoolean("intro", false).apply();
        CrashJournal.event(CrashJournal.Event.INTRO_COMPLETE);
    }

    // ================= Route-based Apple Settings-style list pages (Hub → 分类 → 详情/操作) =================
    private static final String R_HUB = "hub", R_QUICK = "quick", R_QUICK_REC = "quick/records",
            R_PATHS = "paths", R_PATHS_CAPS = "paths/caps",
            R_HEALTH = "health", R_HEALTH_NET = "health/net", R_HEALTH_THERM = "health/thermal", R_HEALTH_AFR = "health/afr",
            R_CRASH = "crash", R_CRASH_LIST = "crash/list",
            R_APPS = "apps", R_APPS_PROFILES = "apps/profiles", R_APPS_STORAGE = "apps/storage",
            R_DEBLOAT = "debloat", R_DEBLOAT_LIST = "debloat/list", R_INTRO = "intro";

    private static int pageOfRoute(String r) {
        if (r == null) return OVERVIEW;
        if (r.startsWith("quick")) return QUICK;
        if (r.startsWith("paths")) return PATHS;
        if (r.startsWith("health")) return HEALTH;
        if (r.startsWith("crash")) return CRASHES;
        if (r.startsWith("apps")) return PROFILE;
        if (r.startsWith("debloat")) return DEBLOAT;
        if (R_INTRO.equals(r)) return INTRO;
        return OVERVIEW;
    }

    private static String routeForPage(int p) {
        switch (p) {
            case QUICK: return R_QUICK;
            case PATHS: return R_PATHS;
            case HEALTH: return R_HEALTH;
            case CRASHES: return R_CRASH;
            case PROFILE: return R_APPS;
            case DEBLOAT: return R_DEBLOAT;
            case INTRO: return R_INTRO;
            default: return R_HUB;
        }
    }

    interface RowStatus { String get(JSONObject s); }

    /** 把一行右侧数值绑定到守护状态（每次 panel_status 回来自动刷新，不用重建整页）。 */
    private void bindRow(TextView v, RowStatus fn) {
        if (v == null || fn == null) return;
        Runnable r = () -> { JSONObject s = lastStatus; if (s != null) { String t = fn.get(s); if (t != null) v.setText(t); } };
        routeStatusUpdaters.add(r);
        r.run();
    }

    private void applyStatus(JSONObject s) {
        if (s == null) return;
        lastStatus = s;
        if (closed) return;
        for (Runnable r : new java.util.ArrayList<>(routeStatusUpdaters)) { try { r.run(); } catch (Throwable ignored) {} }
    }

    private int pageBanner(int p) { return R.string.diag_hub_banner; }

    private void renderPage() { renderCurrent(); }

    private void renderCurrent() {
        if (pageHost == null || closed) return;
        cancelPageAnimator();
        PageEntry en = buildEntry(route);
        pageCache.remove(route);
        pageCache.put(route, en);
        activateEntry(en);
        if (pageHost != null) {
            for (int i = pageHost.getChildCount() - 1; i >= 0; i--) {
                View c = pageHost.getChildAt(i);
                if (c != en.view) { pageHost.removeViewAt(i); c.setLayerType(View.LAYER_TYPE_NONE, null); }
            }
            if (en.view.getParent() != pageHost) pageHost.addView(en.view, new FrameLayout.LayoutParams(-1, -1));
        }
        en.view.setLayerType(View.LAYER_TYPE_NONE, null);
        en.view.setTranslationX(0f);
        currentPageView = en.view;
    }

    private void activateEntry(PageEntry e) {
        route = e.route;
        page = pageOfRoute(e.route);
        currentTitleRes = e.titleRes;
        currentCount = e.count;
        content = e.content;
        headerBar = e.headerBar;
        headerTitle = e.headerTitle;
        headerMeta = e.headerMeta;
        statusBanner = e.statusBanner;
        backBtn = e.backBtn;
        scroll = e.scroll;
        routeStatusUpdaters = e.updaters;
        statusBox = e.statusBox; lastCleanBox = e.lastCleanBox; trendBox = e.trendBox; capsBox = e.capsBox;
        circuitBox = e.circuitBox; watchBox = e.watchBox; auditBox = e.auditBox;
        debloatSummary = e.debloatSummary; dnsLabel = e.dnsLabel; afrLabel = e.afrLabel;
        thermalLabel = e.thermalLabel; netLabel = e.netLabel; syslogLabel = e.syslogLabel; gateBox = e.gateBox;
        gateSummaryBox = e.gateSummaryBox; watchSummaryBox = e.watchSummaryBox; thermal = e.thermal;
        groups = e.groups; usageArea = e.usageArea; debloatExtra = e.debloatExtra;
        profilesArea = e.profilesArea; storageArea = e.storageArea; sysLogsArea = e.sysLogsArea;
        rootMasterBtn = e.rootMasterBtn; rootFallbackBtn = e.rootFallbackBtn; readOnlyBtn = e.readOnlyBtn;
        for (int i = 0; i < 4; i++) { metricValues[i] = e.metricValues[i]; charts[i] = e.charts[i]; }
        activeEntry = e;
        currentPageView = e.view;
    }

    /** 构建某 route 的完整页面视图并封装为可缓存的 PageEntry（不改当前已挂载页面的视图）。 */
    private PageEntry buildEntry(String r) {
        String prevRoute = route;
        route = r;
        page = pageOfRoute(r);
        theme = DiagTheme.resolve(activity);
        routeStatusUpdaters = new java.util.ArrayList<>();
        View pageView = createPageView();
        resetPageRefs();
        if (statusBanner != null) setBannerStyled("", BANNER_INFO, 0L);
        glowEnabled = FeatureFlags.get(activity, FeatureFlags.FOCUS_GLOW);
        switch (r) {
            case R_QUICK: renderQuickRoot(); break;
            case R_QUICK_REC: renderQuickRecords(); break;
            case R_PATHS: renderPathsRoot(); break;
            case R_PATHS_CAPS: renderPathsCaps(); break;
            case R_HEALTH: renderHealthRoot(); break;
            case R_HEALTH_NET: renderHealthNet(); break;
            case R_HEALTH_THERM: renderHealthTherm(); break;
            case R_HEALTH_AFR: renderHealthAfr(); break;
            case R_CRASH: renderCrashRoot(); break;
            case R_CRASH_LIST: renderCrashList(); break;
            case R_APPS: renderAppsRoot(); break;
            case R_APPS_PROFILES: renderAppsProfiles(); break;
            case R_APPS_STORAGE: renderAppsStorage(); break;
            case R_DEBLOAT: renderDebloatRoot(); break;
            case R_DEBLOAT_LIST: renderDebloatList(); break;
            case R_INTRO: renderIntro(); break;
            default: renderHub(); break;
        }
        updateHeader();
        PageEntry e = new PageEntry();
        e.route = r; e.view = pageView; e.content = content; e.headerBar = headerBar;
        e.headerTitle = headerTitle; e.headerMeta = headerMeta; e.statusBanner = statusBanner;
        e.backBtn = backBtn; e.scroll = scroll; e.titleRes = currentTitleRes; e.count = currentCount;
        e.updaters = routeStatusUpdaters;
        e.statusBox = statusBox; e.lastCleanBox = lastCleanBox; e.trendBox = trendBox; e.capsBox = capsBox;
        e.circuitBox = circuitBox; e.watchBox = watchBox; e.auditBox = auditBox;
        e.debloatSummary = debloatSummary; e.dnsLabel = dnsLabel; e.afrLabel = afrLabel;
        e.thermalLabel = thermalLabel; e.netLabel = netLabel; e.syslogLabel = syslogLabel; e.gateBox = gateBox;
        e.gateSummaryBox = gateSummaryBox; e.watchSummaryBox = watchSummaryBox; e.thermal = thermal;
        e.groups = groups; e.usageArea = usageArea; e.debloatExtra = debloatExtra;
        e.profilesArea = profilesArea; e.storageArea = storageArea; e.sysLogsArea = sysLogsArea;
        e.rootMasterBtn = rootMasterBtn; e.rootFallbackBtn = rootFallbackBtn; e.readOnlyBtn = readOnlyBtn;
        e.metricValues = metricValues.clone(); e.charts = charts.clone();
        route = prevRoute;
        return e;
    }

    private void refreshEntryValues(PageEntry e) {
        if (e == null || lastStatus == null) return;
        for (Runnable r : e.updaters) { try { r.run(); } catch (Throwable ignored) {} }
    }

    private void trimCache() {
        while (pageCache.size() > PAGE_CACHE_MAX) {
            java.util.Iterator<java.util.Map.Entry<String, PageEntry>> it = pageCache.entrySet().iterator();
            boolean removed = false;
            while (it.hasNext()) {
                PageEntry e = it.next().getValue();
                if (e != activeEntry && (e.view.getParent() == null)) { it.remove(); removed = true; break; }
            }
            if (!removed) break;
        }
    }

    /**
     * 与设置中心 Canvas 完全一致的 iOS Push / Pop 过渡：240ms 真实纳秒计时 + easeOutCubic（1-(1-t)^3），
     * push：旧页左移 340/1280 视差，新页从右侧整屏滑入并在上层覆盖；pop：目标父页在左下侧视差回位，旧页向右滑出并在上层。
     * 页面背景为不透明烘焙磨砂壁纸底，只改 translationX（不动 setClipBounds），配合过渡期间 HARDWARE layer，
     * 硬件层无需重绘、纯 GPU 合成位移；页面视图本身走缓存复用，进入/返回二三级不再临时构建视图树。
     */
    private void renderCurrentAnimated(int dir) {
        final PageEntry oldEntry = activeEntry;
        final PageEntry target = pageCache.get(route);
        PageEntry use = target != null ? target : buildEntry(route);
        if (target == null) { pageCache.put(route, use); trimCache(); }
        activateEntry(use);
        refreshEntryValues(use);
        if (pageHost == null || closed) return;

        if (oldEntry == null || oldEntry.view == use.view || motionReduced()
                || pageHost.getWidth() <= 0 || pageHost.getHeight() <= 0) {
            cancelPageAnimator();
            for (int i = pageHost.getChildCount() - 1; i >= 0; i--) {
                View c = pageHost.getChildAt(i);
                if (c != use.view) { pageHost.removeViewAt(i); c.setLayerType(View.LAYER_TYPE_NONE, null); }
            }
            if (use.view.getParent() != pageHost) pageHost.addView(use.view, new FrameLayout.LayoutParams(-1, -1));
            use.view.setLayerType(View.LAYER_TYPE_NONE, null);
            use.view.setTranslationX(0f);
            postFocusContentFirst();
            return;
        }

        cancelPageAnimator();
        final View oldPage = oldEntry.view;
        final View newPage = use.view;
        if (oldPage.getParent() != pageHost) pageHost.addView(oldPage, 0, new FrameLayout.LayoutParams(-1, -1));
        if (newPage.getParent() != pageHost) pageHost.addView(newPage, new FrameLayout.LayoutParams(-1, -1));
        // 清理 pageHost 里可能残留的其他页（先 detach 再关图层，避免触发在屏整页重绘）
        for (int i = pageHost.getChildCount() - 1; i >= 0; i--) {
            View c = pageHost.getChildAt(i);
            if (c != oldPage && c != newPage) { pageHost.removeViewAt(i); c.setLayerType(View.LAYER_TYPE_NONE, null); }
        }
        oldPage.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        newPage.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        // 与设置中心 Canvas 绘制顺序一致：push 新页盖在旧页上，pop 旧页盖在目标父页上
        if (dir > 0) pageHost.bringChildToFront(newPage);
        else pageHost.bringChildToFront(oldPage);

        final int w = pageHost.getWidth();
        final float parallax = w * (340f / 1280f);
        applyPageSlideFrame(dir, 0f, w, parallax, oldPage, newPage);
        // 起计时前同步交付新页焦点并预热两张硬件层纹理：避免焦点变化在滑入途中打脏图层、避免边滑边建 4K 离屏层
        if (!use.content.isInTouchMode()) {
            View fv = firstFocusableIn(use.content);
            if (fv != null) fv.requestFocus();
        }
        try { oldPage.buildLayer(); newPage.buildLayer(); } catch (Throwable ignored) {}

        final Runnable cleanup = new Runnable() {
            @Override public void run() {
                pageAnimCleanup = null;
                newPage.setTranslationX(0f);
                if (oldPage.getParent() == pageHost && activeEntry != null && activeEntry.view != oldPage) pageHost.removeView(oldPage);
                oldPage.setLayerType(View.LAYER_TYPE_NONE, null);
                oldPage.setTranslationX(0f);
                // newPage 保留 HARDWARE 图层：落位帧不发生图层关闭重绘，下一次转场也可直接作为 oldPage 复用
            }
        };
        pageAnimCleanup = cleanup;
        final long startNs = System.nanoTime();
        final Runnable runner = new Runnable() {
            @Override public void run() {
                if (pageAnimRunner != this) return;
                if (closed) { pageAnimRunner = null; return; }
                float t = Math.min(1f, (System.nanoTime() - startNs) / 1000000f / (float) UiTokens.MOTION_SLIDE_MS);
                float ease = 1f - (1f - t) * (1f - t) * (1f - t);
                applyPageSlideFrame(dir, ease, w, parallax, oldPage, newPage);
                if (t < 1f) {
                    newPage.postOnAnimation(this);
                } else {
                    pageAnimRunner = null;
                    pageAnimCleanup = null;
                    cleanup.run();
                }
            }
        };
        pageAnimRunner = runner;
        newPage.postOnAnimation(runner);
    }

    private static void applyPageSlideFrame(int dir, float ease, int w, float parallax, View oldPage, View newPage) {
        if (dir > 0) {
            oldPage.setTranslationX(-parallax * ease);
            newPage.setTranslationX((1f - ease) * w);
        } else {
            newPage.setTranslationX(-parallax * (1f - ease));
            oldPage.setTranslationX(ease * w);
        }
    }

    private void cancelPageAnimator() {
        pageAnimRunner = null;
        Runnable c = pageAnimCleanup;
        pageAnimCleanup = null;
        if (c != null) c.run();
    }

    /** 进入下一级页面（压栈），支持 3~4 级菜单。 */
    private void navigate(String r) {
        if (r == null || r.equals(route) || closed || closing) return;
        backStack.push(route);
        bannerMode = BANNER_INFO; bannerHoldUntil = 0L;
        route = r;
        page = pageOfRoute(r);
        renderCurrentAnimated(1);
    }

    /** 兼容旧入口：按顶层页面枚举跳转（主页 4 个入口卡 / Dock 诊断中心 直链）。 */
    private void go(int next) {
        if (R_INTRO.equals(route)) completeIntro();
        navigate(routeForPage(next));
    }

    /** 返回上一级；已在诊断中心 Hub 时退出全屏诊断页回主页（Pop 动画）。 */
    private boolean goBack() {
        if (closed || closing) return true;
        completeIntro();
        String nextRoute;
        if (!backStack.isEmpty()) nextRoute = backStack.pop();
        else if (!R_HUB.equals(route)) nextRoute = R_HUB;
        else { closePanel(); return true; }
        bannerMode = BANNER_INFO; bannerHoldUntil = 0L;
        route = nextRoute;
        page = pageOfRoute(nextRoute);
        renderCurrentAnimated(-1);
        return true;
    }

    private void updateHeader() {
        boolean hub = R_HUB.equals(route) || R_INTRO.equals(route);
        // 总页与子页都保留一行非空文本（总页用不换行空格占位），保证标题行高一致，切页时内容不上下跳。
        if (headerTitle != null) headerTitle.setText(hub ? "\u00A0" : currentTitleRes != 0 ? activity.getString(currentTitleRes) : "");
        if (headerMeta != null) headerMeta.setText(hub ? "" : activity.getString(R.string.diag_hub_count_fmt, currentCount));
        if (backBtn != null) backBtn.setVisibility(View.VISIBLE);
    }

    private void setMeta(int titleRes, int count) { currentTitleRes = titleRes; currentCount = count; }

    private int px(float canvasUnits) {
        return Math.round(canvasUnits * activity.getResources().getDisplayMetrics().widthPixels / 1280f);
    }

    private GradientDrawable roundBg(int color, int radiusCanvas) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(px(radiusCanvas));
        return d;
    }

    private StateListDrawable hubRowBg() {
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_pressed}, roundBg(theme.accentSoft, UiTokens.R_MD));
        sl.addState(new int[]{android.R.attr.state_focused}, new FocusPillDrawable(px(UiTokens.R_MD), focusFillColor(), theme.accent, Colors.withAlpha(theme.accent, theme.light ? 46 : 78)));
        sl.addState(new int[]{}, new ColorDrawable(0));
        return sl;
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

    private String s(int res) { return activity.getString(res); }
    private String s(int res, Object... args) { return activity.getString(res, args); }
    private String yesNo(boolean v) { return s(v ? R.string.diag_on : R.string.diag_off); }

    // ---------- Builders: hero card + one group card of rows + footnote + bottom hint bar ----------

    private LinearLayout listCard() {
        LinearLayout card = column();
        card.setPadding(0, dp(4), 0, dp(4));
        card.setBackground(glassBg(card, 0, UiTokens.R_LG));
        return card;
    }

    private void addListCard(LinearLayout card) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 0, 0, dp(2));
        content.addView(card, lp);
    }

    private void addDivider(LinearLayout card) {
        View d = new View(activity);
        d.setBackgroundColor(theme.sep);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        lp.setMargins(px(66f), 0, dp(16), 0);
        card.addView(d, lp);
    }

    /**
     * 设置中心同款列表行：彩色图标方块 + 标题/副标题 + 右侧值（+ chevron）。
     * onClick == null 时为纯信息行（不可聚焦、无 chevron）；返回右侧值 TextView 供状态绑定。
     */
    private TextView addRow(LinearLayout card, boolean divider, int color, int glyph, String title, String sub, String value, Runnable onClick) {
        if (divider) addDivider(card);
        final LinearLayout rv = new LinearLayout(activity);
        rv.setOrientation(LinearLayout.HORIZONTAL);
        rv.setGravity(Gravity.CENTER_VERTICAL);
        boolean clickable = onClick != null;
        rv.setFocusable(clickable);
        rv.setClickable(clickable);
        if (android.os.Build.VERSION.SDK_INT >= 26) rv.setDefaultFocusHighlightEnabled(false);
        rv.setPadding(dp(16), clickable ? dp(12) : dp(10), dp(16), clickable ? dp(12) : dp(10));
        if (clickable) rv.setBackground(hubRowBg());

        if (glyph >= 0) {
            IconTile icon = new IconTile(activity, color, glyph, px(36f));
            rv.addView(icon, new LinearLayout.LayoutParams(px(36f), px(36f)));
        }
        LinearLayout texts = column();
        texts.setFocusable(false); texts.setClickable(false);
        boolean hubList = R_HUB.equals(route) || R_INTRO.equals(route);
        TextView tt = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_TITLE, theme.text, hubList ? 1 : 0);
        tt.setText(title);
        tt.setIncludeFontPadding(false);
        texts.addView(tt);
        if (sub != null && sub.length() > 0) {
            TextView st = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_CAPTION, theme.text2, 0);
            st.setText(sub);
            st.setPadding(0, dp(3), 0, 0);
            texts.addView(st);
        }
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1);
        tlp.setMargins(glyph >= 0 ? px(14f) : px(2f), 0, dp(8), 0);
        rv.addView(texts, tlp);

        TextView val = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_BODY, theme.text2, theme.glass ? 1 : 0);
        val.setText(value == null ? "" : value);
        val.setGravity(Gravity.END);
        val.setMaxLines(2);
        val.setMaxWidth(px(430f));
        rv.addView(val);

        if (clickable) {
            TextView chev = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_TITLE, theme.text3, 1);
            chev.setText("\u203A");
            chev.setPadding(dp(8), 0, dp(2), 0);
            rv.addView(chev);
        }
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.setMargins(dp(4), dp(2), dp(4), dp(2));
        card.addView(rv, rlp);
        if (clickable) rv.setOnClickListener(v -> { clickSound(); onClick.run(); });
        return val;
    }

    private void addFootnote(String text) {
        if (text == null || text.isEmpty()) return;
        TextView f = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_CAPTION, theme.text2, 0);
        f.setText(text);
        f.setPadding(dp(10), dp(12), dp(10), dp(4));
        f.setLineSpacing(dp(2), 1.12f);
        content.addView(f, new LinearLayout.LayoutParams(-1, -2));
    }

    private void addHintBar(String left, String right) {
        LinearLayout bar = row();
        bar.setPadding(dp(18), dp(11), dp(18), dp(11));
        bar.setBackground(glassBg(bar, 4, UiTokens.R_LG));
        TextView l = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_CAPTION, theme.text2, 0);
        l.setText(left);
        TextView r = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_CAPTION, theme.text, 1);
        r.setText(right);
        bar.addView(l, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(r);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(10), 0, dp(6));
        content.addView(bar, lp);
    }

    private String levelShort(String lvl) {
        if (lvl == null || lvl.isEmpty()) return "—";
        if (lvl.startsWith("L1")) return s(R.string.diag_level_l1_short);
        if (lvl.startsWith("L2")) return s(R.string.diag_level_l2_short);
        if (lvl.startsWith("L3")) return s(R.string.diag_level_l3_short);
        return lvl;
    }

    private String onOff(boolean on) { return s(on ? R.string.diag_on : R.string.diag_off); }
    private String yesMark(boolean ok) { return ok ? "✓" : "—"; }

    private String fmtAvailKb(long kb) {
        if (kb <= 0) return "—";
        if (kb >= 1048576L) return String.format(Locale.US, "%.2f GiB", kb / 1048576f);
        return Math.round(kb / 1024f) + " MB";
    }

    // ---------- L1: 诊断中心 Hub（与设置一级页一致：Hero + 单张分组卡 + 脚注 + 底部提示条） ----------
    private void renderHub() {
        setMeta(R.string.diag_hub_title, 0);
        addPageHero(R.string.diag_hub_title, R.string.diag_hub_sub, theme.accent, Icons.GAUGE);
        LinearLayout card = listCard();
        addRow(card, false, theme.green, Icons.CLEAN, s(R.string.diag_hub_row_quick), s(R.string.diag_hub_row_quick_sub), s(R.string.diag_hub_count_7), () -> navigate(R_QUICK));
        TextView vPaths = addRow(card, true, theme.accent, Icons.SHIELD, s(R.string.diag_hub_row_paths), s(R.string.diag_hub_row_paths_sub), "—", () -> navigate(R_PATHS));
        addRow(card, true, theme.orange, Icons.GAUGE, s(R.string.diag_hub_row_health), s(R.string.diag_hub_row_health_sub), s(R.string.diag_hub_count_3), () -> navigate(R_HEALTH));
        addRow(card, true, activity.paletteInstance().purple, Icons.DOC, s(R.string.diag_hub_row_crash), s(R.string.diag_hub_row_crash_sub),
                CrashJournal.hasUnseen(activity) ? s(R.string.diag_hub_badge_unread) : s(R.string.diag_hub_count_records), () -> navigate(R_CRASH));
        addRow(card, true, activity.paletteInstance().indigo, Icons.SLIDERS, s(R.string.diag_hub_row_profile), s(R.string.diag_hub_row_profile_sub), s(R.string.diag_hub_count_2), () -> navigate(R_APPS));
        addRow(card, true, activity.paletteInstance().teal, Icons.SHIELD, s(R.string.diag_hub_row_debloat), s(R.string.diag_hub_row_debloat_sub), s(R.string.diag_hub_row_scan_short), () -> navigate(R_DEBLOAT));
        addListCard(card);

        // 状态脚注（与设置页脚注同样式，动态刷新）
        TextView f = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_CAPTION, theme.text2, 0);
        f.setPadding(dp(10), dp(12), dp(10), dp(4));
        f.setLineSpacing(dp(2), 1.12f);
        f.setText(R.string.diag_hub_footnote);
        content.addView(f, new LinearLayout.LayoutParams(-1, -2));
        final TextView hubStat = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_CAPTION, theme.text, 1);
        hubStat.setPadding(dp(10), dp(6), dp(10), dp(4));
        content.addView(hubStat, new LinearLayout.LayoutParams(-1, -2));
        bindRow(hubStat, st -> activity.getString(R.string.diag_hub_stat_line_fmt,
                levelShort(st.optString("level")), onOff(st.optBoolean("readOnly")), onOff(st.optBoolean("rootEnabled")),
                onOff(st.optBoolean("autoClean")), fmtAvailKb(st.optLong("availKb")),
                st.optLong("cleanableMb"), st.optLong("lastFreedMb")));
        bindRow(vPaths, st -> activity.getString(R.string.diag_hub_val_paths, levelShort(st.optString("level")), onOff(st.optBoolean("readOnly"))));
        addHintBar(s(R.string.diag_hint_nav_exit), s(R.string.diag_hub_title));
        requestStatusRefresh(null);
    }

    // ---------- L2: 清理与体检 ----------
    private void renderQuickRoot() {
        setMeta(R.string.diag_l2_quick_title, 7);
        addPageHero(R.string.diag_l2_quick_title, R.string.diag_l2_quick_sub, theme.green, Icons.CLEAN);
        LinearLayout card = listCard();
        addRow(card, false, theme.accent, Icons.GAUGE, s(R.string.diag_q_checkup), s(R.string.diag_q_checkup_sub), s(R.string.diag_row_run),
                () -> runRemote("panel_do_checkup", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); }));
        addRow(card, true, theme.green, Icons.CLEAN, s(R.string.diag_q_clean_a), s(R.string.diag_q_clean_a_sub), s(R.string.diag_row_run),
                () -> confirm(s(R.string.diag_clean_a), cleanConfirmText(false), s(R.string.diag_confirm),
                        () -> runRemote("panel_clean_a", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); })));
        addRow(card, true, theme.orange, Icons.CLEAN, s(R.string.diag_q_clean_ab), s(R.string.diag_q_clean_ab_sub), s(R.string.diag_row_recommended),
                () -> confirm(s(R.string.diag_clean_ab), cleanConfirmText(true), s(R.string.diag_confirm),
                        () -> runRemote("panel_clean_ab", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); })));
        addRow(card, true, activity.paletteInstance().teal, Icons.BOLT, s(R.string.diag_q_selftest), s(R.string.diag_q_selftest_sub), s(R.string.diag_row_run),
                () -> runRemote("panel_do_selftest", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); }));
        addRow(card, true, activity.paletteInstance().indigo, Icons.CLOCK, s(R.string.diag_q_records), s(R.string.diag_q_records_sub), s(R.string.diag_row_view),
                () -> navigate(R_QUICK_REC));
        addRow(card, true, activity.paletteInstance().purple, Icons.DOC, s(R.string.diag_q_export), s(R.string.diag_q_export_sub), s(R.string.diag_row_export),
                this::export);
        addRow(card, true, theme.red, Icons.SHIELD, s(R.string.diag_q_emergency), s(R.string.diag_q_emergency_sub), s(R.string.diag_row_confirm),
                this::confirmEmergency);
        addListCard(card);
        addFootnote(s(R.string.diag_honesty_explain_short));
        addHintBar(s(R.string.diag_hint_nav_up), s(R.string.diag_l2_quick_title));
        requestStatusRefresh(null);
    }

    // ---------- L3: 清理记录与趋势（实测前后对比 + 图示 + 汇总） ----------
    private void renderQuickRecords() {
        setMeta(R.string.diag_records_title, 8);
        addPageHero(R.string.diag_records_title, R.string.diag_records_sub, activity.paletteInstance().indigo, Icons.CLOCK);
        final CompareBarView bar = new CompareBarView(activity, theme);
        float totalMb = 4096f;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) { android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo(); am.getMemoryInfo(mi); totalMb = Math.max(1f, mi.totalMem / 1048576f); }
        } catch (Throwable ignored) {}
        final float totalMbF = totalMb;
        LinearLayout statCard = column();
        statCard.setPadding(dp(20), dp(14), dp(20), dp(13));
        statCard.setBackground(glassBg(statCard, 0, UiTokens.R_LG));
        TextView statTitle = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_BODY, theme.text2, 1);
        statTitle.setText(R.string.diag_rec_compare_title);
        statCard.addView(statTitle);
        statCard.addView(bar, new LinearLayout.LayoutParams(-1, px(112f)));
        LinearLayout.LayoutParams slp0 = new LinearLayout.LayoutParams(-1, -2);
        slp0.setMargins(0, 0, 0, dp(8));
        content.addView(statCard, slp0);

        LinearLayout card = listCard();
        TextView vBefore = addRow(card, false, theme.accent, Icons.CHIP, s(R.string.diag_rec_before), "", "—", null);
        TextView vAfter = addRow(card, true, theme.green, Icons.CHIP, s(R.string.diag_rec_after), "", "—", null);
        TextView vDelta = addRow(card, true, theme.accent, Icons.GAUGE, s(R.string.diag_rec_delta), s(R.string.diag_rec_delta_sub), "—", null);
        TextView vPss = addRow(card, true, theme.orange, Icons.CLEAN, s(R.string.diag_rec_pss), s(R.string.diag_rec_pss_sub), "—", null);
        TextView vPkgs = addRow(card, true, activity.paletteInstance().teal, Icons.DOC, s(R.string.diag_rec_pkgs), "", "—", null);
        TextView v24 = addRow(card, true, activity.paletteInstance().indigo, Icons.CLOCK, s(R.string.diag_rec_24h), "", "—", null);
        TextView v7 = addRow(card, true, activity.paletteInstance().indigo, Icons.CLOCK, s(R.string.diag_rec_7d), "", "—", null);
        addListCard(card);
        addFootnote(s(R.string.diag_honesty_explain_short));
        addHintBar(s(R.string.diag_hint_nav_back_only), s(R.string.diag_records_title));

        bindRow(vBefore, st -> {
            JSONObject lc = st.optJSONObject("lastClean");
            long kb = lc == null ? 0 : lc.optLong("beforeAvailKb");
            bar.setData((float) (kb / 1024.0), (float) (lc == null ? 0 : lc.optLong("afterAvailKb") / 1024.0), totalMbF,
                    lc == null ? 0 : lc.optInt("availDeltaMiB"));
            return fmtAvailKb(kb);
        });
        bindRow(vAfter, st -> {
            JSONObject lc = st.optJSONObject("lastClean");
            return fmtAvailKb(lc == null ? 0 : lc.optLong("afterAvailKb"));
        });
        bindRow(vDelta, st -> {
            JSONObject lc = st.optJSONObject("lastClean");
            if (lc == null) return "—";
            int d = lc.optInt("availDeltaMiB");
            return (d >= 0 ? "+" : "") + d + " MB";
        });
        bindRow(vPss, st -> {
            JSONObject lc = st.optJSONObject("lastClean");
            return lc == null ? "—" : lc.optInt("freedPssMiB") + " MB";
        });
        bindRow(vPkgs, st -> {
            JSONObject lc = st.optJSONObject("lastClean");
            return lc == null ? "—" : activity.getString(R.string.diag_rec_free_fmt, lc.optInt("cleanedPackages"));
        });
        bindRow(v24, st -> {
            JSONObject t = st.optJSONObject("trend24h");
            return t == null ? "—" : activity.getString(R.string.diag_rec_sum_fmt, t.optInt("runs"), t.optInt("avgFreedPssMiB"));
        });
        bindRow(v7, st -> {
            JSONObject t = st.optJSONObject("trend7d");
            return t == null ? "—" : activity.getString(R.string.diag_rec_sum_fmt, t.optInt("runs"), t.optInt("avgFreedPssMiB"));
        });
        requestStatusRefresh(null);
    }

    // ---------- L2: 双路径与安全 ----------
    private void renderPathsRoot() {
        setMeta(R.string.diag_hub_row_paths, 6);
        addPageHero(R.string.diag_hub_row_paths, R.string.diag_l2_paths_sub, theme.accent, Icons.SHIELD);
        LinearLayout card = listCard();
        TextView vRoot = addRow(card, false, theme.accent, Icons.LOCK, s(R.string.diag_p_root), s(R.string.diag_p_root_sub), "—", this::toggleRootMaster);
        TextView vFb = addRow(card, true, activity.paletteInstance().teal, Icons.SHIELD, s(R.string.diag_p_fallback), s(R.string.diag_p_fallback_sub), "—", this::toggleRootFallback);
        TextView vRo = addRow(card, true, theme.orange, Icons.LOCK, s(R.string.diag_p_readonly), s(R.string.diag_p_readonly_sub), "—", this::toggleReadOnly);
        TextView vCaps = addRow(card, true, activity.paletteInstance().indigo, Icons.GAUGE, s(R.string.diag_p_caps), s(R.string.diag_p_caps_sub), "—", () -> navigate(R_PATHS_CAPS));
        addRow(card, true, theme.green, Icons.REFRESH, s(R.string.diag_p_exit_ro), s(R.string.diag_p_exit_ro_sub), s(R.string.diag_row_run), this::confirmExitReadOnly);
        addRow(card, true, theme.green, Icons.REFRESH, s(R.string.diag_p_clear_fb), s(R.string.diag_p_clear_fb_sub), s(R.string.diag_row_run),
                () -> runRemote("panel_clear_fallback", "status.json", obj -> { showActionToast(obj); requestStatusRefresh(null); }));
        addListCard(card);
        final TextView note = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_CAPTION, theme.text2, 0);
        note.setPadding(dp(10), dp(12), dp(10), dp(4));
        note.setLineSpacing(dp(2), 1.12f);
        content.addView(note, new LinearLayout.LayoutParams(-1, -2));
        bindRow(note, st -> {
            StringBuilder sb = new StringBuilder();
            sb.append(activity.getString(R.string.diag_adb_level_fmt, st.optString("level"), yesNo(st.optBoolean("readOnly")), yesNo(st.optBoolean("rootEnabled"))));
            String banner = st.optString("fallbackBanner", "");
            if (!banner.isEmpty()) sb.append('\n').append(activity.getString(R.string.diag_fallback_banner_fmt, banner));
            if (st.optInt("simulatedL3Sec") > 0) sb.append('\n').append(activity.getString(R.string.diag_sim_active_fmt, st.optInt("simulatedL3Sec")));
            if (st.optBoolean("readOnly")) sb.append('\n').append(s(R.string.diag_read_only_on_hint));
            return sb.toString();
        });
        addHintBar(s(R.string.diag_hint_nav_up), s(R.string.diag_hub_row_paths));
        bindRow(vRoot, st -> onOff(st.optBoolean("rootEnabled")));
        bindRow(vFb, st -> onOff(st.optBoolean("rootFallback")));
        bindRow(vRo, st -> onOff(st.optBoolean("readOnly")));
        bindRow(vCaps, st -> levelShort(st.optString("level")));
        requestStatusRefresh(null);
    }

    private void toggleRootMaster() {
        JSONObject st = lastStatus;
        boolean cur = st != null ? st.optBoolean("rootEnabled") : FeatureFlags.get(activity, FeatureFlags.ROOT_ENABLED);
        if (!cur) {
            confirm(s(R.string.diag_root_master), s(R.string.diag_root_confirm_msg), s(R.string.diag_confirm),
                    () -> runRemote("panel_root_on", "status.json", obj -> {
                        if (obj != null) applyStatus(obj);
                        setBannerStyled(s(R.string.diag_root_on_done), BANNER_SUCCESS, 4000L);
                        requestStatusRefresh(null);
                    }));
        } else {
            FeatureFlags.set(activity, FeatureFlags.ROOT_ENABLED, false);
            activity.sendCommandFromPanel("sync_backend");
            runRemote("panel_root_off", "status.json", obj -> {
                if (obj != null) applyStatus(obj);
                setBannerStyled(s(R.string.diag_root_off_done), BANNER_SUCCESS, 4000L);
                requestStatusRefresh(null);
            });
        }
    }

    private void toggleRootFallback() {
        boolean on = !FeatureFlags.get(activity, FeatureFlags.ROOT_FALLBACK);
        FeatureFlags.set(activity, FeatureFlags.ROOT_FALLBACK, on);
        activity.sendCommandFromPanel("sync_backend");
        setBannerStyled(activity.getString(R.string.diag_applied_fmt, s(R.string.diag_root_fallback), yesNo(on)), BANNER_SUCCESS, 4000L);
        requestStatusRefresh(null);
    }

    private void toggleReadOnly() {
        JSONObject st = lastStatus;
        boolean cur = st != null ? st.optBoolean("readOnly") : FeatureFlags.get(activity, FeatureFlags.READ_ONLY_KEY);
        if (!cur) {
            confirm(s(R.string.diag_read_only_sw), s(R.string.diag_read_only_on_confirm), s(R.string.diag_confirm),
                    () -> runRemote("panel_readonly_on", "status.json", obj -> {
                        if (obj != null) applyStatus(obj);
                        setBannerStyled(s(R.string.diag_read_only_on_done), BANNER_SUCCESS, 4000L);
                        requestStatusRefresh(null);
                    }));
        } else {
            runRemote("panel_readonly_off", "status.json", obj -> {
                if (obj != null) applyStatus(obj);
                setBannerStyled(s(R.string.diag_read_only_off_done), BANNER_SUCCESS, 4000L);
                requestStatusRefresh(null);
            });
        }
    }

    // ---------- L3: 能力探测（真实能力位列表，✓/— 直观展示） ----------
    private void renderPathsCaps() {
        setMeta(R.string.diag_caps_title, 15);
        addPageHero(R.string.diag_caps_title, R.string.diag_caps_sub, activity.paletteInstance().indigo, Icons.GAUGE);
        LinearLayout card = listCard();
        TextView vLvl = addRow(card, false, theme.accent, Icons.SHIELD, s(R.string.diag_caps_level), "", "—", null);
        TextView vTr = addRow(card, true, theme.accent, Icons.BOLT, s(R.string.diag_caps_transport), "", "—", null);
        TextView vAm = addRow(card, true, theme.green, Icons.PLAY, s(R.string.diag_caps_am), "", "—", null);
        TextView vPm = addRow(card, true, theme.green, Icons.PLAY, s(R.string.diag_caps_pm), "", "—", null);
        TextView vDump = addRow(card, true, theme.green, Icons.PLAY, s(R.string.diag_caps_dumpsys), "", "—", null);
        TextView vPing = addRow(card, true, theme.green, Icons.PLAY, s(R.string.diag_caps_ping), "", "—", null);
        TextView vLog = addRow(card, true, theme.green, Icons.PLAY, s(R.string.diag_caps_logcat), "", "—", null);
        TextView vSet = addRow(card, true, theme.green, Icons.PLAY, s(R.string.diag_caps_settings), "", "—", null);
        TextView vDu = addRow(card, true, theme.green, Icons.PLAY, s(R.string.diag_caps_du), "", "—", null);
        TextView vRoot = addRow(card, true, theme.orange, Icons.LOCK, s(R.string.diag_caps_root), "", "—", null);
        TextView vRo = addRow(card, true, theme.orange, Icons.LOCK, s(R.string.diag_p_readonly), "", "—", null);
        TextView vAuto = addRow(card, true, theme.green, Icons.CLEAN, s(R.string.diag_caps_auto), "", "—", null);
        TextView vBeat = addRow(card, true, activity.paletteInstance().teal, Icons.CLOCK, s(R.string.diag_caps_alive), "", "—", null);
        TextView vWatch = addRow(card, true, activity.paletteInstance().teal, Icons.REFRESH, s(R.string.diag_caps_watch), "", "—", null);
        TextView vCir = addRow(card, true, theme.text2, Icons.SHIELD, s(R.string.diag_caps_circuit), "", "—", null);
        TextView vSnap = addRow(card, true, activity.paletteInstance().indigo, Icons.DOC, s(R.string.diag_caps_snap), "", "—", null);
        addListCard(card);
        addFootnote(s(R.string.diag_caps_footnote));
        addHintBar(s(R.string.diag_hint_nav_back_only), s(R.string.diag_caps_title));
        bindRow(vLvl, st -> levelShort(st.optString("level")) + " (" + st.optString("level") + ")");
        bindRow(vTr, st -> st.optString("transport"));
        bindRow(vAm, st -> yesMark(st.optBoolean("am")));
        bindRow(vPm, st -> yesMark(st.optBoolean("pm")));
        bindRow(vDump, st -> yesMark(st.optBoolean("dumpsys")));
        bindRow(vPing, st -> yesMark(st.optBoolean("ping")));
        bindRow(vLog, st -> yesMark(st.optBoolean("logcat")));
        bindRow(vSet, st -> yesMark(st.optBoolean("settings")));
        bindRow(vDu, st -> yesMark(st.optBoolean("du")));
        bindRow(vRoot, st -> onOff(st.optBoolean("rootEnabled")) + " / " + onOff(st.optBoolean("rootGranted")));
        bindRow(vRo, st -> onOff(st.optBoolean("readOnly")));
        bindRow(vAuto, st -> onOff(st.optBoolean("autoClean")));
        bindRow(vBeat, st -> { long a = st.optLong("heartbeatAgeSec", -1); return a < 0 ? "—" : activity.getString(R.string.diag_caps_ago_fmt, a); });
        bindRow(vWatch, st -> onOff(st.optBoolean("watchdogAuto")) + " · " + st.optInt("watchdogRestarts1h") + " 次/时");
        bindRow(vCir, st -> st.optInt("circuitOpen") + " 个");
        bindRow(vSnap, st -> st.optInt("restorableCount") + " 项");
        requestStatusRefresh(null);
    }

    // ---------- L2: 健康与网络 ----------
    private void renderHealthRoot() {
        setMeta(R.string.diag_l2_health_title, 3);
        addPageHero(R.string.diag_l2_health_title, R.string.diag_l2_health_sub, theme.orange, Icons.GAUGE);
        LinearLayout card = listCard();
        addRow(card, false, theme.accent, Icons.GAUGE, s(R.string.diag_h_net_title), s(R.string.diag_h_net_sub), s(R.string.diag_row_view), () -> navigate(R_HEALTH_NET));
        addRow(card, true, theme.orange, Icons.BOLT, s(R.string.diag_h_therm_title), s(R.string.diag_h_therm_sub), s(R.string.diag_row_view), () -> navigate(R_HEALTH_THERM));
        addRow(card, true, activity.paletteInstance().indigo, Icons.SPEED, s(R.string.diag_h_afr_title), s(R.string.diag_h_afr_sub), s(R.string.diag_row_view), () -> navigate(R_HEALTH_AFR));
        addListCard(card);
        addHintBar(s(R.string.diag_hint_nav_up), s(R.string.diag_l2_health_title));
        requestStatusRefresh(null);
    }

    // ---------- L3: 网络与 DNS ----------
    private void renderHealthNet() {
        setMeta(R.string.diag_h_net_title, 9);
        addPageHero(R.string.diag_h_net_title, R.string.diag_h_net_sub, theme.accent, Icons.GAUGE);
        LinearLayout card = listCard();
        TextView vGw = addRow(card, false, theme.accent, Icons.GAUGE, s(R.string.diag_h_gateway), "", "—", null);
        TextView vDns = addRow(card, true, theme.accent, Icons.GAUGE, s(R.string.diag_h_dns), "", "—", null);
        TextView vJit = addRow(card, true, activity.paletteInstance().teal, Icons.SPEED, s(R.string.diag_h_jitter), "", "—", null);
        TextView vLoss = addRow(card, true, theme.orange, Icons.GAUGE, s(R.string.diag_h_loss), "", "—", null);
        TextView vRes = addRow(card, true, activity.paletteInstance().teal, Icons.CLOCK, s(R.string.diag_h_resolve), "", "—", null);
        TextView vVer = addRow(card, true, theme.green, Icons.DOC, s(R.string.diag_h_verdict), "", "—", null);
        TextView vPdns = addRow(card, true, theme.text2, Icons.LOCK, s(R.string.diag_h_private_dns), "", "—", null);
        addRow(card, true, theme.accent, Icons.REFRESH, s(R.string.diag_h_net_probe), s(R.string.diag_h_net_probe_sub), s(R.string.diag_row_run),
                () -> runRemote("panel_network", "network.json", obj -> renderNetInto(obj, vGw, vDns, vJit, vLoss, vRes, vVer, vPdns)));
        addRow(card, true, activity.paletteInstance().indigo, Icons.LOCK, s(R.string.diag_h_dns_set), s(R.string.diag_h_dns_set_sub), s(R.string.diag_row_edit), this::showDnsEditor);
        addListCard(card);
        addFootnote(s(R.string.diag_caps_footnote));
        addHintBar(s(R.string.diag_hint_nav_up), s(R.string.diag_h_net_title));
        runRemoteSilent("panel_network", "network.json", obj -> renderNetInto(obj, vGw, vDns, vJit, vLoss, vRes, vVer, vPdns));
    }

    private void renderNetInto(JSONObject obj, TextView vGw, TextView vDns, TextView vJit, TextView vLoss, TextView vRes, TextView vVer, TextView vPdns) {
        if (closed || !R_HEALTH_NET.equals(route) || obj == null) return;
        if (vPdns != null) {
            String pd = obj.isNull("privateDns") ? "" : obj.optString("privateDns", "").trim();
            vPdns.setText(pd.isEmpty() || "null".equalsIgnoreCase(pd) ? s(R.string.diag_h_none) : pd);
        }
        JSONObject sm = obj.optJSONObject("summary");
        if (sm == null) {
            String note = obj.isNull("note") ? "" : obj.optString("note", "").trim();
            if (vVer != null) vVer.setText(note.isEmpty() || "null".equalsIgnoreCase(note) ? s(R.string.diag_unavailable) : note);
            return;
        }
        double gw = num(sm, "gatewayMs"), dns = num(sm, "dnsMs"), jit = num(sm, "jitterMs"), loss = num(sm, "lossPct"), res = num(sm, "dnsResolveMs");
        String verdictCode = sm.optString("verdict");
        String vText = "4K_READY".equals(verdictCode) ? s(R.string.diag_net_verdict_4k)
                : "HD_1080".equals(verdictCode) ? s(R.string.diag_net_verdict_hd)
                : "OFFLINE".equals(verdictCode) ? s(R.string.diag_net_verdict_offline) : s(R.string.diag_net_verdict_bad);
        if (vGw != null) vGw.setText(activity.getString(R.string.diag_unit_ms, fmtNum(gw, 1)));
        if (vDns != null) vDns.setText(activity.getString(R.string.diag_unit_ms, fmtNum(dns, 1)));
        if (vJit != null) vJit.setText(activity.getString(R.string.diag_unit_ms, fmtNum(jit, 1)));
        if (vLoss != null) vLoss.setText(activity.getString(R.string.diag_unit_pct, fmtNum(loss, 0)));
        if (vRes != null) vRes.setText(activity.getString(R.string.diag_unit_ms, fmtNum(res, 0)));
        if (vVer != null) vVer.setText(activity.getString(R.string.diag_verdict_fmt, vText, verdictCode));
        // Feed the home page network trend with real measured gateway latency.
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
        IosDialog.show(activity, s(R.string.diag_h_dns_set), s(R.string.diag_dns_dialog_hint), et,
                s(R.string.diag_confirm), s(R.string.diag_cancel),
                () -> {
                    String v = et.getText().toString().trim();
                    confirm(s(R.string.diag_h_dns_set), activity.getString(R.string.diag_dns_confirm_fmt, v), s(R.string.diag_confirm), () -> {
                        String b64 = android.util.Base64.encodeToString(v.getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
                        runRemote("panel_dns_set:" + b64, "action.json", o -> {
                            showActionToast(o);
                            if (R_HEALTH_NET.equals(route)) renderCurrent();
                        });
                    });
                }, null, et);
    }

    // ---------- L3: 散热状态 ----------
    private void renderHealthTherm() {
        setMeta(R.string.diag_h_therm_title, 5);
        addPageHero(R.string.diag_h_therm_title, R.string.diag_h_therm_sub, theme.orange, Icons.BOLT);
        LinearLayout card = listCard();
        TextView vCpu = addRow(card, false, theme.orange, Icons.CHIP, s(R.string.diag_h_cpu_temp), "", "—", null);
        TextView vGpu = addRow(card, true, theme.orange, Icons.CHIP, s(R.string.diag_h_gpu_temp), "", "—", null);
        TextView vLvl = addRow(card, true, theme.green, Icons.SHIELD, s(R.string.diag_h_pressure), "", "—", null);
        TextView vPatrol = addRow(card, true, theme.accent, Icons.CLOCK, s(R.string.diag_h_patrol), "", "—", null);
        addRow(card, true, theme.accent, Icons.REFRESH, s(R.string.diag_h_therm_probe), s(R.string.diag_h_therm_probe_sub), s(R.string.diag_row_run),
                () -> runRemote("panel_thermal", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); }));
        addListCard(card);
        addFootnote(s(R.string.diag_h_therm_note));
        addHintBar(s(R.string.diag_hint_nav_up), s(R.string.diag_h_therm_title));
        bindRow(vCpu, st -> { int c = st.optInt("cpuC10", 0); return c > 0 ? String.format(Locale.US, "%.1f °C", c / 10f) : "—"; });
        bindRow(vGpu, st -> { int c = st.optInt("gpuC10", 0); return c > 0 ? String.format(Locale.US, "%.1f °C", c / 10f) : "—"; });
        bindRow(vLvl, st -> {
            int[] lv = {R.string.diag_thermal_normal, R.string.diag_thermal_light, R.string.diag_thermal_moderate,
                    R.string.diag_thermal_severe, R.string.diag_thermal_critical, R.string.diag_thermal_emergency, R.string.diag_thermal_shutdown};
            int t = st.optInt("thermalStatus", 0);
            return s(t >= 0 && t < lv.length ? lv[t] : R.string.diag_thermal_unknown);
        });
        bindRow(vPatrol, st -> { int p = st.optInt("patrolSec", 0); return p > 0 ? activity.getString(R.string.diag_h_patrol_fmt, p) : "—"; });
        requestStatusRefresh(null);
    }

    // ---------- L3: 刷新率 AFR ----------
    private void renderHealthAfr() {
        setMeta(R.string.diag_h_afr_title, 6);
        addPageHero(R.string.diag_h_afr_title, R.string.diag_h_afr_sub, activity.paletteInstance().indigo, Icons.SPEED);
        LinearLayout card = listCard();
        TextView vScreen = addRow(card, false, activity.paletteInstance().indigo, Icons.SPEED, s(R.string.diag_h_screen_fps), "", "—", null);
        TextView vContent = addRow(card, true, theme.accent, Icons.SPEED, s(R.string.diag_h_content_fps), "", "—", null);
        TextView vMode = addRow(card, true, activity.paletteInstance().teal, Icons.SLIDERS, s(R.string.diag_h_afr_mode), "", "—", null);
        TextView vVerdict = addRow(card, true, theme.green, Icons.DOC, s(R.string.diag_h_verdict), "", "—", null);
        addRow(card, true, theme.accent, Icons.REFRESH, s(R.string.diag_h_afr_auto), s(R.string.diag_h_afr_auto_sub), s(R.string.diag_row_run),
                () -> runRemote("panel_afr", "afr.json", obj -> renderAfrInto(obj, vScreen, vContent, vMode, vVerdict)));
        addRow(card, true, activity.paletteInstance().indigo, Icons.SLIDERS, s(R.string.diag_h_afr_set), s(R.string.diag_h_afr_set_sub), s(R.string.diag_row_edit), this::showAfrChooser);
        addListCard(card);
        addFootnote(s(R.string.diag_h_afr_note));
        addHintBar(s(R.string.diag_hint_nav_up), s(R.string.diag_h_afr_title));
        runRemoteSilent("panel_afr", "afr.json", obj -> renderAfrInto(obj, vScreen, vContent, vMode, vVerdict));
    }

    private void renderAfrInto(JSONObject obj, TextView vScreen, TextView vContent, TextView vMode, TextView vVerdict) {
        if (closed || !R_HEALTH_AFR.equals(route) || obj == null) return;
        if (vScreen != null) vScreen.setText(activity.getString(R.string.diag_unit_hz, fmtNum(num(obj, "screenFps"), 2)));
        if (vContent != null) vContent.setText(activity.getString(R.string.diag_unit_fps, fmtNum(num(obj, "contentFps"), 2)));
        if (vMode != null) vMode.setText(obj.optString("afrMode", "—"));
        if (vVerdict != null) vVerdict.setText(obj.optString("verdict", "—"));
    }

    private void showAfrChooser() {
        runRemote("panel_afr", "afr.json", info -> {
            String cur = info.optString("afrMode", "0");
            LinearLayout box = column();
            box.addView(label(R.string.diag_afr_choose, DesignTokens.SMALL_SP, theme.text2));
            final OverlayScaffold[] holder = new OverlayScaffold[1];
            final Button[] first = new Button[1];
            for (int m = 0; m <= 2; m++) {
                final int mode = m;
                Button b = buttonText(activity.getString(R.string.diag_afr_mode_btn_fmt, m), v -> {
                    Runnable go = () -> confirm(s(R.string.diag_afr_set_entry),
                            activity.getString(R.string.diag_afr_set_confirm, mode, cur),
                            s(R.string.diag_confirm), () -> runRemote("panel_afr_set:" + mode, "action.json", o -> {
                                showActionToast(o);
                                if (R_HEALTH_AFR.equals(route)) renderCurrent();
                            }));
                    if (holder[0] != null) holder[0].dismiss(go); else go.run();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.setMargins(0, dp(4), 0, dp(4));
                box.addView(b, lp);
                if (m == 0) first[0] = b;
            }
            holder[0] = IosDialog.show(activity, s(R.string.diag_afr_set_entry), null, box,
                    null, s(R.string.diag_cancel), null, null, first[0]);
        });
    }

    // ---------- L2: 崩溃与记录 ----------
    private void renderCrashRoot() {
        setMeta(R.string.diag_l2_crashes_title, 3);
        addPageHero(R.string.diag_l2_crashes_title, R.string.diag_l2_crashes_sub, activity.paletteInstance().purple, Icons.DOC);
        LinearLayout card = listCard();
        TextView vList = addRow(card, false, activity.paletteInstance().purple, Icons.DOC, s(R.string.diag_c_list), s(R.string.diag_c_list_sub), "—", () -> navigate(R_CRASH_LIST));
        addRow(card, true, theme.accent, Icons.DOC, s(R.string.diag_q_export), s(R.string.diag_c_export_sub), s(R.string.diag_row_export), this::export);
        addRow(card, true, theme.red, Icons.CLEAN, s(R.string.diag_c_clear), s(R.string.diag_c_clear_sub), s(R.string.diag_row_confirm),
                () -> confirm(s(R.string.diag_clear), s(R.string.diag_clear_confirm), s(R.string.diag_confirm),
                        () -> worker.execute(() -> {
                            boolean cleared = CrashJournal.clear(activity.getApplicationContext());
                            main.post(() -> {
                                if (closed) return;
                                feedback((cleared ? "✓ " : "✗ ") + s(cleared ? R.string.diag_clear_done : R.string.diag_action_error));
                                if (R_CRASH.equals(route) || R_CRASH_LIST.equals(route)) renderCurrent();
                            });
                        })));
        addListCard(card);
        addHintBar(s(R.string.diag_hint_nav_up), s(R.string.diag_l2_crashes_title));
        worker.execute(() -> {
            List<File> files = CrashJournal.records(activity.getApplicationContext());
            main.post(() -> { if (!closed && vList != null) vList.setText(activity.getString(R.string.diag_c_records_count_fmt, files.size())); });
        });
    }

    private void renderCrashList() {
        setMeta(R.string.diag_c_list_title, 0);
        addPageHero(R.string.diag_c_list_title, R.string.diag_c_list_sub, activity.paletteInstance().purple, Icons.DOC);
        LinearLayout card = listCard();
        addListCard(card);
        final int token = generation;
        worker.execute(() -> {
            List<File> files = CrashJournal.records(activity.getApplicationContext());
            if (!files.isEmpty()) CrashJournal.markSeen(activity.getApplicationContext(), files.get(files.size() - 1).getName());
            main.post(() -> {
                if (closed || generation != token || !R_CRASH_LIST.equals(route)) return;
                card.removeAllViews();
                if (files.isEmpty()) {
                    addRow(card, false, theme.green, Icons.DOC, s(R.string.diag_c_empty), s(R.string.diag_c_empty_sub), "", null);
                    addFootnote(s(R.string.diag_c_empty_sub));
                } else {
                    for (int i = files.size() - 1; i >= 0; i--) {
                        final File f = files.get(i);
                        String when = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(new Date(recordTime(f)));
                        addRow(card, i != files.size() - 1, activity.paletteInstance().purple, Icons.DOC,
                                activity.getString(R.string.diag_c_record_fmt, when), f.getName(), s(R.string.diag_row_view), () -> showRecord(f));
                    }
                    addFootnote(s(R.string.diag_c_list_sub));
                }
                addHintBar(s(R.string.diag_hint_nav_back_only), s(R.string.diag_c_list_title));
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
                    IosDialog.show(activity, s(R.string.diag_l2_crashes_title), null, scroller,
                            s(R.string.diag_copy_id), s(R.string.diag_close),
                            () -> {
                                String name = file.getName();
                                if (name.length() > 24) {
                                    ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                                    if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("TVGuard event", name.substring(20, name.length() - 4)));
                                    feedback("✓ " + s(R.string.diag_copied_id));
                                }
                            }, null);
                });
            } catch (Exception ignored) {
                main.post(() -> { if (!closed) feedback("✗ " + s(R.string.diag_action_error)); });
            }
        });
    }

    // ---------- L2: 应用与存储 ----------
    private void renderAppsRoot() {
        setMeta(R.string.diag_hub_group_apps, 2);
        addPageHero(R.string.diag_hub_group_apps, R.string.diag_l2_profile_sub, activity.paletteInstance().indigo, Icons.SLIDERS);
        LinearLayout card = listCard();
        addRow(card, false, activity.paletteInstance().indigo, Icons.SLIDERS, s(R.string.diag_a_profiles), s(R.string.diag_a_profiles_sub), s(R.string.diag_row_scan), () -> navigate(R_APPS_PROFILES));
        addRow(card, true, activity.paletteInstance().teal, Icons.CHIP, s(R.string.diag_a_storage), s(R.string.diag_a_storage_sub), s(R.string.diag_row_scan), () -> navigate(R_APPS_STORAGE));
        addListCard(card);
        addHintBar(s(R.string.diag_hint_nav_up), s(R.string.diag_hub_group_apps));
        requestStatusRefresh(null);
    }

    private void renderAppsProfiles() {
        setMeta(R.string.diag_a_profiles, 0);
        addPageHero(R.string.diag_a_profiles, R.string.diag_a_profiles_sub, activity.paletteInstance().indigo, Icons.SLIDERS);
        LinearLayout card = listCard();
        addListCard(card);
        addHintBar(s(R.string.diag_hint_nav_up), s(R.string.diag_a_profiles));
        if (!FeatureFlags.get(activity, FeatureFlags.APP_PROFILES)) {
            addRow(card, false, theme.accent, Icons.SLIDERS, s(R.string.diag_a_enable), s(R.string.diag_a_enable_sub), s(R.string.diag_row_scan),
                    () -> confirm(s(R.string.diag_a_enable), s(R.string.diag_ff_high_risk_confirm, s(R.string.diag_a_enable)), s(R.string.diag_on), () -> {
                        FeatureFlags.set(activity, FeatureFlags.APP_PROFILES, true);
                        activity.sendCommandFromPanel("sync_backend");
                        renderCurrent();
                    }));
            return;
        }
        runRemoteSilent("panel_profiles", "profiles.json", obj -> main.post(() -> {
            if (closed || !R_APPS_PROFILES.equals(route)) return;
            card.removeAllViews();
            JSONArray arr = obj.optJSONArray("items");
            int n = arr == null ? 0 : arr.length();
            if (n == 0) {
                addRow(card, false, theme.text2, Icons.DOC, s(R.string.diag_empty_profiles), "", "", null);
                return;
            }
            for (int i = 0; i < n; i++) {
                JSONObject p = arr.optJSONObject(i);
                if (p == null) continue;
                final String pkg = p.optString("pkg");
                JSONArray tags = p.optJSONArray("tags");
                StringBuilder tb = new StringBuilder();
                if (tags != null) for (int k = 0; k < tags.length(); k++) { if (tb.length() > 0) tb.append(','); tb.append(tags.optString(k)); }
                String sub = activity.getString(R.string.diag_a_profile_row_fmt, tb.toString(), p.optString("action"), p.optInt("procs"), p.optInt("fgSvc"), p.optInt("cacheMiB"));
                addRow(card, i > 0, activity.paletteInstance().indigo, Icons.SLIDERS, p.optString("label"), sub, s(R.string.diag_a_bg_limit), () -> {
                    boolean canLimit = FeatureFlags.get(activity, FeatureFlags.BG_LIMIT_ADVICE);
                    if (!canLimit) { feedback(s(R.string.diag_quick_flags_off)); return; }
                    confirm(s(R.string.diag_a_bg_limit), activity.getString(R.string.diag_bg_limit_confirm, pkg), s(R.string.diag_confirm), () -> {
                        runRemote("panel_bg_limit:" + pkg, "action.json", o -> { showActionDialog(o); if (R_APPS_PROFILES.equals(route)) renderCurrent(); });
                    });
                });
            }
        }));
    }

    private void renderAppsStorage() {
        setMeta(R.string.diag_a_storage, 0);
        addPageHero(R.string.diag_a_storage, R.string.diag_a_storage_sub, activity.paletteInstance().teal, Icons.CHIP);
        LinearLayout card = listCard();
        addListCard(card);
        addHintBar(s(R.string.diag_hint_nav_up), s(R.string.diag_a_storage));
        runRemoteSilent("panel_storage", "storage.json", obj -> main.post(() -> {
            if (closed || !R_APPS_STORAGE.equals(route)) return;
            card.removeAllViews();
            addRow(card, false, theme.accent, Icons.CHIP, s(R.string.diag_a_storage_total), "", obj.optLong("totalMiB") + " MB", null);
            addRow(card, true, theme.green, Icons.CHIP, s(R.string.diag_a_storage_free), "", obj.optLong("freeMiB") + " MB", null);
            addRow(card, true, theme.orange, Icons.CLEAN, s(R.string.diag_a_storage_cache), "", obj.optLong("cacheSumMiB") + " MB", null);
            addRow(card, true, theme.text2, Icons.DOC, s(R.string.diag_a_storage_residue), "", activity.getString(R.string.diag_a_storage_residue_fmt, obj.optInt("residueCount")), null);
            JSONArray arr = obj.optJSONArray("items");
            int n = arr == null ? 0 : arr.length();
            for (int i = 0; i < n; i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) continue;
                String sub = activity.getString(R.string.diag_a_storage_row_sub, it.optLong("cacheMiB"), it.optLong("dataMiB"), it.optLong("apkMiB"));
                addRow(card, true, activity.paletteInstance().teal, Icons.DOC, it.optString("label"), sub, "", null);
            }
        }));
    }

    // ---------- L2: 卸载审查 ----------
    private void renderDebloatRoot() {
        setMeta(R.string.diag_l2_debloat_title, 5);
        addPageHero(R.string.diag_l2_debloat_title, R.string.diag_l2_debloat_sub, activity.paletteInstance().teal, Icons.SHIELD);
        LinearLayout card = listCard();
        addRow(card, false, activity.paletteInstance().teal, Icons.SHIELD, s(R.string.diag_d_scan), s(R.string.diag_d_scan_sub), s(R.string.diag_row_view), () -> navigate(R_DEBLOAT_LIST));
        addRow(card, true, theme.accent, Icons.GAUGE, s(R.string.diag_d_gate), s(R.string.diag_d_gate_sub), s(R.string.diag_row_run),
                () -> runRemote("panel_debloat_gates", "gates.json", obj -> showGateResults(obj)));
        addRow(card, true, activity.paletteInstance().indigo, Icons.DOC, s(R.string.diag_d_deny), s(R.string.diag_d_deny_sub), s(R.string.diag_row_edit), this::showDenyEditor);
        addRow(card, true, theme.green, Icons.REFRESH, s(R.string.diag_d_restore_all), s(R.string.diag_d_restore_all_sub), s(R.string.diag_row_restore),
                () -> confirm(s(R.string.diag_debloat_restore_all), s(R.string.diag_restore_all_confirm_msg), s(R.string.diag_confirm),
                        () -> runRemote("panel_debloat_restore_all", "action.json", obj -> { showActionDialog(obj); if (R_DEBLOAT.equals(route) || R_DEBLOAT_LIST.equals(route)) renderCurrent(); })));
        TextView vSw = addRow(card, true, theme.text2, Icons.SLIDERS, s(R.string.diag_d_switch), s(R.string.diag_d_switch_sub), "—", () -> {
            boolean on = !FeatureFlags.get(activity, FeatureFlags.DEBLOAT_REVIEW);
            Runnable apply = () -> {
                FeatureFlags.set(activity, FeatureFlags.DEBLOAT_REVIEW, on);
                activity.sendCommandFromPanel("sync_backend");
                setBannerStyled(activity.getString(R.string.diag_applied_fmt, s(R.string.diag_d_switch), yesNo(on)), BANNER_SUCCESS, 4000L);
                renderCurrent();
            };
            if (on) confirm(s(R.string.diag_d_switch), s(R.string.diag_ff_high_risk_confirm, s(R.string.diag_d_switch)), s(R.string.diag_on), apply::run);
            else apply.run();
        });
        addListCard(card);
        addFootnote(s(R.string.diag_debloat_flag_off_hint));
        addHintBar(s(R.string.diag_hint_nav_up), s(R.string.diag_l2_debloat_title));
        bindRow(vSw, st -> onOff(st.optBoolean("debloatEnabled")));
        if (lastStatus == null) vSw.setText(onOff(FeatureFlags.get(activity, FeatureFlags.DEBLOAT_REVIEW)));
        requestStatusRefresh(null);
    }

    private void showGateResults(JSONObject obj) {
        StringBuilder sb = new StringBuilder(s(R.string.diag_gate_selfcheck) + "\n");
        JSONArray arr = obj == null ? null : obj.optJSONArray("items");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) continue;
                sb.append('\n').append(activity.getString(R.string.diag_gate_row_fmt, it.optString("pkg"),
                        s(it.optBoolean("allowed") ? R.string.diag_gate_pass : R.string.diag_gate_block), it.optString("code")));
            }
        }
        buildDialog(s(R.string.diag_d_gate), sb.toString(), null, s(R.string.diag_close), null, null, null);
    }

    private void renderDebloatList() {
        setMeta(R.string.diag_d_list_title, 0);
        addPageHero(R.string.diag_d_list_title, R.string.diag_d_list_sub, activity.paletteInstance().teal, Icons.SHIELD);
        LinearLayout card = listCard();
        addListCard(card);
        addHintBar(s(R.string.diag_hint_nav_up), s(R.string.diag_d_list_title));
        runRemoteSilent("panel_debloat_scan", "debloat.json", obj -> main.post(() -> {
            if (closed || !R_DEBLOAT_LIST.equals(route) || obj == null) return;
            card.removeAllViews();
            boolean enabledFlag = obj.optBoolean("enabled");
            int row = 0;
            JSONArray snaps = obj.optJSONArray("snapshots");
            if (snaps != null) {
                for (int i = 0; i < Math.min(12, snaps.length()); i++) {
                    JSONObject sn = snaps.optJSONObject(i);
                    if (sn == null) continue;
                    final String id = sn.optString("id");
                    addRow(card, row++ > 0, theme.green, Icons.REFRESH, activity.getString(R.string.diag_d_snap_row_fmt, sn.optString("kind") + ":" + sn.optString("target")), "", s(R.string.diag_d_restore),
                            () -> runRemote("panel_debloat_restore_snap:" + id, "action.json", o -> {
                                showActionToast(o);
                                if (R_DEBLOAT_LIST.equals(route)) renderCurrent();
                            }));
                }
            }
            if (!enabledFlag) {
                addRow(card, row > 0, theme.orange, Icons.SHIELD, s(R.string.diag_d_need_flag), s(R.string.diag_d_need_flag_sub), s(R.string.diag_d_enable_btn),
                        () -> confirm(s(R.string.diag_d_enable_btn), s(R.string.diag_ff_high_risk_confirm, s(R.string.diag_d_switch)), s(R.string.diag_on), () -> {
                            FeatureFlags.set(activity, FeatureFlags.DEBLOAT_REVIEW, true);
                            activity.sendCommandFromPanel("sync_backend");
                            renderCurrent();
                        }));
                return;
            }
            JSONArray items = obj.optJSONArray("items");
            int n = items == null ? 0 : items.length();
            if (n == 0) {
                addRow(card, row > 0, theme.text2, Icons.DOC, s(R.string.diag_empty_debloat), "", "", null);
                return;
            }
            for (int i = 0; i < n; i++) {
                JSONObject j = items.optJSONObject(i);
                if (j == null) continue;
                final String pkg = j.optString("pkg");
                boolean en = j.optBoolean("enabled"), gateOk = j.optBoolean("ok");
                String state = s(en ? R.string.diag_d_enabled : R.string.diag_d_not_enabled) + " · "
                        + (gateOk ? s(R.string.diag_d_gate_pass) : s(R.string.diag_d_gate_block) + ":" + j.optString("gate"));
                addRow(card, row++ > 0, activity.paletteInstance().teal, Icons.SHIELD, j.optString("label"), pkg + " · " + state,
                        en && gateOk ? s(R.string.diag_row_disable) : "", () -> showDebloatItem(j, enabledFlag));
            }
        }));
    }

    private void showDebloatItem(JSONObject j, boolean flagOn) {
        final String pkg = j.optString("pkg"), label = j.optString("label");
        boolean en = j.optBoolean("enabled"), gateOk = j.optBoolean("ok");
        boolean canDisable = en && gateOk && flagOn;
        String msg = pkg + "\n" + (en ? s(R.string.diag_d_enabled) : s(R.string.diag_d_not_enabled)) + " · "
                + (gateOk ? s(R.string.diag_d_gate_pass) : s(R.string.diag_d_gate_block) + ":" + j.optString("gate"));
        IosDialog.show(activity, label, msg, null,
                canDisable ? s(R.string.diag_debloat_disable_entry) : null, s(R.string.diag_cancel),
                canDisable ? () -> confirm(pkg, activity.getString(R.string.diag_d_confirm_msg, pkg), s(R.string.diag_confirm),
                        () -> runRemote("panel_debloat_disable:" + pkg, "action.json", o -> {
                            showActionDialog(o);
                            if (R_DEBLOAT_LIST.equals(route)) renderCurrent();
                        })) : null, null);
    }

    private void showDenyEditor() {
        final EditText et = new EditText(activity);
        et.setSingleLine(false); et.setMinLines(2);
        inputBox(et);
        et.setHint(R.string.diag_debloat_deny_hint);
        runRemoteSilent("panel_debloat_scan", "debloat.json", obj -> main.post(() -> {
            et.setText(obj.optString("customDeny", "")); et.setSelection(et.getText().length());
        }));
        IosDialog.show(activity, s(R.string.diag_d_deny), s(R.string.diag_debloat_deny_hint), et,
                s(R.string.diag_confirm), s(R.string.diag_cancel),
                () -> {
                    String b64 = android.util.Base64.encodeToString(et.getText().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
                    runRemote("panel_debloat_deny:" + b64, "action.json", o -> {
                        toast(R.string.diag_debloat_deny_saved);
                        if (R_DEBLOAT_LIST.equals(route)) renderCurrent();
                    });
                }, null, et);
    }

    // ---------- INTRO ----------
    private void renderIntro() {
        setMeta(R.string.diag_intro_title1, 0);
        TextView t = label(R.string.diag_intro_title1, DesignTokens.TITLE_SP, theme.text);
        t.setTypeface(UiTokens.typeface(2));
        content.addView(t);
        content.addView(label(R.string.diag_intro_body1, DesignTokens.BODY_SP, theme.text));
        content.addView(label(R.string.diag_intro_safe_note, DesignTokens.SMALL_SP, theme.text2));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(260), -2);
        blp.setMargins(0, dp(UiTokens.SP4), 0, dp(UiTokens.SP2));
        Button goHome = button(R.string.diag_start, v -> closePanel());
        content.addView(goHome, blp);
        goHome.post(goHome::requestFocus);
    }

    /**
     * 清理前后可用内存对比（实测数字可视化，嵌入玻璃卡内）：柔和渐变圆角条 + 细轨道 + 差值胶囊 + 数值滚动动画，
     * 浅色/深色都使用克制的低饱和灰与苹果绿，避免粗重色块。
     */
    private static final class CompareBarView extends View {
        private final DiagTheme th;
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Paint bold = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float beforeMb, afterMb, totalMb = 4096f, anim = 0f;
        private int deltaMb;
        private final float dmDensity, dmScaled;
        private android.animation.ValueAnimator animator;
        CompareBarView(Context c, DiagTheme th) {
            super(c); this.th = th;
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            dmDensity = dm.density; dmScaled = dm.scaledDensity;
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        void setData(float before, float after, float total, int delta) {
            beforeMb = Math.max(0f, before); afterMb = Math.max(0f, after);
            totalMb = Math.max(1f, Math.max(total, Math.max(before, after) * 1.06f));
            deltaMb = delta;
            if (animator != null) animator.cancel();
            if (isAttachedToWindow()) {
                animator = android.animation.ValueAnimator.ofFloat(0f, 1f);
                animator.setDuration(520L);
                animator.setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f));
                animator.addUpdateListener(a -> { anim = (float) a.getAnimatedValue(); invalidate(); });
                animator.start();
            } else { anim = 1f; invalidate(); }
        }
        private float dp(float v) { return v * dmDensity; }
        private int blendColor(int a, int b, float t) { return Colors.blend(a, b, t); }
        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float ts = UiTokens.textSizeSp(getContext(), 14f) * dmScaled;
            text.setTextSize(ts); text.setTypeface(UiTokens.typeface(0));
            bold.setTextSize(UiTokens.textSizeSp(getContext(), 15f) * dmScaled); bold.setTypeface(UiTokens.typeface(2));
            float labelH = ts * 1.5f;
            float barH = dp(9f);
            float gap = dp(9f);
            float blockH = labelH + dp(5f) + barH + gap;
            float top = Math.max(0f, (h - blockH * 2f) / 2f);
            drawBlock(canvas, 0f, top, w, getContext().getString(R.string.diag_rec_before_short), beforeMb, false, deltaMb, labelH, barH, ts);
            drawBlock(canvas, 0f, top + blockH, w, getContext().getString(R.string.diag_rec_after_short), afterMb, true, deltaMb, labelH, barH, ts);
        }
        private void drawBlock(Canvas canvas, float l, float t, float r, String label, float mb, boolean after, int delta, float labelH, float barH, float ts) {
            float baseline = t + ts;
            text.setColor(th.text2);
            canvas.drawText(label, l, baseline, text);
            // 差值胶囊（仅"清理后"行显示，绿色浅底绿字 / 零或负值用中性灰）
            float valueRight = r;
            if (after && delta != 0) {
                String d = (delta > 0 ? "+" : "") + delta + " MB";
                float dts = UiTokens.textSizeSp(getContext(), 12.5f) * dmScaled;
                bold.setTextSize(dts);
                float tw = bold.measureText(d);
                float pw = tw + dp(16f), ph = dts * 1.55f;
                float pl = l + text.measureText(label) + dp(10f);
                int pbg = delta > 0 ? (th.light ? 0x1F34C759 : 0x3330D158) : (th.light ? 0x14000000 : 0x26FFFFFF);
                int pfg = delta > 0 ? (th.light ? 0xFF15803D : 0xFF5BE07A) : th.text2;
                pill.setStyle(Paint.Style.FILL); pill.setColor(pbg);
                canvas.drawRoundRect(pl, baseline - ph * 0.78f, pl + pw, baseline + ph * 0.28f, ph / 2f, ph / 2f, pill);
                bold.setColor(pfg);
                canvas.drawText(d, pl + dp(8f), baseline - ph * 0.06f, bold);
                bold.setTextSize(UiTokens.textSizeSp(getContext(), 15f) * dmScaled);
            }
            String v = Math.round(mb) + " MB";
            bold.setColor(after ? (th.light ? 0xFF15803D : 0xFF5BE07A) : th.text);
            float vw = bold.measureText(v);
            canvas.drawText(v, valueRight - vw, baseline, bold);

            // 轨道
            float bt = t + labelH + dp(5f);
            float rad = barH / 2f;
            track.setColor(th.light ? 0xFFEDEDF2 : 0xFF2F3138);
            canvas.drawRoundRect(l, bt, r, bt + barH, rad, rad, track);
            // 渐变填充（进度动画）
            float frac = Colors.clamp01(mb / totalMb) * Colors.clamp01(anim);
            float maxW = r - l;
            float fw = Math.max(barH, maxW * frac);
            if (frac <= 0.0005f) return;
            int c0, c1;
            if (after) { c0 = th.light ? 0xFF7BDB8E : 0xFF63E27E; c1 = th.light ? 0xFF34C759 : 0xFF30D158; }
            else { c0 = th.light ? 0xFFC7C7CC : 0xFF98989F; c1 = th.light ? 0xFFA8A8B0 : 0xFF7C7C85; }
            fill.setShader(new android.graphics.LinearGradient(l, 0f, l + fw, 0f, c0, c1, android.graphics.Shader.TileMode.CLAMP));
            canvas.drawRoundRect(l, bt, l + fw, bt + barH, rad, rad, fill);
            fill.setShader(null);
        }
    }

    private Drawable glassBg(View owner, int mode, int radiusDp) {
        if (!theme.glass) {
            return boxBg(mode == 0 ? theme.card : theme.inset, theme.cardStroke, radiusDp, 1);
        }
        return new GlassDrawable(owner, activity.paletteInstance(), theme, mode, dp(radiusDp));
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
        card.setPadding(dp(UiTokens.SP4), dp(UiTokens.SP3), dp(UiTokens.SP4), dp(UiTokens.SP3));
        card.setBackground(glassBg(card, 0, UiTokens.R_LG));
        TextView title = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_TITLE, theme.text, 2);
        title.setText(titleRes);
        title.setPadding(0, dp(2), dp(DesignTokens.XS), dp(UiTokens.SP2));
        card.addView(title, new LinearLayout.LayoutParams(-1, -2));
        return card;
    }

    /** 二级/三级页顶部 Hero 卡（与设置中心分类页同款：彩色图标方块 + 大标题 + 说明）。 */
    private void addPageHero(int titleRes, int descRes, int color, int glyph) {
        LinearLayout hero = row();
        hero.setPadding(dp(18), dp(14), dp(18), dp(14));
        hero.setBackground(glassBg(hero, 0, UiTokens.R_LG));
        IconTile icon = new IconTile(activity, color, glyph, px(44f));
        hero.addView(icon, new LinearLayout.LayoutParams(px(44f), px(44f)));
        LinearLayout t = column();
        TextView tt = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_HEADLINE, theme.text, 2);
        tt.setText(titleRes);
        TextView st = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_BODY, theme.text2, 0);
        st.setText(descRes);
        t.addView(tt);
        t.addView(st);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMargins(px(14f), 0, 0, 0);
        hero.addView(t, lp);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, -2);
        hp.setMargins(0, 0, 0, dp(10));
        content.addView(hero, hp);
    }

    private Button closeButton() {
        FontWidgets.Btn b = new FontWidgets.Btn(activity, DIAG_FONT_LEVEL, UiTokens.FS_BODY, theme.accent, 1);
        b.setText(R.string.diag_close);
        b.setAllCaps(false);
        b.setMinHeight(px(40f));
        b.setMinWidth(0); b.setMinimumWidth(0);
        b.setPadding(px(18f), px(4f), px(18f), px(4f));
        b.setFocusable(true); b.setClickable(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) b.setDefaultFocusHighlightEnabled(false);
        b.setStateListAnimator(null);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_pressed}, roundBg(theme.accentSoft, UiTokens.R_FULL));
        bg.addState(new int[]{android.R.attr.state_focused}, new FocusPillDrawable(px(22f), focusFillColor(), theme.accent, Colors.withAlpha(theme.accent, 46)));
        bg.addState(new int[]{}, new ColorDrawable(0));
        b.setBackground(bg);
        b.setOnClickListener(v -> { clickSound(); closePanel(); });
        return b;
    }

    /** 顶部圆形返回钮：玻璃圆底 + 矢量 chevron（不依赖字体字形），触摸与遥控都可点。 */
    private View backCircleButton(View.OnClickListener l) {
        BackCircleView b = new BackCircleView(activity);
        b.setFocusable(true);
        b.setClickable(true);
        b.setBackground(null);
        if (android.os.Build.VERSION.SDK_INT >= 26) b.setDefaultFocusHighlightEnabled(false);
        b.setStateListAnimator(null);
        b.setOnClickListener(l);
        return b;
    }

    private final class BackCircleView extends View {
        private final Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rp = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        BackCircleView(Context c) { super(c); setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES); }
        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f, r = Math.min(w, h) / 2f - px(5f);
            bp.setStyle(Paint.Style.FILL);
            bp.setColor(isPressed() ? (theme.light ? 0x33000000 : 0x40FFFFFF) : (theme.light ? 0xF2FFFFFF : 0xB32A2F3C));
            canvas.drawCircle(cx, cy, r, bp);
            rp.setStyle(Paint.Style.STROKE);
            rp.setStrokeWidth(Math.max(1f, px(0.9f)));
            rp.setColor(isFocused() ? theme.accent : (theme.light ? 0x1A000000 : 0x33FFFFFF));
            canvas.drawCircle(cx, cy, r - rp.getStrokeWidth() / 2f, rp);
            if (isFocused()) {
                rp.setStyle(Paint.Style.STROKE);
                rp.setStrokeWidth(px(3.4f));
                rp.setColor(Colors.withAlpha(theme.accent, 56));
                canvas.drawCircle(cx, cy, r + px(1.2f), rp);
                rp.setStrokeWidth(px(1.5f));
                rp.setColor(theme.accent);
                canvas.drawCircle(cx, cy, r + px(1.2f), rp);
            }
            // chevron ‹ drawn as vector path (matches settings backCircle geometry, scaled to button size)
            float s = r * 0.46f;
            path.reset();
            path.moveTo(cx + s * 0.36f, cy - s);
            path.lineTo(cx - s * 0.68f, cy);
            path.lineTo(cx + s * 0.36f, cy + s);
            rp.setStyle(Paint.Style.STROKE);
            rp.setStrokeWidth(Math.max(2f, r * 0.13f));
            rp.setStrokeCap(Paint.Cap.ROUND); rp.setStrokeJoin(Paint.Join.ROUND);
            rp.setColor(theme.light ? 0xFF111114 : 0xFFFFFFFF);
            canvas.drawPath(path, rp);
        }
    }

    /**
     * 原生行内彩色圆角图标方块（淡雅版）：浅色主题用「柔和粉彩底 + 同色系深色字形」，深色主题用「低饱和半透明底 + 提亮字形」，
     * 取代高饱和实心色块 + 纯白字形的重色观感，与设置中心的轻盈玻璃卡更协调。渐变在 onSizeChanged 预建，onDraw 零分配。
     */
    private static final class IconTile extends View {
        private final int color, glyph;
        private final CanvasKit kit = new CanvasKit();
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float cx, cy, half, rad;
        private boolean ready;
        IconTile(Context c, int color, int glyph, int sizePx) {
            super(c);
            this.color = color; this.glyph = glyph;
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            setFocusable(false); setClickable(false);
        }
        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            float s = Math.min(w, h);
            cx = w / 2f; cy = h / 2f; half = s / 2f; rad = s * 0.28f;
            boolean light = UiTokens.scheme(getContext()).light;
            int softBg = light ? Colors.blend(0xFFFFFFFF, color, 0.19f) : Colors.withAlpha(color, 76);
            int softFg = light ? Colors.blend(color, 0xFF000000, 0.14f) : Colors.blend(color, 0xFFFFFFFF, 0.34f);
            fill.setStyle(Paint.Style.FILL);
            fill.setShader(new android.graphics.LinearGradient(0f, cy - half, 0f, cy + half,
                    new int[]{Colors.blend(softBg, 0xFFFFFFFF, light ? 0.30f : 0.10f), softBg},
                    null, android.graphics.Shader.TileMode.CLAMP));
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(Math.max(1f, s * 0.02f));
            edge.setColor(Colors.withAlpha(softFg, light ? 30 : 46));
            ready = true;
        }
        @Override protected void onDraw(Canvas canvas) {
            if (!ready) return;
            canvas.drawRoundRect(cx - half, cy - half, cx + half, cy + half, rad, rad, fill);
            float sw = edge.getStrokeWidth() / 2f;
            canvas.drawRoundRect(cx - half + sw, cy - half + sw, cx + half - sw, cy + half - sw, rad - sw, rad - sw, edge);
            Icons.glyph(kit, canvas, glyph, cx, cy, half * 0.51f, edge.getColor() | 0xFF000000);
        }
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
        v.setBackground(glassBg(v, 0, UiTokens.R_MD));
    }

    /** 内嵌信息条（能力探测 / 审计 / 熔断等原始文本块）：浅底圆角 inset，嵌在分区卡内部。 */
    private void insetify(TextView v) {
        v.setPadding(dp(12), dp(8), dp(12), dp(8));
        v.setLineSpacing(dp(2), 1.04f);
        v.setBackground(glassBg(v, 4, UiTokens.R_SM));
    }

    /** 统一空状态卡片：居中浅底提示（暂无记录 / 尚未扫描 / 未启用），不再是一行裸文本。 */
    private TextView emptyCard(int textRes) {
        TextView v = label(textRes, DesignTokens.SMALL_SP, theme.text2);
        v.setGravity(Gravity.CENTER);
        v.setPadding(dp(12), dp(16), dp(12), dp(16));
        v.setBackground(glassBg(v, 4, UiTokens.R_SM));
        return v;
    }

    /** 固定高度内容槽：骨架屏 / 空状态 / 结果列表共用同一槽位，替换内容不改变容器尺寸（零布局跳动）。 */
    private void addSlot(LinearLayout parent, int heightDp, View content) {
        android.widget.FrameLayout box = new android.widget.FrameLayout(activity);
        if (content != null) box.addView(content, new android.widget.FrameLayout.LayoutParams(-1, -1));
        parent.addView(box, new LinearLayout.LayoutParams(-1, dp(heightDp)));
    }

    private void showSkeleton(LinearLayout area, int heightDp, int rows) {
        if (area == null) return;
        area.removeAllViews();
        addSlot(area, heightDp, new SkeletonView(activity, theme, rows));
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

    private String cleanConfirmText(boolean deep) {
        return deep ? s(R.string.diag_clean_ab_confirm_msg) : s(R.string.diag_clean_a_confirm_msg);
    }

    private void confirmEmergency() {
        confirm(s(R.string.diag_open_emergency), s(R.string.diag_emergency_confirm_msg), s(R.string.diag_confirm),
                () -> runRemote("panel_do_emergency", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); }));
    }

    private void confirmExitReadOnly() {
        confirm(s(R.string.diag_exit_read_only), s(R.string.diag_exit_ro_confirm_msg), s(R.string.diag_confirm),
                () -> runRemote("panel_do_exit_ro", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); }));
    }

    // ---------------- Shared helpers: status fetch, remote dispatch, confirm dialog, widgets ----------------
    private boolean statusReqInFlight = false;
    private int statusBatchToken = 0;
    private final java.util.ArrayList<JsonCallback> statusWaiters = new java.util.ArrayList<>();

    /** 合并并发/短时间内的 panel_status 刷新：共享同一后台轮询任务，避免多路 worker 与重复回调堆积。 */
    private void requestStatusRefresh(JsonCallback cb) {
        final int token;
        synchronized (statusWaiters) {
            if (cb != null) statusWaiters.add(cb);
            if (statusReqInFlight) return;
            statusReqInFlight = true;
            token = ++statusBatchToken;
        }
        main.postDelayed(() -> {
            synchronized (statusWaiters) {
                if (statusReqInFlight && statusBatchToken == token) {
                    statusReqInFlight = false;
                    statusWaiters.clear();
                }
            }
        }, 6000L);
        // 被动状态刷新不再走会显示「正在执行：刷新状态…」加载条的 runRemote：进入诊断中心及各级页面切换
        // 期间不能出现加载提示（否则入场/推入动画里先冒出加载条再消失，观感与设置中心不一致）。
        runRemoteSilent("panel_status", "status.json", obj -> {
            java.util.List<JsonCallback> copy;
            synchronized (statusWaiters) {
                if (statusBatchToken != token) return;
                statusReqInFlight = false;
                copy = new java.util.ArrayList<>(statusWaiters);
                statusWaiters.clear();
            }
            lastStatus = obj;
            applyGlobalStatus(obj);
            for (JsonCallback c : copy) if (c != null) c.onResult(obj);
        });
    }

    /** 同步读取上一次的守护状态缓存（仅首帧占位用，随后静默刷新会覆盖为最新值）。 */
    private JSONObject readCachedStatus() {
        try {
            File f = new File(activity.getFilesDir(), "diagnostics/ui/status.json");
            if (!f.isFile() || f.length() <= 2 || f.length() > 512 * 1024L) return null;
            String text = readFileText(f);
            if (text == null || text.length() <= 2) return null;
            return new JSONObject(text);
        } catch (Throwable ignored) { return null; }
    }

    private void applyGlobalStatus(JSONObject s) {
        if (closed) return;
        applyStatus(s);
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
            fill = theme.accentSoft; stroke = mode == BANNER_LOADING ? theme.accentStroke : theme.accentSoft;
            fg = theme.light ? theme.onPrimaryContainer : theme.text;
        }
        if (mode == BANNER_INFO) {
            statusBanner.setTextColor(theme.text2);
            statusBanner.setBackground(new android.graphics.drawable.ColorDrawable(0));
            statusBanner.setPadding(dp(DesignTokens.XS), dp(DesignTokens.SM), dp(DesignTokens.XS), dp(DesignTokens.SM));
            // 占位但不可见：保留固定高度，提示条出现/消失时页面内容不会上下跳动
            statusBanner.setVisibility(View.INVISIBLE);
        } else {
            statusBanner.setVisibility(View.VISIBLE);
            statusBanner.setTextColor(fg);
            statusBanner.setPadding(dp(DesignTokens.MD), dp(DesignTokens.SM), dp(DesignTokens.MD), dp(DesignTokens.SM));
            if (theme.glass && (mode == BANNER_SUCCESS || mode == BANNER_ERROR)) statusBanner.setBackground(boxBg(Colors.withAlpha(fill, 0xB8), stroke, UiTokens.R_MD, 1));
            else if (theme.glass) statusBanner.setBackground(glassBg(statusBanner, 2, UiTokens.R_MD));
            else statusBanner.setBackground(boxBg(fill, stroke, UiTokens.R_SM, 1));
        }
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
                                    if (opToken == opSeq && bannerMode == BANNER_LOADING) {
                                        if ("panel_status".equals(cmd)) {
                                            // 被动状态轮询保持极简安静：恢复中性说明行并隐藏（各页顶部 Hero 已给出说明），不闪绿色「已完成」横幅
                                            setBannerStyled(activity.getString(pageBanner(page)), BANNER_INFO, 0L);
                                            if (statusBanner != null) statusBanner.setVisibility(View.INVISIBLE);
                                        } else if (ok) {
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

    /** 静默后台刷新：不显示加载/成功横幅（用于进入页面时自动拉取数据，避免顶部提示条出现又消失造成布局跳动）。 */
    private void runRemoteSilent(String cmd, String resultFile, JsonCallback cb) {
        final long since = System.currentTimeMillis() - 300L;
        activity.sendCommandFromPanel(cmd);
        worker.execute(() -> {
            long deadline = System.currentTimeMillis() + 25000L;
            File f = new File(activity.getFilesDir(), "diagnostics/ui/" + resultFile);
            while (!closed && System.currentTimeMillis() < deadline) {
                try {
                    if (f.isFile()) {
                        String text = readFileText(f);
                        if (text != null && text.length() > 2) {
                            JSONObject o = new JSONObject(text);
                            if (o.optLong("ts", 0L) >= since) {
                                main.post(() -> { if (!closed) cb.onResult(o); });
                                return;
                            }
                        }
                    }
                    Thread.sleep(300L);
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                catch (Throwable ignored) {}
            }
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
            if (!ec.isEmpty() && !msg.contains(ec)) msg = msg + "，" + ec;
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
    private OverlayScaffold buildDialog(String title, String msg, View content, String okLabel, String cancelLabel, Runnable onOk, Runnable onCancel) {
        return IosDialog.show(activity, title, msg, content, okLabel, cancelLabel, onOk, onCancel);
    }

    private OverlayScaffold buildDialog(String title, String msg, View content, String okLabel, String cancelLabel, Runnable onOk, Runnable onCancel, View focusTarget) {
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
        TextView row = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, UiTokens.FS_BODY, theme.text, 0);
        row.setTextColor(stateTextColors());
        row.setPadding(dp(DesignTokens.MD), dp(DesignTokens.SM), dp(DesignTokens.MD), dp(DesignTokens.SM));
        row.setFocusable(true); row.setClickable(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) row.setDefaultFocusHighlightEnabled(false);
        row.setBackground(rowBackground());
        row.setOnFocusChangeListener((v, f) -> { scrollIntoView(v); if (f) { v.setBackground(focusDrawable(CARD_R)); } else { v.setBackground(rowBackground()); } });
        return row;
    }

    private void scrollIntoView(View v) {
        if (v == null) return;
        v.post(() -> {
            try {
                // 过渡期间新旧两页同时挂载：必须用该行自己所属的 ScrollView，不能用全局当前页 scroll。
                ScrollView sc = null;
                android.view.ViewParent p = v.getParent();
                while (p != null) {
                    if (p instanceof ScrollView) { sc = (ScrollView) p; break; }
                    p = p.getParent();
                }
                if (sc == null) return;
                android.graphics.Rect r = new android.graphics.Rect();
                v.getDrawingRect(r);
                sc.offsetDescendantRectToMyCoords(v, r);
                sc.requestChildRectangleOnScreen(v, r, false);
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

    /** Apple 指标卡排版：大号数字 + 小号浅色单位（同基线 Spannable，不叠多行 View）。 */
    private CharSequence metricValueSpan(String s) {
        if (s == null) return "";
        int sp = s.lastIndexOf(' ');
        android.text.SpannableString ss = new android.text.SpannableString(s);
        float density = activity.getResources().getDisplayMetrics().scaledDensity;
        if (sp > 0 && sp < s.length() - 1 && s.length() - sp < 8) {
            int numPx = Math.round(UiTokens.textSizeSp(activity, UiTokens.FS_METRIC) * density);
            int unitPx = Math.round(UiTokens.textSizeSp(activity, UiTokens.FS_METRIC_UNIT) * density);
            ss.setSpan(new android.text.style.AbsoluteSizeSpan(numPx, false), 0, sp, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ss.setSpan(new android.text.style.AbsoluteSizeSpan(unitPx, false), sp + 1, s.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ss.setSpan(new android.text.style.ForegroundColorSpan(theme.text2), sp, s.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        } else {
            int naPx = Math.round(UiTokens.textSizeSp(activity, UiTokens.FS_METRIC) * density);
            ss.setSpan(new android.text.style.AbsoluteSizeSpan(naPx, false), 0, s.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return ss;
    }

    private void updateMetrics() {
        DiagnosticMetrics.Sample[] samples = history.snapshot();
        if (samples.length == 0 || page != OVERVIEW) return;
        DiagnosticMetrics.Sample last = samples[samples.length - 1];
        for (int i = 0; i < 4; i++) {
            if (metricValues[i] == null || charts[i] == null) continue;
            float value = last.value(i);
            String rawM = Float.isNaN(value) ? activity.getString(R.string.diag_unavailable) :
                    activity.getString(i == DiagnosticMetrics.TEMPERATURE ? R.string.diag_sample_temp
                            : (i == DiagnosticMetrics.NETWORK ? R.string.diag_ms_fmt : R.string.diag_sample_mib), value);
            metricValues[i].setText(metricValueSpan(rawM));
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
        float canvasSize = size >= 26 ? UiTokens.FS_HEADLINE : (size >= 21 ? UiTokens.FS_TITLE
                : (size >= 17 ? UiTokens.FS_BODY : UiTokens.FS_CAPTION));
        int weight = canvasSize >= UiTokens.FS_HEADLINE ? 2 : 0;
        FontWidgets.Label v = new FontWidgets.Label(activity, DIAG_FONT_LEVEL, canvasSize, color, weight);
        v.setText(text);
        v.setPadding(dp(DesignTokens.XS), dp(DesignTokens.SM), dp(DesignTokens.XS), dp(DesignTokens.SM)); return v;
    }
    private GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius)); return d;
    }

    /** 与主界面一致的焦点文字色：聚焦/按下为 systemBlue（落在浅蓝磨砂焦点底上），默认深炭文字色。 */
    private android.content.res.ColorStateList stateTextColors() {
        return new android.content.res.ColorStateList(new int[][]{
                new int[]{android.R.attr.state_focused},
                new int[]{android.R.attr.state_pressed},
                new int[]{android.R.attr.state_selected},
                new int[]{}
        }, new int[]{theme.light ? theme.onPrimaryContainer : 0xFFFFFFFF, theme.light ? theme.onPrimaryContainer : 0xFFFFFFFF, theme.accent, theme.text});
    }

    private StateListDrawable rowBackground() {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, round(theme.accentPress, CARD_R));
        states.addState(new int[]{android.R.attr.state_focused}, focusDrawable(CARD_R));
        states.addState(new int[]{}, round(theme.card, CARD_R));
        return states;
    }

    /** 焦点态：R-SM 按钮 / R-MD 列表行 / R-FULL 筛选 Chip 共用的强调色焦点形状（圆角由调用方 Token 决定）。 */
    private Drawable focusDrawable(int radiusDp) {
        return new FocusPillDrawable(dp(radiusDp), focusFillColor(), theme.accent, Colors.withAlpha(theme.accent, theme.light ? 44 : 72));
    }

    private int focusFillColor() { return theme.light ? 0xF7FFFFFF : 0x332E3A4C; }

    /**
     * 柔和焦点胶囊：外层柔光晕环 + 亮白（深色为半透明石板）填充 + 细主色描边。
     * 取代旧版"浅蓝底 + 2dp 硬边蓝框"的线框感，视觉与设置中心 Canvas 的 focusRing 一致（发光而非画框）。
     */
    private final class FocusPillDrawable extends Drawable {
        private final float rad;
        private final int fill, ring, glow;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        FocusPillDrawable(float radPx, int fill, int ring, int glow) { this.rad = radPx; this.fill = fill; this.ring = ring; this.glow = glow; }
        @Override public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            if (b.isEmpty()) return;
            float d = activity.getResources().getDisplayMetrics().density;
            float inset = 2.0f * d;
            float r = Math.min(rad, Math.max(0f, (b.height() - inset * 2f) / 2f));
            float l = b.left + inset, t = b.top + inset, rr = b.right - inset, bo = b.bottom - inset;
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(4.6f * d); p.setColor(glow);
            c.drawRoundRect(l, t, rr, bo, r, r, p);
            p.setStyle(Paint.Style.FILL); p.setColor(fill);
            float fi = 0.9f * d;
            c.drawRoundRect(l + fi, t + fi, rr - fi, bo - fi, Math.max(0f, r - fi), Math.max(0f, r - fi), p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.9f * d); p.setColor(ring);
            c.drawRoundRect(l, t, rr, bo, r, r, p);
        }
        @Override public void setAlpha(int alpha) { p.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { p.setColorFilter(cf); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** 非聚焦态常规按钮背景（R-SM 小控件圆角，玻璃模式用液态玻璃 Drawable）。 */
    private Drawable idleButtonBg(View v) {
        if (theme.glass) return new GlassDrawable(v, activity.paletteInstance(), theme, 1, dp(UiTokens.R_SM));
        return boxBg(theme.inset, theme.sep, UiTokens.R_SM, 1);
    }

    /** 选中态 Chip：R-FULL 仅用于导航筛选 Chip / 状态胶囊。 */
    private Drawable selectedDrawable(View v) {
        GradientDrawable sel = round(theme.light ? 0xF7FFFFFF : 0xFF4B5362, UiTokens.R_FULL);
        sel.setStroke(Math.max(1, dp(1)), theme.light ? 0x14000000 : 0x33FFFFFF);
        return sel;
    }

    /** 弹窗内输入框：与卡片一致的圆角浅底 + 主题文字/占位色。 */
    private void inputBox(EditText et) {
        UiTokens.applyText(activity, et, UiTokens.FS_BODY, theme.text, 0);
        et.setHintTextColor(theme.text2);
        et.setPadding(dp(14), dp(10), dp(14), dp(10));
        et.setBackground(glassBg(et, 1, UiTokens.R_SM));
    }

    private Button button(int text, View.OnClickListener listener) { return buttonText(activity.getString(text), listener); }

    private Button buttonText(String text, View.OnClickListener listener) {
        Button b = new FontWidgets.Btn(activity, DIAG_FONT_LEVEL, UiTokens.FS_BODY, theme.text, 1);
        b.setTextColor(stateTextColors());
        b.setText(text);
        b.setAllCaps(false); b.setMinHeight(UiTokens.canvasDp(activity, 28f)); b.setFocusable(true); b.setClickable(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) b.setDefaultFocusHighlightEnabled(false);
        b.setPadding(dp(DesignTokens.MD), dp(DesignTokens.SM), dp(DesignTokens.MD), dp(DesignTokens.SM));
        b.setStateListAnimator(null);
        b.setBackground(idleButtonBg(b));
        b.setOnFocusChangeListener((v, focus) -> {
            v.setBackground(focus ? focusDrawable(UiTokens.R_SM) : idleButtonBg(v));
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
            placeholderPaint.setTextSize(UiTokens.textSizeSp(getContext(), UiTokens.FS_CAPTION) * getResources().getDisplayMetrics().scaledDensity);
        }
        void setSamples(DiagnosticMetrics.Sample[] samples) { this.samples = samples; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            float min = Float.POSITIVE_INFINITY, max = Float.NEGATIVE_INFINITY;
            for (DiagnosticMetrics.Sample s : samples) {
                float value = s.value(kind);
                if (!Float.isNaN(value)) { min = Math.min(min, value); max = Math.max(max, value); }
            }
            float w = getWidth(), h = getHeight();
            int valid = 0, lastIdx = -1;
            for (int i = 0; i < samples.length; i++) {
                if (!Float.isNaN(samples[i].value(kind))) { valid++; lastIdx = i; }
            }
            if (valid < 2) {
                // 样本不足时只画一条极浅的参考底线，不堆占位文字与零散圆点
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2f);
                paint.setColor(Colors.withAlpha(accentColor, 38));
                c.drawLine(w * 0.04f, h * 0.62f, w * 0.96f, h * 0.62f, paint);
                return;
            }
            float span = Math.max(1f, max - min);
            path.reset();
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(3.5f); paint.setColor(accentColor);
            paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeJoin(Paint.Join.ROUND);
            boolean connected = false;
            float lx = 0f, ly = 0f;
            for (int i = 0; i < samples.length; i++) {
                float value = samples[i].value(kind);
                if (Float.isNaN(value)) { connected = false; continue; }
                float x = w * 0.04f + (w * 0.92f) * i / Math.max(1, samples.length - 1);
                float y = h * 0.86f - (h * 0.70f) * (value - min) / span;
                if (connected) path.lineTo(x, y); else path.moveTo(x, y);
                connected = true;
                if (i == lastIdx) { lx = x; ly = y; }
            }
            c.drawPath(path, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setStrokeCap(Paint.Cap.BUTT);
            c.drawCircle(lx, ly, 4.5f, paint);
        }
        private float dpLocal(float v) { return v * getResources().getDisplayMetrics().density; }
    }
}

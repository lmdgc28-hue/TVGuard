package com.kmdgc.c2guard;

import android.content.Context;
import android.graphics.Canvas;
import android.view.Choreographer;
import android.view.KeyEvent;
import android.view.SoundEffectConstants;
import android.view.View;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;

/**
 * 视图容器：主界面 + iOS 设置中心多页 + 官方外观快捷面板 + 三档动画速度/三档流畅度调度。
 * 主题只存在官方 iOS 18（扁平）与 iOS 27（液态玻璃）两种风格，各自支持浅色/深色/自动。
 */
final class DashboardView extends View {
    interface Bridge {
        long sendCommand(String cmd);
        long sendSetCfg(String key, String value);
        void ensureApps();
        void openDiagnostics(boolean reducedMotion);
        void openDiagnosticsPage(int page, boolean reducedMotion);
    }

    private final Palette pal;
    private final CanvasKit kit;
    private final DashboardRenderer renderer = new DashboardRenderer();
    private final SettingsRenderer settingsRenderer = new SettingsRenderer();
    private final OverlayRenderer overlays = new OverlayRenderer();
    private final SettingsState settings = new SettingsState();
    private final AppSettings prefs;

    private GuardState state = new GuardState(new HashMap<String, String>(), new ArrayList<float[]>());
    private ScreenModel model;
    private Bridge bridge;

    private Choreographer choreo;
    private boolean resumed = false, framePosted = false, forceFrame = true;
    private long lastFrameNanos = 0L, enterStartNanos = 0L, lastInteractionNanos = 0L, lastDrawNanos = 0L;
    private float enterElapsed = 0f, ambientTime = 0f;
    private float ringAnim = 0f, ringTarget = 0.4f, stackAnim = 0f, detailAnim = 0f;
    private float modalAnim = 0f, snackbarAnim = 0f, autoToggleAnim = 1f;
    private float stylePanelAnim = 0f, styleModeAnim = 1f, styleThemeAnim = 0f;
    private final float[] focusAnim = new float[8];
    private final float[] pressAnim = new float[8];

    private int focus = 0;
    private boolean detail = false;
    private String snackbarText = "";
    private long snackbarUntil = 0L, lastCommandAtMs = 0L;
    private long lastMoveAt = 0L, lastActivateAt = 0L, lastMenuAt = 0L;
    private int autoPeriod = -1;

    private int confirmKind = -1, confirmBtn = 1;
    private String confirmCmd = "", confirmTitle = "", confirmDesc = "", confirmOkLabel = "确认";

    // Official appearance quick panel
    private boolean stylePanelOpen = false;
    private int stylePanelRow = 0; // 0 = 浅色/深色/自动, 1 = iOS 18/iOS 27, 2 = 壁纸中心入口
    private String lastAppliedPaletteKey = "";

    // Global unified motion state (drives all non-basic transitions with one speed multiplier)
    private boolean segFocused = false; // main page focus on 守护趋势/详细诊断 segmented control (remote reachable!)
    private int topFocus = -1; // -1 none; 0..3 top metric cards
    private int tileFocus = -1; // -1 none; 0..3 = 4 张横向功能入口卡（双路径与安全 / 清理与体检 / 健康与网络 / 崩溃与用量）
    private float topFocusAnim = 0f, tileFocusAnim = 0f, prevDockFocusWeight = 0f, topFocusPos = 0f;
    private final float[] tilePressAnim = new float[DashboardRenderer.FEATURE_COUNT];
    private long lastTileStatusAt = 0L;
    private float navTransT = 1f, segFocusAnim = 0f, modalBtnAnim = 1f, styleRowAnim = 0f;
    private int navDir = 1, lastNavKey = -1;
    private long lastBackAt = 0L;

    // Cached modal content so fade-out never swaps icon/accent on confirmKind = -1
    private int drawModalKind = 0;
    private String drawModalTitle = "", drawModalDesc = "", drawModalOk = "确认";

    // LAN QR wallpaper upload server (only alive while PAGE_UPLOAD is open)
    private final LanUploader uploader;

    // Reused low-res snapshot for true iOS push/pop slide (allocated once, drawn only during 0.32s transitions)
    private android.graphics.Bitmap navSnap = null, navScratch = null;
    private android.graphics.Canvas navSnapCanvas = null, navScratchCanvas = null;
    private boolean navSnapValid = false;
    private android.graphics.Bitmap navNext = null;
    private android.graphics.Canvas navNextCanvas = null;
    private boolean navNextValid = false;
    private final android.graphics.Paint snapBmpPaint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
    private final android.graphics.RectF snapDst = new android.graphics.RectF(0f, 0f, UiConfig.W, UiConfig.H);
    private static final int SNAP_W = 640, SNAP_H = 360;
    private final android.graphics.Rect snapSrc = new android.graphics.Rect(0, 0, SNAP_W, SNAP_H);

    // Async double-buffered frosted backdrops (blur math runs off UI thread; zero bitmap recycling races)
    private static final java.util.concurrent.ExecutorService BLUR_WORKER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvguard-backdrop-blur") { public void run() { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); super.run(); } }; t.setDaemon(true); return t;
    });
    private static final android.os.Handler MAIN_HANDLER = new android.os.Handler(android.os.Looper.getMainLooper());
    private final android.graphics.Bitmap[] obRaw = new android.graphics.Bitmap[2], obOut = new android.graphics.Bitmap[2];
    private final android.graphics.Canvas[] obCanvas = new android.graphics.Canvas[2];
    private boolean obBusy = false, obToggle = false, overlayBlurValid = false, prevOverlayOpen = false;
    private android.graphics.Bitmap overlayBlurBmp = null;

    private final android.graphics.Bitmap[] sbRaw = new android.graphics.Bitmap[2], sbOut = new android.graphics.Bitmap[2];
    private final android.graphics.Canvas[] sbCanvas = new android.graphics.Canvas[2];
    private boolean sbBusy = false, sbToggle = false;

    private final android.graphics.Paint overlayBlurPaint = new android.graphics.Paint(
            android.graphics.Paint.ANTI_ALIAS_FLAG | android.graphics.Paint.FILTER_BITMAP_FLAG);
    private final android.graphics.RectF fullCanvasRect = new android.graphics.RectF(0f, 0f, UiConfig.W, UiConfig.H);

    DashboardView(Context context, Palette palette, AppSettings prefs) {
        super(context);
        this.pal = palette;
        this.prefs = prefs;
        pal.appContext = context.getApplicationContext();
        settingsRenderer.appCtx = context.getApplicationContext();
        Wallpapers.refreshCustom(context);
        uploader = new LanUploader(context, (wpId, sessionCount) -> {
            settings.upSessionCount = sessionCount;
            prefs.setString("glass_wallpaper", wpId);
            syncPalette(false);
            rebuildModel();
            showSnackbar("已收到壁纸并应用预览：" + Wallpapers.labelOf(wpId));
            forceFrame = true; wake();
        });

        syncPalette(false);
        this.kit = new CanvasKit(palette);
        Wallpapers.onThumbBatch = thumbBatchWake;
        setFocusable(true);
        setFocusableInTouchMode(true);
        requestFocus();
        model = new ScreenModel(state, prefs, pal, detail, System.currentTimeMillis());
        styleModeAnim = appearanceModeIndex();
        styleThemeAnim = Themes.IOS27.equals(prefs.uiStyle) ? 1f : 0f;
    }

    void setBridge(Bridge b) { this.bridge = b; }

    private float speedMul() {
        // 移除慢/中/快三档歧义设置，统一标准动效速率（smooth 与 reduced-motion 由 anim_level 单独控制）
        return 1.0f;
    }

    private int lastServerPage = -1;
    private long lastServerStartAt = 0L;
    private boolean timerPosted = false;
    private final Runnable timerWakeRunnable = new Runnable() {
        @Override public void run() { timerPosted = false; forceFrame = true; wake(); }
    };
    private final Runnable thumbBatchWake = new Runnable() {
        @Override public void run() { forceFrame = true; wake(); }
    };

    private float enterSpanSec() {
        return 0.28f;
    }

    private boolean fullLevel() { return "full".equals(prefs.animLevel); }
    private boolean basicLevel() { return "basic".equals(prefs.animLevel); }

    private final SettingsState.Host settingsHost = new SettingsState.Host() {
        @Override public GuardState state() { return state; }
        @Override public AppSettings prefs() { return prefs; }
        @Override public long sendCmd(String cmd) { lastCommandAtMs = System.currentTimeMillis(); long id = bridge.sendCommand(cmd); wake(); return id; }
        @Override public long sendSetCfg(String key, String value) { lastCommandAtMs = System.currentTimeMillis(); long id = bridge.sendSetCfg(key, value); wake(); return id; }
        @Override public void snack(String msg) { showSnackbar(msg); }
        @Override public void clickSound() { DashboardView.this.clickSound(); }
        @Override public void changedLocal() {
            syncPalette(true);
            rebuildModel();
            forceFrame = true; wake();
        }
        @Override public void previewLocal(String key, String value) {
            if ("glass_density".equals(key) || "glass_highlight".equals(key)) {
                try { prefs.setIntPreview(key, Integer.parseInt(value)); } catch (Exception ignored) {}
            } else if ("glass_wallpaper".equals(key)) {
                prefs.setStringPreview(key, value);
            } else if (key.startsWith("fs_")) {
                FontStyle.setPreviewValue(key, value);
                forceFrame = true; wake();
                return;
            } else return;
            // Apply to live global palette WITHOUT restarting entrance animations (smooth 60fps slider preview)
            syncPalette(false);
            rebuildModel();
            forceFrame = true; wake();
        }
        @Override public void restorePreview() {
            FontStyle.clearPreviewValues();
            prefs.reloadSavedGlass();
            syncPalette(false);
            rebuildModel();
            forceFrame = true; wake();
        }
        @Override public void openConfirm(int kind, String title, String msg, String cmd, int defaultBtn) {
            confirmKind = kind; confirmCmd = cmd; confirmTitle = title; confirmDesc = msg; confirmBtn = defaultBtn;
            confirmOkLabel = kind == 9 ? "确认重载" : "确认执行";
            wake();
        }
        @Override public void ensureApps() { bridge.ensureApps(); }
        @Override public void openDiagnostics() {
            bridge.openDiagnostics(basicLevel() || "eco".equals(state.get("perf_mode", "balanced")));
        }
        @Override public void openDiagnosticsPage(int page) {
            bridge.openDiagnosticsPage(page, basicLevel() || "eco".equals(state.get("perf_mode", "balanced")));
        }
        @Override public void openSettingsSearch() {
            SettingsSearch.show(getContext(), (category, item) -> {
                prepareNavSnapshot(); settings.navigateTo(category, item); wake();
            });
        }
        @Override public void openUpdateChecker() {
            android.content.Context c = getContext();
            if (c instanceof android.app.Activity) UpdateDialog.show((android.app.Activity) c);
        }
        @Override public void requestReport() { lastCommandAtMs = System.currentTimeMillis(); bridge.sendCommand("report"); wake(); }
        @Override public float animSpeedMul() { return basicLevel() ? 1000f : speedMul(); }
        @Override public android.content.Context context() { return getContext(); }
    };

    private boolean resolveLightMode() {
        if ("light".equals(prefs.appearanceMode)) { autoPeriod = 1; return true; }
        if ("dark".equals(prefs.appearanceMode)) { autoPeriod = 0; return false; }
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        boolean day = hour >= 7 && hour < 19;
        autoPeriod = day ? 1 : 0;
        return day;
    }

    private void syncPalette(boolean animateEntrance) {
        boolean wasLight = pal.light, wasGlass = pal.glass;
        String prevKey = lastAppliedPaletteKey;
        boolean lm = resolveLightMode();
        pal.configure(prefs.uiStyle, lm, prefs.glassDensity, prefs.glassHighlight);
        String key = prefs.uiStyle + "_" + lm;
        boolean appearanceChanged = prevKey.length() > 0 && !key.equals(prevKey);
        lastAppliedPaletteKey = key;
        pal.ensureWallpaper(prefs.glassWallpaper);

        if (animateEntrance && appearanceChanged && !basicLevel()) {
            enterStartNanos = System.nanoTime();
            enterElapsed = 0f;
            ringAnim = 0f;
            stackAnim = 0f;
        } else if (appearanceChanged && basicLevel()) {
            enterStartNanos = System.nanoTime() - 10000000000L;
        }
        if (appearanceChanged && navTransT >= 1f) navSnapValid = false;
        if (appearanceChanged && (stylePanelOpen || confirmKind >= 0)) overlayBlurValid = false;
        if (wasLight != pal.light || wasGlass != pal.glass) kitDirtyHint();
    }

    private void kitDirtyHint() { /* CanvasKit colors all read from pal dynamically; nothing cached */ }

    private int appearanceModeIndex() {
        if ("light".equals(prefs.appearanceMode)) return 0;
        if ("auto".equals(prefs.appearanceMode)) return 2;
        return 1;
    }

    private void checkAutoTimePeriod() {
        if (!"auto".equals(prefs.appearanceMode)) return;
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        int period = (hour >= 7 && hour < 19) ? 1 : 0;
        if (autoPeriod != -1 && period != autoPeriod) {
            syncPalette(true);
            rebuildModel();
            showSnackbar("已按时间自动切换为" + (period == 1 ? "浅色" : "深色") + "外观");
        }
        autoPeriod = period;
    }

    void onState(GuardState st) {
        state = st;
        checkAutoTimePeriod();
        rebuildModel();
        ringTarget = Colors.clamp01(st.num("avail", 0L) / (float) Math.max(1L, st.num("total_mem_kb", 3016424L)));
        if (resumed) { forceFrame = true; wake(); }
    }

    public void onFeedback(String msg) { showSnackbar(msg); }
    public void onParamResult(long reqId, String key, boolean ok, String msgCode) {
        if (ok && settings.page == SettingsState.PAGE_EDIT) prepareNavSnapshot();
        settings.onParamResult(reqId, key, ok, msgCode, settingsHost);
        wake();
    }
    public void onReport(String content) { prepareNavSnapshot(); settings.onReport(content, settingsHost); wake(); }
    public void onInstalledApps(List<String[]> apps) { settings.onInstalledApps(apps, settingsHost); wake(); }

    private void rebuildModel() {
        model = new ScreenModel(state, prefs, pal, detail, System.currentTimeMillis());
        renderer.setFeatureData(buildFeatureValues());
    }

    /** 主页底部 4 个横向功能入口卡的主值（单值简洁表达，次级解释收进目标页内）。 */
    private volatile float cachedNetMs = -1f;
    private volatile long lastNetMsReadAt = 0L;

    private String[] buildFeatureValues() {
        String[] v = new String[DashboardRenderer.FEATURE_COUNT];
        android.content.Context ctx = getContext();
        boolean shz = state.num("shz_granted", 0L) == 1L;
        boolean dump = state.num("perm_dump", 0L) == 1L;
        String lvl = FeatureFlags.get(ctx, FeatureFlags.READ_ONLY_KEY) ? "只读" : (shz || dump ? "L1 完整" : "L2 受限");
        v[0] = lvl + "，Root " + (FeatureFlags.get(ctx, FeatureFlags.ROOT_ENABLED) ? "开" : "关");
        long cm = state.num("cleanable_mb", 0L), cp = state.num("cleanable_pkgs", 0L);
        v[1] = cm > 0L ? ("可清 " + cm + "M，" + cp + " 个应用") : "后台很干净";
        // 网络时延缓存值最多每 5s 读一次文件，避免每次 rebuildModel 都在 UI 主线程加跨进程文件锁读盘
        float net = cachedNetMs;
        if (System.currentTimeMillis() - lastNetMsReadAt > 5000L) {
            lastNetMsReadAt = System.currentTimeMillis();
            try {
                java.io.File dir = new java.io.File(ctx.getFilesDir(), "diagnostics");
                KeyValueFile kv = new KeyValueFile(dir, "runtime_flags.properties");
                String raw = kv.get("net_ms");
                if (raw != null) net = Float.parseFloat(raw.trim());
            } catch (Throwable ignored) {}
            cachedNetMs = net;
        }
        if (!(net > 0f)) net = (float) state.num("net_ms", -1L);
        v[2] = net > 0f ? ("网络 " + Math.round(net) + " ms") : "健康洞察";
        org.json.JSONObject st = readTileStatus(ctx);
        int crashes = CrashJournal.hasUnseen(ctx) ? 1 : 0;
        v[3] = crashes > 0 ? "有未查看异常" : "记录与导出";
        return v;
    }

    private org.json.JSONObject readTileStatus(android.content.Context ctx) {
        long now = System.currentTimeMillis();
        if (now - lastTileStatusAt < 1500L) return cachedTileStatus;
        lastTileStatusAt = now;
        try {
            java.io.File f = new java.io.File(ctx.getFilesDir(), "diagnostics/ui/status.json");
            if (!f.isFile() || f.length() <= 2 || f.length() > 512 * 1024L) { cachedTileStatus = null; return null; }
            byte[] b = new byte[(int) f.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                int off = 0;
                while (off < b.length) { int r = in.read(b, off, b.length - off); if (r < 0) break; off += r; }
            }
            cachedTileStatus = new org.json.JSONObject(new String(b, 0, b.length, java.nio.charset.StandardCharsets.UTF_8));
        } catch (Throwable ignored) { cachedTileStatus = null; }
        return cachedTileStatus;
    }
    private org.json.JSONObject cachedTileStatus;

    private final android.os.Handler snackHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable snackExpireWake = new Runnable() { @Override public void run() { wake(); } };

    void showSnackbar(String text) {
        snackbarText = text == null ? "" : text;
        // 较长提示（如自检结果）多留几秒便于遥控器用户读完，避免 3.8s 一闪而过
        long dur = Math.min(8000L, Math.max(3800L, snackbarText.length() * 150L));
        snackbarUntil = System.currentTimeMillis() + dur;
        lastInteractionNanos = System.nanoTime();
        snackHandler.removeCallbacks(snackExpireWake);
        snackHandler.postDelayed(snackExpireWake, dur + 20L); // wake at expiry so snackbar fades out then stops frames
        wake();
    }

    void startAnimation() {
        if (choreo == null) choreo = Choreographer.getInstance();
        resumed = true; lastFrameNanos = 0L; lastDrawNanos = 0L; framePosted = false; forceFrame = true;
        syncPalette(false);
        enterStartNanos = basicLevel() ? (System.nanoTime() - 10000000000L) : (System.nanoTime() - 16000000L);
        enterElapsed = basicLevel() ? 10f : 0.016f;
        lastInteractionNanos = System.nanoTime();
        ringAnim = 0f; stackAnim = basicLevel() ? 1f : 0f;
        lastTileStatusAt = 0L;
        rebuildModel();
        wake();
    }

    void stopAnimation() {
        resumed = false; framePosted = false; timerPosted = false; lastFrameNanos = 0L; lastDrawNanos = 0L;
        uploader.stop();
        snackHandler.removeCallbacks(snackExpireWake);
        snackHandler.removeCallbacks(timerWakeRunnable);
        if (choreo != null) choreo.removeFrameCallback(frameCallback);
    }

    void release() {
        stopAnimation();
        uploader.stop();
        if (Wallpapers.onThumbBatch == thumbBatchWake) Wallpapers.onThumbBatch = null;
        if (navSnap != null) { navSnap.recycle(); navSnap = null; }
        if (navScratch != null) { navScratch.recycle(); navScratch = null; }
        if (navNext != null) { navNext.recycle(); navNext = null; }
        for (int i = 0; i < 2; i++) {
            if (obRaw[i] != null) { obRaw[i].recycle(); obRaw[i] = null; }
            if (obOut[i] != null) { obOut[i].recycle(); obOut[i] = null; }
            if (sbRaw[i] != null) { sbRaw[i].recycle(); sbRaw[i] = null; }
            if (sbOut[i] != null) { sbOut[i].recycle(); sbOut[i] = null; }
        }
        pal.release();
    }

    private void wake() {
        forceFrame = true;
        if (!resumed || choreo == null || framePosted) return;
        lastFrameNanos = 0L; // fresh vsync on wake-up: never compute dt from stale sleep gap
        framePosted = true;
        choreo.postFrameCallback(frameCallback);
    }

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            if (!resumed) return;
            float dt = lastFrameNanos == 0L ? 0.016f : (frameTimeNanos - lastFrameNanos) / 1000000000f;
            // 慢帧时按真实流逝时间推进（上限 100ms 防睡眠跳变），不再把 60ms 慢帧重置成 16ms 导致动画拖慢 3-4 倍
            if (dt < 0f) dt = 0.016f;
            if (dt > 0.1f) dt = 0.1f;
            lastFrameNanos = frameTimeNanos;

            // Scoped LAN upload server lifecycle: starts on page entry or explicit retry, 6s backoff on failure
            long nowMsTick = System.currentTimeMillis();
            boolean wantServer = settings.page == SettingsState.PAGE_UPLOAD;
            if (settings.forceServerRetry) {
                settings.forceServerRetry = false;
                if (uploader.isRunning()) uploader.stop();
                lastServerStartAt = nowMsTick; lastServerPage = SettingsState.PAGE_UPLOAD;
                uploader.start();
            } else if (wantServer && !uploader.isRunning()) {
                if (lastServerPage != SettingsState.PAGE_UPLOAD || nowMsTick - lastServerStartAt >= 6000L) {
                    lastServerStartAt = nowMsTick; lastServerPage = SettingsState.PAGE_UPLOAD;
                    uploader.start();
                }
            } else if (!wantServer && uploader.isRunning()) {
                uploader.stop();
            }
            if (wantServer) lastServerPage = SettingsState.PAGE_UPLOAD; else lastServerPage = settings.page;
            settingsRenderer.lanUrl = uploader.url();
            settingsRenderer.lanRunning = uploader.isRunning();
            settingsRenderer.lanStatusText = uploader.isRunning() ? "服务已开启" : "端口暂不可用，按上键重试";
            ambientTime += dt;
            enterElapsed = basicLevel() ? 10f : Math.max(0f, (frameTimeNanos - enterStartNanos) / 1000000000f);

            boolean settingsActive = settings.tick(System.currentTimeMillis(), settingsHost);

            boolean active;
            if (basicLevel()) {
                snapAnimations();
                active = false;
            } else {
                active = updateInterpolations(dt, speedMul()) || settingsActive;
            }

            // Cancel pending idle timer while frames are actively running; settings.tick already runs each frame
            if (timerPosted) { snackHandler.removeCallbacks(timerWakeRunnable); timerPosted = false; }

            // Pure vsync-driven motion: draw while animations are active OR a single wake/forceFrame was requested;
            // then stop the callback chain immediately once settled (zero idle frames, zero dropped wake redraws).
            boolean needDraw = active || forceFrame;
            forceFrame = false;
            if (needDraw) {
                invalidate();
                lastDrawNanos = frameTimeNanos;
            }
            if (active) {
                choreo.postFrameCallback(this);
            } else {
                framePosted = false;
                long delay = settings.nextTimerDelayMs(System.currentTimeMillis());
                if (wantServer && !uploader.isRunning()) delay = delay < 0 ? 6000L : Math.min(delay, 6000L);
                if (delay >= 0L) {
                    snackHandler.removeCallbacks(timerWakeRunnable);
                    snackHandler.postDelayed(timerWakeRunnable, Math.max(120L, delay));
                    timerPosted = true;
                }
            }
        }
    };

    private void snapAnimations() {
        focusAnim[0] = (confirmKind < 0 && !stylePanelOpen && !segFocused && topFocus < 0 && tileFocus < 0 && settings.page == SettingsState.PAGE_MAIN && focus == 0) ? 1f : 0f;
        for (int i = 1; i < 8; i++) {
            focusAnim[i] = (confirmKind < 0 && !stylePanelOpen && !segFocused && topFocus < 0 && tileFocus < 0 && settings.page == SettingsState.PAGE_MAIN && focus == i) ? 1f : 0f;
            pressAnim[i] = 0f;
        }
        tileFocusAnim = (confirmKind < 0 && !stylePanelOpen && tileFocus >= 0 && settings.page == SettingsState.PAGE_MAIN) ? 1f : 0f;
        for (int i = 0; i < tilePressAnim.length; i++) tilePressAnim[i] = 0f;
        ringAnim = ringTarget; stackAnim = 1f;
        detailAnim = detail ? 1f : 0f;
        modalAnim = confirmKind >= 0 ? 1f : 0f;
        stylePanelAnim = stylePanelOpen ? 1f : 0f;
        styleModeAnim = appearanceModeIndex();
        styleThemeAnim = Themes.IOS27.equals(prefs.uiStyle) ? 1f : 0f;
        autoToggleAnim = model.btAutoOn ? 1f : 0f;
        snackbarAnim = (confirmKind < 0 && !stylePanelOpen && System.currentTimeMillis() < snackbarUntil) ? 1f : 0f;
        segFocusAnim = (segFocused && topFocus < 0 && tileFocus < 0) ? 1f : 0f;
        topFocusAnim = topFocus >= 0 ? 1f : 0f;
        topFocusPos = Math.max(0, Math.min(3, topFocus));
        modalBtnAnim = confirmBtn;
        styleRowAnim = stylePanelRow;
        renderer.dockFocusX = DashboardRenderer.DOCK_FIRST_X + focus * DashboardRenderer.DOCK_SLOT;
        navTransT = 1f; navSnapValid = false;
        lastNavKey = settings.page * 10 + settings.setZone;
    }

    private boolean updateInterpolations(float dt, float sm) {
        boolean active = enterElapsed < enterSpanSec() * 2.4f;
        active |= pal.tickGlassMotion(dt, sm, false);
        float kf = 1f - (float) Math.exp(-UiTokens.RATE_FOCUS * sm * dt);
        for (int i = 0; i < 8; i++) {
            float target = (confirmKind < 0 && !stylePanelOpen && !segFocused && topFocus < 0 && tileFocus < 0 && settings.page == SettingsState.PAGE_MAIN && focus == i) ? 1f : 0f;
            float v = focusAnim[i];
            if (Math.abs(target - v) > 0.003f) active = true;
            v += (target - v) * kf;
            if (Math.abs(target - v) < 0.003f) v = target;
            focusAnim[i] = v;
            float pv = pressAnim[i];
            if (pv > 0.002f) {
                active = true; pv *= (float) Math.exp(-UiTokens.RATE_FOCUS * sm * dt);
                if (pv < 0.002f) pv = 0f;
                pressAnim[i] = pv;
            }
        }
        float tileTarget = (confirmKind < 0 && !stylePanelOpen && tileFocus >= 0 && settings.page == SettingsState.PAGE_MAIN) ? 1f : 0f;
        tileFocusAnim = interpStep(tileFocusAnim, tileTarget, UiTokens.RATE_FOCUS * sm, dt, 0.004f, active);
        active = Math.abs(tileTarget - tileFocusAnim) > 0.004f || active;
        for (int i = 0; i < tilePressAnim.length; i++) {
            float tp = tilePressAnim[i];
            if (tp > 0.002f) {
                active = true; tp *= (float) Math.exp(-UiTokens.RATE_FOCUS * sm * dt);
                if (tp < 0.002f) tp = 0f;
                tilePressAnim[i] = tp;
            }
        }
        active = interp(active, ringTarget - ringAnim, 0.0008f); ringAnim = approach(ringAnim, ringTarget, UiTokens.RATE_OVERLAY * sm, dt);
        if (stackAnim < 0.998f) {
            active = true; stackAnim += (1f - stackAnim) * (1f - (float) Math.exp(-UiTokens.RATE_OVERLAY * sm * dt));
            if (stackAnim > 0.998f) stackAnim = 1f;
        }
        // 分段切换采用固定 0.22s 时长插值（无指数长尾），快速到位不拖沓
        float dTarget = detail ? 1f : 0f;
        float dStep = dt * sm / 0.22f;
        if (Math.abs(dTarget - detailAnim) <= dStep) detailAnim = dTarget;
        else detailAnim += (dTarget > detailAnim ? dStep : -dStep);
        active = Math.abs(dTarget - detailAnim) > 0.0005f || active;
        modalAnim = interpStep(modalAnim, confirmKind >= 0 ? 1f : 0f, UiTokens.RATE_OVERLAY * sm, dt, 0.003f, active); active = Math.abs((confirmKind >= 0 ? 1f : 0f) - modalAnim) > 0.003f || active;
        stylePanelAnim = interpStep(stylePanelAnim, stylePanelOpen ? 1f : 0f, UiTokens.RATE_OVERLAY * sm, dt, 0.003f, active); active = Math.abs((stylePanelOpen ? 1f : 0f) - stylePanelAnim) > 0.003f || active;
        styleModeAnim = interpStep(styleModeAnim, appearanceModeIndex(), UiTokens.RATE_OVERLAY * sm, dt, 0.004f, active); active = Math.abs(appearanceModeIndex() - styleModeAnim) > 0.004f || active;
        styleThemeAnim = interpStep(styleThemeAnim, Themes.IOS27.equals(prefs.uiStyle) ? 1f : 0f, UiTokens.RATE_OVERLAY * sm, dt, 0.004f, active); active = Math.abs((Themes.IOS27.equals(prefs.uiStyle) ? 1f : 0f) - styleThemeAnim) > 0.004f || active;
        autoToggleAnim = interpStep(autoToggleAnim, model.btAutoOn ? 1f : 0f, UiTokens.RATE_OVERLAY * sm, dt, 0.004f, active); active = Math.abs((model.btAutoOn ? 1f : 0f) - autoToggleAnim) > 0.004f || active;
        segFocusAnim = interpStep(segFocusAnim, (segFocused && topFocus < 0 && tileFocus < 0) ? 1f : 0f, UiTokens.RATE_FOCUS * sm, dt, 0.004f, active); active = Math.abs((segFocused ? 1f : 0f) - segFocusAnim) > 0.004f || active;
        topFocusAnim = interpStep(topFocusAnim, topFocus >= 0 ? 1f : 0f, UiTokens.RATE_FOCUS * sm, dt, 0.004f, active); active = Math.abs((topFocus >= 0 ? 1f : 0f) - topFocusAnim) > 0.004f || active;
        if (topFocus >= 0) {
            topFocusPos = approach(topFocusPos, topFocus, UiTokens.RATE_FOCUS * sm, dt);
            if (Math.abs(topFocus - topFocusPos) > 0.002f) active = true;
        }
        modalBtnAnim = interpStep(modalBtnAnim, confirmBtn, UiTokens.RATE_OVERLAY * sm, dt, 0.004f, active); active = Math.abs(confirmBtn - modalBtnAnim) > 0.004f || active;
        styleRowAnim = interpStep(styleRowAnim, stylePanelRow, UiTokens.RATE_OVERLAY * sm, dt, 0.004f, active); active = Math.abs(stylePanelRow - styleRowAnim) > 0.004f || active;

        long now = System.currentTimeMillis();
        float ts = (confirmKind < 0 && !stylePanelOpen && now < snackbarUntil) ? 1f : 0f;
        if (Math.abs(ts - snackbarAnim) > 0.004f) active = true;
        snackbarAnim += (ts - snackbarAnim) * (1f - (float) Math.exp(-UiTokens.RATE_FOCUS * sm * dt));
        if (Math.abs(ts - snackbarAnim) < 0.004f) snackbarAnim = ts;

        // Unified sliding Dock focus bubble X (one shared motion curve & speed multiplier)
        float dockTarget = DashboardRenderer.DOCK_FIRST_X + focus * DashboardRenderer.DOCK_SLOT;
        renderer.dockFocusX = approach(renderer.dockFocusX, dockTarget, UiTokens.RATE_FOCUS * sm, dt);
        if (Math.abs(dockTarget - renderer.dockFocusX) > 0.25f) active = true;

        // Global page push/pop slide transition (one unified curve & speed multiplier)
        int navKey = settings.page * 10 + settings.setZone;
        if (lastNavKey != -1 && navKey != lastNavKey) {
            int rOld = navRankOf(lastNavKey), rNew = navRankOf(navKey);
            navDir = rNew >= rOld ? 1 : -1;
            navTransT = 0f;
            navNextValid = false;
        }
        lastNavKey = navKey;
        if (navTransT < 1f) {
            navTransT = Math.min(1f, navTransT + dt * sm / (UiTokens.MOTION_SLIDE_MS / 1000f));
            active = true;
        } else {
            navSnapValid = false;
            navNextValid = false;
        }

        return active;
    }

    private int navRankOf(int key) {
        int pg = key / 10, zone = key % 10;
        if (pg == SettingsState.PAGE_MAIN) return 0;
        if (pg == SettingsState.PAGE_SETTINGS) return zone == 0 ? 10 : 20;
        return 30;
    }

    private boolean interp(boolean active, float diff, float eps) { return active || Math.abs(diff) > eps; }
    private float approach(float cur, float target, float rate, float dt) {
        float v = cur + (target - cur) * (1f - (float) Math.exp(-rate * dt));
        return Math.abs(target - v) < 0.0008f ? target : v;
    }
    private float interpStep(float cur, float target, float rate, float dt, float eps, boolean dummy) {
        float v = cur + (target - cur) * (1f - (float) Math.exp(-rate * dt));
        return Math.abs(target - v) < eps ? target : v;
    }

    private String effectiveFrameMode() {
        if ("eco".equals(prefs.framePref)) return "eco";
        if ("smooth".equals(prefs.framePref)) return "smooth";
        String pm = state.get("perf_mode", "balanced");
        if ("eco".equals(pm)) return "eco";
        if ("turbo".equals(pm)) return "smooth";
        return "balanced";
    }

    private void drawPageContent(Canvas c) {
        kit.fontLevel = 1;
        if (settings.page == SettingsState.PAGE_MAIN) {
            boolean segFocNow = segFocused && confirmKind < 0 && !stylePanelOpen;
            renderer.draw(kit, c, model, detailAnim,
                    pressAnim, confirmKind >= 0 || stylePanelOpen, segFocNow, segFocusAnim,
                    topFocus, topFocusAnim, topFocusPos, tileFocus, tileFocusAnim, tilePressAnim);
        } else {
            settingsRenderer.draw(kit, c, settings, state, prefs, pal, model, 0f, 0f);
        }
    }

    private void prepareNavSnapshot() {
        if (basicLevel()) { navSnapValid = false; captureParentBlur(); return; }
        if (navSnap == null) {
            navSnap = android.graphics.Bitmap.createBitmap(SNAP_W, SNAP_H, android.graphics.Bitmap.Config.ARGB_8888);
            navSnapCanvas = new android.graphics.Canvas(navSnap);
        }
        if (navScratch == null) {
            navScratch = android.graphics.Bitmap.createBitmap(SNAP_W, SNAP_H, android.graphics.Bitmap.Config.ARGB_8888);
            navScratchCanvas = new android.graphics.Canvas(navScratch);
        }
        if (navTransT < 1f && navSnapValid) {
            // Capture the exact composite currently on screen (outgoing snapshot + cached/live incoming page)
            float t = navTransT;
            float ease = 1f - (1f - t) * (1f - t) * (1f - t);
            ensureNavNext();
            navScratchCanvas.save();
            navScratchCanvas.scale(SNAP_W / UiConfig.W, SNAP_H / UiConfig.H);
            if (navDir > 0) {
                int sA = navScratchCanvas.save();
                navScratchCanvas.translate(-ease * 340f, 0f);
                navScratchCanvas.drawBitmap(navSnap, snapSrc, snapDst, snapBmpPaint);
                navScratchCanvas.restoreToCount(sA);
                int sB = navScratchCanvas.save();
                navScratchCanvas.translate((1f - ease) * UiConfig.W, 0f);
                navScratchCanvas.drawBitmap(navNext, snapSrc, snapDst, snapBmpPaint);
                navScratchCanvas.restoreToCount(sB);
            } else {
                int sD = navScratchCanvas.save();
                navScratchCanvas.translate(-(1f - ease) * 340f, 0f);
                navScratchCanvas.drawBitmap(navNext, snapSrc, snapDst, snapBmpPaint);
                navScratchCanvas.restoreToCount(sD);
                int sS = navScratchCanvas.save();
                navScratchCanvas.translate(ease * UiConfig.W, 0f);
                navScratchCanvas.drawBitmap(navSnap, snapSrc, snapDst, snapBmpPaint);
                navScratchCanvas.restoreToCount(sS);
            }
            navScratchCanvas.restore();
            navSnapCanvas.drawBitmap(navScratch, 0f, 0f, null);
        } else {
            navSnapCanvas.save();
            navSnapCanvas.scale(SNAP_W / UiConfig.W, SNAP_H / UiConfig.H);
            drawPageContent(navSnapCanvas);
            navSnapCanvas.restore();
        }
        kit.resetPaints();
        navSnapValid = true;
        captureParentBlur();
    }

    private void ensureNavNext() {
        if (navNext == null) {
            navNext = android.graphics.Bitmap.createBitmap(SNAP_W, SNAP_H, android.graphics.Bitmap.Config.ARGB_8888);
            navNextCanvas = new android.graphics.Canvas(navNext);
        }
        if (!navNextValid) {
            navNextCanvas.save();
            navNextCanvas.scale(SNAP_W / UiConfig.W, SNAP_H / UiConfig.H);
            drawPageContent(navNextCanvas);
            navNextCanvas.restore();
            kit.resetPaints();
            navNextValid = true;
        }
    }

    @Override protected void onDraw(Canvas raw) {
        float s = Math.min(getWidth() / UiConfig.W, getHeight() / UiConfig.H);
        raw.save();
        raw.translate((getWidth() - UiConfig.W * s) / 2f, (getHeight() - UiConfig.H * s) / 2f);
        raw.scale(s, s);


        boolean blurAsBase = overlayBlurValid && overlayBlurBmp != null
                && (stylePanelOpen || confirmKind >= 0 || modalAnim > 0.004f || stylePanelAnim > 0.004f) && navTransT >= 1f;
        if (blurAsBase) {
            // 底层磨砂快照本身就是当前页面的模糊图：直接作为底层绘制（与上层半透明叠底像素一致），跳过 4K 主页整页实时重绘
            raw.drawColor(pal.bg);
            overlayBlurPaint.setAlpha(255);
            raw.drawBitmap(overlayBlurBmp, null, fullCanvasRect, overlayBlurPaint);
        } else if (!basicLevel() && navTransT < 1f && navSnapValid && navSnap != null) {
            // Standard iOS UINavigationController Push / Pop geometry (cached navNext bitmap, zero per-frame live redraw)
            float t = navTransT;
            float ease = 1f - (1f - t) * (1f - t) * (1f - t);
            if (navDir > 0) {
                int sOld = raw.save();
                raw.translate(-ease * 340f, 0f);
                raw.drawBitmap(navSnap, snapSrc, snapDst, snapBmpPaint);
                raw.restoreToCount(sOld);

                ensureNavNext();
                int sNew = raw.save();
                raw.translate((1f - ease) * UiConfig.W, 0f);
                raw.drawBitmap(navNext, snapSrc, snapDst, snapBmpPaint);
                raw.restoreToCount(sNew);
            } else {
                ensureNavNext();
                int sNew = raw.save();
                raw.translate(-(1f - ease) * 340f, 0f);
                raw.drawBitmap(navNext, snapSrc, snapDst, snapBmpPaint);
                raw.restoreToCount(sNew);

                int sOld = raw.save();
                raw.translate(ease * UiConfig.W, 0f);
                raw.drawBitmap(navSnap, snapSrc, snapDst, snapBmpPaint);
                raw.restoreToCount(sOld);
            }
        } else {
            drawPageContent(raw);
        }

        // 磨砂玻璃模糊底层页面：外观快捷设置面板 / 确认弹窗打开时，底层主页或设置页柔焦虚化
        boolean overlayOpenNow = confirmKind >= 0 || stylePanelOpen;
        float blurProgress = Colors.clamp01(Math.max(modalAnim, stylePanelAnim));
        if (overlayOpenNow && (!prevOverlayOpen || !overlayBlurValid)) captureOverlayBlur();
        prevOverlayOpen = overlayOpenNow;
        if (!blurAsBase && blurProgress > 0.004f && overlayBlurBmp != null && navTransT >= 1f) {
            float be = 1f - (1f - blurProgress) * (1f - blurProgress);
            overlayBlurPaint.setAlpha((int) (255f * be));
            raw.drawBitmap(overlayBlurBmp, null, fullCanvasRect, overlayBlurPaint);
        }

        kit.fontLevel = 1;
        if (modalAnim > 0.004f && navTransT >= 1f) {
            if (confirmKind >= 0) {
                drawModalKind = confirmKind; drawModalTitle = confirmTitle; drawModalDesc = confirmDesc; drawModalOk = confirmOkLabel;
            }
            overlays.drawModal(kit, raw, drawModalKind, confirmBtn, modalAnim, modalBtnAnim, drawModalTitle, drawModalDesc, drawModalOk);
        }
        if (stylePanelAnim > 0.004f && navTransT >= 1f) {
            String summary = "当前：" + (Themes.IOS27.equals(prefs.uiStyle) ? "iOS 27 液态玻璃" : "iOS 18 官方扁平") + "，"
                    + ("light".equals(prefs.appearanceMode) ? "浅色" : "dark".equals(prefs.appearanceMode) ? "深色" : "自动（当前" + (pal.light ? "浅" : "深") + "色）");
            overlays.drawStylePanel(kit, raw, stylePanelAnim, stylePanelRow, styleModeAnim, styleThemeAnim, styleRowAnim, summary);
        }
        if (snackbarAnim > 0.004f) overlays.drawSnackbar(kit, raw, snackbarText, snackbarAnim);

        kit.resetPaints();
        raw.restore();
    }

    /** Capture current page (home or settings) into a small offscreen buffer and velvet-blur it once per overlay open. */
    private void captureOverlayBlur() {
        if (obBusy) return;
        final int slot = obToggle ? 1 : 0; obToggle = !obToggle;
        if (obRaw[slot] == null) {
            obRaw[slot] = BackdropBlur.newBitmap();
            obOut[slot] = BackdropBlur.newBitmap();
            obCanvas[slot] = new android.graphics.Canvas(obRaw[slot]);
        }
        obCanvas[slot].save();
        obCanvas[slot].scale(BackdropBlur.W / UiConfig.W, BackdropBlur.H / UiConfig.H);
        drawPageContent(obCanvas[slot]);
        obCanvas[slot].restore();
        kit.resetPaints();
        obBusy = true;
        final android.graphics.Bitmap rawB = obRaw[slot], outB = obOut[slot];
        BLUR_WORKER.execute(() -> {
            BackdropBlur.blurInto(rawB, outB);
            MAIN_HANDLER.post(() -> {
                obBusy = false;
                overlayBlurBmp = outB;
                overlayBlurValid = true;
                forceFrame = true; wake();
            });
        });
    }

    /** Capture outgoing page before navigation into blurred backdrop for 2nd/3rd-level settings pages (works in reduced-motion too). */
    private void captureParentBlur() {
        if (sbBusy) return;
        final int slot = sbToggle ? 1 : 0; sbToggle = !sbToggle;
        if (sbRaw[slot] == null) {
            sbRaw[slot] = BackdropBlur.newBitmap();
            sbOut[slot] = BackdropBlur.newBitmap();
            sbCanvas[slot] = new android.graphics.Canvas(sbRaw[slot]);
        }
        if (navSnapValid && navSnap != null) {
            sbCanvas[slot].drawBitmap(navSnap, null, new android.graphics.RectF(0f, 0f, BackdropBlur.W, BackdropBlur.H), snapBmpPaint);
        } else {
            sbCanvas[slot].save();
            sbCanvas[slot].scale(BackdropBlur.W / UiConfig.W, BackdropBlur.H / UiConfig.H);
            drawPageContent(sbCanvas[slot]);
            sbCanvas[slot].restore();
            kit.resetPaints();
        }
        sbBusy = true;
        final android.graphics.Bitmap rawB = sbRaw[slot], outB = sbOut[slot];
        BLUR_WORKER.execute(() -> {
            BackdropBlur.blurInto(rawB, outB);
            MAIN_HANDLER.post(() -> {
                sbBusy = false;
                settingsRenderer.frostedParent = outB;
                forceFrame = true; wake();
            });
        });
    }

    private void clickSound() {
        if (prefs.soundOn) playSoundEffect(SoundEffectConstants.CLICK);
    }

    private boolean isOkKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_BUTTON_A
                || keyCode == KeyEvent.KEYCODE_SPACE;
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        long now = System.currentTimeMillis();
        lastInteractionNanos = System.nanoTime();
        wake();

        // 1. Modal confirm dialog
        if (confirmKind >= 0) {
            if (keyCode == KeyEvent.KEYCODE_BACK) { confirmKind = -1; clickSound(); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) { if (confirmBtn != 0) clickSound(); confirmBtn = 0; return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) { if (confirmBtn != 1) clickSound(); confirmBtn = 1; return true; }
            if (isOkKey(keyCode)) {
                if (now - lastActivateAt < 350L) return true;
                lastActivateAt = now;
                clickSound();
                if (confirmBtn == 0) confirmKind = -1;
                else {
                    String cmd = confirmCmd; int kind = confirmKind;
                    confirmKind = -1;
                    if (kind >= 0 && kind < 5) pressAnim[kind] = 1f;
                    lastCommandAtMs = now;
                    bridge.sendCommand(cmd);
                }
                return true;
            }
            return true;
        }

        // 2. Official appearance quick panel (rows: 0 mode, 1 style, 2 wallpaper gallery entry)
        if (stylePanelOpen) {
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_MENU) {
                stylePanelOpen = false; clickSound(); return true;
            }
            if (isOkKey(keyCode)) {
                if (stylePanelRow == 2 || stylePanelRow == 3) {
                    prepareNavSnapshot();
                    stylePanelOpen = false;
                    stylePanelAnim = 0f; // 切页推入动画期间不再叠加绘制正在关闭的浮层玻璃与其模糊底，避免双层全屏混合卡顿
                    overlayBlurValid = false;
                    segFocused = false; topFocus = -1;
                    if (stylePanelRow == 2) {
                        settings.setCat = 4; settings.setZone = 1;
                        settings.openWallpaperGallery(settingsHost, SettingsState.PAGE_MAIN);
                    } else {
                        settings.openCards(SettingsState.PAGE_MAIN, 0, settingsHost);
                    }
                    wake();
                } else if (stylePanelRow == 0) {
                    int idx = (appearanceModeIndex() + 1) % 3;
                    String m = idx == 0 ? "light" : idx == 2 ? "auto" : "dark";
                    prefs.setString("appearance_mode", m);
                    syncPalette(true); rebuildModel(); clickSound(); wake();
                } else {
                    String st = Themes.IOS27.equals(prefs.uiStyle) ? Themes.IOS18 : Themes.IOS27;
                    prefs.setString("ui_style", st);
                    syncPalette(true); rebuildModel(); clickSound(); wake();
                }
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                int d = keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : 3;
                stylePanelRow = (stylePanelRow + d) % 4;
                clickSound(); wake(); return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                int d = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                if (stylePanelRow == 0) {
                    int idx = appearanceModeIndex() + d;
                    idx = Math.max(0, Math.min(2, idx));
                    String m = idx == 0 ? "light" : idx == 2 ? "auto" : "dark";
                    if (!m.equals(prefs.appearanceMode)) {
                        prefs.setString("appearance_mode", m);
                        syncPalette(true); rebuildModel(); clickSound(); wake();
                    }
                } else if (stylePanelRow == 1) {
                    int idx = (Themes.IOS27.equals(prefs.uiStyle) ? 1 : 0) + d;
                    idx = Math.max(0, Math.min(1, idx));
                    String st = idx == 1 ? Themes.IOS27 : Themes.IOS18;
                    if (!st.equals(prefs.uiStyle)) {
                        prefs.setString("ui_style", st);
                        syncPalette(true); rebuildModel(); clickSound(); wake();
                    }
                }
                return true;
            }
            return true;
        }

        // 3. Settings center pages (BACK debounce prevents accidental double-pop; snapshot on real navigation keys)
        if (settings.page != SettingsState.PAGE_MAIN) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (now - lastBackAt < 200L) return true;
                lastBackAt = now;
            }
            if (willChangeNavKey(keyCode)) prepareNavSnapshot();
            settings.handleKey(keyCode, event, settingsHost);
            wake();
            return true;
        }

        // 4. Main dashboard — two spatial focus zones: top = 守护趋势/详细诊断 开关, bottom = 8 键 Dock
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (now - lastMenuAt < 260L) return true;
            lastMenuAt = now;
            detail = !detail; rebuildModel(); clickSound(); wake();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (tileFocus >= 0) { tileFocus = -1; clickSound(); wake(); return true; }
            if (topFocus >= 0) { topFocus = -1; clickSound(); wake(); return true; }
            if (segFocused) { segFocused = false; clickSound(); wake(); return true; }
            if (detail) { detail = false; rebuildModel(); clickSound(); wake(); return true; }
            return super.onKeyDown(keyCode, event);
        }
        if (isOkKey(keyCode)) {
            if (now - lastActivateAt < 320L) return true;
            lastActivateAt = now;
            if (tileFocus >= 0) {
                int tf = tileFocus;
                if (!basicLevel()) tilePressAnim[tf] = 1f;
                clickSound();
                openTile(tf);
                wake();
                return true;
            }
            if (topFocus >= 0) {
                // 恢复原先直达体验：主页 4 张指标卡（可用内存/交换占用/CPU/GPU 温度）按 OK 进入「自定义主页卡片」二级页并定位当前卡槽
                int slot = Math.max(0, Math.min(3, topFocus));
                prepareNavSnapshot();
                topFocus = -1; topFocusAnim = 0f; segFocused = false;
                settings.openCards(SettingsState.PAGE_MAIN, slot, settingsHost);
                wake();
                return true;
            }
            if (segFocused) {
                detail = !detail; rebuildModel(); clickSound(); wake();
                return true;
            }
            pressAnim[focus] = basicLevel() ? 0f : 1f;
            clickSound();
            activateMain();
            return true;
        }
        boolean dpad = keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                || keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN;
        if (!dpad) return super.onKeyDown(keyCode, event);
        if (event.getRepeatCount() > 0 && now - lastMoveAt < 95L) return true;
        lastMoveAt = now;

        if (topFocus >= 0) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (topFocus > 0) { topFocus--; clickSound(); }
                    break;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (topFocus < 3) { topFocus++; clickSound(); }
                    break;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    topFocus = -1; segFocused = true; clickSound();
                    break;
                default:
                    break;
            }
            wake();
            return true;
        }

        if (segFocused) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (detail) { detail = false; rebuildModel(); clickSound(); }
                    break;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (!detail) { detail = true; rebuildModel(); clickSound(); }
                    break;
                case KeyEvent.KEYCODE_DPAD_UP:
                    topFocus = 0; segFocused = false; clickSound();
                    break;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    segFocused = false; tileFocus = lastTile; clickSound();
                    break;
                default:
                    break;
            }
            wake();
            return true;
        }

        if (tileFocus >= 0) {
            // 4 张横向入口卡：左右直走，上回趋势分段，下落点按水平距离最近的 Dock 项
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (tileFocus > 0) { tileFocus--; lastTile = tileFocus; clickSound(); }
                    break;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (tileFocus < 3) { tileFocus++; lastTile = tileFocus; clickSound(); }
                    break;
                case KeyEvent.KEYCODE_DPAD_UP:
                    tileFocus = -1; segFocused = true; clickSound();
                    break;
                case KeyEvent.KEYCODE_DPAD_DOWN: {
                    int[] toDock = {0, 1, 3, 4};
                    focus = toDock[Math.max(0, Math.min(3, tileFocus))];
                    tileFocus = -1; clickSound();
                    break;
                }
                default:
                    break;
            }
            wake();
            return true;
        }

        // Dock focus: UP moves up onto the feature tiles, LEFT/RIGHT slide smoothly along 5-item Dock
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP: {
                int[] toTile = {0, 1, 1, 2, 3};
                tileFocus = toTile[Math.max(0, Math.min(4, focus))];
                lastTile = tileFocus;
                clickSound(); wake(); return true;
            }
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return true; // Dock stays at bottom edge
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (focus > 0) { focus--; clickSound(); }
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (focus < DashboardRenderer.DOCK_COUNT - 1) { focus++; clickSound(); }
                break;
        }
        wake();
        return true;
    }

    private int lastTile = 0;

    private void openTile(int idx) {
        if (bridge == null) return;
        int[] pages = {DiagnosticPanel.PATHS, DiagnosticPanel.QUICK, DiagnosticPanel.HEALTH, DiagnosticPanel.CRASHES};
        int i = Math.max(0, Math.min(pages.length - 1, idx));
        lastTile = i;
        bridge.openDiagnosticsPage(pages[i], basicLevel() || "eco".equals(state.get("perf_mode", "balanced")));
    }

    /** True only when the key is likely to change page/setZone (avoids redundant software snapshot draws). */
    private boolean willChangeNavKey(int keyCode) {
        int pg = settings.page;
        if (pg == SettingsState.PAGE_SETTINGS) {
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_MENU) return true;
            if (settings.setZone == 0) {
                return keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || isOkKey(keyCode);
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return true;
            if (isOkKey(keyCode)) {
                Params.Spec[] items = settings.curItems();
                if (settings.itemIdx < 0 || settings.itemIdx >= items.length) return false;
                Params.Spec p = items[settings.itemIdx];
                if (p.type == Params.T_BOOL || p.type == Params.T_INFO) return false;
                if (p.type == Params.T_ACTION) {
                    String k = p.key;
                    return "glass_wallpaper".equals(k) || "custom_cards".equals(k)
                            || "upload_wallpaper".equals(k) || "whitelist".equals(k);
                }
                return true;
            }
            return false;
        }
        // Sub-pages: BACK always pops; report/menu handled in-page; other actions mostly stay on same page
        return keyCode == KeyEvent.KEYCODE_BACK;
    }

    private void activateMain() {
        segFocused = false;
        topFocus = -1;
        boolean paused = state.num("paused", 0L) == 1L;
        // 精简后 5 项 Dock：0 立即清理 · 1 暂停/恢复守护 · 2 诊断中心 · 3 设置中心 · 4 外观壁纸
        switch (focus) {
            case 0:
                if (state.num("shz_granted", 0L) == 1L) {
                    confirmKind = 4; confirmCmd = "clean_cached"; confirmTitle = "立即清理后台？";
                    confirmDesc = "结束非保护后台缓存与顽固占存应用，前台、媒体会话与白名单不受影响";
                    confirmOkLabel = "确认清理";
                } else {
                    confirmKind = 4; confirmCmd = "clean_cached"; confirmTitle = "去清理后台大户？";
                    confirmDesc = "未启用 Shizuku，将打开最大非保护占存应用详情页，在系统页点强行停止即可释放";
                    confirmOkLabel = "打开详情页";
                }
                confirmBtn = 1;
                break;
            case 1:
                lastCommandAtMs = System.currentTimeMillis();
                bridge.sendCommand(paused ? "resume" : "pause");
                break;
            case 2:
                bridge.openDiagnostics(basicLevel() || "eco".equals(state.get("perf_mode", "balanced")));
                break;
            case 3:
                prepareNavSnapshot();
                settings.open();
                wake();
                break;
            default:
                stylePanelOpen = true;
                stylePanelRow = 0;
                styleRowAnim = 0f;
                styleModeAnim = appearanceModeIndex();
                styleThemeAnim = Themes.IOS27.equals(prefs.uiStyle) ? 1f : 0f;
                break;
        }
    }
}

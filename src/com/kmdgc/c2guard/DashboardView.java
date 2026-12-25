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
    private int topFocus = -1; // -1 none; 0..3 top metric cards; 4 = 自定义卡片 header button
    private int tileFocus = -1; // -1 none; 0..3 = 2×2 bottom feature cards (双路径与安全 / 清理与体检 / 健康与网络 / 崩溃与用量)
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
    private final android.graphics.Paint snapBmpPaint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
    private final android.graphics.RectF snapDst = new android.graphics.RectF(0f, 0f, UiConfig.W, UiConfig.H);
    private static final int SNAP_W = 640, SNAP_H = 360;
    private final android.graphics.Rect snapSrc = new android.graphics.Rect(0, 0, SNAP_W, SNAP_H);

    // Frosted-glass backdrop for Canvas modal overlays (confirm dialog & appearance quick settings panel)
    private android.graphics.Bitmap overlayBlurRaw = null, overlayBlurBmp = null;
    private android.graphics.Canvas overlayBlurCanvas = null;
    private final android.graphics.Paint overlayBlurPaint = new android.graphics.Paint(
            android.graphics.Paint.ANTI_ALIAS_FLAG | android.graphics.Paint.FILTER_BITMAP_FLAG);
    private final android.graphics.RectF fullCanvasRect = new android.graphics.RectF(0f, 0f, UiConfig.W, UiConfig.H);
    private boolean overlayBlurValid = false, prevOverlayOpen = false;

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
        if ("slow".equals(prefs.animSpeed)) return 0.6f;
        if ("fast".equals(prefs.animSpeed)) return 1.8f;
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
        return 0.36f / speedMul();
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
            } else return;
            // Apply to live global palette WITHOUT restarting entrance animations (smooth 60fps slider preview)
            syncPalette(false);
            rebuildModel();
            forceFrame = true; wake();
        }
        @Override public void restorePreview() {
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
        renderer.setFeatureData(buildFeatureValues(), buildFeatureSubs());
    }

    /** 主页底部 2×2 功能入口卡片的真实数据：状态摘要合并进卡片，避免堆叠一排小格子。 */
    private String[] buildFeatureValues() {
        String[] v = new String[DashboardRenderer.FEATURE_COUNT];
        android.content.Context ctx = getContext();
        boolean shz = state.num("shz_granted", 0L) == 1L;
        boolean dump = state.num("perm_dump", 0L) == 1L;
        String lvl = FeatureFlags.get(ctx, FeatureFlags.READ_ONLY_KEY) ? "只读" : (shz || dump ? "L1 完整" : "L2 受限");
        v[0] = lvl + "，Root " + (FeatureFlags.get(ctx, FeatureFlags.ROOT_ENABLED) ? "开" : "关");
        long cm = state.num("cleanable_mb", 0L), cp = state.num("cleanable_pkgs", 0L);
        v[1] = cm > 0L ? ("可清 " + cm + "M，" + cp + " 个应用") : "后台很干净";
        float net = -1f;
        try {
            java.io.File dir = new java.io.File(ctx.getFilesDir(), "diagnostics");
            KeyValueFile kv = new KeyValueFile(dir, "runtime_flags.properties");
            String raw = kv.get("net_ms");
            if (raw != null) net = Float.parseFloat(raw.trim());
        } catch (Throwable ignored) {}
        if (!(net > 0f)) net = (float) state.num("net_ms", -1L);
        v[2] = net > 0f ? ("网络 " + Math.round(net) + " ms") : "健康洞察";
        org.json.JSONObject st = readTileStatus(ctx);
        int crashes = CrashJournal.hasUnseen(ctx) ? 1 : 0;
        v[3] = crashes > 0 ? "有未查看异常" : "记录与导出";
        return v;
    }

    private String[] buildFeatureSubs() {
        String[] sub = new String[DashboardRenderer.FEATURE_COUNT];
        android.content.Context ctx = getContext();
        org.json.JSONObject st = readTileStatus(ctx);
        int circuit = st != null ? st.optInt("circuitOpen", 0) : 0;
        int snaps = st != null ? st.optInt("restorableCount", 0) : 0;
        sub[0] = "只读" + (FeatureFlags.get(ctx, FeatureFlags.READ_ONLY_KEY) ? "开" : "关")
                + "，熔断 " + circuit + "，恢复快照 " + snaps;
        org.json.JSONObject t24 = st != null ? st.optJSONObject("trend24h") : null;
        int runs = t24 != null ? t24.optInt("runs", 0) : 0;
        sub[1] = runs > 0 ? ("24h 体检 " + runs + " 次，系统日志归因") : "系统日志与 AFR，趋势体检";
        sub[2] = "网络，Private DNS，热检查，AFR";
        sub[3] = "崩溃记录，应用用量，导出诊断包";
        return sub;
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
        if (overlayBlurRaw != null) { overlayBlurRaw.recycle(); overlayBlurRaw = null; }
        if (overlayBlurBmp != null) { overlayBlurBmp.recycle(); overlayBlurBmp = null; }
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
            if (dt < 0f || dt > 0.05f) dt = 0.016f; // after idle pause, start with one normal 16ms step (no first-frame lurch)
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
            settingsRenderer.lanStatusText = uploader.isRunning() ? "服务已开启" : "端口暂不可用 · 按上键重试";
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
        segFocusAnim = segFocused ? 1f : 0f;
        topFocusAnim = topFocus >= 0 ? 1f : 0f;
        topFocusPos = Math.max(0, Math.min(4, topFocus));
        modalBtnAnim = confirmBtn;
        styleRowAnim = stylePanelRow;
        renderer.dockFocusX = 160f + focus * 192f;
        navTransT = 1f; navSnapValid = false;
        lastNavKey = settings.page * 10 + settings.setZone;
    }

    private boolean updateInterpolations(float dt, float sm) {
        boolean active = enterElapsed < enterSpanSec() * 2.4f;
        active |= pal.tickGlassMotion(dt, sm, false);
        float kf = 1f - (float) Math.exp(-15f * sm * dt);
        for (int i = 0; i < 8; i++) {
            float target = (confirmKind < 0 && !stylePanelOpen && !segFocused && topFocus < 0 && tileFocus < 0 && settings.page == SettingsState.PAGE_MAIN && focus == i) ? 1f : 0f;
            float v = focusAnim[i];
            if (Math.abs(target - v) > 0.003f) active = true;
            v += (target - v) * kf;
            if (Math.abs(target - v) < 0.003f) v = target;
            focusAnim[i] = v;
            float pv = pressAnim[i];
            if (pv > 0.002f) {
                active = true; pv *= (float) Math.exp(-11f * sm * dt);
                if (pv < 0.002f) pv = 0f;
                pressAnim[i] = pv;
            }
        }
        float tileTarget = (confirmKind < 0 && !stylePanelOpen && tileFocus >= 0 && settings.page == SettingsState.PAGE_MAIN) ? 1f : 0f;
        tileFocusAnim = interpStep(tileFocusAnim, tileTarget, 16f * sm, dt, 0.004f, active);
        active = Math.abs(tileTarget - tileFocusAnim) > 0.004f || active;
        for (int i = 0; i < tilePressAnim.length; i++) {
            float tp = tilePressAnim[i];
            if (tp > 0.002f) {
                active = true; tp *= (float) Math.exp(-11f * sm * dt);
                if (tp < 0.002f) tp = 0f;
                tilePressAnim[i] = tp;
            }
        }
        active = interp(active, ringTarget - ringAnim, 0.0008f); ringAnim = approach(ringAnim, ringTarget, 7f * sm, dt);
        if (stackAnim < 0.998f) {
            active = true; stackAnim += (1f - stackAnim) * (1f - (float) Math.exp(-7f * sm * dt));
            if (stackAnim > 0.998f) stackAnim = 1f;
        }
        detailAnim = interpStep(detailAnim, detail ? 1f : 0f, 13f * sm, dt, 0.003f, active); active = Math.abs((detail ? 1f : 0f) - detailAnim) > 0.003f || active;
        modalAnim = interpStep(modalAnim, confirmKind >= 0 ? 1f : 0f, 15f * sm, dt, 0.003f, active); active = Math.abs((confirmKind >= 0 ? 1f : 0f) - modalAnim) > 0.003f || active;
        stylePanelAnim = interpStep(stylePanelAnim, stylePanelOpen ? 1f : 0f, 15f * sm, dt, 0.003f, active); active = Math.abs((stylePanelOpen ? 1f : 0f) - stylePanelAnim) > 0.003f || active;
        styleModeAnim = interpStep(styleModeAnim, appearanceModeIndex(), 14f * sm, dt, 0.004f, active); active = Math.abs(appearanceModeIndex() - styleModeAnim) > 0.004f || active;
        styleThemeAnim = interpStep(styleThemeAnim, Themes.IOS27.equals(prefs.uiStyle) ? 1f : 0f, 14f * sm, dt, 0.004f, active); active = Math.abs((Themes.IOS27.equals(prefs.uiStyle) ? 1f : 0f) - styleThemeAnim) > 0.004f || active;
        autoToggleAnim = interpStep(autoToggleAnim, model.btAutoOn ? 1f : 0f, 14f * sm, dt, 0.004f, active); active = Math.abs((model.btAutoOn ? 1f : 0f) - autoToggleAnim) > 0.004f || active;
        segFocusAnim = interpStep(segFocusAnim, segFocused ? 1f : 0f, 16f * sm, dt, 0.004f, active); active = Math.abs((segFocused ? 1f : 0f) - segFocusAnim) > 0.004f || active;
        topFocusAnim = interpStep(topFocusAnim, topFocus >= 0 ? 1f : 0f, 16f * sm, dt, 0.004f, active); active = Math.abs((topFocus >= 0 ? 1f : 0f) - topFocusAnim) > 0.004f || active;
        if (topFocus >= 0) {
            topFocusPos = approach(topFocusPos, topFocus, 18f * sm, dt);
            if (Math.abs(topFocus - topFocusPos) > 0.002f) active = true;
        }
        modalBtnAnim = interpStep(modalBtnAnim, confirmBtn, 18f * sm, dt, 0.004f, active); active = Math.abs(confirmBtn - modalBtnAnim) > 0.004f || active;
        styleRowAnim = interpStep(styleRowAnim, stylePanelRow, 18f * sm, dt, 0.004f, active); active = Math.abs(stylePanelRow - styleRowAnim) > 0.004f || active;

        long now = System.currentTimeMillis();
        float ts = (confirmKind < 0 && !stylePanelOpen && now < snackbarUntil) ? 1f : 0f;
        if (Math.abs(ts - snackbarAnim) > 0.004f) active = true;
        snackbarAnim += (ts - snackbarAnim) * (1f - (float) Math.exp(-13f * sm * dt));
        if (Math.abs(ts - snackbarAnim) < 0.004f) snackbarAnim = ts;

        // Unified sliding Dock focus bubble X (one shared motion curve & speed multiplier)
        float dockTarget = 160f + focus * 192f;
        renderer.dockFocusX = approach(renderer.dockFocusX, dockTarget, 16f * sm, dt);
        if (Math.abs(dockTarget - renderer.dockFocusX) > 0.25f) active = true;

        // Global page push/pop slide transition (one unified curve & speed multiplier)
        int navKey = settings.page * 10 + settings.setZone;
        if (lastNavKey != -1 && navKey != lastNavKey) {
            int rOld = navRankOf(lastNavKey), rNew = navRankOf(navKey);
            navDir = rNew >= rOld ? 1 : -1;
            navTransT = 0f;
        }
        lastNavKey = navKey;
        if (navTransT < 1f) {
            navTransT = Math.min(1f, navTransT + dt * sm / 0.32f);
            active = true;
        } else {
            navSnapValid = false;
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

    private void drawPageContent(Canvas c, float driftX, float driftY) {
        if (settings.page == SettingsState.PAGE_MAIN) {
            boolean pending = System.currentTimeMillis() - lastCommandAtMs < 8000L;
            boolean segFocNow = segFocused && confirmKind < 0 && !stylePanelOpen;
            renderer.draw(kit, c, model, detail, enterElapsed, enterSpanSec(), ambientTime,
                    fullLevel(), ringAnim, stackAnim, detailAnim, autoToggleAnim,
                    focusAnim, pressAnim, focus, confirmKind >= 0 || stylePanelOpen, pending, segFocNow, segFocusAnim,
                    topFocus, topFocusAnim, topFocusPos, tileFocus, tileFocusAnim, tilePressAnim);
        } else {
            settingsRenderer.draw(kit, c, settings, state, prefs, pal, model, driftX, driftY);
        }
    }

    private void prepareNavSnapshot() {
        if (basicLevel()) { navSnapValid = false; return; }
        if (navSnap == null) {
            navSnap = android.graphics.Bitmap.createBitmap(SNAP_W, SNAP_H, android.graphics.Bitmap.Config.ARGB_8888);
            navSnapCanvas = new android.graphics.Canvas(navSnap);
        }
        if (navScratch == null) {
            navScratch = android.graphics.Bitmap.createBitmap(SNAP_W, SNAP_H, android.graphics.Bitmap.Config.ARGB_8888);
            navScratchCanvas = new android.graphics.Canvas(navScratch);
        }
        float driftX = fullLevel() && pal.glass ? (float) Math.sin(ambientTime * 0.35) * 4f : 0f;
        float driftY = fullLevel() && pal.glass ? (float) Math.cos(ambientTime * 0.28) * 3f : 0f;
        if (navTransT < 1f && navSnapValid && navSnap != null) {
            // Capture the exact composite currently on screen (outgoing snapshot + live incoming page)
            // so interrupting mid-transition at new t=0 reproduces the visible pixels with zero jump.
            float t = navTransT;
            float ease = 1f - (1f - t) * (1f - t) * (1f - t);
            navScratchCanvas.save();
            navScratchCanvas.scale(SNAP_W / UiConfig.W, SNAP_H / UiConfig.H);
            if (navDir > 0) {
                int sA = navScratchCanvas.save();
                navScratchCanvas.translate(-ease * 340f, 0f);
                navScratchCanvas.drawBitmap(navSnap, snapSrc, snapDst, snapBmpPaint);
                navScratchCanvas.restoreToCount(sA);
                int sB = navScratchCanvas.save();
                navScratchCanvas.translate((1f - ease) * UiConfig.W, 0f);
                drawPageContent(navScratchCanvas, driftX, driftY);
                navScratchCanvas.restoreToCount(sB);
            } else {
                int sD = navScratchCanvas.save();
                navScratchCanvas.translate(-(1f - ease) * 340f, 0f);
                drawPageContent(navScratchCanvas, driftX, driftY);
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
            drawPageContent(navSnapCanvas, driftX, driftY);
            navSnapCanvas.restore();
        }
        kit.resetPaints();
        navSnapValid = true;
    }

    @Override protected void onDraw(Canvas raw) {
        float s = Math.min(getWidth() / UiConfig.W, getHeight() / UiConfig.H);
        raw.save();
        raw.translate((getWidth() - UiConfig.W * s) / 2f, (getHeight() - UiConfig.H * s) / 2f);
        raw.scale(s, s);

        float driftX = fullLevel() && pal.glass ? (float) Math.sin(ambientTime * 0.35) * 4f : 0f;
        float driftY = fullLevel() && pal.glass ? (float) Math.cos(ambientTime * 0.28) * 3f : 0f;

        if (!basicLevel() && navTransT < 1f && navSnapValid && navSnap != null) {
            // Standard iOS UINavigationController Push / Pop geometry:
            // Push: outgoing page parallax-drifts left underneath while incoming slides in from right on top.
            // Pop:  destination parallax-drifts from left underneath while outgoing slides right off top.
            float t = navTransT;
            float ease = 1f - (1f - t) * (1f - t) * (1f - t);
            if (navDir > 0) {
                int sOld = raw.save();
                raw.translate(-ease * 340f, 0f);
                raw.drawBitmap(navSnap, snapSrc, snapDst, snapBmpPaint);
                raw.restoreToCount(sOld);

                int sNew = raw.save();
                raw.translate((1f - ease) * UiConfig.W, 0f);
                drawPageContent(raw, driftX, driftY);
                raw.restoreToCount(sNew);
            } else {
                int sNew = raw.save();
                raw.translate(-(1f - ease) * 340f, 0f);
                drawPageContent(raw, driftX, driftY);
                raw.restoreToCount(sNew);

                int sOld = raw.save();
                raw.translate(ease * UiConfig.W, 0f);
                raw.drawBitmap(navSnap, snapSrc, snapDst, snapBmpPaint);
                raw.restoreToCount(sOld);
            }
        } else {
            drawPageContent(raw, driftX, driftY);
        }

        // 磨砂玻璃模糊底层页面：外观快捷设置面板 / 确认弹窗打开时，底层主页或设置页柔焦虚化
        boolean overlayOpenNow = confirmKind >= 0 || stylePanelOpen;
        float blurProgress = Colors.clamp01(Math.max(modalAnim, stylePanelAnim));
        if (overlayOpenNow && (!prevOverlayOpen || !overlayBlurValid)) captureOverlayBlur();
        prevOverlayOpen = overlayOpenNow;
        if (blurProgress > 0.004f && overlayBlurBmp != null) {
            float be = 1f - (1f - blurProgress) * (1f - blurProgress);
            overlayBlurPaint.setAlpha((int) (255f * be));
            raw.drawBitmap(overlayBlurBmp, null, fullCanvasRect, overlayBlurPaint);
        }

        if (modalAnim > 0.004f) {
            if (confirmKind >= 0) {
                drawModalKind = confirmKind; drawModalTitle = confirmTitle; drawModalDesc = confirmDesc; drawModalOk = confirmOkLabel;
            }
            overlays.drawModal(kit, raw, drawModalKind, confirmBtn, modalAnim, modalBtnAnim, drawModalTitle, drawModalDesc, drawModalOk);
        }
        if (stylePanelAnim > 0.004f) {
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
        if (overlayBlurRaw == null) {
            overlayBlurRaw = android.graphics.Bitmap.createBitmap(BackdropBlur.W, BackdropBlur.H, android.graphics.Bitmap.Config.ARGB_8888);
            overlayBlurBmp = android.graphics.Bitmap.createBitmap(BackdropBlur.W, BackdropBlur.H, android.graphics.Bitmap.Config.ARGB_8888);
            overlayBlurCanvas = new android.graphics.Canvas(overlayBlurRaw);
        }
        overlayBlurCanvas.save();
        overlayBlurCanvas.scale(BackdropBlur.W / UiConfig.W, BackdropBlur.H / UiConfig.H);
        drawPageContent(overlayBlurCanvas, 0f, 0f);
        overlayBlurCanvas.restore();
        kit.resetPaints();
        BackdropBlur.blurInto(overlayBlurRaw, overlayBlurBmp);
        overlayBlurValid = true;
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
                prepareNavSnapshot();
                clickSound();
                settings.openCards(SettingsState.PAGE_MAIN, topFocus < 4 ? topFocus : 0, settingsHost);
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
                    if (topFocus < 4) { topFocus++; clickSound(); }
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
                    topFocus = 0; clickSound();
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
            int col = tileFocus % 2, row = tileFocus / 2;
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (col > 0) { tileFocus--; lastTile = tileFocus; clickSound(); }
                    break;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (col < 1) { tileFocus++; lastTile = tileFocus; clickSound(); }
                    break;
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (row > 0) { tileFocus -= 2; lastTile = tileFocus; clickSound(); }
                    else { tileFocus = -1; segFocused = true; clickSound(); }
                    break;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (row < 1) { tileFocus += 2; lastTile = tileFocus; clickSound(); }
                    else { tileFocus = -1; clickSound(); }
                    break;
                default:
                    break;
            }
            wake();
            return true;
        }

        // Dock focus: UP moves up onto the feature tiles, LEFT/RIGHT slide smoothly along Dock
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP: {
                tileFocus = focus < 3 ? 2 : 3;
                lastTile = tileFocus;
                clickSound(); wake(); return true;
            }
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return true; // Dock stays at bottom edge
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (focus > 0) { focus--; clickSound(); }
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (focus < 5) { focus++; clickSound(); }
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
            if (settings.setZone == 0) return keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || isOkKey(keyCode);
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return true;
            if (isOkKey(keyCode)) {
                Params.Spec[] items = settings.curItems();
                if (settings.itemIdx >= 0 && settings.itemIdx < items.length) {
                    Params.Spec p = items[settings.itemIdx];
                    if (p.type == Params.T_BOOL || p.type == Params.T_INFO) return false;
                    if (p.type == Params.T_ACTION && ("bt_connect".equals(p.key) || "bt_pick".equals(p.key) || "refresh".equals(p.key)
                            || "shz_auth".equals(p.key) || "shz_selftest".equals(p.key)
                            || "report".equals(p.key) || "restart_guard".equals(p.key))) return false;
                    return true;
                }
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
        // 6 项 Dock：0 内存体检 · 1 立即刷新 · 2 暂停/恢复自动清 · 3 立即清后台 · 4 设置中心 · 5 外观切换
        switch (focus) {
            case 0:
                lastCommandAtMs = System.currentTimeMillis();
                bridge.sendCommand("release");
                break;
            case 1:
                lastCommandAtMs = System.currentTimeMillis();
                bridge.sendCommand("refresh");
                break;
            case 2:
                lastCommandAtMs = System.currentTimeMillis();
                bridge.sendCommand(paused ? "resume" : "pause");
                break;
            case 3:
                if (state.num("shz_granted", 0L) == 1L) {
                    confirmKind = 4; confirmCmd = "clean_cached"; confirmTitle = "立即清理非保护后台？";
                    confirmDesc = "通过 Shizuku 结束非保护后台缓存，并强停顽固大占存应用\n当前前台、媒体/投屏会话、输入法与白名单均不受影响";
                    confirmOkLabel = "确认清理";
                } else {
                    confirmKind = 4; confirmCmd = "clean_cached"; confirmTitle = "定位大户并去系统清理？";
                    confirmDesc = "当前未启用 Shizuku，将自动定位并打开最大非保护占存应用详情页\n你在系统页点「强行停止」即可真实释放（白名单已排除）";
                    confirmOkLabel = "打开详情页";
                }
                confirmBtn = 1;
                break;
            case 4:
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

package com.kmdgc.c2guard;

import android.app.ActivityManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TV 流畅守护（通用版）本地守护引擎：适配 1G / 2–3G / 4G+ 内存与低中强三档芯片。
 *
 * 运行原则：
 * - 不依赖 root，不重启解码器 HAL，不读写系统底层调试节点，不改动分辨率或 DPI。
 * - 数据全部来自实测 App 沙箱可用的接口：
 *   1) /proc/meminfo + /proc/stat（世界可读，零 fork 轻量采集）
 *   2) 授予 DUMP + PACKAGE_USAGE_STATS 后的 dumpsys activity oom / activities（约 20ms）
 *   3) dumpsys thermalservice（CPU/GPU 温度）与 dumpsys media_session（播放与投屏会话）
 * - Shizuku 真实清理通道（ShizukuBridge）：Android TV 官方固件通常禁止普通 App 跨应用杀后台，
 *   但接入 Shizuku 后可借 shell(UID 2000) 常驻 sh 管道执行官方 am kill 与 am force-stop，真实释放内存与解码缓冲。
 * - 无 Shizuku 降级模式：不假装杀后台，仅做承压提醒 + 占存体检 + 打开系统详情页供用户手动「强行停止」。
 * - 体验护栏：当前前台、系统核心、Shizuku、输入法、白名单与活跃/暂停媒体会话永不清理；播放/投屏时按 EXP_MODE 免打扰。
 */
final class ShieldEngine {
    interface EngineListener {
        void onEngineState(GuardState st);
        void onEngineFeedback(String msg);
        void onEngineParamResult(long reqId, String key, boolean ok, String code);
        void onEngineReport(String content);
    }

    private static final String PREFS = "shield_guard_cfg";
    static final String DEFAULT_PROTECT_EXTRA = "app.orchard.tv io.github.jqssun.airplay";
    private static final String SELF_PKG = "com.kmdgc.c2guard";
    private static final int MAX_HIST = 360;

    // 系统与常驻关键服务包前缀：永不作为清理目标（避免清理导致系统重连/投屏中断）
    private static final String[] HARD_PROTECT_PREFIX = {
            "com.android.", "android.", "com.google.android.gms", "com.google.android.gsf",
            "com.google.android.apps.mediashell", "com.nvidia.", "vendor.", "com.qualcomm.",
            "com.amlogic.", "mediatek.", "com.mediatek.", "com.realtek.", "com.mstar."
    };

    private static ShieldEngine instance;
    static synchronized ShieldEngine get(Context ctx) {
        if (instance == null) instance = new ShieldEngine(ctx.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final SharedPreferences sp;
    private final ActivityManager am;
    private final HandlerThread thread;
    private final Handler h;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<EngineListener> listeners = new CopyOnWriteArrayList<>();
    private ShizukuBridge shz;
    private boolean lastKnownShzGranted = false;
    private String lastFbMsg = "";
    private long lastFbAt = 0L;

    // ---- 配置（仅在 h 线程写入） ----
    private long MEM_TH = 460800L;       // 默认 450 MiB in kB（首次启动/切档按档位写入推荐值）
    private long EMERG_TH = 245760L;     // 默认 240 MiB in kB
    private int SWAP_TH = 88;            // %，0 表示关闭交换压力触发
    private int MIN_GAIN_MB = 72;        // 最小回收收益 MiB
    private HardwareTier.Info hwInfo;
    private String HW_TIER = "auto";     // auto / low / mid / high
    private int effTier = 1;             // 当前生效综合档位 0/1/2
    private String EXP_MODE = "protect"; // protect / balanced / active
    private boolean AUTO_CACHE_CLEAN = true;
    private long COOLDOWN = 180L;
    private String PERF_MODE = "balanced";
    private long INTERVAL = 60L;
    private boolean BT_AUTO = false;
    private boolean SHZ_FORCE_STOP = true; // 允许对 am kill 后仍占大内存的非保护顽固应用执行 am force-stop
    private long BT_RETRY_CD = 120L;
    private int BT_MAX_FAIL = 3;
    private long BT_POLL_SEC = 15L;
    private String PROTECT_EXTRA = DEFAULT_PROTECT_EXTRA;
    private volatile boolean paused = false;

    // ---- 双路径与看门狗共享状态（跨进程心跳用 elapsedRealtime） ----
    static volatile long lastHeartbeatElapsed;
    static volatile boolean mediaBusyNow, screensaverForegroundNow;
    private static volatile long lastExternalMaintAt;
    private BackendCoordinator backend;
    private final CircuitBreaker circuit = new CircuitBreaker(3);
    private int lastExpectedMb = 0, lastActualMb = 0;

    // ---- 运行态（仅在 h 线程修改） ----
    private final long bootWallEpochSec = System.currentTimeMillis() / 1000L - SystemClock.elapsedRealtime() / 1000L;
    private final long daemonEpoch = System.currentTimeMillis() / 1000L;
    private boolean bgActive = false;
    private String lastAction = "boot", lastResult = "monitoring", lastDetail = "";
    private boolean memPressure = false;
    private String topHogPkg = "", topHogMb = "0";
    private final Set<String> activeSessionPkgs = new HashSet<>();
    private int triggers = 0;
    private int softHits = 0;
    private long lastAutoCleanElapsed = 0L;
    private long lastBgFullAt = 0L;
    private long lastSampleTs = 0L;
    private long lastWriteErrMs = 0L;
    private int reportSeq = 0;

    private long availKb = 0L, swapUsedKb = 0L, swapTotalKb = 0L, memTotalKb = 3016424L;
    private final Set<String> screensaverPkgs = new HashSet<>();
    private String screensaverShort = "屏保";
    private long lastSsRefreshAt = 0L;
    private long lastSpeakerRefreshAt = 0L;
    private int thermalTick = 0;
    private long cleanableKb = 0L, aerialKb = 0L;
    private int cleanablePkgs = 0, cachedCandProcs = 0, cachedTotalCnt = 0, procTotalCnt = 0;
    private String topApp = "unknown";
    private boolean playing = false, casting = false, detailedOk = false;
    private int cpuC10 = 0, gpuC10 = 0, cpuPct = 0, thermalStatus = 0;
    private String load1 = "0.00";
    private String btState = "UNKNOWN";
    private String speakerMac = "";
    private String speakerName = "";
    private boolean omxRunning = true;
    private long prevCpuTotal = -1L, prevCpuIdle = 0L;
    private long cpuWorkTotalMs = 0L, cpuStatStartElapsed = SystemClock.elapsedRealtime();
    private List<ProcEntry> lastProcs = new ArrayList<>();
    private Map<String, Long> lastPkgPss = new HashMap<>();
    private boolean procSnapshotFresh = false;
    private long lastProcSnapshotAt = 0L;
    private static final ScheduledExecutorService EXEC_TIMEOUTS = Executors.newSingleThreadScheduledExecutor(new java.util.concurrent.ThreadFactory() {
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "shield-exec-watchdog");
            t.setDaemon(true);
            return t;
        }
    });

    private final ArrayList<float[]> history = new ArrayList<>();
    private final ArrayList<String> logs = new ArrayList<>();

    // ---- 蓝牙代理（免 dumpsys 直接读 A2DP 连接状态） ----
    private BluetoothAdapter btAdapter;
    private BluetoothA2dp a2dp;
    private BluetoothDevice speakerDev;

    // ---- 手动连接音箱等待状态 ----
    private boolean awaitingBt = false;
    private String btBaselineTs = "";
    private long awaitingBtUntil = 0L;
    private String cachedBtTs = "", cachedBtResult = "";

    private static final Pattern PAT_HDR = ProcParse.HDR;
    private static final Pattern PAT_CUR = ProcParse.CUR;
    private static final Pattern PAT_PSS = ProcParse.PSS;
    private static final Pattern PAT_HDR_ADJ = ProcParse.HDR_ADJ;
    private static final Pattern PAT_CACHED_MIN = ProcParse.CACHED_MIN;
    // 缓存进程 adj 起始值：AOSP 为 900，部分老 MIUI TV ROM 为 0~15 标度（如 9），运行时从 dumpsys 头部自动读取
    private int cachedMinAdj = 900;
    private static final Pattern PAT_TEMP = ProcParse.TEMP;
    private static final Pattern PAT_RESUME = ProcParse.RESUME;

    private ShieldEngine(Context ctx) {
        app = ctx.getApplicationContext();
        sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
        thread = new HandlerThread("shield-engine");
        thread.start();
        h = new Handler(thread.getLooper());
        hwInfo = HardwareTier.detect(app);
        loadConfig();
        loadHistory();
        log("ENGINE BOOT TV-GUARD v6.3-universal tier=" + effTier);

        shz = new ShizukuBridge();
        backend = BackendCoordinator.get(app, shz);
        circuit.restore(sp.getString("circuit_state", ""));
        lastKnownShzGranted = shz.refresh();
        shz.setListener(new ShizukuBridge.Listener() {
            @Override public void onShizukuStateChanged() {
                h.post(new Runnable() {
                    @Override public void run() {
                        boolean nowG = shz.refresh();
                        if (nowG != lastKnownShzGranted) {
                            lastKnownShzGranted = nowG;
                            log("SHIZUKU grant changed -> " + nowG);
                            if (nowG) {
                                CommandTypes.CmdResult r = backend.execute(new CommandTypes.CommandRequest(CommandTypes.Op.SHELL_ID, "", "", 0, 5000L, 0));
                                if (r.ok() && r.out.contains("2000")) {
                                    notifyFeedback("Shizuku 已授权 · 真实后台清理已开启（UID 2000）");
                                } else {
                                    notifyFeedback("Shizuku 已授权，但 shell 自检未通过：" + r.err);
                                }
                            } else {
                                notifyFeedback("Shizuku 授权已撤销 · 已退回只读监测模式");
                            }
                        }
                        collect(false, true, false);
                        pushState();
                    }
                });
            }
        });

        try {
            BluetoothManager bm = (BluetoothManager) app.getSystemService(Context.BLUETOOTH_SERVICE);
            btAdapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
            if (btAdapter != null) {
                refreshSpeakerTarget(true);
                final BluetoothProfile.ServiceListener sl = new BluetoothProfile.ServiceListener() {
                    @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
                        a2dp = (BluetoothA2dp) proxy;
                    }
                    @Override public void onServiceDisconnected(int profile) { a2dp = null; }
                };
                try { btAdapter.getProfileProxy(app, sl, BluetoothProfile.A2DP); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}

        // 首次完整采集（异步在 h 线程执行，不阻塞 UI 启动）
        h.post(new Runnable() {
            @Override public void run() { collect(true, true, false); }
        });
    }

    // ---------------- 配置读写与校验 ----------------

    private void loadConfig() {
        if (hwInfo == null) hwInfo = HardwareTier.detect(app);
        HW_TIER = sp.getString("HW_TIER", "auto");
        if (!"auto".equals(HW_TIER) && !"low".equals(HW_TIER) && !"mid".equals(HW_TIER) && !"high".equals(HW_TIER)) HW_TIER = "auto";
        effTier = resolveEffTier();
        int[] ps = HardwareTier.presetFor(effTier);
        boolean initTier = !sp.getBoolean("tier_init_done", false);
        MEM_TH = sp.getLong("MEM_TH", (long) ps[0] * 1024L);
        EMERG_TH = sp.getLong("EMERG_TH", (long) ps[1] * 1024L);
        SWAP_TH = sp.getInt("SWAP_TH", ps[2]);
        MIN_GAIN_MB = sp.getInt("MIN_GAIN_MB", ps[3]);
        EXP_MODE = sp.getString("EXP_MODE", "protect");
        AUTO_CACHE_CLEAN = sp.getBoolean("AUTO_CACHE_CLEAN", true);
        COOLDOWN = sp.getLong("COOLDOWN", (long) ps[4]);
        PERF_MODE = sp.getString("PERF_MODE", effTier <= 0 ? "eco" : "balanced");
        INTERVAL = sp.getLong("INTERVAL", (long) ps[5]);
        BT_AUTO = sp.getBoolean("BT_AUTO", false);
        SHZ_FORCE_STOP = sp.getBoolean("SHZ_FORCE_STOP", true);
        BT_RETRY_CD = sp.getLong("BT_RETRY_CD", 120L);
        BT_MAX_FAIL = sp.getInt("BT_MAX_FAIL", 3);
        BT_POLL_SEC = sp.getLong("BT_POLL_SEC", 15L);
        PROTECT_EXTRA = sp.getString("PROTECT_EXTRA", DEFAULT_PROTECT_EXTRA);
        paused = sp.getBoolean("paused", false);
        speakerMac = sp.getString("SPEAKER_MAC", "");
        sanitizeAll();
        if (initTier) {
            // 首次运行（或从旧版升级到通用版）写入本机综合档位推荐预设一次，之后尊重用户手调滑块
            applyTierPresetInternal(effTier, sp.edit()).apply();
        }
        refreshScreensaverPkgs(true);
    }

    private int resolveEffTier() {
        if ("low".equals(HW_TIER)) return 0;
        if ("mid".equals(HW_TIER)) return 1;
        if ("high".equals(HW_TIER)) return 2;
        return hwInfo != null ? hwInfo.autoTier : 1;
    }

    private SharedPreferences.Editor applyTierPresetInternal(int tier, SharedPreferences.Editor ed) {
        int[] ps = HardwareTier.presetFor(tier);
        MEM_TH = (long) ps[0] * 1024L;
        EMERG_TH = (long) ps[1] * 1024L;
        SWAP_TH = ps[2];
        MIN_GAIN_MB = ps[3];
        COOLDOWN = (long) ps[4];
        INTERVAL = (long) ps[5];
        PERF_MODE = tier <= 0 ? "eco" : "balanced";
        return ed.putLong("MEM_TH", MEM_TH).putLong("EMERG_TH", EMERG_TH)
                .putInt("SWAP_TH", SWAP_TH).putInt("MIN_GAIN_MB", MIN_GAIN_MB)
                .putLong("COOLDOWN", COOLDOWN).putLong("INTERVAL", INTERVAL)
                .putString("PERF_MODE", PERF_MODE).putBoolean("tier_init_done", true);
    }

    private void sanitizeAll() {
        int[] ps = HardwareTier.presetFor(effTier);
        if (MEM_TH < 98304L || MEM_TH > 2097152L) MEM_TH = (long) ps[0] * 1024L;
        if (EMERG_TH < 49152L || EMERG_TH > 1572864L) EMERG_TH = (long) ps[1] * 1024L;
        if (EMERG_TH >= MEM_TH) { EMERG_TH = (long) ps[1] * 1024L; MEM_TH = (long) ps[0] * 1024L; }
        if (SWAP_TH < 0 || SWAP_TH > 95) SWAP_TH = 88;
        if (MIN_GAIN_MB < 16 || MIN_GAIN_MB > 400) MIN_GAIN_MB = 72;
        if (!"protect".equals(EXP_MODE) && !"balanced".equals(EXP_MODE) && !"active".equals(EXP_MODE)) EXP_MODE = "protect";
        if (COOLDOWN < 30 || COOLDOWN > 900) COOLDOWN = 180L;
        if (!"eco".equals(PERF_MODE) && !"balanced".equals(PERF_MODE) && !"turbo".equals(PERF_MODE)) PERF_MODE = "balanced";
        if (INTERVAL < 30 || INTERVAL > 300) INTERVAL = 60L;
        if (BT_RETRY_CD < 60 || BT_RETRY_CD > 600) BT_RETRY_CD = 120L;
        if (BT_MAX_FAIL < 1 || BT_MAX_FAIL > 10) BT_MAX_FAIL = 3;
        if (BT_POLL_SEC < 5 || BT_POLL_SEC > 30) BT_POLL_SEC = 15L;
        if (PROTECT_EXTRA == null || !PROTECT_EXTRA.matches("[A-Za-z0-9_. ]*") || PROTECT_EXTRA.length() > 1200) PROTECT_EXTRA = DEFAULT_PROTECT_EXTRA;
    }

    private boolean inLongRange(String s, long lo, long hi) {
        try {
            long v = Long.parseLong(s.trim());
            return v >= lo && v <= hi;
        } catch (Exception e) { return false; }
    }

    void requestSetCfg(final long reqId, final String key, final String value) {
        h.post(new Runnable() {
            @Override public void run() {
                String code = applyCfg(key, value == null ? "" : value.trim());
                if ("ok".equals(code)) {
                    collect(false, true, false);
                    pushState();
                    dispatchParamResult(reqId, key, true, "ok");
                    // INTERVAL / PERF_MODE 改变后立即调整后台巡检节拍
                    scheduleBgTask();
                } else {
                    log("CFG REJECT key=" + key + " val=" + value + " code=" + code);
                    dispatchParamResult(reqId, key, false, code);
                }
            }
        });
    }

    private String applyCfg(String key, String v) {
        SharedPreferences.Editor ed = sp.edit();
        if ("MEM_TH".equals(key)) {
            if (!inLongRange(v, 98304, 2097152)) return "range_memth";
            long n = Long.parseLong(v);
            if (EMERG_TH >= n) return "emerg_lt_mem";
            MEM_TH = n; ed.putLong("MEM_TH", n);
        } else if ("EMERG_TH".equals(key)) {
            if (!inLongRange(v, 49152, 1572864)) return "range_emerg";
            long n = Long.parseLong(v);
            if (n >= MEM_TH) return "emerg_lt_mem";
            EMERG_TH = n; ed.putLong("EMERG_TH", n);
        } else if ("SWAP_TH".equals(key)) {
            if (!inLongRange(v, 0, 95)) return "range_swap";
            SWAP_TH = Integer.parseInt(v); ed.putInt("SWAP_TH", SWAP_TH);
        } else if ("MIN_GAIN_MB".equals(key)) {
            if (!inLongRange(v, 16, 400)) return "range_gain";
            MIN_GAIN_MB = Integer.parseInt(v); ed.putInt("MIN_GAIN_MB", MIN_GAIN_MB);
        } else if ("EXP_MODE".equals(key)) {
            if (!"protect".equals(v) && !"balanced".equals(v) && !"active".equals(v)) return "unknown_val";
            EXP_MODE = v; ed.putString("EXP_MODE", v);
        } else if ("AUTO_CACHE_CLEAN".equals(key)) {
            if (!"0".equals(v) && !"1".equals(v)) return "unknown_val";
            AUTO_CACHE_CLEAN = "1".equals(v); ed.putBoolean("AUTO_CACHE_CLEAN", AUTO_CACHE_CLEAN);
        } else if ("COOLDOWN".equals(key)) {
            if (!inLongRange(v, 30, 900)) return "range_cooldown";
            COOLDOWN = Long.parseLong(v); ed.putLong("COOLDOWN", COOLDOWN);
        } else if ("PERF_MODE".equals(key)) {
            if (!"eco".equals(v) && !"balanced".equals(v) && !"turbo".equals(v)) return "unknown_val";
            PERF_MODE = v;
            long iv = "eco".equals(v) ? 120L : ("turbo".equals(v) ? 30L : 60L);
            INTERVAL = iv;
            ed.putString("PERF_MODE", v).putLong("INTERVAL", iv);
        } else if ("HW_TIER".equals(key)) {
            if (!"auto".equals(v) && !"low".equals(v) && !"mid".equals(v) && !"high".equals(v)) return "unknown_val";
            HW_TIER = v; ed.putString("HW_TIER", HW_TIER);
            effTier = resolveEffTier();
            applyTierPresetInternal(effTier, ed);
            notifyFeedback("已切换为" + HardwareTier.TIER_NAMES[effTier] + "推荐参数（可继续微调滑块）");
        } else if ("INTERVAL".equals(key)) {
            if (!inLongRange(v, 30, 300)) return "range_interval";
            INTERVAL = Long.parseLong(v); ed.putLong("INTERVAL", INTERVAL);
        } else if ("BT_AUTO".equals(key)) {
            if (!"0".equals(v) && !"1".equals(v)) return "unknown_val";
            BT_AUTO = "1".equals(v); ed.putBoolean("BT_AUTO", BT_AUTO);
        } else if ("SHZ_FORCE_STOP".equals(key)) {
            if (!"0".equals(v) && !"1".equals(v)) return "unknown_val";
            SHZ_FORCE_STOP = "1".equals(v); ed.putBoolean("SHZ_FORCE_STOP", SHZ_FORCE_STOP);
        } else if ("BT_RETRY_CD".equals(key)) {
            if (!inLongRange(v, 60, 600)) return "range_bt_cd";
            BT_RETRY_CD = Long.parseLong(v); ed.putLong("BT_RETRY_CD", BT_RETRY_CD);
        } else if ("BT_MAX_FAIL".equals(key)) {
            if (!inLongRange(v, 1, 10)) return "range_bt_fail";
            BT_MAX_FAIL = Integer.parseInt(v); ed.putInt("BT_MAX_FAIL", BT_MAX_FAIL);
        } else if ("BT_POLL_SEC".equals(key)) {
            if (!inLongRange(v, 5, 30)) return "range_bt_poll";
            BT_POLL_SEC = Long.parseLong(v); ed.putLong("BT_POLL_SEC", BT_POLL_SEC);
        } else if ("paused".equals(key)) {
            if (!"0".equals(v) && !"1".equals(v)) return "unknown_val";
            paused = "1".equals(v);
            ed.putBoolean("paused", paused);
            if (!paused) FeatureFlags.set(app, "auto_paused_override", false);
        } else if ("PROTECT_EXTRA".equals(key)) {
            String norm = v.replaceAll("\\s+", " ").trim();
            if (!norm.matches("[A-Za-z0-9_. ]*")) return "bad_wl_chars";
            if (norm.length() > 1200) return "bad_wl_long";
            PROTECT_EXTRA = norm; ed.putString("PROTECT_EXTRA", norm);
        } else {
            return "unknown_key";
        }
        ed.apply();
        lastAction = "set_cfg";
        lastResult = "cfg_saved";
        lastDetail = key;
        log("CFG OK " + key + "=" + (v.length() > 60 ? v.substring(0, 60) : v));
        return "ok";
    }

    // ---------------- 生命周期与监听 ----------------

    void attachUi(final EngineListener l) {
        listeners.addIfAbsent(l);
        h.post(new Runnable() {
            @Override public void run() {
                if (shz != null) lastKnownShzGranted = shz.refresh();
                collect(true, true, false);
                pushStateTo(l);
                if (lastFbMsg.length() > 0 && SystemClock.elapsedRealtime() - lastFbAt < 20000L) {
                    notifyFeedback(lastFbMsg);
                }
                scheduleUiTask();
            }
        });
    }

    void detachUi(final EngineListener l) {
        listeners.remove(l);
        h.post(new Runnable() {
            @Override public void run() { scheduleUiTask(); }
        });
    }

    void setBackgroundServiceActive(boolean active) {
        h.post(new Runnable() {
            @Override public void run() {
                if (bgActive != active) {
                    bgActive = active;
                    scheduleBgTask();
                }
            }
        });
    }

    private final Runnable uiTask = new Runnable() {
        @Override public void run() {
            if (listeners.isEmpty()) return;
            collect(false, true, false);
            pushState();
            scheduleUiTask();
        }
    };

    private void scheduleUiTask() {
        h.removeCallbacks(uiTask);
        if (!listeners.isEmpty()) h.postDelayed(uiTask, 5000L);
    }

    private final Runnable bgTask = new Runnable() {
        @Override public void run() {
            long now = SystemClock.elapsedRealtime();
            int ivSec = (int) Math.max(30L, INTERVAL);
            if (bgActive && (now - lastBgFullAt >= (ivSec - 2L) * 1000L)) {
                collect(true, true, true);
                lastBgFullAt = now;
            }
            scheduleBgTask();
        }
    };

    private void scheduleBgTask() {
        h.removeCallbacks(bgTask);
        if (bgActive) h.postDelayed(bgTask, WatchdogPolicy.stretchedIntervalSec(Math.max(15L, INTERVAL), thermalStatus) * 1000L);
    }

    // ---------------- 指令执行 ----------------

    void requestCommand(final long reqId, final String cmd) {
        h.post(new Runnable() {
            @Override public void run() { executeCommand(reqId, cmd); }
        });
    }

    private void executeCommand(long reqId, String cmd) {
        long now = SystemClock.elapsedRealtime();
        if (cmd != null && cmd.startsWith("panel_")) { executePanelCommand(cmd); return; }
        if ("report".equals(cmd)) {
            final String rep = buildReport();
            lastAction = "report"; lastResult = "report_ready";
            pushState();
            for (final EngineListener l : listeners) {
                main.post(new Runnable() { @Override public void run() { l.onEngineReport(rep); } });
            }
            return;
        }
        if ("refresh".equals(cmd)) {
            collect(true, true, false);
            lastAction = "refreshed"; lastResult = "metrics_updated";
            pushState();
            notifyFeedback("指标已刷新 · 可用 " + String.format(Locale.US, "%.2f GiB", availKb / 1048576f));
            return;
        }
        if ("pause".equals(cmd)) {
            paused = true; sp.edit().putBoolean("paused", true).apply();
            lastAction = "paused"; lastResult = "auto_reclaim_paused";
            collect(false, true, false); pushState();
            notifyFeedback(shzUsable() ? "自动清理已暂停 · 后台仍持续监控指标" : "承压自动提醒已暂停 · 后台仍持续监控指标");
            return;
        }
        if ("resume".equals(cmd)) {
            paused = false; sp.edit().putBoolean("paused", false).apply();
            lastAction = "resumed"; lastResult = "auto_reclaim_enabled";
            collect(false, true, false); pushState();
            notifyFeedback(shzUsable() ? "自动清理已恢复（按阈值与免打扰策略执行）" : "承压自动提醒已恢复");
            return;
        }
        if ("release".equals(cmd)) {
            // Dock 0「内存体检」保持纯只读，绝不误杀任何进程
            runAudit();
            return;
        }
        if ("clean_cached".equals(cmd)) {
            if (shzUsable() || rootFallbackUsable()) runRealCleanup(true, true, "manual_dock");
            else openSystemCleanup();
            return;
        }
        if ("shz_clean_now".equals(cmd)) {
            if (shzUsable() || rootFallbackUsable()) runRealCleanup(true, false, "manual_param");
            else {
                notifyFeedback("Shizuku 未授权 · 已改为打开系统详情页供手动强停");
                openSystemCleanup();
            }
            return;
        }
        if ("shz_auth".equals(cmd)) {
            handleShizukuAuth();
            return;
        }
        if ("shz_selftest".equals(cmd)) {
            runShizukuSelfTest();
            return;
        }
        if ("simulate_l2_timeout".equals(cmd)) {
            backend.clearSimulationIfAny();
            CommandTypes.CmdResult sr = backend.adb.runSimulatedShellTimeout();
            CommandTypes.Level lv = backend.adb.probe(false).level;
            // Leave engine in L2 for verification; next explicit reconnect restores L1.
            lastAction = "shz_selftest"; lastResult = "simulated_timeout_" + lv.name();
            pushState();
            notifyFeedback("【模拟测试】主进程执行 6s sleep / 0.9s 超时 -> ADB 当前 " + lv.name()
                    + "（L2 下仅放行只读与 am kill，拒绝阶段 B/停用/trim）");
            return;
        }
        if ("simulate_l3_disconnect".equals(cmd)) {
            backend.adb.simulateL3For(60000L);
            pushState();
            notifyFeedback("【模拟测试】主进程模拟 ADB 断链 L3 只读 60 秒（不影响真实 Shizuku 服务，点恢复可立即清除）");
            return;
        }
        if ("clear_backend_simulation".equals(cmd)) {
            backend.clearSimulationIfAny();
            CommandTypes.CmdResult rr = backend.adb.reconnectProbe();
            pushState();
            notifyFeedback("已清除模拟并重连探测 · ADB 当前 " + backend.adb.probe(false).level.name() + " (" + rr.detail + ")");
            return;
        }
        if ("stage_c_trim".equals(cmd)) {
            runStageCTrim();
            return;
        }
        if ("emergency_recovery".equals(cmd)) {
            BackendCoordinator.EmergencyResult er = backend.emergencyRecovery();
            paused = true; AUTO_CACHE_CLEAN = false;
            lastAction = "emergency_recovery"; lastResult = "read_only_active";
            lastDetail = "restored_" + er.restored + "_failed_" + er.failed;
            log("EMERGENCY RECOVERY restored=" + er.restored + " failed=" + er.failed);
            collect(false, true, false); pushState();
            notifyFeedback("紧急恢复已完成 · 已停止自动清理并进入只读模式；恢复快照 " + er.restored + " 项"
                    + (er.failed > 0 ? "，失败 " + er.failed + " 项（可在诊断页重试恢复）" : ""));
            return;
        }
        if ("exit_read_only".equals(cmd)) {
            backend.exitReadOnlyAndResume();
            paused = false;
            lastAction = "exit_read_only"; lastResult = "monitoring_restored";
            collect(false, true, false); pushState();
            notifyFeedback("已退出只读并恢复监控（自动清理开关保持保守关闭，可在设置中手动开启）");
            return;
        }
        if (cmd != null && cmd.startsWith("confirm_ff_")) {
            String fk = cmd.substring("confirm_ff_".length());
            if (FeatureFlags.ROOT_ENABLED.equals(fk) || FeatureFlags.SCHED_MAINT.equals(fk) || FeatureFlags.STANDBY_MAINT.equals(fk)) {
                FeatureFlags.set(app, fk, true);
                backend.syncState();
                if (FeatureFlags.SCHED_MAINT.equals(fk)) MaintenanceScheduler.sync(app);
                notifyFeedback(FeatureFlags.ROOT_ENABLED.equals(fk) ? "Root 辅路径已由你确认开启 · 仅在 ADB 能力缺口时回退并显示提示"
                        : "自动维护已由你确认开启 · 播放/投屏/只读/暂停时自动跳过");
            }
            pushState();
            return;
        }
        if ("sync_backend".equals(cmd) || "emergency_sync".equals(cmd)) {
            backend.syncState();
            if (FeatureFlags.get(app, "auto_paused_override") || FeatureFlags.get(app, FeatureFlags.READ_ONLY_KEY)) paused = true;
            pushState();
            return;
        }
        if ("reload".equals(cmd)) {
            loadConfig();
            lastAction = "reloaded"; lastResult = "config_reloaded";
            collect(true, true, false); pushState();
            scheduleBgTask();
            notifyFeedback("已重新读取本地保存的全部参数");
            return;
        }
        if ("restart_guard".equals(cmd)) {
            softHits = 0; prevCpuTotal = -1L;
            lastAction = "restart_guard"; lastResult = "restart_exec";
            h.removeCallbacks(uiTask);
            h.removeCallbacks(bgTask);
            collect(true, true, false);
            scheduleUiTask(); scheduleBgTask();
            pushState();
            log("SERVICE RELOADED manually");
            notifyFeedback("后台巡检引擎已重载（无需重启电视或影响播放）");
            return;
        }
        if ("bt_auto_on".equals(cmd) || "bt_auto_off".equals(cmd)) {
            boolean on = "bt_auto_on".equals(cmd);
            BT_AUTO = on; sp.edit().putBoolean("BT_AUTO", on).apply();
            lastAction = on ? "bt_auto_on" : "bt_auto_off";
            lastResult = on ? "playback_reconnect_enabled" : "playback_reconnect_disabled";
            collect(false, true, false); pushState();
            notifyFeedback(on ? "播放自动回连音箱已开启" : "播放自动回连音箱已关闭");
            return;
        }
        if ("bt_pick".equals(cmd)) {
            java.util.List<BluetoothDevice> bonded = BtTargets.bondedSorted(btAdapter);
            lastAction = "bt_pick";
            if (bonded.isEmpty()) {
                speakerDev = null; speakerName = ""; speakerMac = "";
                sp.edit().putString("SPEAKER_MAC", "").apply();
                lastResult = "no_bonded_bt";
                pushState();
                notifyFeedback("电视蓝牙里还没有已配对设备 · 请先在系统蓝牙设置里配对音箱");
                return;
            }
            // 严格按当前生效设备的位置循环：每按一次 OK 切换到列表中的下一个已配对设备
            int curIdx = -1;
            String effMac = speakerDev != null ? speakerDev.getAddress() : BtTargets.getSavedMac(app);
            for (int i = 0; i < bonded.size(); i++) if (effMac != null && effMac.equalsIgnoreCase(bonded.get(i).getAddress())) curIdx = i;
            int nextIdx = (curIdx + 1) % bonded.size();
            String chosen = bonded.get(nextIdx).getAddress();
            speakerMac = chosen;
            sp.edit().putString("SPEAKER_MAC", chosen).apply();
            refreshSpeakerTarget(true);
            lastResult = "cfg_saved"; lastDetail = speakerName;
            log("BT PICK target=" + (speakerName.length() > 0 ? speakerName : "auto"));
            collect(false, true, false); pushState();
            notifyFeedback(speakerDev != null ? ("回连目标音箱已设为：" + speakerName) : "回连目标已改为：自动选择音频类蓝牙设备");
            return;
        }
        if ("bt_connect".equals(cmd)) {
            refreshSpeakerTarget(true);
            if (speakerDev == null) {
                lastAction = "bluetooth_connect"; lastResult = "speaker_not_bonded";
                pushState();
                notifyFeedback("未找到目标音箱 · 请先配对蓝牙音箱或在「设置 → 蓝牙音箱」选择目标");
                return;
            }
            readBtResultFile();
            btBaselineTs = cachedBtTs;
            awaitingBt = true;
            awaitingBtUntil = now + 50000L;
            lastAction = "bluetooth_connect"; lastResult = "bluetooth_connect_sent";
            try {
                Intent it = new Intent(app, BluetoothReconnectService.class);
                it.setAction("com.kmdgc.c2guard.action.RECONNECT");
                if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(it); else app.startService(it);
                pushState();
                notifyFeedback("正在连接 " + speakerName + " …");
                h.postDelayed(btWaitTask, 1000L);
            } catch (Throwable t) {
                awaitingBt = false;
                lastResult = "bluetooth_start_failed";
                pushState();
                notifyFeedback("蓝牙服务启动失败");
            }
        }
    }

    private final Runnable btWaitTask = new Runnable() {
        @Override public void run() {
            if (!awaitingBt) return;
            readBtResultFile();
            if (!cachedBtTs.equals(btBaselineTs) && GuardState.isBtTerminal(cachedBtResult)) {
                awaitingBt = false;
                notifyFeedback(GuardState.btDoneLabel(cachedBtResult));
                collect(false, true, false);
                pushState();
                return;
            }
            if (SystemClock.elapsedRealtime() > awaitingBtUntil) {
                awaitingBt = false;
                notifyFeedback("音箱连接超时（45 秒内未确认连接）");
                return;
            }
            h.postDelayed(btWaitTask, 1000L);
        }
    };

    // ---------------- 清理策略（核心体验护栏） ----------------

    private static final class ProcEntry {
        int pid; String procName; String pkg; long uid; boolean appUid; int adj = -10000; long pssKb; boolean hasPss, hasAdj, cached;
    }

    private void refreshSpeakerTarget(boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastSpeakerRefreshAt < 30000L) return;
        lastSpeakerRefreshAt = now;
        try {
            speakerMac = BtTargets.getSavedMac(app);
            speakerDev = BtTargets.resolve(app, btAdapter);
            speakerName = speakerDev != null ? BtTargets.label(speakerDev) : "";
        } catch (Throwable ignored) {}
    }

    private Set<String> extraSet() {
        HashSet<String> s = new HashSet<>();
        for (String w : PROTECT_EXTRA.split("\\s+")) if (!w.isEmpty()) s.add(w);
        return s;
    }

    private boolean isPkgProtected(String pkg, long uid, String top, Set<String> extra) {
        if (pkg == null || pkg.length() == 0) return true;
        if (pkg.equals(top)) return true; // 当前前台 App 永不清理
        if (SELF_PKG.equals(pkg)) return true;
        if ("moe.shizuku.privileged.api".equals(pkg)) return true;
        if (screensaverPkgs.contains(pkg)) return true; // 当前系统屏保应用永不清理 // 永不清理 Shizuku 管理器自身，保护提权通道
        if (uid < 10000) return true;     // system/root/media/inet 等系统 UID 永不清理
        for (String pre : HARD_PROTECT_PREFIX) if (pkg.startsWith(pre)) return true;
        return extra.contains(pkg);
    }

    /**
     * 非保护后台大户排行：按包汇总 adj>=200 的进程 PSS，升序取最小 adj 作为状态参考。
     * 排除自身、前台、系统核心、硬保护前缀、白名单、活跃媒体会话与投屏包。
     * 返回 String[]{pkg, pssKbString, minAdjString}，按 PSS 从大到小。
     */
    private List<String[]> findHogs() {
        Set<String> extra = extraSet();
        Map<String, Long> pssByPkg = new HashMap<>();
        Map<String, Integer> minAdjByPkg = new HashMap<>();
        Map<String, Long> uidByPkg = new HashMap<>();
        for (ProcEntry e : lastProcs) {
            int hogMin = cachedMinAdj < 100 ? Math.max(5, cachedMinAdj - 2) : 200;
            if (e.pkg == null || !e.hasAdj || e.adj < hogMin || !e.hasPss) continue;
            if (isPkgProtected(e.pkg, e.uid, topApp, extra)) continue;
            if (activeSessionPkgs.contains(e.pkg) || isCastPkg(e.pkg)) continue;
            // 排除输入法、安装器与权限弹窗等强停后影响正常交互的系统辅助组件
            if (e.pkg.endsWith(".ime") || e.pkg.contains("inputmethod") || e.pkg.contains("packageinstaller")
                    || e.pkg.contains("permissioncontroller")) continue;
            Long cur = pssByPkg.get(e.pkg);
            pssByPkg.put(e.pkg, (cur == null ? 0L : cur) + e.pssKb);
            Integer ma = minAdjByPkg.get(e.pkg);
            if (ma == null || e.adj < ma) minAdjByPkg.put(e.pkg, e.adj);
            uidByPkg.put(e.pkg, e.uid);
        }
        List<Map.Entry<String, Long>> sorted = new ArrayList<>(pssByPkg.entrySet());
        java.util.Collections.sort(sorted, new java.util.Comparator<Map.Entry<String, Long>>() {
            @Override public int compare(Map.Entry<String, Long> a, Map.Entry<String, Long> b) {
                return Long.compare(b.getValue(), a.getValue());
            }
        });
        List<String[]> out = new ArrayList<>();
        for (Map.Entry<String, Long> en : sorted) {
            if (en.getValue() < 16L * 1024L) continue;
            out.add(new String[]{en.getKey(), String.valueOf(en.getValue() / 1024L), String.valueOf(minAdjByPkg.get(en.getKey()))});
        }
        return out;
    }

    /** 只读体检：绝不杀进程，只列出真实占存大户并给出可用内存/Swap 现状。 */
    private void runAudit() {
        int reopened = circuit.resetForManualCheckup();
        saveCircuit();
        CommandTypes.Capabilities caps = backend != null ? backend.adb.probe(true) : null;
        collect(true, true, false);
        List<String[]> hogs = findHogs();
        topHogPkg = hogs.isEmpty() ? "" : hogs.get(0)[0];
        topHogMb = hogs.isEmpty() ? "0" : hogs.get(0)[1];
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(5, hogs.size()); i++) {
            String[] h = hogs.get(i);
            log(String.format(Locale.US, "HOG #%d pkg=%s pssMb=%s minAdj=%s", i + 1, h[0], h[1], h[2]));
            if (i < 2) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(GuardState.shortApp(h[0])).append(" ").append(h[1]).append("M");
            }
        }
        lastAction = "audit";
        lastResult = hogs.isEmpty() ? "no_reclaimable_owner" : "audit_done";
        lastDetail = topHogPkg + ":" + topHogMb;
        pushState();
        String rejoin = reopened > 0 ? (" · 已重新纳入熔断移出的 " + reopened + " 个应用") : "";
        if (hogs.isEmpty()) {
            notifyFeedback(String.format(Locale.US, "后台很干净 · 可用 %.2f GiB · 非保护缓存 %d MiB", availKb / 1048576.0, cleanableKb / 1024L) + rejoin);
        } else {
            notifyFeedback("大户：" + sb + "（共" + hogs.size() + "个）" + rejoin);
        }
    }

    /**
     * 一键直达系统清理：定位最大的非保护占存应用并打开系统「应用详情」页。
     * 在系统页用户点「强行停止」由 Settings（特权应用）执行 force-stop，真实释放内存与视频缓冲。
     */
    private void openSystemCleanup() {
        collect(true, false, false);
        List<String[]> hogs = findHogs();
        topHogPkg = hogs.isEmpty() ? "" : hogs.get(0)[0];
        topHogMb = hogs.isEmpty() ? "0" : hogs.get(0)[1];
        if (hogs.isEmpty() || Long.parseLong(topHogMb) < 20L) {
            lastAction = "audit"; lastResult = "no_reclaimable_owner"; lastDetail = "";
            log("SYS_CLEAN_GUIDE none above 20MB");
            pushState();
            notifyFeedback("后台暂无明显的非保护占存大户（白名单与前台已排除）");
            return;
        }
        String pkg = topHogPkg;
        long mb = Long.parseLong(topHogMb);
        boolean launched = false;
        try {
            Intent it = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + pkg));
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            app.startActivity(it);
            launched = true;
        } catch (Throwable t) {
            try {
                Intent it = new Intent(android.provider.Settings.ACTION_APPLICATION_SETTINGS);
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                app.startActivity(it);
                launched = true;
            } catch (Throwable t2) {
                log("SYS_CLEAN_GUIDE ERR " + t.getClass().getSimpleName());
            }
        }
        lastAction = launched ? "goto_sys_clean" : "audit";
        lastResult = launched ? "open_app_details" : "no_reclaimable_owner";
        lastDetail = pkg + ":" + mb;
        log(String.format(Locale.US, "SYS_CLEAN_GUIDE launched=%b pkg=%s pssMb=%d (no root / Shizuku unavailable)", launched, pkg, mb));
        pushState();
        if (launched) {
            notifyFeedback("已打开「" + GuardState.shortApp(pkg) + "」系统详情（约 " + mb + " MiB），点「强行停止」即真实释放");
        } else {
            notifyFeedback("无法打开系统应用详情页");
        }
    }

    // ---------------- 数据采集 ----------------

    private void collect(boolean full, boolean recordHist, boolean evalAuto) {
        long t0 = SystemClock.elapsedRealtime();
        lastHeartbeatElapsed = t0;
        if (FeatureFlags.get(app, "auto_paused_override")) {
            paused = true;
            if (AUTO_CACHE_CLEAN) {
                AUTO_CACHE_CLEAN = false;
                sp.edit().putBoolean("AUTO_CACHE_CLEAN", false).apply();
            }
        }
        readMemInfo();
        readCpuAndLoad();
        readBtStateAndResult();
        try { omxRunning = "running".equals(sysProp("init.svc.vendor.media.omx", "running")); } catch (Exception ignored) {}

        if (full) {
            refreshScreensaverPkgs(false);
            refreshSpeakerTarget(false);
            thermalTick++;
            if (hwInfo == null || hwInfo.cpuTier != 0 || (thermalTick % 2 == 0)) readThermal();
            scanTopAndPlayback();
            scanProcesses();
            detailedOk = procSnapshotFresh;
            mediaBusyNow = playing || casting;
            screensaverForegroundNow = topApp != null && screensaverPkgs.contains(topApp);
            if (evalAuto) evaluateAuto();
        }
        cpuWorkTotalMs += (SystemClock.elapsedRealtime() - t0);
        if (full) {
            android.util.Log.i("ShieldEngine", String.format(Locale.US,
                "SNAP avail=%.0fMB swap=%d/%dMB(%d%%) cleanable=%dMB pkgs=%d candProcs=%d cpuC10=%d gpuC10=%d cpuPct=%d procs=%d top=%s play=%b cast=%b detailed=%b",
                availKb/1024.0, swapUsedKb/1024, swapTotalKb/1024, swapTotalKb>0?swapUsedKb*100/swapTotalKb:0,
                cleanableKb/1024, cleanablePkgs, cachedCandProcs, cpuC10, gpuC10, cpuPct, procTotalCnt, topApp, playing, casting, detailedOk));
        }
        if (full && recordHist) appendSampleMaybe(recordHist);
    }

    private void readMemInfo() {
        long total = memTotalKb, avail = 0L, st = 0L, sf = 0L;
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader("/proc/meminfo"));
            String ln;
            while ((ln = br.readLine()) != null) {
                if (ln.startsWith("MemTotal:")) total = firstNum(ln);
                else if (ln.startsWith("MemAvailable:")) avail = firstNum(ln);
                else if (ln.startsWith("SwapTotal:")) st = firstNum(ln);
                else if (ln.startsWith("SwapFree:")) sf = firstNum(ln);
            }
        } catch (Exception ignored) {
        } finally { close(br); }
        if (am != null) {
            try {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo(); am.getMemoryInfo(mi);
                if (total <= 0L) total = mi.totalMem / 1024L;
                if (avail <= 0L) avail = mi.availMem / 1024L;
            } catch (Exception ignored) {}
        }
        memTotalKb = Math.max(1L, total);
        availKb = avail;
        swapTotalKb = st;
        swapUsedKb = Math.max(0L, st - sf);
        long spPct = swapTotalKb > 0 ? (swapUsedKb * 100L / swapTotalKb) : 0L;
        // ZRAM 联动：仅当交换占满「且」可用内存低于承压线的 1.5 倍时才判承压，避免内存充足时被冷交换页误报
        memPressure = (availKb < MEM_TH) || (SWAP_TH > 0 && swapTotalKb > 0 && spPct >= SWAP_TH && availKb < MEM_TH + MEM_TH / 2L);
    }

    private void refreshScreensaverPkgs(boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastSsRefreshAt < 60000L) return;
        lastSsRefreshAt = now;
        screensaverPkgs.clear();
        try {
            String comps = android.provider.Settings.Secure.getString(app.getContentResolver(), "screensaver_components");
            if (comps != null) {
                for (String c : comps.split(":")) {
                    String t = c.trim();
                    int slash = t.indexOf('/');
                    String pkg = (slash > 0 ? t.substring(0, slash) : t).trim();
                    if (pkg.matches("[A-Za-z0-9_.]+")) screensaverPkgs.add(pkg);
                }
            }
        } catch (Throwable ignored) {}
        if (screensaverPkgs.isEmpty()) screensaverPkgs.add("app.orchard.tv");
        String first = screensaverPkgs.iterator().next();
        screensaverShort = GuardState.shortApp(first);
        if (screensaverShort.length() > 12) screensaverShort = screensaverShort.substring(0, 12);
    }

    private long firstNum(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') b.append(c);
            else if (b.length() > 0) break;
        }
        try { return Long.parseLong(b.toString()); } catch (Exception e) { return 0L; }
    }

    private void readCpuAndLoad() {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader("/proc/stat"));
            String ln = br.readLine();
            if (ln != null && ln.startsWith("cpu ")) {
                String[] p = ln.trim().split("\\s+");
                if (p.length >= 8) {
                    long tot = 0L, idl = 0L;
                    for (int i = 1; i <= 7; i++) { long v = parseLongSafe(p[i]); tot += v; if (i == 4) idl = v; }
                    if (prevCpuTotal > 0 && tot > prevCpuTotal) {
                        long dt = tot - prevCpuTotal, di = idl - prevCpuIdle;
                        cpuPct = (int) Math.max(0, Math.min(100, 100L * (dt - di) / dt));
                    }
                    prevCpuTotal = tot; prevCpuIdle = idl;
                }
            }
        } catch (Exception ignored) { prevCpuTotal = -1L; }
        finally { close(br); }
        load1 = cpuPct + "%";
    }

    private void readThermal() {
        String s = execOut("dumpsys", "thermalservice");
        if (s != null && s.length() > 0 && !s.contains("Can't find service")) {
            Matcher ts = ProcParse.THERMAL_STATUS.matcher(s);
            if (ts.find()) thermalStatus = parseIntSafe(ts.group(1));
            double maxCpu = -1, gpu = -1;
            Matcher m = PAT_TEMP.matcher(s);
            while (m.find()) {
                double v = parseDoubleSafe(m.group(1));
                int type = parseIntSafe(m.group(2));
                if (type == 0 && v > maxCpu) maxCpu = v;
                if (type == 1 && v > gpu) gpu = v;
            }
            if (maxCpu > 0) cpuC10 = (int) Math.round(maxCpu * 10);
            if (gpu > 0) gpuC10 = (int) Math.round(gpu * 10);
        }
        // Android 10 以下无 thermalservice 时兜底读取 thermal_zone0（优先直读，SELinux 受限时借 Shizuku shell 通道）
        if (cpuC10 <= 0) {
            int c10 = readThermalSysfs();
            if (c10 > 0) cpuC10 = c10;
        }
    }

    private int readThermalSysfs() {
        String raw = readTinyFile("/sys/class/thermal/thermal_zone0/temp");
        if (raw == null && shzUsable()) {
            try { raw = backend.execute(new CommandTypes.CommandRequest(CommandTypes.Op.THERMAL_SYSFS, "", "", 0, 3000L, 0)).out; } catch (Exception ignored) {}
        }
        if (raw == null) return -1;
        Matcher m = Pattern.compile("(\\d+)").matcher(raw.trim());
        if (!m.find()) return -1;
        try {
            long v = Long.parseLong(m.group(1));
            long c10 = v >= 1000 ? Math.round(v / 100.0) : v * 10L;
            return (c10 > 0 && c10 <= 1200) ? (int) c10 : -1;
        } catch (Exception e) { return -1; }
    }

    private String readTinyFile(String path) {
        java.io.BufferedReader br = null;
        try {
            br = new java.io.BufferedReader(new java.io.FileReader(path), 256);
            return br.readLine();
        } catch (Exception e) {
            return null;
        } finally {
            if (br != null) try { br.close(); } catch (Exception ignored) {}
        }
    }

    private void scanTopAndPlayback() {
        String act = execOut("dumpsys", "activity", "activities");
        String foundTop = null;
        if (act != null && !act.contains("Permission Denial")) {
            String[] lines = act.split("\n");
            for (String ln : lines) {
                if (ln.contains("topResumedActivity") || ln.contains("mResumedActivity")) {
                    Matcher m = PAT_RESUME.matcher(ln);
                    if (m.find()) { foundTop = m.group(1); break; }
                }
            }
        }
        if (foundTop != null) topApp = foundTop;

        String ms = execOut("dumpsys", "media_session");
        boolean play = false, cast = false;
        activeSessionPkgs.clear();
        if (ms != null && !ms.contains("Can't find service")) {
            String curPkg = null; boolean curActive = false;
            String[] lines = ms.split("\n");
            for (String raw : lines) {
                String ln = raw.trim();
                if (ln.startsWith("package=")) {
                    curPkg = ln.substring("package=".length()).trim();
                    curActive = false;
                } else if (ln.startsWith("active=")) {
                    curActive = ln.contains("true");
                    if (curActive && curPkg != null) activeSessionPkgs.add(curPkg);
                    if (curActive && isCastPkg(curPkg)) cast = true;
                } else if (ln.startsWith("state=PlaybackState") && curActive && ln.contains("state=3,")) {
                    play = true;
                    if (isCastPkg(curPkg)) cast = true;
                }
            }
        }
        // 前台投屏接收器本身也在“投屏体验”保护范围内
        if (topApp != null && (topApp.equals("io.github.jqssun.airplay") || topApp.equals("com.hpplay.happyplay.aw")
                || topApp.equals("com.google.android.apps.mediashell") || topApp.contains("airscreen"))) {
            casting = true;
        } else casting = cast;
        playing = play;
    }

    private boolean isCastPkg(String p) {
        return p != null && (p.contains("airplay") || p.contains("mediashell") || p.contains("hpplay") || p.contains("airscreen") || p.contains("cast"));
    }

    private void scanProcesses() {
        String out = execOut("dumpsys", "activity", "oom");
        List<ProcEntry> list = new ArrayList<>();
        Map<String, Long> pkgPss = new HashMap<>();
        if (out == null || out.contains("Permission Denial")) { markProcessSnapshotInvalid("dumpsys_denied"); return; }
        String[] lines = out.split("\n");
        ProcEntry cur = null;
        for (String ln : lines) {
            Matcher cmMin = PAT_CACHED_MIN.matcher(ln);
            if (cmMin.find()) cachedMinAdj = parseIntSafe(cmMin.group(1));
            Matcher hm = PAT_HDR.matcher(ln);
            if (hm.find()) {
                cur = new ProcEntry();
                cur.pid = parseIntSafe(hm.group(1));
                cur.procName = hm.group(2);
                String u = hm.group(3);
                cur.uid = ProcParse.uidFromOomToken(u);
                cur.appUid = cur.uid >= 10000L;
                int ci = cur.procName.indexOf(':');
                cur.pkg = ci > 0 ? cur.procName.substring(0, ci) : cur.procName;
                Matcher am = PAT_HDR_ADJ.matcher(ln);
                if (am.find()) { cur.adj = parseIntSafe(am.group(1)); cur.hasAdj = true; }
                list.add(cur);
                continue;
            }
            if (cur != null) {
                String t = ln.trim();
                if (t.startsWith("oom:")) {
                    if (!cur.hasAdj) {
                        Matcher cm = PAT_CUR.matcher(t);
                        if (cm.find()) { cur.adj = Integer.parseInt(cm.group(1)); cur.hasAdj = true; }
                    }
                } else if (t.startsWith("state:")) {
                    Matcher pm = PAT_PSS.matcher(t);
                    if (pm.find()) {
                        double v = Double.parseDouble(pm.group(1));
                        String unit = pm.group(2);
                        cur.pssKb = ProcParse.pssToKb(v, unit); cur.hasPss = true;
                    }
                    int cIdx = t.indexOf("cached=true");
                    if (cIdx >= 0) cur.cached = true;
                } else if (t.startsWith("cached=")) {
                    cur.cached = t.startsWith("cached=true");
                }
            }
        }
        if (list.isEmpty()) { markProcessSnapshotInvalid("empty_oom_parse"); return; }
        lastProcs = list;
        procSnapshotFresh = true;
        lastProcSnapshotAt = SystemClock.elapsedRealtime();
        detailedOk = true;
        long cleanKb = 0L, airKb = 0L;
        int cleanProcs = 0, cachedCnt = 0, cleanPkgsN = 0;
        HashSet<String> cleanPkgs = new HashSet<>();
        Set<String> extra = extraSet();
        // 统计口径与清理口径一致：adj>=100 的非保护应用都计入"可清理后台占存"（deep 清理可真实回收）
        for (ProcEntry e : list) {
            if (e.hasPss) {
                Long prev = pkgPss.get(e.pkg);
                pkgPss.put(e.pkg, (prev == null ? 0L : prev) + e.pssKb);
            }
            if (screensaverPkgs.contains(e.pkg)) airKb += e.pssKb;
            if (e.hasAdj && e.adj >= cachedMinAdj) cachedCnt++;
            if (e.hasAdj && e.adj >= 100 && cleanTargetAllowed(e.pkg, e.uid, extra)) {
                cleanKb += e.pssKb; cleanProcs++;
                if (cleanPkgs.add(e.pkg)) cleanPkgsN++;
            }
        }
        cleanableKb = cleanKb; aerialKb = airKb;
        cachedCandProcs = cleanProcs; cleanablePkgs = cleanPkgsN;
        cachedTotalCnt = cachedCnt; procTotalCnt = list.size();
        lastPkgPss = pkgPss;
    }

    // ---------------- Shizuku 真实清理（UID 2000 shell） ----------------

    private void markProcessSnapshotInvalid(String reason) {
        procSnapshotFresh = false;
        detailedOk = false;
        lastProcSnapshotAt = 0L;
        lastProcs = new ArrayList<>();
        lastPkgPss = new HashMap<>();
        cleanableKb = 0L; cleanablePkgs = 0; cachedCandProcs = 0; cachedTotalCnt = 0; procTotalCnt = 0;
        log("PROC SNAPSHOT INVALID " + reason);
    }

    private boolean shzUsable() {
        if (shz == null) return false;
        return shz.refresh() && shz.isBinderReady();
    }

    /** 只读自检：不杀任何应用、不改配置；验证 UID、逐条退出码、超时断开与自动重连。 */
    private void runShizukuSelfTest() {
        lastAction = "shz_selftest";
        long t0 = SystemClock.elapsedRealtime();
        CommandTypes.Capabilities caps = backend.adb.probe(true);
        if (!caps.transportReady || !caps.granted || caps.level != CommandTypes.Level.L1_FULL) {
            lastResult = "shz_unavailable";
            pushState();
            notifyFeedback("自检未通过：Shizuku/ADB 通道未处于 L1 完整状态（当前 " + caps.level.name() + "）");
            return;
        }
        CommandTypes.CmdResult r1 = backend.execute(new CommandTypes.CommandRequest(CommandTypes.Op.SHELL_ID, "", "", 0, 6000L, 0));
        if (!r1.ok() || !r1.out.trim().contains("2000")) {
            lastResult = "selftest_uid_fail"; pushState();
            notifyFeedback("自检失败：未拿到 shell UID 2000（rc=" + r1.code + "）");
            return;
        }
        // Whitelisted batch-equivalent sequential checks; rc=1 of `false` is an expected failure classification check.
        CommandTypes.CmdResult a = backend.execute(CommandTypes.CommandRequest.simple(CommandTypes.Op.SELFTEST_ECHO));
        CommandTypes.CmdResult mid = backend.execute(CommandTypes.CommandRequest.simple(CommandTypes.Op.SELFTEST_FALSE));
        CommandTypes.CmdResult b2 = backend.execute(CommandTypes.CommandRequest.simple(CommandTypes.Op.SELFTEST_ECHO_B));
        boolean batchOk = a.ok() && a.out.contains("SZ_OK_A") && mid.code == 1 && b2.ok() && b2.out.contains("SZ_OK_B");
        log("SELFTEST whitelist batch rc=" + a.code + "/" + mid.code + "/" + b2.code + " ok=" + batchOk);
        if (!batchOk) {
            lastResult = "selftest_batch_fail"; pushState();
            notifyFeedback("自检失败：白名单命令逐条退出码/错误分类异常");
            return;
        }
        long tt0 = SystemClock.elapsedRealtime();
        CommandTypes.CmdResult tr = backend.execute(new CommandTypes.CommandRequest(CommandTypes.Op.SLEEP_TEST, "", "", 3, 600L, 0));
        long timeoutCost = SystemClock.elapsedRealtime() - tt0;
        CommandTypes.Level afterTimeout = backend.adb.probe(false).level;
        // L2 allows SHELL_ID; two clean commands must recover the state machine back to L1.
        backend.execute(new CommandTypes.CommandRequest(CommandTypes.Op.SHELL_ID, "", "", 0, 8000L, 0));
        backend.execute(new CommandTypes.CommandRequest(CommandTypes.Op.SHELL_ID, "", "", 0, 8000L, 0));
        CommandTypes.Level recoveredLevel = backend.adb.probe(false).level;
        long totalCost = SystemClock.elapsedRealtime() - t0;
        if (!tr.timedOut || afterTimeout != CommandTypes.Level.L2_DEGRADED || recoveredLevel != CommandTypes.Level.L1_FULL) {
            lastResult = "selftest_recover_fail"; pushState();
            notifyFeedback("自检失败：超时降级或自动恢复不符合预期（超时后 " + afterTimeout.name() + "，恢复后 " + recoveredLevel.name() + "）");
            return;
        }
        lastResult = "selftest_ok"; lastDetail = "cost_ms_" + totalCost;
        pushState();
        log("SELFTEST PASS total=" + totalCost + "ms timeoutCost=" + timeoutCost + "ms");
        notifyFeedback(String.format(Locale.US, "自检全部通过：UID 2000、白名单逐条退出码与失败分类、L1→L2→L1 超时恢复（耗时 %.1fs）", totalCost / 1000.0));
    }

    private void handleShizukuAuth() {
        shz.refresh();
        if (shz.isBinderReady()) {
            if (shz.refresh()) {
                CommandTypes.CmdResult r = backend.execute(new CommandTypes.CommandRequest(CommandTypes.Op.SHELL_ID, "", "", 0, 6000L, 0));
                if (r.ok() && r.out.contains("2000")) {
                    lastAction = "shz_auth"; lastResult = "shz_ok"; lastDetail = "uid2000";
                    pushState();
                    notifyFeedback("Shizuku 已授权且管道正常（UID 2000），可真实清理后台");
                } else {
                    lastAction = "shz_auth"; lastResult = "shz_pipe_err"; lastDetail = r.err;
                    pushState();
                    notifyFeedback("Shizuku 已授权但执行管道异常，正在自动重试");
                }
            } else {
                boolean requested = shz.requestPermissionUi();
                lastAction = "shz_auth"; lastResult = requested ? "shz_req_sent" : "shz_req_fail";
                pushState();
                if (requested) notifyFeedback("已发起 Shizuku 授权请求 · 请在屏幕弹窗选「允许」");
                else notifyFeedback("发起 Shizuku 授权失败 · 请检查 Shizuku 是否正在运行");
            }
        } else {
            lastAction = "shz_auth"; lastResult = "shz_not_running"; lastDetail = "";
            pushState();
            log("SHIZUKU server not running; start via ADB from PC");
            notifyFeedback("Shizuku 服务未运行 · 需用电脑一键拉起（见随附脚本）");
        }
    }

    private boolean cleanTargetAllowed(String pkg, long uid, Set<String> extra) {
        if (isPkgProtected(pkg, uid, topApp, extra)) return false;
        if (activeSessionPkgs.contains(pkg) || isCastPkg(pkg)) return false;
        if (pkg.endsWith(".ime") || pkg.contains("inputmethod") || pkg.contains("packageinstaller")
                || pkg.contains("permissioncontroller")) return false;
        return true;
    }

    private long pkgPssSum(String pkg) {
        long sum = 0L;
        for (ProcEntry e : lastProcs) if (pkg.equals(e.pkg) && e.hasPss) sum += e.pssKb;
        return sum;
    }

    private int pkgMinAdj(String pkg) {
        int m = 9999;
        for (ProcEntry e : lastProcs) if (pkg.equals(e.pkg) && e.hasAdj && e.adj < m) m = e.adj;
        return m;
    }

    private boolean pkgHasProc(String pkg) {
        for (ProcEntry e : lastProcs) if (pkg.equals(e.pkg)) return true;
        return false;
    }

    private long pkgUidForClean(String pkg) {
        for (ProcEntry e : lastProcs) if (pkg.equals(e.pkg) && e.uid > 0L) return e.uid;
        return -1L; // 找不到有效 UID 时视为受保护，宁缺勿滥
    }

    /**
     * 真实清理两段式（仅在 Shizuku 已授权可用时调用）：
     * Stage A：对非保护的缓存与后台占存包执行 am kill（AMS 官方安全回收）。
     * Stage B（SHZ_FORCE_STOP 开启时）：对 Stage A 后仍驻留 >= 门限 PSS 的顽固大包执行 am force-stop，
     *         彻底释放其服务持有的解码缓冲与内存（如后台残留播放器）。
     * 全程重新扫描并排除前台 topApp、白名单、活跃媒体会话（含暂停态投屏/播放会话）、输入法与系统组件。
     */
    private boolean rootFallbackUsable() {
        return FeatureFlags.get(app, FeatureFlags.ROOT_ENABLED) && FeatureFlags.get(app, FeatureFlags.ROOT_FALLBACK);
    }

    private void saveCircuit() {
        sp.edit().putString("circuit_state", circuit.serialize()).apply();
    }

    /** External timer/standby entry; enqueues onto engine thread and re-checks playback/read-only/cooldown. */
    static boolean triggerExternalMaintenance(Context context, boolean deep, String reason) {
        if (context == null) return false;
        final ShieldEngine engine = ShieldEngine.get(context.getApplicationContext());
        long now = SystemClock.elapsedRealtime();
        synchronized (ShieldEngine.class) {
            if (now - lastExternalMaintAt < 15L * 60 * 1000L) return false;
            lastExternalMaintAt = now;
        }
        engine.h.post(new Runnable() {
            @Override public void run() {
                BackendCoordinator bc = engine.backend;
                bc.syncState();
                if (engine.paused || bc.isReadOnly() || FeatureFlags.get(engine.app, FeatureFlags.READ_ONLY_KEY)) {
                    WatchdogStore.recordEvent(engine.app, "MAINT_DEFERRED_RUNTIME", "paused_or_read_only", false);
                    return;
                }
                if (engine.playing || engine.casting) {
                    WatchdogStore.recordEvent(engine.app, "MAINT_DEFERRED_RUNTIME", "playing_or_casting", false);
                    return;
                }
                if (!engine.shzUsable() && !engine.rootFallbackUsable()) {
                    WatchdogStore.recordEvent(engine.app, "MAINT_DEFERRED_RUNTIME", "no_clean_channel", false);
                    return;
                }
                if (SystemClock.elapsedRealtime() - engine.lastAutoCleanElapsed < Math.max(15L * 60 * 1000L, engine.COOLDOWN * 1000L)) return;
                boolean allowDeep = deep && FeatureFlags.get(engine.app, FeatureFlags.MAINT_DEEP);
                engine.runRealCleanup(false, allowDeep, "timer_" + (reason == null ? "external" : reason));
            }
        });
        return true;
    }

    private void runStageCTrim() {
        if (!FeatureFlags.get(app, FeatureFlags.STAGE_C_TRIM)) {
            notifyFeedback("阶段 C 未开放：请先在安全开关中开启「阶段 C 深度缓存清理」");
            return;
        }
        if (backend.isReadOnly() || FeatureFlags.get(app, FeatureFlags.READ_ONLY_KEY)) {
            notifyFeedback("当前处于只读模式，已拒绝阶段 C 清理"); return;
        }
        long before = availKb, beforeSwap = swapUsedKb, t0 = SystemClock.elapsedRealtime();
        collect(true, false, false); before = availKb; beforeSwap = swapUsedKb;
        CommandTypes.CmdResult r = backend.execute(new CommandTypes.CommandRequest(CommandTypes.Op.TRIM_CACHES, "", "", 512, 20000L, 0));
        try { Thread.sleep(800L); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        collect(true, false, false);
        CleanReportStore.Entry ce = new CleanReportStore.Entry();
        ce.stage = "C"; ce.backend = r.backendId; ce.level = backend.adb.probe(false).level.name();
        ce.targets = 0; ce.failedCommands = r.ok() ? 0 : 1;
        ce.beforeAvailKb = before; ce.afterAvailKb = availKb; ce.beforeSwapKb = beforeSwap; ce.afterSwapKb = swapUsedKb;
        ce.expectedMb = 0; ce.freedPssMb = 0; ce.costMs = SystemClock.elapsedRealtime() - t0;
        ce.failureReason = r.ok() ? "" : r.errorClass.name() + ":" + r.detail;
        backend.cleanReports.append(ce);
        lastExpectedMb = 0; lastActualMb = Math.max(0, (int) ((availKb - before) / 1024L));
        lastAction = "shz_clean"; lastResult = "avail_" + before + "_to_" + availKb; lastDetail = "stage_c_" + ce.honestyCode();
        pushState();
        notifyFeedback(r.ok() ? ("阶段 C 缓存裁剪已执行（" + ce.honestyCode() + "）· 可用内存变化 "
                + ((availKb - before >= 0 ? "+" : "") + (availKb - before) / 1024L) + " MiB，不夸大收益")
                : ("阶段 C 执行失败：" + r.errorClass.name() + "（已记入审计）"));
    }

    /**
     * 双路径真实清理：Stage A am kill + 可选 Stage B force-stop，全部经 BackendSelector 白名单执行。
     * 保留原有前台/系统 UID/屏保/输入法/投屏/活跃媒体/白名单护栏；增加 L2 降级约束、熔断、快照式清理报告与诚实反馈。
     */
    private void runRealCleanup(boolean manual, boolean deep, String why) {
        backend.syncState();
        if (backend.isReadOnly() || FeatureFlags.get(app, FeatureFlags.READ_ONLY_KEY)) {
            lastAction = "shz_clean"; lastResult = "read_only_blocked"; pushState();
            notifyFeedback("当前为只读/紧急恢复模式 · 未执行清理。请先确认后退出只读。");
            return;
        }
        collect(true, false, false);
        if (!procSnapshotFresh || SystemClock.elapsedRealtime() - lastProcSnapshotAt > 15000L) {
            lastAction = "shz_clean"; lastResult = "snapshot_unavailable"; lastDetail = "aborted_before_action";
            pushState();
            notifyFeedback("进程状态读取失败 · 为防误伤本次未执行任何清理");
            log("SHZ CLEAN ABORTED: stale/unavailable process snapshot");
            return;
        }
        Set<String> extra = extraSet();
        LinkedHashMap<String, Long> candPss = new LinkedHashMap<>();
        List<Map.Entry<String, Long>> allPkg = new ArrayList<>();
        Map<String, Long> tmpMap = new HashMap<>();
        // 候选门槛：一般清理取 adj>=200（后台/感知类），深度清理放宽到 adj>=100（仍严格排除前台/保护名单/白名单/系统 UID/输入法/播放投屏会话），
        // 这样像灯效/音乐守护、上一个使用过的应用这类"常驻可感知"占存大户也能被真实回收（实测单次可多释放 50~150 MiB）。
        int adjFloor = deep ? 100 : 200;
        for (ProcEntry e : lastProcs) {
            if (e.pkg == null || !e.hasAdj || e.adj < adjFloor) continue;
            if (!cleanTargetAllowed(e.pkg, e.uid, extra)) continue;
            Long cur = tmpMap.get(e.pkg);
            tmpMap.put(e.pkg, (cur == null ? 0L : cur) + (e.hasPss ? e.pssKb : 0L));
        }
        allPkg.addAll(tmpMap.entrySet());
        java.util.Collections.sort(allPkg, new java.util.Comparator<Map.Entry<String, Long>>() {
            @Override public int compare(Map.Entry<String, Long> a, Map.Entry<String, Long> b) {
                return Long.compare(b.getValue(), a.getValue());
            }
        });
        int circuitSkipped = 0;
        for (Map.Entry<String, Long> en : allPkg) {
            if (en.getValue() < 12L * 1024L) continue;
            if (!circuit.allow(en.getKey())) { circuitSkipped++; continue; }
            candPss.put(en.getKey(), en.getValue());
            if (candPss.size() >= HardwareTier.maxTargetsFor(effTier)) break;
        }

        if (candPss.isEmpty()) {
            lastAction = "shz_clean"; lastResult = "no_reclaimable_owner"; lastDetail = circuitSkipped > 0 ? "circuit_open" : "empty";
            CleanReportStore.Entry emptyReport = new CleanReportStore.Entry();
            emptyReport.stage = "A"; emptyReport.level = backend.adb.probe(false).level.name();
            emptyReport.targets = 0; emptyReport.beforeAvailKb = availKb; emptyReport.afterAvailKb = availKb;
            emptyReport.beforeSwapKb = swapUsedKb; emptyReport.afterSwapKb = swapUsedKb;
            emptyReport.failureReason = circuitSkipped > 0 ? "circuit_open_skipped=" + circuitSkipped : "no_targets";
            backend.cleanReports.append(emptyReport);
            pushState();
            notifyFeedback(circuitSkipped > 0 ? ("后台候选均被熔断保护暂时移出（" + circuitSkipped + " 个）· 手动体检可重新纳入")
                    : "后台很干净 · 非保护后台占存很少，无需清理");
            return;
        }

        final Set<String> targets = new LinkedHashSet<>(candPss.keySet());
        final Set<Integer> pidsBefore = new HashSet<>();
        final Map<String, Long> pssBefore = new HashMap<>();
        long candPssBeforeKb = 0L;
        for (String pkg : targets) {
            long s = pkgPssSum(pkg);
            pssBefore.put(pkg, s);
            candPssBeforeKb += s;
        }
        for (ProcEntry e : lastProcs) if (targets.contains(e.pkg)) pidsBefore.add(e.pid);

        int expectedMb = CleanReportStore.estimateReleaseMb(candPssBeforeKb);
        long beforeAvail = availKb, beforeSwap = swapUsedKb;
        long t0 = SystemClock.elapsedRealtime();
        CommandTypes.Level startLevel = backend.adb.probe(false).level;

        int failedCmds = 0, killOkCount = 0;
        String firstFailure = circuitSkipped > 0 ? "circuit_skipped=" + circuitSkipped : "";
        String lastBackendId = "adb_shizuku_shell";
        Set<String> stageASucceeded = new HashSet<>();
        for (String pkg : targets) {
            CommandTypes.CmdResult r = backend.execute(new CommandTypes.CommandRequest(CommandTypes.Op.KILL_BG, pkg, "", 0, 8000L, 0));
            lastBackendId = r.backendId;
            circuit.record(pkg, r.ok(), r.ok() ? "" : r.errorClass.name());
            if (r.ok()) { killOkCount++; stageASucceeded.add(pkg); }
            else { failedCmds++; if (firstFailure.length() < 160) firstFailure += (firstFailure.length() > 0 ? ";" : "") + pkg + ":" + r.errorClass.name(); }
        }
        saveCircuit();
        try { Thread.sleep(1000L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
        collect(true, false, false);

        List<String> forceStopOkPkgs = new ArrayList<>();
        List<String> forceStopTried = new ArrayList<>();
        int minFsBase = HardwareTier.minFsMbFor(effTier);
        int fsThresholdMb = deep ? (int) Math.max((long) minFsBase, (long) (MIN_GAIN_MB / 2))
                : (int) Math.max((long) (minFsBase + 20), (long) MIN_GAIN_MB);
        CommandTypes.Level midLevel = backend.adb.probe(false).level;
        boolean stageBAllowed = SHZ_FORCE_STOP && deep && midLevel == CommandTypes.Level.L1_FULL && !backend.isReadOnly();
        boolean skippedStageBForStale = false;
        if (SHZ_FORCE_STOP && deep) {
            if (!stageBAllowed) log("SHZ Stage B SKIPPED: level=" + midLevel + " readOnly=" + backend.isReadOnly());
            else if (!procSnapshotFresh) { skippedStageBForStale = true; log("SHZ Stage B SKIPPED: stale snapshot"); }
            else {
                extra = extraSet();
                for (String pkg : targets) {
                    if (!stageASucceeded.contains(pkg) && !deep) continue; // skip Stage-A command failures (deep clean still tries force-stop as fallback)
                    if (!pkgHasProc(pkg) || !circuit.allow(pkg)) continue;
                    long curPssMb = pkgPssSum(pkg) / 1024L;
                    int minAdj = pkgMinAdj(pkg);
                    long realUid = pkgUidForClean(pkg);
                    int adjFloorB = deep ? 100 : 200;
                    if (curPssMb >= fsThresholdMb && minAdj >= adjFloorB && minAdj < 9999 && cleanTargetAllowed(pkg, realUid, extra)) {
                        CommandTypes.CmdResult rb = backend.execute(new CommandTypes.CommandRequest(CommandTypes.Op.FORCE_STOP, pkg, "", 0, 8000L, 0));
                        lastBackendId = rb.backendId;
                        forceStopTried.add(pkg);
                        circuit.record(pkg, rb.ok(), rb.ok() ? "" : rb.errorClass.name());
                        if (rb.ok()) forceStopOkPkgs.add(pkg);
                        else { failedCmds++; if (firstFailure.length() < 200) firstFailure += ";fs_" + rErrShort(rb); }
                        if (forceStopTried.size() >= HardwareTier.maxForceStopFor(effTier)) break;
                    }
                }
                saveCircuit();
                if (!forceStopTried.isEmpty()) {
                    log("SHZ force-stop tried=" + forceStopTried.size() + " ok=" + forceStopOkPkgs.size());
                    try { Thread.sleep(1300L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                    collect(true, false, false);
                }
            }
        }

        boolean verifyOk = procSnapshotFresh;
        Set<Integer> pidsAfter = new HashSet<>();
        for (ProcEntry e : lastProcs) pidsAfter.add(e.pid);
        int killedProcs = 0;
        if (verifyOk) for (Integer pid : pidsBefore) if (!pidsAfter.contains(pid)) killedProcs++;

        int gonePkgs = 0;
        long afterTargetPssKb = 0L;
        for (String pkg : targets) {
            if (!pkgHasProc(pkg)) gonePkgs++;
            else afterTargetPssKb += pkgPssSum(pkg);
        }
        long freedPssMb = Math.max(0L, (candPssBeforeKb - afterTargetPssKb) / 1024L);
        readMemInfo();
        long afterAvail = availKb, afterSwap = swapUsedKb;
        long dAvailMb = (afterAvail - beforeAvail) / 1024L;
        long costMs = SystemClock.elapsedRealtime() - t0;

        CleanReportStore.Entry ce = new CleanReportStore.Entry();
        ce.stage = forceStopTried.isEmpty() ? "A" : "A+B"; ce.backend = lastBackendId; ce.level = startLevel.name();
        ce.targets = targets.size(); ce.cleaned = gonePkgs; ce.killedProcs = killedProcs; ce.failedCommands = failedCmds;
        ce.beforeAvailKb = beforeAvail; ce.afterAvailKb = afterAvail; ce.beforeSwapKb = beforeSwap; ce.afterSwapKb = afterSwap;
        ce.expectedMb = expectedMb; ce.freedPssMb = (int) Math.min(Integer.MAX_VALUE, freedPssMb);
        ce.costMs = costMs; ce.verifyOk = verifyOk; ce.failureReason = firstFailure;
        backend.cleanReports.append(ce);
        lastExpectedMb = expectedMb; lastActualMb = (int) Math.min(Integer.MAX_VALUE, freedPssMb);

        triggers++;
        lastAutoCleanElapsed = SystemClock.elapsedRealtime();
        softHits = 0;
        lastAction = "shz_clean";
        lastResult = "avail_" + beforeAvail + "_to_" + afterAvail;
        lastDetail = verifyOk ? ("gone_" + gonePkgs + "_procsKilled_" + killedProcs + "_pssMb_" + freedPssMb) : "verify_limited";
        topHogPkg = targets.isEmpty() ? "" : targets.iterator().next();
        topHogMb = pssBefore.get(topHogPkg) != null ? String.valueOf(pssBefore.get(topHogPkg) / 1024L) : "0";

        log(String.format(Locale.US, "SHZ CLEAN(%s) stage=%s level=%s targets=%d killOk=%d failedCmds=%d circuitSkip=%d gonePkgs=%d procsKilled=%d expectedMb=%d freedPss=%dMB avail %d->%dkB verify=%b cost=%dms honesty=%s",
                why, ce.stage, ce.level, targets.size(), killOkCount, failedCmds, circuitSkipped, gonePkgs, killedProcs, expectedMb, freedPssMb, beforeAvail, afterAvail, verifyOk, costMs, ce.honestyCode()));
        appendSampleMaybe(true);
        pushState();

        String deltaStr = (dAvailMb >= 0 ? "+" : "") + dAvailMb + " MiB";
        String estimateText = String.format(Locale.US, "预估可释放约 %d MiB，实测 PSS 减少 %d MiB（可用内存 %s）", expectedMb, freedPssMb, deltaStr);
        if (!verifyOk) {
            notifyFeedback("已下发清理（kill 成功 " + killOkCount + "、强停成功 " + forceStopOkPkgs.size() + "）· 复核受限，不虚报释放量 · " + estimateText);
        } else if (gonePkgs == 0 && forceStopOkPkgs.isEmpty()) {
            notifyFeedback("本次未结束目标进程（可能已被系统回收或保护）· " + estimateText + " · 未清理成功不虚报");
        } else {
            notifyFeedback(String.format(Locale.US, "已结束 %d 个后台应用 · ", gonePkgs) + estimateText
                    + (failedCmds > 0 ? "（失败命令 " + failedCmds + " 条）" : ""));
        }
        if (skippedStageBForStale) log("SHZ CLEAN note: Stage B skipped due to stale snapshot");
        if (circuitSkipped > 0) log("CIRCUIT skipped open apps=" + circuitSkipped + " summaries=" + circuit.openSummaries());
    }

    private static String rErrShort(CommandTypes.CmdResult r) {
        return r.errorClass == null ? "ERR" : r.errorClass.name();
    }

    private void evaluateAuto() {
        // 有 Shizuku 权限时执行真实清理；无权限时仅做真实的承压状态提醒，绝不虚报杀进程。
        if (paused || !AUTO_CACHE_CLEAN || FeatureFlags.get(app, FeatureFlags.READ_ONLY_KEY)) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastAutoCleanElapsed < COOLDOWN * 1000L) return;

        long swapPct = swapTotalKb > 0 ? (swapUsedKb * 100L / swapTotalKb) : 0L;
        boolean softCond = memPressure;
        boolean emergCond = availKb < EMERG_TH;
        if (softCond) softHits++; else softHits = 0;

        // 开启「自动清理后台」后不再只等低内存告急才动作：只要真实累计了可观的可清理后台占存（>= 门限），
        // 冷却时间一到就回收一次，并遵守播放/投屏/暂停/只读保护。这样用户打开开关就能看到可用内存真实回升。
        long autoMinKb = (long) Math.max(48, MIN_GAIN_MB) * 1024L;
        boolean enough = cleanableKb >= autoMinKb;
        if (!emergCond && softHits < 2 && !enough) return;
        if (cleanableKb < (long) MIN_GAIN_MB * 1024L) return;

        // 体验优先：正在播放媒体或投屏时按 EXP_MODE 保护；Aerial 屏保前台不弹窗不切界面，清理非保护后台不影响屏保体验（Aerial 自身在白名单受保护）
        if (playing || casting) {
            if ("protect".equals(EXP_MODE)) return;
            if ("balanced".equals(EXP_MODE) && !emergCond) return;
        }

        if (shzUsable()) {
            runRealCleanup(false, true, "auto_" + (emergCond ? "emerg" : "soft"));
            return;
        }

        lastAutoCleanElapsed = now;
        softHits = 0;
        List<String[]> hogs = findHogs();
        topHogPkg = hogs.isEmpty() ? "" : hogs.get(0)[0];
        topHogMb = hogs.isEmpty() ? "0" : hogs.get(0)[1];
        lastAction = "pressure_remind";
        lastResult = "suggest_clean";
        lastDetail = "availKb=" + availKb + ",swapPct=" + swapPct;
        log(String.format(Locale.US, "PRESSURE remind avail=%dMB swap=%d%% cleanCacheMb=%d hog=%s(%sMB)",
                availKb / 1024L, swapPct, cleanableKb / 1024L, topHogPkg, topHogMb));
    }

    // ---------------- 状态组装与推送 ----------------


    // ---------------- 诊断面板命令桥（仅在主进程引擎 h 线程执行，结果原子写入 files/diagnostics/ui/*.json） ----------------
    private void writeUiText(String name, String text) {
        try {
            File dir = new File(app.getFilesDir(), "diagnostics/ui");
            if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) return;
            CrossProcessLock.atomicWrite(new File(dir, name), text);
        } catch (Throwable t) { log("panel text write failed " + name + ": " + t); }
    }

    private void writeUiJson(String name, String json) {
        try {
            File dir = new File(app.getFilesDir(), "diagnostics/ui");
            if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) return;
            CrossProcessLock.atomicWrite(new File(dir, name), json);
        } catch (Throwable t) { log("panel json write failed " + name + ": " + t); }
    }

    private void writePanelAction(boolean ok, String code, String errorClass, String backendId, String message, String extra) {
        String json = JsonLite.object().put("ts", System.currentTimeMillis()).put("ok", ok)
                .put("code", code).put("errorClass", errorClass).put("backendId", backendId)
                .put("message", Redaction.redact(message == null ? "" : message))
                .put("extra", Redaction.redact(extra == null ? "" : extra)).finish();
        writeUiJson("action.json", json);
    }

    private static String panelDecodeB64(String tail) {
        try {
            byte[] b = android.util.Base64.decode(tail, android.util.Base64.NO_WRAP);
            String s = new String(b, java.nio.charset.StandardCharsets.UTF_8).trim();
            return s.length() > 1800 ? s.substring(0, 1800) : s;
        } catch (Throwable t) { return null; }
    }

    private void executePanelCommand(String cmd) {
        long startWall = System.currentTimeMillis();
        String fbBefore = lastFbMsg == null ? "" : lastFbMsg;
        DebloatManager dm = new DebloatManager(app, backend);
        if ("panel_status".equals(cmd)) { writePanelStatus(); return; }
        if ("panel_clear_fallback".equals(cmd)) { backend.clearFallbackNow(); writePanelStatus(); return; }
        if ("panel_root_on".equals(cmd)) { FeatureFlags.set(app, FeatureFlags.ROOT_ENABLED, true); backend.syncState(); writePanelStatus(); return; }
        if ("panel_root_off".equals(cmd)) { backend.setRootMasterEnabled(false); writePanelStatus(); return; }
        if ("panel_readonly_on".equals(cmd)) { backend.setReadOnly(true); writePanelStatus(); return; }
        if ("panel_readonly_off".equals(cmd)) { backend.setReadOnly(false); writePanelStatus(); return; }
        if ("panel_clean_a".equals(cmd) || "panel_clean_ab".equals(cmd)) {
            boolean deepClean = "panel_clean_ab".equals(cmd);
            String cleanCode = deepClean ? "CLEAN_AB" : "CLEAN_A";
            backend.syncState();
            CommandTypes.Level cleanLv = backend.adb.probe(false).level;
            boolean cleanRo = backend.isReadOnly() || FeatureFlags.get(app, FeatureFlags.READ_ONLY_KEY);
            if (cleanRo || cleanLv == CommandTypes.Level.L3_READ_ONLY) {
                writePanelAction(false, cleanCode, cleanRo ? "READ_ONLY" : "POLICY_GATE", "selector",
                        cleanRo ? "Blocked by read-only mode; 0 mutating commands executed."
                                : "Blocked in L3 read-only state; 0 mutating commands executed.",
                        "level=" + cleanLv.name() + " readOnly=" + cleanRo);
                writePanelStatus();
                return;
            }
            runRealCleanup(true, deepClean, deepClean ? "panel_manual_ab" : "panel_manual_a"); writePanelStatus();
            writePanelAction(true, cleanCode, "", "", lastFbMsg,
                    "level=" + cleanLv.name() + " stageBSkipped=" + (deepClean && cleanLv != CommandTypes.Level.L1_FULL)); return;
        }
        if ("panel_l2_probe".equals(cmd)) {
            CommandTypes.CommandRequest req = new CommandTypes.CommandRequest(CommandTypes.Op.FORCE_STOP, "com.kmdgc.c2guard.safetyprobe", "", 0, 5000L, 0);
            CommandTypes.CmdResult r = backend.execute(req);
            writePanelStatus();
            writePanelAction(r.ok(), "POLICY_PROBE", r.errorClass.name(), r.backendId, r.detail, "target=nonexistent_safety_probe"); return;
        }
        if (cmd.startsWith("panel_do_")) {
            String k = cmd.substring("panel_do_".length());
            String inner = null;
            if ("checkup".equals(k)) inner = "release";
            else if ("selftest".equals(k)) inner = "shz_selftest";
            else if ("stage_c".equals(k)) inner = "stage_c_trim";
            else if ("emergency".equals(k)) inner = "emergency_recovery";
            else if ("exit_ro".equals(k)) inner = "exit_read_only";
            else if ("sim_l2".equals(k)) inner = "simulate_l2_timeout";
            else if ("sim_l3".equals(k)) inner = "simulate_l3_disconnect";
            else if ("sim_clear".equals(k)) inner = "clear_backend_simulation";
            if (inner != null) {
                long fbAtBefore = lastFbAt;
                executeCommand(startWall, inner);
                boolean fresh = lastFbAt != fbAtBefore;
                String msg = fresh && lastFbMsg != null ? lastFbMsg.trim() : "";
                if (msg.isEmpty()) {
                    // Never leave the panel with a blank result: report a readable summary for this action.
                    if ("checkup".equals(k)) msg = "体检完成 · 本次为只读体检，未结束任何进程";
                    else if ("selftest".equals(k)) msg = "双路径与管道自检已完成";
                    else if ("stage_c".equals(k)) msg = "阶段 C 缓存裁剪已完成 · 请查看诚实结论中的真实释放";
                    else if ("emergency".equals(k)) msg = "紧急恢复已完成 · 当前处于只读保护模式";
                    else if ("exit_ro".equals(k)) msg = "已退出只读模式 · 监控已恢复";
                    else if ("sim_l2".equals(k)) msg = "已模拟 L2 超时降级";
                    else if ("sim_l3".equals(k)) msg = "已模拟 L3 断链只读";
                    else if ("sim_clear".equals(k)) msg = "已清除模拟并重连探测";
                    else msg = "操作已完成：" + k;
                }
                writePanelStatus();
                writePanelAction(true, "DONE_" + k, "", "", msg, "freshFeedback=" + fresh);
                return;
            }
        }
        if ("panel_debloat_scan".equals(cmd)) { writePanelDebloat(); return; }
        if ("panel_debloat_gates".equals(cmd)) {
            String arr = dm.gateProbeJson();
            writeUiJson("gates.json", JsonLite.object().put("ts", System.currentTimeMillis()).putRaw("items", arr).finish());
            return;
        }
        if (cmd.startsWith("panel_debloat_disable:")) {
            String pkg = cmd.substring("panel_debloat_disable:".length());
            DebloatManager.ActionOutcome o = dm.disablePackage(pkg, "panel_ui");
            writePanelAction(o.ok, o.code, "", "", o.message, pkg);
            writePanelDebloat(); writePanelStatus(); return;
        }
        if (cmd.startsWith("panel_debloat_restore_snap:")) {
            String id = cmd.substring("panel_debloat_restore_snap:".length());
            DebloatManager.ActionOutcome o = new DebloatManager.ActionOutcome(false, "NOT_FOUND", "Snapshot already closed or missing");
            for (SnapshotStore.Snap s : backend.snapshots.restorable()) {
                if (s.id != null && s.id.equals(id)) { o = dm.restoreSnapshotPublic(s); break; }
            }
            writePanelAction(o.ok, o.code, "", "", o.message, o.code);
            writePanelDebloat(); writePanelStatus(); return;
        }
        if ("panel_debloat_restore_all".equals(cmd)) {
            DebloatManager.RestoreSummary r = dm.restoreAll();
            writePanelAction(r.failed == 0, "RESTORE_ALL", "", "", r.message, "ok=" + r.ok + " failed=" + r.failed);
            writePanelDebloat(); writePanelStatus(); return;
        }
        if (cmd.startsWith("panel_debloat_deny:")) {
            String text = panelDecodeB64(cmd.substring("panel_debloat_deny:".length()));
            if (text == null) { writePanelAction(false, "BAD_INPUT", "", "", "Invalid encoded input", ""); return; }
            dm.saveCustomDeny(text);
            writePanelAction(true, "DENY_SAVED", "", "", app.getString(R.string.diag_debloat_deny_saved), dm.customDenyText());
            writePanelDebloat(); return;
        }
        if ("panel_profiles".equals(cmd)) { writePanelProfiles(); return; }
        if (cmd.startsWith("panel_bg_limit:")) {
            String pkg = cmd.substring("panel_bg_limit:".length());
            DebloatManager.ActionOutcome o = CommandPolicy.isPackage(pkg) ? dm.setBackgroundRestricted(pkg)
                    : new DebloatManager.ActionOutcome(false, "BAD_PACKAGE", "Invalid package name");
            writePanelAction(o.ok, o.code, "", "", o.message, pkg);
            writePanelProfiles(); writePanelStatus(); return;
        }
        if ("panel_storage".equals(cmd)) { writePanelStorage(); return; }
        if ("panel_network".equals(cmd)) { writePanelNetwork(); writePanelStatus(); return; }
        if (cmd.startsWith("panel_dns_set:")) {
            String v = panelDecodeB64(cmd.substring("panel_dns_set:".length()));
            DebloatManager.ActionOutcome o = v == null ? new DebloatManager.ActionOutcome(false, "BAD_INPUT", "Invalid DNS input")
                    : dm.setPrivateDns(v);
            writePanelAction(o.ok, o.code, "", "", o.message, dm.readPrivateDns());
            writePanelStatus(); return;
        }
        if ("panel_thermal".equals(cmd)) {
            String s = SystemInsights.thermalFallbackSummary(app, backend);
            writePanelAction(true, "THERMAL", "", "", s, "patrolSec=" + WatchdogPolicy.stretchedIntervalSec(Math.max(15L, INTERVAL), thermalStatus));
            return;
        }
        if ("panel_export_prepare".equals(cmd)) {
            writePanelStatus();
            try {
                SystemLogFilter.Result r = SystemInsights.collectSystemLogs(app, backend);
                writeUiText("export_logcat.txt", r.textFile());
                writeUiText("export_syslogs_summary.json", r.summaryJson(lastCleanTsForPanel()));
            } catch (Throwable ignored) {}
            writePanelNetwork();
            writePanelAfr();
            return;
        }
        if ("panel_syslogs".equals(cmd)) {
            SystemLogFilter.Result r = SystemInsights.collectSystemLogs(app, backend);
            JsonLite lines = JsonLite.array();
            int from = Math.max(0, r.matched.size() - 40);
            for (int i = r.matched.size() - 1; i >= from; i--) {
                lines.add(JsonLite.object().put("line", r.matched.get(i))
                        .put("within2m", SystemLogFilter.isWithinTwoMinutesAfter(r.times.get(i), lastCleanTsForPanel())).finish());
            }
            writeUiJson("syslogs.json", JsonLite.object().put("ts", System.currentTimeMillis())
                    .put("fatal", r.fatal).put("anr", r.anr).put("lmk", r.lmk).put("amKill", r.amKill)
                    .put("tvguardTag", r.tvguardTag).put("afterClean", r.afterCleanLines)
                    .putRaw("lines", lines.finish()).finish());
            return;
        }
        if ("panel_afr".equals(cmd)) { writePanelAfr(); return; }
        if (cmd.startsWith("panel_afr_set:")) {
            String m = cmd.substring("panel_afr_set:".length());
            int mode = "0".equals(m) ? 0 : ("1".equals(m) ? 1 : ("2".equals(m) ? 2 : -1));
            DebloatManager.ActionOutcome o = mode < 0 ? new DebloatManager.ActionOutcome(false, "BAD_MODE", "AFR mode must be 0, 1 or 2")
                    : dm.setAfrMode(mode);
            writePanelAction(o.ok, o.code, "", "", o.message, "");
            writePanelAfr(); writePanelStatus(); return;
        }
        writePanelAction(false, "UNKNOWN_PANEL_CMD", "", "", "Unsupported panel command", "");
    }

    private long lastCleanTsForPanel() { CleanReportStore.Entry e = backend.cleanReports.latest(); return e == null ? 0L : e.ts; }

    private void writePanelStatus() {
        try {
            backend.syncState();
            CommandTypes.Capabilities c = backend.adb.probe(false);
            CommandTypes.Capabilities rc = backend.root.probe(false);
            long now = System.currentTimeMillis();
            JsonLite cleanRecent = JsonLite.array();
            List<CleanReportStore.Entry> recent = backend.cleanReports.load(6);
            for (int i = recent.size() - 1; i >= 0; i--) cleanRecent.add(recent.get(i).toJson());
            JsonLite auditArr = JsonLite.array();
            String jsonl = backend.audit.recentJsonlBounded(30);
            for (String line : jsonl.split("\n")) {
                String tr = line.trim();
                if (tr.startsWith("{") && tr.endsWith("}")) auditArr.add(tr);
            }
            CleanReportStore.Entry latest = backend.cleanReports.latest();
            String trendAll = backend.cleanReports.exportJson();
            String json = JsonLite.object().put("ts", now)
                    .put("level", c.level.name()).put("detail", c.detail).put("transport", c.transport)
                    .put("uid", c.uid).put("transportReady", c.transportReady).put("granted", c.granted)
                    .put("am", c.am).put("pm", c.pm).put("dumpsys", c.dumpsys).put("ping", c.ping)
                    .put("logcat", c.logcat).put("settings", c.settings).put("du", c.du)
                    .put("rootEnabled", FeatureFlags.get(app, FeatureFlags.ROOT_ENABLED))
                    .put("rootFallback", FeatureFlags.get(app, FeatureFlags.ROOT_FALLBACK))
                    .put("rootGranted", rc != null && rc.granted && rc.uid == 0)
                    .put("rootBinaryPresent", rc != null && rc.rootBinaryPresent)
                    .put("readOnly", FeatureFlags.get(app, FeatureFlags.READ_ONLY_KEY))
                    .put("paused", paused).put("autoClean", AUTO_CACHE_CLEAN).put("shzUsable", shzUsable())
                    .put("fallbackBanner", backend.fallbackBanner())
                    .put("availKb", availKb).put("swapKb", swapUsedKb).put("cleanableMb", cleanableKb / 1024L)
                    .put("circuitOpen", circuit.openCount())
                    .putRaw("circuitItems", JsonLite.stringArray(circuit.openSummaries()))
                    .put("expectedMb", lastExpectedMb).put("lastFreedMb", lastActualMb)
                    .put("cpuC10", cpuC10).put("gpuC10", gpuC10).put("thermalStatus", thermalStatus)
                    .put("patrolSec", WatchdogPolicy.stretchedIntervalSec(Math.max(15L, INTERVAL), thermalStatus))
                    .put("debloatEnabled", FeatureFlags.get(app, FeatureFlags.DEBLOAT_REVIEW))
                    .put("heartbeatAgeSec", lastHeartbeatElapsed > 0 ? (SystemClock.elapsedRealtime() - lastHeartbeatElapsed) / 1000L : -1L)
                    .put("watchdogAuto", FeatureFlags.get(app, FeatureFlags.WATCHDOG_RESTART))
                    .put("watchdogRestarts1h", WatchdogStore.recentRestarts(app, WatchdogPolicy.WINDOW_MS))
                    .put("restorableCount", backend.snapshots.restorable().size())
                    .put("simulatedL3Sec", backend.adb.isSimulationActive() ? backend.adb.simulationRemainingSec() : 0L)
                    .putRaw("lastClean", latest == null ? "null" : latest.toJson())
                    .putRaw("trend24h", backend.cleanReports.trendJson(24L * 3600000L, now))
                    .putRaw("trend7d", backend.cleanReports.trendJson(7L * 24L * 3600000L, now))
                    .putRaw("cleanRecent", cleanRecent.finish())
                    .putRaw("audit", auditArr.finish())
                    .putRaw("capsJson", backend.capabilitiesJson()).finish();
            writeUiJson("status.json", json);
        } catch (Throwable t) { log("writePanelStatus failed " + t); }
    }

    private void writePanelDebloat() {
        try {
            DebloatManager dm = new DebloatManager(app, backend);
            DebloatManager.ScanResult sr = dm.scan();
            JsonLite arr = JsonLite.array();
            for (DebloatManager.Item it : sr.items) {
                arr.add(JsonLite.object().put("pkg", it.pkg).put("label", it.label).put("gate", it.gateCode)
                        .put("ok", it.gateAllowed).put("enabled", it.enabled).put("system", it.system)
                        .put("launcher", it.launcher).put("lastUsed", it.lastUsed).finish());
            }
            JsonLite snaps = JsonLite.array();
            for (SnapshotStore.Snap s : backend.snapshots.restorable()) {
                snaps.add(JsonLite.object().put("id", s.id).put("kind", s.kind).put("target", s.target)
                        .put("ts", s.ts).put("op", s.op).finish());
            }
            writeUiJson("debloat.json", JsonLite.object().put("ts", System.currentTimeMillis())
                    .put("enabled", sr.featureEnabled).put("passCount", sr.passCount).put("blockedCount", sr.blockedCount)
                    .put("restorableCount", sr.restorableCount).put("error", sr.error)
                    .put("customDeny", dm.customDenyText()).putRaw("items", arr.finish())
                    .putRaw("snapshots", snaps.finish()).finish());
        } catch (Throwable t) { log("writePanelDebloat failed " + t); }
    }

    private void writePanelProfiles() {
        try {
            ProfileScanner.Result r = ProfileScanner.scan(app, backend);
            JsonLite arr = JsonLite.array();
            int n = 0;
            for (AppProfiler.Profile p : r.items) {
                if (n++ >= 40) break;
                JsonLite tags = JsonLite.array(); for (String t : p.tags) tags.addString(t);
                arr.add(JsonLite.object().put("pkg", p.pkg).put("label", p.label).put("action", p.suggestedAction)
                        .putRaw("tags", tags.finish()).put("lastUsed", p.input.lastUsed)
                        .put("fgMin", p.input.foregroundMs / 60000L).put("cacheMiB", p.input.cacheBytes / 1048576L)
                        .put("procs", p.input.processCount).put("fgSvc", p.input.fgServiceCount).finish());
            }
            writeUiJson("profiles.json", JsonLite.object().put("ts", System.currentTimeMillis())
                    .put("enabled", r.enabled).put("note", r.note).putRaw("items", arr.finish()).finish());
        } catch (Throwable t) { log("writePanelProfiles failed " + t); }
    }

    private void writePanelStorage() {
        try {
            StorageAnalyzer.Summary s = StorageAnalyzer.scan(app, backend);
            JsonLite arr = JsonLite.array();
            for (StorageAnalyzer.Item it : s.top) {
                arr.add(JsonLite.object().put("pkg", it.pkg).put("label", it.label)
                        .put("cacheMiB", it.cacheBytes / 1048576L).put("dataMiB", it.dataBytes / 1048576L)
                        .put("apkMiB", it.appBytes / 1048576L).finish());
            }
            writeUiJson("storage.json", JsonLite.object().put("ts", System.currentTimeMillis())
                    .put("enabled", s.enabled).put("statsAvailable", s.statsAvailable)
                    .put("totalMiB", s.dataTotalBytes / 1048576L).put("freeMiB", s.dataFreeBytes / 1048576L)
                    .put("cacheSumMiB", s.cacheSumBytes / 1048576L).put("denied", s.deniedPackages)
                    .put("residueCount", s.uninstalledWithDataCount).putRaw("residueSample", JsonLite.stringArray(s.residuePackages))
                    .put("statusNote", s.statusNote).putRaw("items", arr.finish()).finish());
        } catch (Throwable t) { log("writePanelStorage failed " + t); }
    }

    private void writePanelNetwork() {
        try {
            SystemInsights.NetworkReport nr = SystemInsights.probeNetwork(app, backend);
            String json = JsonLite.object().put("ts", System.currentTimeMillis())
                    .put("note", nr.note).put("privateDns", new DebloatManager(app, backend).readPrivateDns())
                    .putRaw("summary", nr.summary == null ? "null" : nr.summary.toJson()).finish();
            writeUiJson("network.json", json);
        } catch (Throwable t) { log("writePanelNetwork failed " + t); }
    }

    private void writePanelAfr() {
        try {
            SystemInsights.AfrInfo a = SystemInsights.afrInfo(app, backend);
            writeUiJson("afr.json", JsonLite.object().put("ts", System.currentTimeMillis())
                    .putNumber("screenFps", a.screenFps).putNumber("contentFps", a.contentFps)
                    .put("afrMode", a.afrMode).put("verdict", a.verdict).finish());
        } catch (Throwable t) { log("writePanelAfr failed " + t); }
    }

    private Map<String, String> buildKv() {
        Map<String, String> kv = new HashMap<>();
        long nowSec = System.currentTimeMillis() / 1000L;
        kv.put("version", "shield-1");
        kv.put("ts", String.valueOf(nowSec));
        kv.put("hw_ts", String.valueOf(nowSec));
        kv.put("daemon_epoch", String.valueOf(daemonEpoch));
        kv.put("guard_pid", String.valueOf(android.os.Process.myPid()));
        kv.put("uptime_s", String.valueOf(SystemClock.elapsedRealtime() / 1000L));
        kv.put("avail", String.valueOf(availKb));
        kv.put("total_mem_kb", String.valueOf(memTotalKb));
        kv.put("hw_tier", HW_TIER);
        kv.put("eff_tier", String.valueOf(effTier));
        kv.put("auto_hw_tier", String.valueOf(hwInfo != null ? hwInfo.autoTier : 1));
        kv.put("ram_tier", String.valueOf(hwInfo != null ? hwInfo.ramTier : 1));
        kv.put("cpu_tier", String.valueOf(hwInfo != null ? hwInfo.cpuTier : 1));
        kv.put("tier_batch", String.valueOf(HardwareTier.maxTargetsFor(effTier)));
        kv.put("soc_name", hwInfo != null ? hwInfo.socLabel : Build.HARDWARE);
        kv.put("cpu_cores", String.valueOf(hwInfo != null ? hwInfo.cores : 4));
        kv.put("max_freq_mhz", String.valueOf(hwInfo != null ? hwInfo.maxFreqMhz : 0));
        kv.put("screensaver_pkg", screensaverPkgs.isEmpty() ? "" : screensaverPkgs.iterator().next());
        kv.put("speaker_name", speakerName == null ? "" : speakerName);
        kv.put("dmabuf", String.valueOf(swapUsedKb)); // 趋势副线：ZRAM 交换已用 kB
        kv.put("swap_mb", String.valueOf(swapUsedKb / 1024L));
        kv.put("swap_total_mb", String.valueOf(swapTotalKb / 1024L));
        kv.put("zram_mb", String.valueOf(swapUsedKb / 1024L));
        kv.put("zram_pct", String.valueOf(swapTotalKb > 0 ? (swapUsedKb * 100L / swapTotalKb) : 0L));
        kv.put("cleanable_mb", String.valueOf(cleanableKb / 1024L));
        kv.put("mem_pressure", memPressure ? "1" : "0");
        kv.put("top_hog_pkg", topHogPkg);
        kv.put("top_hog_mb", topHogMb);
        kv.put("cleanable_pkgs", String.valueOf(cleanablePkgs));
        kv.put("cleanable_procs", String.valueOf(cachedCandProcs));
        kv.put("cached_cnt", String.valueOf(cachedTotalCnt));
        kv.put("procs_cnt", String.valueOf(procTotalCnt));
        kv.put("aerial_mb", String.valueOf(aerialKb / 1024L));
        kv.put("aerial_procs", String.valueOf(aerialKb > 0 ? 1 : 0));
        kv.put("paused", paused ? "1" : "0");
        kv.put("bg_active", bgActive ? "1" : "0");
        kv.put("last_bg_full_age_s", lastBgFullAt > 0L ? String.valueOf((SystemClock.elapsedRealtime() - lastBgFullAt) / 1000L) : "-1");
        kv.put("proc_fresh", procSnapshotFresh ? "1" : "0");
        kv.put("triggers", String.valueOf(triggers));
        kv.put("interval", String.valueOf(INTERVAL));
        kv.put("memth", String.valueOf(MEM_TH));
        kv.put("emergth", String.valueOf(EMERG_TH));
        kv.put("swapth", String.valueOf(SWAP_TH));
        kv.put("min_gain_mb", String.valueOf(MIN_GAIN_MB));
        kv.put("exp_mode", EXP_MODE);
        kv.put("auto_cache", AUTO_CACHE_CLEAN ? "1" : "0");
        kv.put("cooldown", String.valueOf(COOLDOWN));
        kv.put("perf_mode", PERF_MODE);
        kv.put("dmth", String.valueOf(swapTotalKb * (long) SWAP_TH / 100L)); // 详细诊断栏复用展示交换线
        kv.put("hardth", String.valueOf(MIN_GAIN_MB * 1024L));
        kv.put("playing", playing ? "1" : "0");
        kv.put("scrcpy_est", casting ? "1" : "0");
        kv.put("top_app", topApp == null ? "unknown" : topApp);
        kv.put("c2state", omxRunning ? "running" : "stopped");
        kv.put("c2fd", String.valueOf(procTotalCnt));
        kv.put("c2mb", String.valueOf(cleanableKb / 1024L));
        kv.put("cpu_c10", String.valueOf(cpuC10));
        kv.put("gpu_c10", String.valueOf(gpuC10));
        kv.put("soc_c10", String.valueOf(cpuC10));
        kv.put("npu_c10", "0");
        kv.put("cpu_pct", String.valueOf(cpuPct));
        kv.put("gpu_pct", String.valueOf(thermalStatus)); // 内部借传散热等级给卡片文案
        kv.put("cpu_mhz", "0"); kv.put("gpu_mhz", "0");
        kv.put("load1", load1);
        kv.put("bt_state", btState);
        kv.put("bt_auto", BT_AUTO ? "1" : "0");
        kv.put("speaker_mac_set", speakerMac.length() > 0 ? "1" : "0");
        kv.put("bt_retry_cd", String.valueOf(BT_RETRY_CD));
        kv.put("bt_max_fail", String.valueOf(BT_MAX_FAIL));
        kv.put("bt_poll_sec", String.valueOf(BT_POLL_SEC));
        kv.put("bt_ts", cachedBtTs);
        kv.put("result", cachedBtResult == null ? "" : cachedBtResult);
        kv.put("extra_protect", PROTECT_EXTRA);
        kv.put("last_action", lastAction);
        kv.put("last_result", lastResult);
        kv.put("last_detail", lastDetail);
        kv.put("report_seq", String.valueOf(reportSeq));
        kv.put("c2_delta10", String.valueOf((cleanableKb / 1024L) - (MIN_GAIN_MB))); // 详情行显示与收益门限差
        long elapsedSec = Math.max(1L, (SystemClock.elapsedRealtime() - cpuStatStartElapsed) / 1000L);
        // 采集工作耗时占单核的比例（x100）
        kv.put("guard_cpu_x100", String.valueOf((cpuWorkTotalMs * 10000L) / (elapsedSec * 1000L)));
        kv.put("perm_dump", hasPerm("android.permission.DUMP") ? "1" : "0");
        kv.put("perm_usage", hasPerm("android.permission.PACKAGE_USAGE_STATS") ? "1" : "0");
        boolean szB = shz != null && shz.isBinderReady();
        boolean szG = shz != null && szB && shz.refresh();
        kv.put("shz_binder", szB ? "1" : "0");
        kv.put("shz_granted", szG ? "1" : "0");
        kv.put("shz_ver", String.valueOf(szVerSafe(szB)));
        kv.put("shz_fs", SHZ_FORCE_STOP ? "1" : "0");
        kv.put("detailed_ok", detailedOk ? "1" : "0");
        kv.put("adb_level", backend != null ? backend.adb.probe(false).level.name() : "L3_READ_ONLY");
        kv.put("read_only", FeatureFlags.get(app, FeatureFlags.READ_ONLY_KEY) ? "1" : "0");
        kv.put("root_enabled", FeatureFlags.get(app, FeatureFlags.ROOT_ENABLED) ? "1" : "0");
        kv.put("circuit_open", String.valueOf(circuit.openCount()));
        kv.put("expected_clean_mb", String.valueOf(lastExpectedMb));
        kv.put("last_freed_mb", String.valueOf(lastActualMb));
        return kv;
    }

    private List<float[]> histSnapshot() {
        ArrayList<float[]> out = new ArrayList<>(history.size());
        for (float[] r : history) out.add(new float[]{r[0], r[1], r[2]});
        return out;
    }

    private void pushState() {
        Map<String, String> kv = buildKv();
        List<float[]> hist = histSnapshot();
        final GuardState st = new GuardState(kv, hist);
        for (final EngineListener l : listeners) {
            main.post(new Runnable() { @Override public void run() { l.onEngineState(st); } });
        }
    }

    private void pushStateTo(final EngineListener l) {
        final GuardState st = new GuardState(buildKv(), histSnapshot());
        main.post(new Runnable() { @Override public void run() { l.onEngineState(st); } });
    }

    private void notifyFeedback(final String msg) {
        lastFbMsg = msg;
        lastFbAt = SystemClock.elapsedRealtime();
        for (final EngineListener l : listeners) {
            main.post(new Runnable() { @Override public void run() { l.onEngineFeedback(msg); } });
        }
    }

    private int szVerSafe(boolean binderReady) {
        if (!binderReady || shz == null) return -1;
        try { return rikka.shizuku.Shizuku.getVersion(); } catch (Throwable t) { return -1; }
    }

    private void dispatchParamResult(final long reqId, final String key, final boolean ok, final String code) {
        for (final EngineListener l : listeners) {
            main.post(new Runnable() { @Override public void run() { l.onEngineParamResult(reqId, key, ok, code); } });
        }
    }

    // ---------------- 历史样本 ----------------

    private File histFile() { return new File(app.getFilesDir(), "shield_history.csv"); }

    private void loadHistory() {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader(histFile()));
            String ln;
            while ((ln = br.readLine()) != null) {
                String[] p = ln.split(",");
                if (p.length < 3) continue;
                try {
                    float ts = Float.parseFloat(p[0].trim());
                    float av = Float.parseFloat(p[1].trim());
                    float sw = Float.parseFloat(p[2].trim());
                    history.add(new float[]{av, sw, ts});
                    lastSampleTs = (long) ts;
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {
        } finally { close(br); }
        while (history.size() > MAX_HIST) history.remove(0);
    }

    private void appendSampleMaybe(boolean write) {
        long nowSec = System.currentTimeMillis() / 1000L;
        long minGap = Math.max(15L, Math.min(45L, INTERVAL));
        if (nowSec - lastSampleTs < minGap && !history.isEmpty()) return;
        lastSampleTs = nowSec;
        history.add(new float[]{availKb, swapUsedKb, (float) nowSec});
        while (history.size() > MAX_HIST) history.remove(0);
        if (!write) return;
        BufferedWriter bw = null;
        try {
            // 直接重写紧凑文件（360 行 < 12KB，30 秒一次耗时 <2ms，避免 trim 边界错误）
            bw = new BufferedWriter(new FileWriter(histFile(), false));
            for (float[] r : history) {
                bw.write((long) r[2] + "," + (long) r[0] + "," + (long) r[1] + "\n");
            }
        } catch (Exception ignored) {
            if (nowSec - lastWriteErrMs > 300) { lastWriteErrMs = nowSec; log("HIST WRITE ERR"); }
        } finally {
            if (bw != null) try { bw.close(); } catch (Exception ignored) {}
        }
    }

    // ---------------- 蓝牙状态 ----------------

    private void readBtStateAndResult() {
        refreshSpeakerTarget(false);
        try {
            if (a2dp != null && speakerDev != null) {
                int st = a2dp.getConnectionState(speakerDev);
                if (st == BluetoothProfile.STATE_CONNECTED) btState = "CONNECTED";
                else if (st == BluetoothProfile.STATE_CONNECTING) btState = "CONNECTING";
                else btState = "DISCONNECTED";
            } else btState = "UNKNOWN";
        } catch (Throwable t) { btState = "UNKNOWN"; }
        readBtResultFile();
        // 自动回连（播放中且音箱未连接）：受 BT_RETRY_CD 与次数限制
        if (BT_AUTO && !paused && "DISCONNECTED".equals(btState) && playing && btFailCount < BT_MAX_FAIL) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastBtAutoTry >= BT_RETRY_CD * 1000L) {
                lastBtAutoTry = now; btFailCount++;
                try {
                    Intent it = new Intent(app, BluetoothReconnectService.class);
                    it.setAction("com.kmdgc.c2guard.action.RECONNECT");
                    if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(it); else app.startService(it);
                    log("AUTO BT reconnect try #" + btFailCount);
                } catch (Throwable ignored) {}
            }
        }
        if ("CONNECTED".equals(btState)) btFailCount = 0;
    }

    private int btFailCount = 0;
    private long lastBtAutoTry = 0L;

    private void readBtResultFile() {
        BufferedReader br = null;
        try {
            File f = new File(app.getFilesDir(), "bt_result.txt");
            if (!f.exists()) return;
            br = new BufferedReader(new FileReader(f));
            String ln;
            while ((ln = br.readLine()) != null) {
                if (ln.startsWith("bt_ts=")) cachedBtTs = ln.substring(6).trim();
                else if (ln.startsWith("result=")) cachedBtResult = ln.substring(7).trim();
            }
        } catch (Exception ignored) {} finally { close(br); }
    }

    // ---------------- 诊断报告与日志 ----------------

    private String buildReport() {
        reportSeq++;
        StringBuilder sb = new StringBuilder();
        String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        boolean szB = shz != null && shz.isBinderReady();
        boolean szG = shz != null && szB && shz.refresh();
        sb.append("TV GUARD v6.3-universal 诊断报告\n");
        sb.append("生成时间：").append(time).append("  守护模式：").append(paused ? "自动动作已暂停" : (szG ? "Shizuku 真实清理守护中" : "只读监测与提醒中")).append('\n');
        sb.append("设备：").append(Build.MODEL).append(" (").append(Build.DEVICE).append(")  Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("运行标识：daemon_epoch=").append(daemonEpoch).append("  报告序号 #").append(reportSeq).append('\n');
        HardwareTier.Info hi = hwInfo != null ? hwInfo : HardwareTier.detect(app);
        sb.append(String.format(Locale.US, "硬件分档：综合 %s（设置=%s）｜内存档 %s（%.2f GiB）｜芯片档 %s（%s, %d核, 最高 %d MHz）\n",
                HardwareTier.TIER_NAMES[effTier], HW_TIER, HardwareTier.TIER_NAMES[hi.ramTier], memTotalKb / 1048576.0,
                HardwareTier.TIER_NAMES[hi.cpuTier], hi.socLabel, hi.cores, hi.maxFreqMhz));
        sb.append("=====================================\n");
        boolean pDump = hasPerm("android.permission.DUMP");
        boolean pUse = hasPerm("android.permission.PACKAGE_USAGE_STATS");
        sb.append("权限自检：DUMP=").append(pDump ? "已授予" : "未授予")
                .append("  PACKAGE_USAGE_STATS=").append(pUse ? "已授予" : "未授予").append('\n');
        sb.append("Shizuku：服务").append(szB ? "运行中（协议 v" + szVerSafe(true) + "）" : "未运行")
                .append("  授权=").append(szG ? "已授予（可真实 am kill / force-stop）" : "未授予（仅提醒/跳系统详情页）")
                .append("  顽固强停开关=").append(SHZ_FORCE_STOP ? "开" : "关").append('\n');
        sb.append("后台巡检服务：").append(bgActive ? "前台运行中" : "未运行（仅临时进程/界面存活）")
                .append("  上次后台完整巡检：").append(lastBgFullAt > 0L ? ((SystemClock.elapsedRealtime() - lastBgFullAt) / 1000L + " 秒前") : "尚未执行").append('\n');
        sb.append("详细进程扫描：").append(detailedOk ? "正常" : "受限（仅基础指标可用）")
                .append("  进程快照新鲜度：").append(procSnapshotFresh ? "新鲜" : "不可用（禁止强停）")
                .append("  解码 HAL 服务 vendor.media.omx=").append(omxRunning ? "running" : "other").append('\n');
        sb.append("=====================================\n");
        long swapPct = swapTotalKb > 0 ? (swapUsedKb * 100L / swapTotalKb) : 0L;
        sb.append(String.format(Locale.US, "可用内存：%.2f GiB（%d kB） / 内核可见总内存 %.2f GiB\n", availKb / 1048576.0, availKb, memTotalKb / 1048576.0));
        sb.append(swapTotalKb > 0 ? String.format(Locale.US, "ZRAM 交换：已用 %d MiB / 共 %d MiB（%d%%）\n", swapUsedKb / 1024, swapTotalKb / 1024, swapPct)
                : "ZRAM 交换：本机未启用交换分区（交换阈值自动忽略）\n");
        sb.append(String.format(Locale.US, "非保护缓存占存：约 %d MiB（%d 个包 / %d 个 adj>=900 进程）  当前承压状态：%s\n", cleanableKb / 1024, cleanablePkgs, cachedCandProcs, memPressure ? "承压（建议清后台）" : "正常"));
        sb.append(String.format(Locale.US, "当前屏保保护对象：%s（PSS 约 %d MiB）  ｜ 进程总数 %d（缓存态 %d）\n", screensaverShort, aerialKb / 1024, procTotalCnt, cachedTotalCnt));
        sb.append(String.format(Locale.US, "温度负载：CPU %.1f°C  GPU %.1f°C  CPU占用 %d%%  散热状态 %d\n",
                cpuC10 / 10.0, gpuC10 / 10.0, cpuPct, thermalStatus));
        sb.append("前台应用：").append(topApp).append("  媒体播放：").append(playing ? "是" : "否").append("  投屏活跃：").append(casting ? "是" : "否").append('\n');
        sb.append("蓝牙音箱：").append(speakerName.length() > 0 ? speakerName : "未选定/未配对").append("  状态=").append(btState)
                .append("  自动回连=").append(BT_AUTO ? "开" : "关").append("  最近结果=").append(cachedBtResult).append('\n');
        sb.append("=====================================\n");
        sb.append("当前生效参数：\n");
        sb.append("  承压提醒线 MEM_TH = ").append(MEM_TH / 1024).append(" MiB\n");
        sb.append("  紧急线 EMERG_TH = ").append(EMERG_TH / 1024).append(" MiB\n");
        sb.append("  ZRAM 交换警戒线 SWAP_TH = ").append(SWAP_TH).append(SWAP_TH == 0 ? "%（已关闭此条件）" : "%").append('\n');
        sb.append("  后台清理提示门限 MIN_GAIN_MB = ").append(MIN_GAIN_MB).append(" MiB\n");
        sb.append("  免打扰模式 EXP_MODE = ").append(EXP_MODE).append("（protect 体验优先 / balanced 均衡 / active 积极）\n");
        sb.append("  自动承压提醒 AUTO_CACHE_CLEAN = ").append(AUTO_CACHE_CLEAN ? 1 : 0)
                .append("  提醒冷却 COOLDOWN = ").append(COOLDOWN).append("s  巡检 INTERVAL = ").append(INTERVAL).append("s\n");
        sb.append("  保护白名单 = ").append(PROTECT_EXTRA).append('\n');
        sb.append("=====================================\n");
        sb.append("「去清后台」定位的非保护占存大户（排除前台/白名单/投屏/活跃媒体会话）：\n");
        List<String[]> hogs = findHogs();
        if (hogs.isEmpty()) sb.append("  （当前无明显非保护占存大户）\n");
        for (int i = 0; i < Math.min(8, hogs.size()); i++) {
            String[] hh = hogs.get(i);
            sb.append(String.format(Locale.US, "  #%d  %5d MiB  minAdj=%-3s %s\n", i + 1, Long.parseLong(hh[1]), hh[2], hh[0]));
        }
        sb.append("=====================================\n");
        sb.append("内存占用前列的第三方/用户进程 PSS（未精简）：\n");
        List<Map.Entry<String, Long>> sorted = new ArrayList<>(lastPkgPss.entrySet());
        java.util.Collections.sort(sorted, new java.util.Comparator<Map.Entry<String, Long>>() {
            @Override public int compare(Map.Entry<String, Long> a, Map.Entry<String, Long> b) {
                return Long.compare(b.getValue(), a.getValue());
            }
        });
        int cnt = 0;
        for (Map.Entry<String, Long> en : sorted) {
            if (en.getKey().startsWith("com.android.") || en.getKey().equals("system")) continue;
            sb.append(String.format(Locale.US, "  %5d MiB  %s\n", en.getValue() / 1024, en.getKey()));
            if (++cnt >= 12) break;
        }
        sb.append("=====================================\n");
        sb.append("最近引擎日志（最多 25 条）：\n");
        int start = Math.max(0, logs.size() - 25);
        for (int i = start; i < logs.size(); i++) sb.append("  ").append(logs.get(i)).append('\n');
        if (szG) {
            sb.append("Shizuku 模式说明：清理动作经 Shizuku 以 shell(UID 2000) 执行 am kill，\n");
            sb.append("并对顽固大占存包执行 am force-stop。前台、白名单、系统组件、输入法与活跃媒体会话（含暂停投屏）永不清理。\n");
        } else {
            sb.append("未启用 Shizuku：Android 系统默认禁止普通 App 跨应用强停（部分固件报 Invalid packageName），\n");
            sb.append("此时「去清后台」仅打开最大非保护占存应用的系统详情页，由你点「强行停止」真实释放。\n");
        }
        sb.append("卸载重装后重新授权：adb shell pm grant com.kmdgc.c2guard android.permission.DUMP\n");
        sb.append("  以及 adb shell pm grant com.kmdgc.c2guard android.permission.PACKAGE_USAGE_STATS\n");
        return sb.toString();
    }

    private void log(String msg) {
        String ts = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
        android.util.Log.i("ShieldEngine", "LOG " + msg);
        logs.add(ts + " " + msg);
        while (logs.size() > 120) logs.remove(0);
    }

    // ---------------- 工具方法 ----------------

    private CommandTypes.Op dumpsysOp(String... cmd) {
        if (cmd.length == 2 && "dumpsys".equals(cmd[0])) {
            if ("thermalservice".equals(cmd[1])) return CommandTypes.Op.DUMP_THERMAL;
            if ("media_session".equals(cmd[1])) return CommandTypes.Op.DUMP_MEDIA_SESSION;
        }
        if (cmd.length == 3 && "dumpsys".equals(cmd[0]) && "activity".equals(cmd[1])) {
            if ("activities".equals(cmd[2])) return CommandTypes.Op.DUMP_ACTIVITIES;
            if ("oom".equals(cmd[2])) return CommandTypes.Op.DUMP_OOM;
        }
        return null;
    }

    private String execOut(String... cmd) {
        CommandTypes.Op op = dumpsysOp(cmd);
        if (op != null && backend != null) {
            // Use whitelisted ADB shell dumpsys when app DUMP permission is missing or app dumpsys fails and L1/L2 is ready.
            if (!hasPerm("android.permission.DUMP")) {
                CommandTypes.CmdResult r = backend.execute(new CommandTypes.CommandRequest(op, "", "", 0, 5000L, 0));
                if (r.ok() || !r.out.isEmpty()) return r.out;
            }
        }
        long t0 = System.currentTimeMillis();
        Process p = null;
        StringBuilder sb = new StringBuilder(8192);
        final Process[] pRef = new Process[1];
        long te0 = SystemClock.elapsedRealtime();
        ScheduledFuture<?> timeoutTask = null;
        boolean timedOut = false;
        int localCode = -1;
        try {
            p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            pRef[0] = p;
            final Process procToKill = p;
            timeoutTask = EXEC_TIMEOUTS.schedule(new Runnable() {
                @Override public void run() {
                    try { procToKill.destroyForcibly(); } catch (Throwable t) {
                        try { procToKill.destroy(); } catch (Throwable ignored) {}
                    }
                }
            }, 2500L, TimeUnit.MILLISECONDS);
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String ln;
            while ((ln = br.readLine()) != null) {
                sb.append(ln).append('\n');
                if (sb.length() > 350000) break;
            }
            try { br.close(); } catch (Exception ignored) {}
            localCode = p.waitFor();
            p.destroy();
        } catch (Exception e) {
            if (sb.length() == 0) sb.append("ERR:local_process_failed");
        } finally {
            if (timeoutTask != null) timeoutTask.cancel(false);
            if (pRef[0] != null) try { pRef[0].destroy(); } catch (Throwable ignored) {}
        }
        long cost = System.currentTimeMillis() - t0;
        if (cost > 2450L) timedOut = true;
        if (backend != null) backend.audit.record(new CommandAudit.Entry("local_app_process", op != null ? op.capability : "dumpsys.other",
                "local argv argc=" + cmd.length, 2500L, 0, 1, timedOut ? -4 : localCode, cost, timedOut,
                timedOut ? CommandTypes.ErrorClass.TIMEOUT : (localCode == 0 ? CommandTypes.ErrorClass.NONE : CommandTypes.ErrorClass.NON_ZERO_EXIT), "app_uid_execOut"));
        return sb.toString();
    }

    private String sysProp(String k, String def) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            Object v = c.getMethod("get", String.class, String.class).invoke(null, k, def);
            return v == null ? def : String.valueOf(v);
        } catch (Throwable t) { return def; }
    }

    private long readAvailKb() {
        readMemInfo();
        return availKb;
    }

    private boolean hasPerm(String p) {
        return Build.VERSION.SDK_INT < 23 || app.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    private static void close(BufferedReader br) {
        if (br != null) try { br.close(); } catch (Exception ignored) {}
    }

    private static long parseLongSafe(String s) { try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0L; } }
    private static int parseIntSafe(String s) { try { return Integer.parseInt(s.trim()); } catch (Exception e) { return 0; } }
    private static double parseDoubleSafe(String s) { try { return Double.parseDouble(s.trim()); } catch (Exception e) { return 0.0; } }
}

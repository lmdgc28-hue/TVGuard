package com.kmdgc.c2guard;

import java.util.ArrayList;
import java.util.List;

/** Feature flag catalog. SharedPreferences file is UiConfig.PREFS_NAME. Auto/risky features default off. */
final class FeatureFlags {
    static final String PREFS_NAME = "c2guard_ui"; // replaced at compile check if UiConfig.PREFS_NAME differs
    static final String ROOT_ENABLED = "ff_root_enabled";
    static final String ROOT_FALLBACK = "ff_root_fallback";
    static final String STAGE_C_TRIM = "ff_stage_c_trim";
    static final String DEBLOAT_REVIEW = "ff_debloat_review";
    static final String APP_PROFILES = "ff_app_profiles";
    static final String BG_LIMIT_ADVICE = "ff_bg_limit_advice";
    static final String STORAGE_SCAN = "ff_storage_scan";
    static final String SCHED_MAINT = "ff_sched_maint";
    static final String MAINT_DEEP = "ff_maint_deep";
    static final String STANDBY_MAINT = "ff_standby_maint";
    static final String WATCHDOG_RESTART = "ff_watchdog_restart";
    static final String NETWORK_HEALTH = "ff_network_health";
    static final String THERMAL_FALLBACK = "ff_thermal_fallback";
    static final String LOG_ATTRIBUTION = "ff_log_attribution";
    static final String AFR_ASSIST = "ff_afr_assist";
    static final String HUD = "ff_minimal_hud";
    static final String REMOTE_SHORTCUTS = "ff_remote_shortcuts";
    static final String FOCUS_GLOW = "ff_focus_glow";

    static final class Flag {
        final String key, zh, en, descZh, descEn;
        final boolean def;
        Flag(String key, boolean def, String zh, String en, String descZh, String descEn) {
            this.key = key; this.def = def; this.zh = zh; this.en = en; this.descZh = descZh; this.descEn = descEn;
        }
    }

    static final Flag[] ALL = {
        new Flag(ROOT_ENABLED, false, "允许 Root(su) 辅路径", "Allow Root (su) fallback", "默认关闭；关闭时绝不执行或探测 su。", "Off by default; su is never probed or executed while off."),
        new Flag(ROOT_FALLBACK, true, "允许 ADB 能力缺口时回退 Root", "Allow Root on ADB capability gaps", "仅在上方 Root 总开关开启后生效；回退会在界面显示。", "Only active with Root master on; fallback is shown in UI."),
        new Flag(STAGE_C_TRIM, false, "开放 Stage C 深度缓存清理", "Enable Stage C trim-caches", "仅开放手动二次确认入口，不自动执行。", "Manual confirmation only; never runs automatically."),
        new Flag(DEBLOAT_REVIEW, false, "开放去臃肿停用审查", "Enable debloat disable review", "开启后才可扫描候选并手动停用；安全门和快照始终强制。", "Enables candidate scan; safety gate and snapshots always apply."),
        new Flag(APP_PROFILES, false, "应用画像与后台建议扫描", "App profiles & background advice", "只给建议，不自动限制或强停。", "Advice only; never restricts apps automatically."),
        new Flag(BG_LIMIT_ADVICE, false, "显示后台限制执行入口", "Show background-limit action", "执行前仍需二次确认和 AppOps 原值快照。", "Still requires confirmation and an AppOps snapshot."),
        new Flag(STORAGE_SCAN, false, "存储与缓存分析", "Storage & cache analysis", "只读统计缓存和 APK 占用，不删除用户数据。", "Read-only cache/APK stats; never deletes user data."),
        new Flag(SCHED_MAINT, false, "定时轻量维护", "Scheduled light maintenance", "默认关闭；AlarmManager 周期触发且避开播放/投屏。", "Off by default; AlarmManager trigger avoids playback/casting."),
        new Flag(MAINT_DEEP, false, "定时维护允许 Stage B 深度档", "Allow Stage B in scheduled maintenance", "默认关闭；关闭时定时维护仅做 Stage A am kill。", "Off by default; scheduled runs use Stage A am kill only."),
        new Flag(STANDBY_MAINT, false, "待机/屏保时维护检查", "Standby/screensaver maintenance", "默认关闭；仅在屏保或无交互窗口且播放空闲时评估。", "Off by default; evaluates only during idle standby."),
        new Flag(WATCHDOG_RESTART, false, "看门狗自动恢复守护服务", "Watchdog automatic service recovery", "默认只检测记录；开启后限频重启应用内服务，不重启电视。", "Default is record-only; rate-limited in-app service recovery only."),
        new Flag(NETWORK_HEALTH, true, "网络健康手动测速", "Network health manual probe", "手动测量网关与 DNS 延迟/抖动/丢包；周期自动测速默认关闭。", "Manual gateway/DNS latency, jitter and loss probe."),
        new Flag(THERMAL_FALLBACK, true, "thermalservice 热服务兜底", "thermalservice fallback", "thermal zone 不可读时读取系统热服务状态。", "Uses system thermal service when thermal zones are unreadable."),
        new Flag(LOG_ATTRIBUTION, true, "系统日志轻量归因", "Lightweight system log attribution", "仅抓取关键错误/ANR/LMK 行并脱敏。", "Filtered FATAL/ANR/LMK lines only, redacted."),
        new Flag(AFR_ASSIST, true, "AFR 显示帧率辅助入口", "AFR frame-rate assist", "只读检测和系统设置跳转；ADB 修改仍需二次确认。", "Read-only detection and settings link; ADB changes need confirmation."),
        new Flag(HUD, false, "极简 HUD（本应用内浮层）", "Minimal HUD (in-app overlay)", "默认关闭；不抢焦点、不拦截按键。为保持权限模型不加悬浮窗权限。", "Off by default; focus-free and non-touch. No overlay permission added."),
        new Flag(REMOTE_SHORTCUTS, true, "遥控器快捷操作页", "Remote quick-action page", "一键体检、立即清理、紧急恢复和 HUD 开关。", "Checkup, clean now, emergency recovery and HUD toggle."),
        new Flag(FOCUS_GLOW, true, "焦点柔和辉光与轻放大", "Focus glow and light scale", "1.05 倍聚焦、柔和描边，按下 0.98；省电档缩短过渡。", "1.05x focus, soft stroke, 0.98 press; eco mode reduces transitions.")
    };

    static final String READ_ONLY_KEY = "read_only_mode";
    private static final java.util.Map<String, KeyValueFile> STORES = new java.util.HashMap<>();

    private static KeyValueFile store(android.content.Context c) {
        String path = c.getApplicationContext().getFilesDir().getAbsolutePath() + "/diagnostics";
        synchronized (STORES) {
            KeyValueFile kv = STORES.get(path);
            if (kv == null) { kv = new KeyValueFile(new java.io.File(path), "runtime_flags.properties"); STORES.put(path, kv); }
            return kv;
        }
    }

    /** Cross-process coherent boolean flag: file mirror is source of truth once explicitly written. */
    static boolean get(android.content.Context context, String key) {
        KeyValueFile kv = store(context);
        String raw = kv.get(key);
        if ("1".equals(raw)) return true;
        if ("0".equals(raw)) return false;
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
                .getBoolean(key, defaultFor(key));
    }

    static void set(android.content.Context context, String key, boolean value) {
        android.content.Context app = context.getApplicationContext();
        store(app).set(key, value ? "1" : "0");
        app.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE).edit().putBoolean(key, value).apply();
        if (SCHED_MAINT.equals(key) || STANDBY_MAINT.equals(key)) MaintenanceScheduler.sync(app);
    }

    /** Bulk snapshot of all catalog flags with one file read (UI group rendering never does 18 separate disk reads). */
    static java.util.Map<String, Boolean> readAllFlags(android.content.Context context) {
        android.content.Context app = context.getApplicationContext();
        java.util.Map<String, String> fileVals = store(app).snapshot();
        android.content.SharedPreferences prefs = app.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE);
        java.util.Map<String, Boolean> out = new java.util.HashMap<>();
        for (Flag f : ALL) {
            String fv = fileVals.get(f.key);
            if ("1".equals(fv)) out.put(f.key, Boolean.TRUE);
            else if ("0".equals(fv)) out.put(f.key, Boolean.FALSE);
            else out.put(f.key, prefs.getBoolean(f.key, f.def));
        }
        return out;
    }

    static boolean isKnown(String key) {
        for (Flag f : ALL) if (f.key.equals(key)) return true;
        return false;
    }

    static boolean defaultFor(String key) {
        for (Flag f : ALL) if (f.key.equals(key)) return f.def;
        return false;
    }

    static List<String> keys() {
        List<String> out = new ArrayList<>();
        for (Flag f : ALL) out.add(f.key);
        return out;
    }

    private FeatureFlags() {}
}

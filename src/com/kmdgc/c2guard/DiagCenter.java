package com.kmdgc.c2guard;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.Button;
import android.widget.LinearLayout;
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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 诊断中心数据与动作模型（纯状态，不持有列表页 View 树）：
 * 列表行、选中态、滚动、开关动画与页面转场全部由设置中心引擎（SettingsState / SettingsRenderer / DashboardView）驱动，
 * 保证诊断中心的选上选下、开关、推入/推出动画与设置中心逐像素一致。
 */
final class DiagCenter {
    // 诊断页枚举（供 Intent 参数 diag_page / 入口卡定位）
    static final int INTRO = -1, OVERVIEW = 0, CRASHES = 1, USAGE = 2, SETTINGS = 3,
            QUICK = 4, PATHS = 5, DEBLOAT = 6, PROFILE = 7, HEALTH = 8;

    static android.content.SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("diagnostic_display", Context.MODE_PRIVATE);
    }

    interface Wake { void run(); }
    interface ValBind { String get(JSONObject st); }
    interface ToggleBind { boolean get(JSONObject st); }
    interface JsonCb { void onResult(JSONObject obj); }

    static final String R_HUB = "hub", R_QUICK = "quick", R_QUICK_REC = "quick/records",
            R_PATHS = "paths", R_PATHS_CAPS = "paths/caps",
            R_HEALTH = "health", R_HEALTH_NET = "health/net", R_HEALTH_THERM = "health/thermal", R_HEALTH_AFR = "health/afr",
            R_CRASH = "crash", R_CRASH_LIST = "crash/list",
            R_APPS = "apps", R_APPS_PROFILES = "apps/profiles", R_APPS_STORAGE = "apps/storage",
            R_DEBLOAT = "debloat", R_DEBLOAT_LIST = "debloat/list", R_INTRO = "intro";

    // 颜色标签 → SettingsRenderer 中用当前 Palette 映射
    static final int C_ACCENT = 0, C_GREEN = 1, C_ORANGE = 2, C_PURPLE = 3, C_INDIGO = 4, C_TEAL = 5, C_RED = 6, C_MUTED = 7;

    static final class Row {
        String title = "", sub = "", value = "";
        int colorTag = C_ACCENT, glyph = Icons.DOC;
        boolean isBool, boolOn, clickable, chevron;
        ValBind bind;
        ToggleBind toggle;
        Runnable action;
    }

    MainActivity activity;
    private Wake wake = () -> {};
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean active;
    private volatile JSONObject lastStatus;
    private long lastStatusFetchAt = 0L;
    private boolean statusInFlight = false;

    String route = R_HUB;
    final ArrayList<String> stack = new ArrayList<>();
    private final Map<String, Integer> memIdx = new HashMap<>();
    final ArrayList<Row> rows = new ArrayList<>();

    int titleRes = R.string.diag_hub_title;
    String heroTitle = "", heroDesc = "", footnote = "", hintLeft = "", rightLabel = "";
    int heroGlyph = Icons.GAUGE, heroColorTag = C_ACCENT;

    // 网络 / AFR / 动态列表缓存（避免返回页面时重新等待数据）
    private JSONObject netCache, afrCache, storageCache, profilesCache, debloatCache;
    private int crashCount = -1;
    private List<File> crashFiles;

    void attach(MainActivity activity, Wake wake) {
        this.activity = activity;
        this.wake = wake != null ? wake : () -> {};
        this.active = true;
        if (lastStatus == null) lastStatus = readCachedStatus();
    }

    void onClosed() {
        active = false;
        completeIntroFlag();
    }

    private void completeIntroFlag() {
        try {
            android.content.SharedPreferences sp = preferences(activity);
            if (sp.getBoolean("intro", true)) {
                sp.edit().putBoolean("intro", false).apply();
                CrashJournal.event(CrashJournal.Event.INTRO_COMPLETE);
            }
        } catch (Throwable ignored) {}
    }

    /** 对应设置中心 route 的排序键：hub < L2 < L3，供 DashboardView navKey/navRank 判 push/pop 方向。 */
    int routeKey() {
        if (route == null) return 1;
        if (R_HUB.equals(route)) return 1;
        if (R_INTRO.equals(route)) return 2;
        switch (route) {
            case R_QUICK: return 10;
            case R_PATHS: return 11;
            case R_HEALTH: return 12;
            case R_CRASH: return 13;
            case R_APPS: return 14;
            case R_DEBLOAT: return 15;
            default: return 20; // 三级详情页
        }
    }

    void openFromPage(int diagPage, SettingsState st) {
        stack.clear();
        memIdx.clear();
        String r;
        switch (diagPage) {
            case DiagCenter.QUICK: r = R_QUICK; break;
            case DiagCenter.PATHS: r = R_PATHS; break;
            case DiagCenter.HEALTH: r = R_HEALTH; break;
            case DiagCenter.CRASHES: r = R_CRASH; break;
            case DiagCenter.PROFILE: r = R_APPS; break;
            case DiagCenter.DEBLOAT: r = R_DEBLOAT; break;
            case DiagCenter.INTRO: r = R_INTRO; break;
            default: r = R_HUB; break;
        }
        route = r;
        st.itemIdx = 0;
        st.itemScroll = 0;
        rebuildRoute(st, false);
    }

    private void pushRoute(String r, SettingsState st) {
        if (r == null || r.equals(route)) return;
        memIdx.put(route, st.itemIdx);
        stack.add(route);
        route = r;
        rebuildRoute(st, false);
        hWake();
    }

    /** 返回 true 表示仍停留在诊断中心；返回 false 表示退出到主页（由 SettingsState 把 page 置为 PAGE_MAIN）。 */
    boolean back(SettingsState st) {
        if (!stack.isEmpty()) {
            route = stack.remove(stack.size() - 1);
            rebuildRoute(st, true);
            hWake();
            return true;
        }
        if (!R_HUB.equals(route) && !R_INTRO.equals(route)) {
            route = R_HUB;
            rebuildRoute(st, true);
            hWake();
            return true;
        }
        completeIntroFlag();
        return false;
    }

    void handleKey(int keyCode, android.view.KeyEvent ev, SettingsState st, SettingsState.Host h) {
        boolean repeat = ev != null && ev.getRepeatCount() > 0;
        long now = System.currentTimeMillis();
        if (keyCode == android.view.KeyEvent.KEYCODE_BACK) {
            if (back(st)) h.clickSound();
            else { onClosed(); st.page = st.diagReturnPage; h.clickSound(); }
            return;
        }
        int n = rows.size();
        if (n == 0) return;
        if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP || keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
            if (throttleRepeat(repeat, now, st)) return;
            int d = keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1;
            int next = Math.max(0, Math.min(n - 1, st.itemIdx + d));
            if (next != st.itemIdx) { st.itemIdx = next; st.adjustDiagScroll(); h.clickSound(); }
            return;
        }
        if (isOk(keyCode)) {
            if (repeat) return;
            activateIndex(st.itemIdx, st, h);
        }
    }

    private long lastRepeatAt;
    private boolean throttleRepeat(boolean repeat, long now, SettingsState st) {
        if (!repeat) return false;
        if (now - lastRepeatAt < 110L) return true;
        lastRepeatAt = now;
        return false;
    }

    private static boolean isOk(int keyCode) {
        return keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER || keyCode == android.view.KeyEvent.KEYCODE_ENTER;
    }

    /** 点选/激活某一行（OK 或触屏点按共用）。 */
    void activateIndex(int idx, SettingsState st, SettingsState.Host h) {
        if (idx < 0 || idx >= rows.size()) return;
        Row r = rows.get(idx);
        if (!r.clickable || r.action == null) return;
        r.action.run();
    }

    private void hWake() { try { wake.run(); } catch (Throwable ignored) {} }

    private String s(int res) { return activity.getString(res); }
    private String s(int res, Object... args) { return activity.getString(res, args); }

    private Row row(String title, String sub, String value, int colorTag, int glyph, boolean clickable, Runnable action) {
        Row r = new Row();
        r.title = title == null ? "" : title;
        r.sub = sub == null ? "" : sub;
        r.value = value == null ? "" : value;
        r.colorTag = colorTag; r.glyph = glyph; r.clickable = clickable;
        r.chevron = clickable; r.action = action;
        return r;
    }

    private void add(String title, String sub, String value, int colorTag, int glyph, boolean clickable, Runnable action) {
        rows.add(row(title, sub, value, colorTag, glyph, clickable, action));
    }

    private void addBound(String title, String sub, ValBind bind, int colorTag, int glyph, Runnable action) {
        Row r = row(title, sub, "—", colorTag, glyph, action != null, action);
        r.bind = bind;
        if (lastStatus != null) r.value = bind.get(lastStatus);
        rows.add(r);
    }

    private void addToggle(String title, String sub, ToggleBind get, ValBind label, int colorTag, int glyph, Runnable toggleAction) {
        Row r = row(title, sub, label.get(lastStatus), colorTag, glyph, true, toggleAction);
        r.isBool = true;
        r.chevron = false;
        r.boolOn = lastStatus != null ? get.get(lastStatus) : Boolean.FALSE;
        r.toggle = get;
        r.action = toggleAction;
        rows.add(r);
    }

    private void rebuildRoute(SettingsState st, boolean restoreIdx) {
        int wantIdx = restoreIdx && memIdx.containsKey(route) ? memIdx.get(route) : 0;
        String keepRoute = route;
        rows.clear();
        footnote = "";
        hintLeft = "上下键 选择项目   OK 键 确认/进入   返回键 回上级";
        switch (keepRoute) {
            case R_QUICK: buildQuickRoot(); break;
            case R_QUICK_REC: buildQuickRecords(); break;
            case R_PATHS: buildPathsRoot(); break;
            case R_PATHS_CAPS: buildPathsCaps(); break;
            case R_HEALTH: buildHealthRoot(); break;
            case R_HEALTH_NET: buildHealthNet(); break;
            case R_HEALTH_THERM: buildHealthTherm(); break;
            case R_HEALTH_AFR: buildHealthAfr(); break;
            case R_CRASH: buildCrashRoot(); break;
            case R_CRASH_LIST: buildCrashList(); break;
            case R_APPS: buildAppsRoot(); break;
            case R_APPS_PROFILES: buildAppsProfiles(); break;
            case R_APPS_STORAGE: buildAppsStorage(); break;
            case R_DEBLOAT: buildDebloatRoot(); break;
            case R_DEBLOAT_LIST: buildDebloatList(); break;
            case R_INTRO: buildIntro(); break;
            default: buildHub(); break;
        }
        st.itemIdx = wantIdx;
        st.adjustDiagScroll();
        updateRightLabel(st);
        applyStatusToRows();
        hWake();
        loadRouteData();
    }

    private void updateRightLabel(SettingsState st) {
        int n = rows.size();
        rightLabel = "第 " + (st.itemIdx + 1) + " / " + Math.max(1, n) + " 项";
    }

    /** 数据刷新时只更新行动态文本/开关态，不重建行、不动 itemIdx/itemScroll（零布局跳动）。 */
    private void applyStatusToRows() {
        for (Row r : rows) {
            if (r.bind != null && lastStatus != null) { try { r.value = r.bind.get(lastStatus); } catch (Throwable ignored) {} }
            if (r.toggle != null && lastStatus != null) {
                try { r.boolOn = r.toggle.get(lastStatus); } catch (Throwable ignored) {}
            }
        }
    }

    // ---------------- Page builders（行数据 + 动作，外观由 SettingsRenderer 统一画成设置中心样式） ----------------

    private void buildHub() {
        titleRes = R.string.diag_hub_title;
        heroTitle = s(R.string.diag_hub_title); heroDesc = s(R.string.diag_hub_sub);
        heroColorTag = C_ACCENT; heroGlyph = Icons.GAUGE;
        hintLeft = "上下键 选择分类   OK 键 进入   返回键 回主界面";
        add(s(R.string.diag_hub_row_quick), s(R.string.diag_hub_row_quick_sub), s(R.string.diag_hub_count_7), C_GREEN, Icons.CLEAN, true, () -> nav(R_QUICK));
        addBound(s(R.string.diag_hub_row_paths), s(R.string.diag_hub_row_paths_sub),
                st -> s(R.string.diag_hub_val_paths, levelShort(st.optString("level")), onOff(st.optBoolean("readOnly"))), C_ACCENT, Icons.SHIELD, () -> nav(R_PATHS));
        add(s(R.string.diag_hub_row_health), s(R.string.diag_hub_row_health_sub), s(R.string.diag_hub_count_3), C_ORANGE, Icons.GAUGE, true, () -> nav(R_HEALTH));
        add(s(R.string.diag_hub_row_crash), s(R.string.diag_hub_row_crash_sub),
                CrashJournal.hasUnseen(activity) ? s(R.string.diag_hub_badge_unread) : s(R.string.diag_hub_count_records), C_PURPLE, Icons.DOC, true, () -> nav(R_CRASH));
        add(s(R.string.diag_hub_row_profile), s(R.string.diag_hub_row_profile_sub), s(R.string.diag_hub_count_2), C_INDIGO, Icons.SLIDERS, true, () -> nav(R_APPS));
        add(s(R.string.diag_hub_row_debloat), s(R.string.diag_hub_row_debloat_sub), s(R.string.diag_hub_row_scan_short), C_TEAL, Icons.SHIELD, true, () -> nav(R_DEBLOAT));
        footnote = s(R.string.diag_hub_footnote);
    }

    private void buildQuickRoot() {
        titleRes = R.string.diag_l2_quick_title;
        heroTitle = s(R.string.diag_l2_quick_title); heroDesc = s(R.string.diag_l2_quick_sub);
        heroColorTag = C_GREEN; heroGlyph = Icons.CLEAN;
        add(s(R.string.diag_q_checkup), s(R.string.diag_q_checkup_sub), s(R.string.diag_row_run), C_ACCENT, Icons.GAUGE, true,
                () -> runRemote("panel_do_checkup", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(); }));
        add(s(R.string.diag_q_clean_a), s(R.string.diag_q_clean_a_sub), s(R.string.diag_row_run), C_GREEN, Icons.CLEAN, true,
                () -> confirm(s(R.string.diag_clean_a), s(R.string.diag_clean_a_confirm_msg), s(R.string.diag_confirm),
                        () -> runRemote("panel_clean_a", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(); })));
        add(s(R.string.diag_q_clean_ab), s(R.string.diag_q_clean_ab_sub), s(R.string.diag_row_recommended), C_ORANGE, Icons.CLEAN, true,
                () -> confirm(s(R.string.diag_clean_ab), s(R.string.diag_clean_ab_confirm_msg), s(R.string.diag_confirm),
                        () -> runRemote("panel_clean_ab", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(); })));
        add(s(R.string.diag_q_selftest), s(R.string.diag_q_selftest_sub), s(R.string.diag_row_run), C_TEAL, Icons.BOLT, true,
                () -> runRemote("panel_do_selftest", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(); }));
        add(s(R.string.diag_q_records), s(R.string.diag_q_records_sub), s(R.string.diag_row_view), C_INDIGO, Icons.CLOCK, true, () -> nav(R_QUICK_REC));
        add(s(R.string.diag_q_export), s(R.string.diag_q_export_sub), s(R.string.diag_row_export), C_PURPLE, Icons.DOC, true, this::export);
        add(s(R.string.diag_q_emergency), s(R.string.diag_q_emergency_sub), s(R.string.diag_row_confirm), C_RED, Icons.SHIELD, true, this::confirmEmergency);
        footnote = s(R.string.diag_honesty_explain_short);
    }

    private void buildQuickRecords() {
        titleRes = R.string.diag_records_title;
        heroTitle = s(R.string.diag_records_title); heroDesc = s(R.string.diag_records_sub);
        heroColorTag = C_INDIGO; heroGlyph = Icons.CLOCK;
        addBound(s(R.string.diag_rec_before), s(R.string.diag_rec_compare_title), st -> {
            JSONObject lc = st.optJSONObject("lastClean");
            return fmtAvailKb(lc == null ? 0 : lc.optLong("beforeAvailKb"));
        }, C_ACCENT, Icons.CHIP, null);
        addBound(s(R.string.diag_rec_after), s(R.string.diag_rec_compare_title), st -> {
            JSONObject lc = st.optJSONObject("lastClean");
            return fmtAvailKb(lc == null ? 0 : lc.optLong("afterAvailKb"));
        }, C_GREEN, Icons.CHIP, null);
        addBound(s(R.string.diag_rec_delta), s(R.string.diag_rec_delta_sub), st -> {
            JSONObject lc = st.optJSONObject("lastClean");
            if (lc == null) return "—";
            int d = lc.optInt("availDeltaMiB");
            return (d >= 0 ? "+" : "") + d + " MB";
        }, C_ACCENT, Icons.GAUGE, null);
        addBound(s(R.string.diag_rec_pss), s(R.string.diag_rec_pss_sub), st -> {
            JSONObject lc = st.optJSONObject("lastClean");
            return lc == null ? "—" : lc.optInt("freedPssMiB") + " MB";
        }, C_ORANGE, Icons.CLEAN, null);
        addBound(s(R.string.diag_rec_pkgs), "", st -> {
            JSONObject lc = st.optJSONObject("lastClean");
            return lc == null ? "—" : s(R.string.diag_rec_free_fmt, lc.optInt("cleanedPackages"));
        }, C_TEAL, Icons.DOC, null);
        addBound(s(R.string.diag_rec_24h), "", st -> {
            JSONObject t = st.optJSONObject("trend24h");
            return t == null ? "—" : s(R.string.diag_rec_sum_fmt, t.optInt("runs"), t.optInt("avgFreedPssMiB"));
        }, C_INDIGO, Icons.CLOCK, null);
        addBound(s(R.string.diag_rec_7d), "", st -> {
            JSONObject t = st.optJSONObject("trend7d");
            return t == null ? "—" : s(R.string.diag_rec_sum_fmt, t.optInt("runs"), t.optInt("avgFreedPssMiB"));
        }, C_INDIGO, Icons.CLOCK, null);
        footnote = s(R.string.diag_honesty_explain_short);
        hintLeft = s(R.string.diag_hint_nav_back_only);
    }

    private void buildPathsRoot() {
        titleRes = R.string.diag_hub_row_paths;
        heroTitle = s(R.string.diag_hub_row_paths); heroDesc = s(R.string.diag_l2_paths_sub);
        heroColorTag = C_ACCENT; heroGlyph = Icons.SHIELD;
        addToggle(s(R.string.diag_p_root), s(R.string.diag_p_root_sub),
                st -> st.optBoolean("rootEnabled"), st -> onOff(st.optBoolean("rootEnabled")), C_ACCENT, Icons.LOCK, this::toggleRootMaster);
        addToggle(s(R.string.diag_p_fallback), s(R.string.diag_p_fallback_sub),
                st -> st.optBoolean("rootFallback"), st -> onOff(st.optBoolean("rootFallback")), C_TEAL, Icons.SHIELD, this::toggleRootFallback);
        addToggle(s(R.string.diag_p_readonly), s(R.string.diag_p_readonly_sub),
                st -> st.optBoolean("readOnly"), st -> onOff(st.optBoolean("readOnly")), C_ORANGE, Icons.LOCK, this::toggleReadOnly);
        addBound(s(R.string.diag_p_caps), s(R.string.diag_p_caps_sub), st -> levelShort(st.optString("level")), C_INDIGO, Icons.GAUGE, () -> nav(R_PATHS_CAPS));
        add(s(R.string.diag_p_exit_ro), s(R.string.diag_p_exit_ro_sub), s(R.string.diag_row_run), C_GREEN, Icons.REFRESH, true, this::confirmExitReadOnly);
        add(s(R.string.diag_p_clear_fb), s(R.string.diag_p_clear_fb_sub), s(R.string.diag_row_run), C_GREEN, Icons.REFRESH, true,
                () -> runRemote("panel_clear_fallback", "status.json", obj -> { showActionToast(obj); requestStatusRefresh(); }));
        footnote = s(R.string.diag_adb_level_fmt, lastStatus != null ? lastStatus.optString("level", "L1") : "L1",
                yesNo(lastStatus != null && lastStatus.optBoolean("readOnly")), yesNo(lastStatus != null && lastStatus.optBoolean("rootEnabled")));
    }

    private void buildPathsCaps() {
        titleRes = R.string.diag_caps_title;
        heroTitle = s(R.string.diag_caps_title); heroDesc = s(R.string.diag_caps_sub);
        heroColorTag = C_INDIGO; heroGlyph = Icons.GAUGE;
        addBound(s(R.string.diag_caps_level), s(R.string.diag_caps_level), st -> levelShort(st.optString("level")) + " (" + st.optString("level") + ")", C_ACCENT, Icons.SHIELD, null);
        addBound(s(R.string.diag_caps_transport), "", st -> st.optString("transport"), C_ACCENT, Icons.BOLT, null);
        addBound(s(R.string.diag_caps_am), "", st -> yesMark(st.optBoolean("am")), C_GREEN, Icons.PLAY, null);
        addBound(s(R.string.diag_caps_pm), "", st -> yesMark(st.optBoolean("pm")), C_GREEN, Icons.PLAY, null);
        addBound(s(R.string.diag_caps_dumpsys), "", st -> yesMark(st.optBoolean("dumpsys")), C_GREEN, Icons.PLAY, null);
        addBound(s(R.string.diag_caps_ping), "", st -> yesMark(st.optBoolean("ping")), C_GREEN, Icons.PLAY, null);
        addBound(s(R.string.diag_caps_logcat), "", st -> yesMark(st.optBoolean("logcat")), C_GREEN, Icons.PLAY, null);
        addBound(s(R.string.diag_caps_settings), "", st -> yesMark(st.optBoolean("settings")), C_GREEN, Icons.PLAY, null);
        addBound(s(R.string.diag_caps_du), "", st -> yesMark(st.optBoolean("du")), C_GREEN, Icons.PLAY, null);
        addBound(s(R.string.diag_caps_root), "", st -> onOff(st.optBoolean("rootEnabled")) + " / " + onOff(st.optBoolean("rootGranted")), C_ORANGE, Icons.LOCK, null);
        addBound(s(R.string.diag_p_readonly), "", st -> onOff(st.optBoolean("readOnly")), C_ORANGE, Icons.LOCK, null);
        addBound(s(R.string.diag_caps_auto), "", st -> onOff(st.optBoolean("autoClean")), C_GREEN, Icons.CLEAN, null);
        addBound(s(R.string.diag_caps_alive), "", st -> { long a = st.optLong("heartbeatAgeSec", -1); return a < 0 ? "—" : s(R.string.diag_caps_ago_fmt, a); }, C_TEAL, Icons.CLOCK, null);
        addBound(s(R.string.diag_caps_watch), "", st -> onOff(st.optBoolean("watchdogAuto")) + " · " + st.optInt("watchdogRestarts1h") + " 次/时", C_TEAL, Icons.REFRESH, null);
        addBound(s(R.string.diag_caps_circuit), "", st -> st.optInt("circuitOpen") + " 个", C_MUTED, Icons.SHIELD, null);
        addBound(s(R.string.diag_caps_snap), "", st -> st.optInt("restorableCount") + " 项", C_INDIGO, Icons.DOC, null);
        footnote = s(R.string.diag_caps_footnote);
        hintLeft = s(R.string.diag_hint_nav_back_only);
    }

    private void buildHealthRoot() {
        titleRes = R.string.diag_l2_health_title;
        heroTitle = s(R.string.diag_l2_health_title); heroDesc = s(R.string.diag_l2_health_sub);
        heroColorTag = C_ORANGE; heroGlyph = Icons.GAUGE;
        add(s(R.string.diag_h_net_title), s(R.string.diag_h_net_sub), s(R.string.diag_row_view), C_ACCENT, Icons.GAUGE, true, () -> nav(R_HEALTH_NET));
        add(s(R.string.diag_h_therm_title), s(R.string.diag_h_therm_sub), s(R.string.diag_row_view), C_ORANGE, Icons.BOLT, true, () -> nav(R_HEALTH_THERM));
        add(s(R.string.diag_h_afr_title), s(R.string.diag_h_afr_sub), s(R.string.diag_row_view), C_INDIGO, Icons.SPEED, true, () -> nav(R_HEALTH_AFR));
        footnote = s(R.string.diag_l2_health_sub);
    }

    private void buildHealthNet() {
        titleRes = R.string.diag_h_net_title;
        heroTitle = s(R.string.diag_h_net_title); heroDesc = s(R.string.diag_h_net_sub);
        heroColorTag = C_ACCENT; heroGlyph = Icons.GAUGE;
        add(s(R.string.diag_h_gateway), s(R.string.diag_h_net_sub), netVal("gw"), C_ACCENT, Icons.GAUGE, false, null);
        add(s(R.string.diag_h_dns), "", netVal("dns"), C_ACCENT, Icons.GAUGE, false, null);
        add(s(R.string.diag_h_jitter), "", netVal("jit"), C_TEAL, Icons.SPEED, false, null);
        add(s(R.string.diag_h_loss), "", netVal("loss"), C_ORANGE, Icons.GAUGE, false, null);
        add(s(R.string.diag_h_resolve), "", netVal("res"), C_TEAL, Icons.CLOCK, false, null);
        add(s(R.string.diag_h_verdict), "", netVal("ver"), C_GREEN, Icons.DOC, false, null);
        add(s(R.string.diag_h_private_dns), "", netVal("pdns"), C_MUTED, Icons.LOCK, false, null);
        add(s(R.string.diag_h_net_probe), s(R.string.diag_h_net_probe_sub), s(R.string.diag_row_run), C_ACCENT, Icons.REFRESH, true,
                () -> runRemoteSilent("panel_network", "network.json", obj -> { netCache = obj; rebuildDynamicIf(R_HEALTH_NET); }));
        add(s(R.string.diag_h_dns_set), s(R.string.diag_h_dns_set_sub), s(R.string.diag_row_edit), C_INDIGO, Icons.LOCK, true, this::showDnsEditor);
        footnote = s(R.string.diag_caps_footnote);
    }

    private String netVal(String which) {
        JSONObject obj = netCache;
        if (obj == null) return "—";
        JSONObject sm = obj.optJSONObject("summary");
        if ("pdns".equals(which)) {
            String pd = obj.isNull("privateDns") ? "" : obj.optString("privateDns", "").trim();
            return pd.isEmpty() || "null".equalsIgnoreCase(pd) ? s(R.string.diag_h_none) : pd;
        }
        if ("ver".equals(which)) {
            if (sm == null) {
                String note = obj.isNull("note") ? "" : obj.optString("note", "").trim();
                return note.isEmpty() || "null".equalsIgnoreCase(note) ? s(R.string.diag_unavailable) : note;
            }
            String verdictCode = sm.optString("verdict");
            String vText = "4K_READY".equals(verdictCode) ? s(R.string.diag_net_verdict_4k)
                    : "HD_1080".equals(verdictCode) ? s(R.string.diag_net_verdict_hd)
                    : "OFFLINE".equals(verdictCode) ? s(R.string.diag_net_verdict_offline) : s(R.string.diag_net_verdict_bad);
            return s(R.string.diag_verdict_fmt, vText, verdictCode);
        }
        if (sm == null) return "—";
        double gw = num(sm, "gatewayMs"), dns = num(sm, "dnsMs"), jit = num(sm, "jitterMs"), loss = num(sm, "lossPct"), res = num(sm, "dnsResolveMs");
        if ("gw".equals(which)) return s(R.string.diag_unit_ms, fmtNum(gw, 1));
        if ("dns".equals(which)) return s(R.string.diag_unit_ms, fmtNum(dns, 1));
        if ("jit".equals(which)) return s(R.string.diag_unit_ms, fmtNum(jit, 1));
        if ("loss".equals(which)) return s(R.string.diag_unit_pct, fmtNum(loss, 0));
        if ("res".equals(which)) return s(R.string.diag_unit_ms, fmtNum(res, 0));
        return "—";
    }

    private void buildHealthTherm() {
        titleRes = R.string.diag_h_therm_title;
        heroTitle = s(R.string.diag_h_therm_title); heroDesc = s(R.string.diag_h_therm_sub);
        heroColorTag = C_ORANGE; heroGlyph = Icons.BOLT;
        addBound(s(R.string.diag_h_cpu_temp), s(R.string.diag_h_therm_note), st -> { int c = st.optInt("cpuC10", 0); return c > 0 ? String.format(Locale.US, "%.1f °C", c / 10f) : "—"; }, C_ORANGE, Icons.CHIP, null);
        addBound(s(R.string.diag_h_gpu_temp), "", st -> { int c = st.optInt("gpuC10", 0); return c > 0 ? String.format(Locale.US, "%.1f °C", c / 10f) : "—"; }, C_ORANGE, Icons.CHIP, null);
        addBound(s(R.string.diag_h_pressure), "", st -> {
            int[] lv = {R.string.diag_thermal_normal, R.string.diag_thermal_light, R.string.diag_thermal_moderate,
                    R.string.diag_thermal_severe, R.string.diag_thermal_critical, R.string.diag_thermal_emergency, R.string.diag_thermal_shutdown};
            int t = st.optInt("thermalStatus", 0);
            return s(t >= 0 && t < lv.length ? lv[t] : R.string.diag_thermal_unknown);
        }, C_GREEN, Icons.SHIELD, null);
        addBound(s(R.string.diag_h_patrol), "", st -> { int p = st.optInt("patrolSec", 0); return p > 0 ? s(R.string.diag_h_patrol_fmt, p) : "—"; }, C_ACCENT, Icons.CLOCK, null);
        add(s(R.string.diag_h_therm_probe), s(R.string.diag_h_therm_probe_sub), s(R.string.diag_row_run), C_ACCENT, Icons.REFRESH, true,
                () -> runRemote("panel_thermal", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(); }));
        footnote = s(R.string.diag_h_therm_note);
    }

    private void buildHealthAfr() {
        titleRes = R.string.diag_h_afr_title;
        heroTitle = s(R.string.diag_h_afr_title); heroDesc = s(R.string.diag_h_afr_sub);
        heroColorTag = C_INDIGO; heroGlyph = Icons.SPEED;
        add(s(R.string.diag_h_screen_fps), s(R.string.diag_h_afr_note), afrCache != null ? s(R.string.diag_unit_hz, fmtNum(num(afrCache, "screenFps"), 2)) : "—", C_INDIGO, Icons.SPEED, false, null);
        add(s(R.string.diag_h_content_fps), "", afrCache != null ? s(R.string.diag_unit_fps, fmtNum(num(afrCache, "contentFps"), 2)) : "—", C_ACCENT, Icons.SPEED, false, null);
        add(s(R.string.diag_h_afr_mode), "", afrCache != null ? afrCache.optString("afrMode", "—") : "—", C_TEAL, Icons.SLIDERS, false, null);
        add(s(R.string.diag_h_verdict), "", afrCache != null ? afrCache.optString("verdict", "—") : "—", C_GREEN, Icons.DOC, false, null);
        add(s(R.string.diag_h_afr_auto), s(R.string.diag_h_afr_auto_sub), s(R.string.diag_row_run), C_ACCENT, Icons.REFRESH, true,
                () -> runRemoteSilent("panel_afr", "afr.json", obj -> { afrCache = obj; rebuildDynamicIf(R_HEALTH_AFR); }));
        add(s(R.string.diag_h_afr_set), s(R.string.diag_h_afr_set_sub), s(R.string.diag_row_edit), C_INDIGO, Icons.SLIDERS, true, this::showAfrChooser);
        footnote = s(R.string.diag_h_afr_note);
    }

    private void rebuildDynamicIf(String r) {
        if (!active || activity == null || !r.equals(route) || currentSt == null) return;
        SettingsState st = currentSt;
        int keepIdx = st.itemIdx, keepScroll = st.itemScroll;
        // 仅按当前 route 重新构行（先清空旧行，且只读内存缓存不发网络请求）
        rows.clear();
        switch (r) {
            case R_QUICK: buildQuickRoot(); break;
            case R_HUB: buildHub(); break;
            case R_PATHS: buildPathsRoot(); break;
            case R_PATHS_CAPS: buildPathsCaps(); break;
            case R_HEALTH: buildHealthRoot(); break;
            case R_QUICK_REC: buildQuickRecords(); break;
            case R_HEALTH_NET: buildHealthNet(); break;
            case R_HEALTH_THERM: buildHealthTherm(); break;
            case R_HEALTH_AFR: buildHealthAfr(); break;
            case R_CRASH: buildCrashRoot(); break;
            case R_CRASH_LIST: buildCrashList(); break;
            case R_APPS: buildAppsRoot(); break;
            case R_APPS_PROFILES: buildAppsProfiles(); break;
            case R_APPS_STORAGE: buildAppsStorage(); break;
            case R_DEBLOAT: buildDebloatRoot(); break;
            case R_DEBLOAT_LIST: buildDebloatList(); break;
            case R_INTRO: buildIntro(); break;
            default: break;
        }
        applyStatusToRows();
        st.itemIdx = Math.max(0, Math.min(rows.size() - 1, keepIdx));
        st.itemScroll = keepScroll;
        st.adjustDiagScroll();
        updateRightLabel(st);
        hWake();
    }

    private SettingsState currentSt;

    void bindState(SettingsState st) { this.currentSt = st; }

    void rebuildCurrentIf(String r) { rebuildDynamicIf(r); }

    private void buildCrashRoot() {
        titleRes = R.string.diag_l2_crashes_title;
        heroTitle = s(R.string.diag_l2_crashes_title); heroDesc = s(R.string.diag_l2_crashes_sub);
        heroColorTag = C_PURPLE; heroGlyph = Icons.DOC;
        String cnt = crashCount >= 0 ? s(R.string.diag_c_records_count_fmt, crashCount) : "—";
        add(s(R.string.diag_c_list), s(R.string.diag_c_list_sub), cnt, C_PURPLE, Icons.DOC, true, () -> nav(R_CRASH_LIST));
        add(s(R.string.diag_q_export), s(R.string.diag_c_export_sub), s(R.string.diag_row_export), C_ACCENT, Icons.DOC, true, this::export);
        add(s(R.string.diag_c_clear), s(R.string.diag_c_clear_sub), s(R.string.diag_row_confirm), C_RED, Icons.CLEAN, true,
                () -> confirm(s(R.string.diag_clear), s(R.string.diag_clear_confirm), s(R.string.diag_confirm),
                        () -> worker.execute(() -> {
                            boolean cleared = CrashJournal.clear(activity.getApplicationContext());
                            crashCount = 0;
                            crashFiles = new ArrayList<>();
                            main.post(() -> {
                                toast((cleared ? "✓ " : "✗ ") + s(cleared ? R.string.diag_clear_done : R.string.diag_action_error));
                                if (R_CRASH.equals(route)) rebuildDynamicIf(R_CRASH);
                            });
                        })));
    }

    private void buildCrashList() {
        titleRes = R.string.diag_c_list_title;
        heroTitle = s(R.string.diag_c_list_title); heroDesc = s(R.string.diag_c_list_sub);
        heroColorTag = C_PURPLE; heroGlyph = Icons.DOC;
        footnote = s(R.string.diag_c_list_sub);
        fillCrashListRows();
    }

    private void fillCrashListRows() {
        rows.clear();
        List<File> files = crashFiles;
        if (files == null) {
            add(s(R.string.diag_c_list), s(R.string.diag_c_list_sub), "…", C_MUTED, Icons.DOC, false, null);
            return;
        }
        if (files.isEmpty()) {
            add(s(R.string.diag_c_empty), s(R.string.diag_c_empty_sub), "", C_GREEN, Icons.DOC, false, null);
            footnote = s(R.string.diag_c_empty_sub);
        } else {
            for (int i = files.size() - 1; i >= 0; i--) {
                final File f = files.get(i);
                String when = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(new Date(recordTime(f)));
                add(s(R.string.diag_c_record_fmt, when), f.getName(), s(R.string.diag_row_view), C_PURPLE, Icons.DOC, true, () -> showRecord(f));
            }
        }
    }

    /** 进入某 route 时触发一次后台数据拉取（纯行构建函数内绝不发网络请求，避免回调→重建→再请求的循环）。 */
    private void loadRouteData() {
        switch (route) {
            case R_HUB:
            case R_QUICK:
            case R_PATHS:
            case R_PATHS_CAPS:
            case R_HEALTH:
            case R_QUICK_REC:
            case R_HEALTH_THERM:
            case R_APPS:
                requestStatusRefresh();
                break;
            case R_HEALTH_NET:
                runRemoteSilent("panel_network", "network.json", obj -> { netCache = obj; rebuildDynamicIf(R_HEALTH_NET); });
                break;
            case R_HEALTH_AFR:
                runRemoteSilent("panel_afr", "afr.json", obj -> { afrCache = obj; rebuildDynamicIf(R_HEALTH_AFR); });
                break;
            case R_CRASH:
                worker.execute(() -> {
                    List<File> files = CrashJournal.records(activity.getApplicationContext());
                    crashCount = files.size();
                    main.post(() -> rebuildDynamicIf(R_CRASH));
                });
                break;
            case R_CRASH_LIST:
                worker.execute(() -> {
                    List<File> files = CrashJournal.records(activity.getApplicationContext());
                    if (!files.isEmpty()) CrashJournal.markSeen(activity.getApplicationContext(), files.get(files.size() - 1).getName());
                    crashFiles = files;
                    crashCount = files.size();
                    main.post(() -> rebuildDynamicIf(R_CRASH_LIST));
                });
                break;
            case R_APPS_PROFILES:
                if (FeatureFlags.get(activity, FeatureFlags.APP_PROFILES)) {
                    runRemoteSilent("panel_profiles", "profiles.json", obj -> { profilesCache = obj; rebuildDynamicIf(R_APPS_PROFILES); });
                }
                break;
            case R_APPS_STORAGE:
                runRemoteSilent("panel_storage", "storage.json", obj -> { storageCache = obj; rebuildDynamicIf(R_APPS_STORAGE); });
                break;
            case R_DEBLOAT_LIST:
                runRemoteSilent("panel_debloat_scan", "debloat.json", obj -> { debloatCache = obj; rebuildDynamicIf(R_DEBLOAT_LIST); });
                break;
            default: break;
        }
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
                    TextView body = new TextView(activity);
                    body.setText(text);
                    body.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f);
                    body.setTypeface(Typeface.MONOSPACE);
                    body.setTextIsSelectable(true);
                    body.setPadding(24, 20, 24, 20);
                    ScrollView scroller = new ScrollView(activity);
                    scroller.addView(body);
                    IosDialog.show(activity, s(R.string.diag_l2_crashes_title), null, scroller,
                            s(R.string.diag_copy_id), s(R.string.diag_close),
                            () -> {
                                String name = file.getName();
                                if (name.length() > 24) {
                                    ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                                    if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("TVGuard event", name.substring(20, name.length() - 4)));
                                    toast("✓ " + s(R.string.diag_copied_id));
                                }
                            }, null);
                });
            } catch (Exception ignored) {
                main.post(() -> toast("✗ " + s(R.string.diag_action_error)));
            }
        });
    }

    private void buildAppsRoot() {
        titleRes = R.string.diag_hub_group_apps;
        heroTitle = s(R.string.diag_hub_group_apps); heroDesc = s(R.string.diag_l2_profile_sub);
        heroColorTag = C_INDIGO; heroGlyph = Icons.SLIDERS;
        add(s(R.string.diag_a_profiles), s(R.string.diag_a_profiles_sub), s(R.string.diag_row_scan), C_INDIGO, Icons.SLIDERS, true, () -> nav(R_APPS_PROFILES));
        add(s(R.string.diag_a_storage), s(R.string.diag_a_storage_sub), s(R.string.diag_row_scan), C_TEAL, Icons.CHIP, true, () -> nav(R_APPS_STORAGE));
        footnote = s(R.string.diag_l2_profile_sub);
    }

    private void buildAppsProfiles() {
        titleRes = R.string.diag_a_profiles;
        heroTitle = s(R.string.diag_a_profiles); heroDesc = s(R.string.diag_a_profiles_sub);
        heroColorTag = C_INDIGO; heroGlyph = Icons.SLIDERS;
        if (!FeatureFlags.get(activity, FeatureFlags.APP_PROFILES)) {
            add(s(R.string.diag_a_enable), s(R.string.diag_a_enable_sub), s(R.string.diag_row_scan), C_ACCENT, Icons.SLIDERS, true,
                    () -> confirm(s(R.string.diag_a_enable), s(R.string.diag_ff_high_risk_confirm, s(R.string.diag_a_enable)), s(R.string.diag_on), () -> {
                        FeatureFlags.set(activity, FeatureFlags.APP_PROFILES, true);
                        activity.sendCommandFromPanel("sync_backend");
                        rebuildDynamicIf(R_APPS_PROFILES);
                    }));
            return;
        }
        if (profilesCache != null) { fillProfilesRows(profilesCache); footnote = s(R.string.diag_a_profiles_sub); }
        else add(s(R.string.diag_a_profiles), s(R.string.diag_a_profiles_sub), "…", C_MUTED, Icons.SLIDERS, false, null);
    }

    private void fillProfilesRows(JSONObject obj) {
        rows.clear();
        JSONArray arr = obj.optJSONArray("items");
        int n = arr == null ? 0 : arr.length();
        if (n == 0) {
            add(s(R.string.diag_empty_profiles), "", "", C_MUTED, Icons.DOC, false, null);
            return;
        }
        for (int i = 0; i < n; i++) {
            JSONObject p = arr.optJSONObject(i);
            if (p == null) continue;
            final String pkg = p.optString("pkg");
            JSONArray tags = p.optJSONArray("tags");
            StringBuilder tb = new StringBuilder();
            if (tags != null) for (int k = 0; k < tags.length(); k++) { if (tb.length() > 0) tb.append(','); tb.append(tags.optString(k)); }
            String sub = s(R.string.diag_a_profile_row_fmt, tb.toString(), p.optString("action"), p.optInt("procs"), p.optInt("fgSvc"), p.optInt("cacheMiB"));
            add(p.optString("label"), sub, s(R.string.diag_a_bg_limit), C_INDIGO, Icons.SLIDERS, true, () -> {
                if (!FeatureFlags.get(activity, FeatureFlags.BG_LIMIT_ADVICE)) { toast(s(R.string.diag_quick_flags_off)); return; }
                confirm(s(R.string.diag_a_bg_limit), s(R.string.diag_bg_limit_confirm, pkg), s(R.string.diag_confirm), () -> {
                    runRemote("panel_bg_limit:" + pkg, "action.json", o -> { showActionDialog(o); profilesCache = null; rebuildDynamicIf(R_APPS_PROFILES); });
                });
            });
        }
    }

    private void buildAppsStorage() {
        titleRes = R.string.diag_a_storage;
        heroTitle = s(R.string.diag_a_storage); heroDesc = s(R.string.diag_a_storage_sub);
        heroColorTag = C_TEAL; heroGlyph = Icons.CHIP;
        if (storageCache != null) { fillStorageRows(storageCache); footnote = s(R.string.diag_a_storage_sub); }
        else add(s(R.string.diag_a_storage), s(R.string.diag_a_storage_sub), "…", C_MUTED, Icons.CHIP, false, null);
    }

    private void fillStorageRows(JSONObject obj) {
        rows.clear();
        add(s(R.string.diag_a_storage_total), s(R.string.diag_a_storage_sub), obj.optLong("totalMiB") + " MB", C_ACCENT, Icons.CHIP, false, null);
        add(s(R.string.diag_a_storage_free), "", obj.optLong("freeMiB") + " MB", C_GREEN, Icons.CHIP, false, null);
        add(s(R.string.diag_a_storage_cache), "", obj.optLong("cacheSumMiB") + " MB", C_ORANGE, Icons.CLEAN, false, null);
        add(s(R.string.diag_a_storage_residue), "", s(R.string.diag_a_storage_residue_fmt, obj.optInt("residueCount")), C_MUTED, Icons.DOC, false, null);
        JSONArray arr = obj.optJSONArray("items");
        int n = arr == null ? 0 : arr.length();
        for (int i = 0; i < n; i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it == null) continue;
            String sub = s(R.string.diag_a_storage_row_sub, it.optLong("cacheMiB"), it.optLong("dataMiB"), it.optLong("apkMiB"));
            add(it.optString("label"), sub, "", C_TEAL, Icons.DOC, false, null);
        }
    }

    private void buildDebloatRoot() {
        titleRes = R.string.diag_l2_debloat_title;
        heroTitle = s(R.string.diag_l2_debloat_title); heroDesc = s(R.string.diag_l2_debloat_sub);
        heroColorTag = C_TEAL; heroGlyph = Icons.SHIELD;
        add(s(R.string.diag_d_scan), s(R.string.diag_d_scan_sub), s(R.string.diag_row_view), C_TEAL, Icons.SHIELD, true, () -> nav(R_DEBLOAT_LIST));
        add(s(R.string.diag_d_gate), s(R.string.diag_d_gate_sub), s(R.string.diag_row_run), C_ACCENT, Icons.GAUGE, true,
                () -> runRemote("panel_debloat_gates", "gates.json", this::showGateResults));
        add(s(R.string.diag_d_deny), s(R.string.diag_d_deny_sub), s(R.string.diag_row_edit), C_INDIGO, Icons.DOC, true, this::showDenyEditor);
        add(s(R.string.diag_d_restore_all), s(R.string.diag_d_restore_all_sub), s(R.string.diag_row_restore), C_GREEN, Icons.REFRESH, true,
                () -> confirm(s(R.string.diag_debloat_restore_all), s(R.string.diag_restore_all_confirm_msg), s(R.string.diag_confirm),
                        () -> runRemote("panel_debloat_restore_all", "action.json", obj -> { showActionDialog(obj); rebuildDynamicIf(R_DEBLOAT); })));
        addToggle(s(R.string.diag_d_switch), s(R.string.diag_d_switch_sub),
                st -> st.optBoolean("debloatEnabled", FeatureFlags.get(activity, FeatureFlags.DEBLOAT_REVIEW)),
                st -> onOff(st.optBoolean("debloatEnabled", FeatureFlags.get(activity, FeatureFlags.DEBLOAT_REVIEW))), C_MUTED, Icons.SLIDERS, () -> {
                    boolean on = !FeatureFlags.get(activity, FeatureFlags.DEBLOAT_REVIEW);
                    Runnable apply = () -> {
                        FeatureFlags.set(activity, FeatureFlags.DEBLOAT_REVIEW, on);
                        activity.sendCommandFromPanel("sync_backend");
                        if (lastStatus != null) { try { lastStatus.put("debloatEnabled", on); } catch (Throwable ignored) {} }
                        applyStatusToRows();
                        toast(s(R.string.diag_applied_fmt, s(R.string.diag_d_switch), yesNo(on)));
                        requestStatusRefresh();
                    };
                    if (on) confirm(s(R.string.diag_d_switch), s(R.string.diag_ff_high_risk_confirm, s(R.string.diag_d_switch)), s(R.string.diag_on), apply::run);
                    else apply.run();
                });
        footnote = s(R.string.diag_debloat_flag_off_hint);
    }

    private void buildDebloatList() {
        titleRes = R.string.diag_d_list_title;
        heroTitle = s(R.string.diag_d_list_title); heroDesc = s(R.string.diag_d_list_sub);
        heroColorTag = C_TEAL; heroGlyph = Icons.SHIELD;
        if (debloatCache != null) { fillDebloatRows(debloatCache); footnote = s(R.string.diag_d_list_sub); }
        else add(s(R.string.diag_d_list_title), s(R.string.diag_d_list_sub), "…", C_MUTED, Icons.SHIELD, false, null);
    }

    private void fillDebloatRows(JSONObject obj) {
        if (obj == null) return;
        rows.clear();
        boolean enabledFlag = obj.optBoolean("enabled");
        JSONArray snaps = obj.optJSONArray("snapshots");
        if (snaps != null) {
            for (int i = 0; i < Math.min(12, snaps.length()); i++) {
                JSONObject sn = snaps.optJSONObject(i);
                if (sn == null) continue;
                final String id = sn.optString("id");
                add(s(R.string.diag_d_snap_row_fmt, sn.optString("kind") + ":" + sn.optString("target")), "", s(R.string.diag_d_restore), C_GREEN, Icons.REFRESH, true,
                        () -> runRemote("panel_debloat_restore_snap:" + id, "action.json", o -> { showActionToast(o); debloatCache = null; rebuildDynamicIf(R_DEBLOAT_LIST); }));
            }
        }
        if (!enabledFlag) {
            add(s(R.string.diag_d_need_flag), s(R.string.diag_d_need_flag_sub), s(R.string.diag_d_enable_btn), C_ORANGE, Icons.SHIELD, true,
                    () -> confirm(s(R.string.diag_d_enable_btn), s(R.string.diag_ff_high_risk_confirm, s(R.string.diag_d_switch)), s(R.string.diag_on), () -> {
                        FeatureFlags.set(activity, FeatureFlags.DEBLOAT_REVIEW, true);
                        activity.sendCommandFromPanel("sync_backend");
                        debloatCache = null;
                        rebuildDynamicIf(R_DEBLOAT_LIST);
                    }));
            return;
        }
        JSONArray items = obj.optJSONArray("items");
        int n = items == null ? 0 : items.length();
        if (n == 0) {
            add(s(R.string.diag_empty_debloat), "", "", C_MUTED, Icons.DOC, false, null);
            return;
        }
        for (int i = 0; i < n; i++) {
            JSONObject j = items.optJSONObject(i);
            if (j == null) continue;
            final String pkg = j.optString("pkg");
            boolean en = j.optBoolean("enabled"), gateOk = j.optBoolean("ok");
            String state = s(en ? R.string.diag_d_enabled : R.string.diag_d_not_enabled) + " · "
                    + (gateOk ? s(R.string.diag_d_gate_pass) : s(R.string.diag_d_gate_block) + ":" + j.optString("gate"));
            add(j.optString("label"), pkg + " · " + state, en && gateOk ? s(R.string.diag_row_disable) : "", C_TEAL, Icons.SHIELD, true, () -> showDebloatItem(j, enabledFlag));
        }
    }

    private void showDebloatItem(JSONObject j, boolean flagOn) {
        final String pkg = j.optString("pkg"), label = j.optString("label");
        boolean en = j.optBoolean("enabled"), gateOk = j.optBoolean("ok");
        boolean canDisable = en && gateOk && flagOn;
        String msg = pkg + "\n" + (en ? s(R.string.diag_d_enabled) : s(R.string.diag_d_not_enabled)) + " · "
                + (gateOk ? s(R.string.diag_d_gate_pass) : s(R.string.diag_d_gate_block) + ":" + j.optString("gate"));
        IosDialog.show(activity, label, msg, null,
                canDisable ? s(R.string.diag_debloat_disable_entry) : null, s(R.string.diag_cancel),
                canDisable ? () -> confirm(pkg, s(R.string.diag_d_confirm_msg, pkg), s(R.string.diag_confirm),
                        () -> runRemote("panel_debloat_disable:" + pkg, "action.json", o -> {
                            showActionDialog(o);
                            debloatCache = null;
                            rebuildDynamicIf(R_DEBLOAT_LIST);
                        })) : null, null);
    }

    private void buildIntro() {
        titleRes = R.string.diag_intro_title1;
        heroTitle = s(R.string.diag_intro_title1); heroDesc = s(R.string.diag_intro_body1);
        heroColorTag = C_ACCENT; heroGlyph = Icons.SHIELD;
        add(s(R.string.diag_intro_safe_note), s(R.string.diag_intro_body1), "", C_ACCENT, Icons.SHIELD, false, null);
        add(s(R.string.diag_start), "", s(R.string.diag_row_run), C_GREEN, Icons.GAUGE, true, () -> {
            completeIntroFlag();
            route = R_HUB;
            if (currentSt != null) rebuildRoute(currentSt, false);
        });
        hintLeft = s(R.string.diag_start);
    }

    // ---------------- Actions & navigation glue ----------------

    private void nav(String r) {
        SettingsState st = currentSt;
        if (st == null) return;
        pushRoute(r, st);
    }

    private void toggleRootMaster() {
        boolean cur = lastStatus != null ? lastStatus.optBoolean("rootEnabled") : FeatureFlags.get(activity, FeatureFlags.ROOT_ENABLED);
        if (!cur) {
            confirm(s(R.string.diag_root_master), s(R.string.diag_root_confirm_msg), s(R.string.diag_confirm),
                    () -> runRemote("panel_root_on", "status.json", obj -> {
                        if (obj != null) onStatusObj(obj);
                        toast(s(R.string.diag_root_on_done));
                        requestStatusRefresh();
                    }));
        } else {
            FeatureFlags.set(activity, FeatureFlags.ROOT_ENABLED, false);
            activity.sendCommandFromPanel("sync_backend");
            runRemote("panel_root_off", "status.json", obj -> {
                if (obj != null) onStatusObj(obj);
                toast(s(R.string.diag_root_off_done));
                requestStatusRefresh();
            });
        }
    }

    private void toggleRootFallback() {
        boolean on = !FeatureFlags.get(activity, FeatureFlags.ROOT_FALLBACK);
        FeatureFlags.set(activity, FeatureFlags.ROOT_FALLBACK, on);
        activity.sendCommandFromPanel("sync_backend");
        if (lastStatus != null) { try { lastStatus.put("rootFallback", on); } catch (Throwable ignored) {} }
        applyStatusToRows();
        hWake();
        toast(s(R.string.diag_applied_fmt, s(R.string.diag_root_fallback), yesNo(on)));
        requestStatusRefresh();
    }

    private void toggleReadOnly() {
        boolean cur = lastStatus != null ? lastStatus.optBoolean("readOnly") : FeatureFlags.get(activity, FeatureFlags.READ_ONLY_KEY);
        if (!cur) {
            confirm(s(R.string.diag_read_only_sw), s(R.string.diag_read_only_on_confirm), s(R.string.diag_confirm),
                    () -> runRemote("panel_readonly_on", "status.json", obj -> {
                        if (obj != null) onStatusObj(obj);
                        toast(s(R.string.diag_read_only_on_done));
                        requestStatusRefresh();
                    }));
        } else {
            runRemote("panel_readonly_off", "status.json", obj -> {
                if (obj != null) onStatusObj(obj);
                toast(s(R.string.diag_read_only_off_done));
                requestStatusRefresh();
            });
        }
    }

    private void confirmEmergency() {
        confirm(s(R.string.diag_open_emergency), s(R.string.diag_emergency_confirm_msg), s(R.string.diag_confirm),
                () -> runRemote("panel_do_emergency", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(); }));
    }

    private void confirmExitReadOnly() {
        confirm(s(R.string.diag_exit_read_only), s(R.string.diag_exit_ro_confirm_msg), s(R.string.diag_confirm),
                () -> runRemote("panel_do_exit_ro", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(); }));
    }

    private void showDnsEditor() {
        final EditText et = new EditText(activity);
        et.setSingleLine(true);
        et.setHint(R.string.diag_dns_dialog_hint);
        et.setText(R.string.diag_dns_off_value);
        et.setSelection(et.getText().length());
        IosDialog.show(activity, s(R.string.diag_h_dns_set), s(R.string.diag_dns_dialog_hint), et,
                s(R.string.diag_confirm), s(R.string.diag_cancel),
                () -> {
                    String v = et.getText().toString().trim();
                    confirm(s(R.string.diag_h_dns_set), s(R.string.diag_dns_confirm_fmt, v), s(R.string.diag_confirm), () -> {
                        String b64 = android.util.Base64.encodeToString(v.getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
                        runRemote("panel_dns_set:" + b64, "action.json", o -> {
                            showActionToast(o);
                            if (R_HEALTH_NET.equals(route)) { netCache = null; rebuildDynamicIf(R_HEALTH_NET); }
                        });
                    });
                }, null, et);
    }

    private void showAfrChooser() {
        runRemote("panel_afr", "afr.json", info -> {
            String cur = info.optString("afrMode", "0");
            LinearLayout box = new LinearLayout(activity);
            box.setOrientation(LinearLayout.VERTICAL);
            final OverlayScaffold[] holder = new OverlayScaffold[1];
            final View[] first = new View[1];
            for (int m = 0; m <= 2; m++) {
                final int mode = m;
                Button b = new android.widget.Button(activity);
                b.setText(s(R.string.diag_afr_mode_btn_fmt, m));
                b.setOnClickListener(v -> {
                    Runnable go = () -> confirm(s(R.string.diag_afr_set_entry),
                            s(R.string.diag_afr_set_confirm, mode, cur),
                            s(R.string.diag_confirm), () -> runRemote("panel_afr_set:" + mode, "action.json", o -> {
                                showActionToast(o);
                                if (R_HEALTH_AFR.equals(route)) { afrCache = null; rebuildDynamicIf(R_HEALTH_AFR); }
                            }));
                    if (holder[0] != null) holder[0].dismiss(go); else go.run();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                box.addView(b, lp);
                if (m == 0) first[0] = b;
            }
            holder[0] = IosDialog.show(activity, s(R.string.diag_afr_set_entry), null, box,
                    null, s(R.string.diag_cancel), null, null, first[0]);
        });
    }

    private void showGateResults(JSONObject obj) {
        StringBuilder sb = new StringBuilder(s(R.string.diag_gate_selfcheck) + "\n");
        JSONArray arr = obj == null ? null : obj.optJSONArray("items");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) continue;
                sb.append('\n').append(s(R.string.diag_gate_row_fmt, it.optString("pkg"),
                        s(it.optBoolean("allowed") ? R.string.diag_gate_pass : R.string.diag_gate_block), it.optString("code")));
            }
        }
        TextView tv = dialogBody(sb.toString());
        IosDialog.show(activity, s(R.string.diag_d_gate), null, tv, s(R.string.diag_close), null, null, null);
    }

    private void showDenyEditor() {
        final EditText et = new EditText(activity);
        et.setSingleLine(false);
        et.setMinLines(2);
        et.setHint(R.string.diag_debloat_deny_hint);
        runRemoteSilent("panel_debloat_scan", "debloat.json", obj -> main.post(() -> {
            et.setText(obj.optString("customDeny", ""));
            et.setSelection(et.getText().length());
        }));
        IosDialog.show(activity, s(R.string.diag_d_deny), s(R.string.diag_debloat_deny_hint), et,
                s(R.string.diag_confirm), s(R.string.diag_cancel),
                () -> {
                    String b64 = android.util.Base64.encodeToString(et.getText().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
                    runRemote("panel_debloat_deny:" + b64, "action.json", o -> {
                        toast(R.string.diag_debloat_deny_saved);
                        if (R_DEBLOAT_LIST.equals(route)) { debloatCache = null; rebuildDynamicIf(R_DEBLOAT_LIST); }
                    });
                }, null, et);
    }

    private void export() {
        CrashJournal.event(CrashJournal.Event.EXPORT_REQUESTED);
        activity.requestDiagnosticExport();
    }

    private TextView dialogBody(String text) {
        TextView v = new TextView(activity);
        v.setText(text);
        v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f);
        v.setLineSpacing(4f, 1.1f);
        v.setPadding(20, 16, 20, 16);
        return v;
    }

    // ---------------- Status & remote command plumbing (silent background) ----------------

    private void onStatusObj(JSONObject obj) {
        lastStatus = obj;
        if (route.equals(R_PATHS) || route.equals(R_QUICK) || route.equals(R_HUB)) applyStatusToRows();
    }

    void requestStatusRefresh() {
        if (!active || statusInFlight) return;
        lastStatusFetchAt = System.currentTimeMillis();
        statusInFlight = true;
        runRemoteSilent("panel_status", "status.json", obj -> {
            statusInFlight = false;
            lastStatus = obj;
            applyStatusToRows();
            hWake();
        });
        main.postDelayed(() -> statusInFlight = false, 6000L);
    }

    /** 由 SettingsState.tick 驱动：仅在展示状态值的页面且超过 5s 未刷新时静默拉取，平时零开销。 */
    void tickStatus() {
        if (!active) return;
        if (System.currentTimeMillis() - lastStatusFetchAt < 5000L) return;
        if (route.equals(R_HUB) || route.equals(R_QUICK) || route.equals(R_PATHS)
                || route.startsWith("health/therm") || route.equals(R_PATHS_CAPS) || route.equals(R_QUICK_REC)) {
            requestStatusRefresh();
        }
    }

    private void runRemoteSilent(String cmd, String resultFile, JsonCb cb) {
        final long since = System.currentTimeMillis() - 300L;
        activity.sendCommandFromPanel(cmd);
        worker.execute(() -> {
            long deadline = System.currentTimeMillis() + 20000L;
            File f = new File(activity.getFilesDir(), "diagnostics/ui/" + resultFile);
            while (active && System.currentTimeMillis() < deadline) {
                try {
                    if (f.isFile()) {
                        String text = readFileText(f);
                        if (text != null && text.length() > 2) {
                            JSONObject o = new JSONObject(text);
                            if (o.optLong("ts", 0L) >= since) {
                                main.post(() -> { if (active) cb.onResult(o); });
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

    private void runRemote(String cmd, String resultFile, JsonCb cb) {
        toast("正在执行：" + cmdLabel(cmd) + "…");
        final long since = System.currentTimeMillis() - 300L;
        activity.sendCommandFromPanel(cmd);
        worker.execute(() -> {
            long deadline = System.currentTimeMillis() + 25000L;
            File f = new File(activity.getFilesDir(), "diagnostics/ui/" + resultFile);
            while (active && System.currentTimeMillis() < deadline) {
                try {
                    if (f.isFile()) {
                        String text = readFileText(f);
                        if (text != null && text.length() > 2) {
                            JSONObject o = new JSONObject(text);
                            if (o.optLong("ts", 0L) >= since) {
                                main.post(() -> { if (active) cb.onResult(o); });
                                return;
                            }
                        }
                    }
                    Thread.sleep(300L);
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                catch (Throwable ignored) {}
            }
            main.post(() -> { if (active) toast("✗ " + s(R.string.diag_timeout_final)); });
        });
    }

    private String cmdLabel(String cmd) {
        String c = cmd == null ? "" : cmd;
        if (c.equals("panel_do_checkup")) return s(R.string.diag_checkup);
        if (c.equals("panel_clean_a")) return s(R.string.diag_clean_a);
        if (c.equals("panel_clean_ab")) return s(R.string.diag_clean_ab);
        if (c.equals("panel_do_selftest")) return s(R.string.diag_q_selftest);
        if (c.startsWith("panel_dns_set")) return s(R.string.diag_dns_set_btn);
        if (c.startsWith("panel_bg_limit")) return s(R.string.diag_bg_limit_action);
        return s(R.string.diag_op_load);
    }

    private void showActionToast(JSONObject obj) {
        if (obj == null) return;
        boolean ok = obj.optBoolean("ok", false);
        String msg = obj.optString("message", "").trim();
        if (msg.isEmpty()) msg = ok ? s(R.string.diag_action_done) : s(R.string.diag_action_failed_fmt, obj.optString("code", "—"));
        toast((ok ? "✓ " : "✗ ") + msg);
    }

    private void showActionDialog(JSONObject obj) {
        if (obj == null) return;
        boolean ok = obj.optBoolean("ok", false);
        String msg = obj.optString("message", "");
        if (msg.isEmpty()) msg = s(ok ? R.string.diag_action_done : R.string.diag_action_failed_fmt, obj.optString("code", "—"));
        String extra = obj.optString("extra", "").replace(";", "\n").trim();
        TextView v = dialogBody(extra.isEmpty() ? msg : msg + "\n" + extra);
        IosDialog.show(activity, s(ok ? R.string.diag_result_ok : R.string.diag_result_failed), null, v,
                s(R.string.diag_close), null, null, null);
    }

    private void confirm(String title, String msg, String okLabel, Runnable onConfirm) {
        IosDialog.show(activity, title, msg, null, okLabel, s(R.string.diag_cancel), onConfirm, null);
    }

    private static String readFileText(File f) {
        try {
            long len = f.length();
            if (len <= 0 || len > 4 * 1024 * 1024L) return null;
            byte[] b = new byte[(int) len];
            try (FileInputStream in = new FileInputStream(f)) {
                int off = 0;
                while (off < b.length) { int r = in.read(b, off, b.length - off); if (r < 0) break; off += r; }
            }
            return new String(b, 0, b.length, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable ignored) { return null; }
    }

    private JSONObject readCachedStatus() {
        try {
            File f = new File(activity.getFilesDir(), "diagnostics/ui/status.json");
            if (!f.isFile() || f.length() <= 2 || f.length() > 512 * 1024L) return null;
            String text = readFileText(f);
            return text == null || text.length() <= 2 ? null : new JSONObject(text);
        } catch (Throwable ignored) { return null; }
    }

    private void toast(String text) {
        if (text == null || text.isEmpty() || activity == null) return;
        Toast.makeText(activity, text, text.length() > 22 ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
    }

    private void toast(int res) { toast(s(res)); }

    private String levelShort(String lvl) {
        if (lvl == null || lvl.isEmpty()) return "—";
        if (lvl.startsWith("L1")) return s(R.string.diag_level_l1_short);
        if (lvl.startsWith("L2")) return s(R.string.diag_level_l2_short);
        if (lvl.startsWith("L3")) return s(R.string.diag_level_l3_short);
        return lvl;
    }

    private String onOff(boolean on) { return s(on ? R.string.diag_on : R.string.diag_off); }
    private String yesNo(boolean v) { return s(v ? R.string.diag_on : R.string.diag_off); }
    private String yesMark(boolean ok) { return ok ? "✓" : "—"; }

    private String fmtAvailKb(long kb) {
        if (kb <= 0) return "—";
        if (kb >= 1048576L) return String.format(Locale.US, "%.2f GiB", kb / 1048576f);
        return Math.round(kb / 1024f) + " MB";
    }

    private static String fmtNum(double v, int digits) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return "—";
        return String.format(Locale.ROOT, digits == 0 ? "%.0f" : (digits == 1 ? "%.1f" : "%.2f"), v);
    }

    private static double num(JSONObject o, String key) {
        Object v = o == null ? null : o.opt(key);
        return v instanceof Number ? ((Number) v).doubleValue() : Double.NaN;
    }
}

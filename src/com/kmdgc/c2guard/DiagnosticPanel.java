package com.kmdgc.c2guard;

import android.app.AlertDialog;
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
    private static final int[][] NAV_GRID = {
            {OVERVIEW, QUICK, PATHS},
            {DEBLOAT, PROFILE, HEALTH},
            {SETTINGS, CRASHES, USAGE}
    };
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
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final DiagnosticMetrics.History history = new DiagnosticMetrics.History();
    private final TextView[] metricValues = new TextView[4];
    private final Sparkline[] charts = new Sparkline[4];
    private final Set<String> collapsed = new HashSet<>();

    private LinearLayout root, nav, content, groups, usageArea;
    private ScrollView scroll;
    private TextView thermal, statusBanner, statusBox, lastCleanBox, trendBox, capsBox, circuitBox, watchBox, auditBox;
    private TextView debloatSummary, dnsLabel, afrLabel, thermalLabel, netLabel, syslogLabel, gateBox;
    private LinearLayout debloatExtra, profilesArea, storageArea, sysLogsArea;
    private ScheduledFuture<?> sampling;
    private int page, step = 1, generation;
    private boolean active = true, closed, introPending, monitorExpanded = true, introExpanded = true;
    private String query = "";
    private volatile JSONObject lastStatus;
    private boolean glowEnabled = true;
    private Button rootMasterBtn, rootFallbackBtn, readOnlyBtn;
    private TextView homeSyslogBox, homeSafetyBox, homeCircuitWatchBox, homeProfileBox, homeStorageBox;

    interface JsonCallback { void onResult(JSONObject obj); }
    interface ConfirmCallback { void onConfirm(); }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("diagnostic_display", Context.MODE_PRIVATE);
    }

    DiagnosticPanel(MainActivity activity, int initialPage, boolean reducedMotion) {
        this.activity = activity; this.page = initialPage; this.reducedMotion = reducedMotion;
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
        root.setPadding(dp(DesignTokens.XL), dp(DesignTokens.LG), dp(DesignTokens.XL), dp(DesignTokens.LG));
        root.setBackground(round(DesignTokens.BACKGROUND, DesignTokens.CARD_RADIUS));
        LinearLayout header = row();
        TextView title = label(R.string.diag_title, DesignTokens.TITLE_SP, DesignTokens.TEXT);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(button(R.string.diag_close, v -> dialog.dismiss()));
        root.addView(header);
        nav = column();
        LinearLayout.LayoutParams navLp = new LinearLayout.LayoutParams(-1, -2);
        navLp.setMargins(0, dp(DesignTokens.SM), 0, dp(DesignTokens.SM));
        root.addView(nav, navLp);
        statusBanner = label(R.string.diag_subtitle, DesignTokens.SMALL_SP, DesignTokens.MUTED);
        statusBanner.setTag("statusBanner");
        root.addView(statusBanner);
        scroll = new FocusFollowScrollView(activity, this);
        scroll.setFillViewport(true);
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
        scheduleSample(0);
    }

    void pause() { active = false; stopSampling(); }
    void resume() { if (!closed) { active = true; scheduleSample(0); } }
    void dismiss() { if (!closed) dialog.dismiss(); }

    private void go(int next) {
        if (page == INTRO) completeIntro();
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
        statusBanner.setVisibility(page == INTRO ? View.GONE : View.VISIBLE);
        nav.removeAllViews(); content.removeAllViews();
        if (scroll != null) scroll.scrollTo(0, 0);
        resetPageRefs();
        glowEnabled = FeatureFlags.get(activity, FeatureFlags.FOCUS_GLOW);
        if (page != INTRO) {
            for (int r = 0; r < NAV_GRID.length; r++) {
                LinearLayout line = row();
                for (int c = 0; c < NAV_GRID[r].length; c++) {
                    final int dest = NAV_GRID[r][c];
                    Button b = buttonText(activity.getString(tabTitle(dest)), v -> { if (page != dest) go(dest); });
                    b.setTag("nav_" + dest);
                    b.setSelected(page == dest);
                    b.setTextSize(DesignTokens.SMALL_SP);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
                    lp.setMargins(dp(4), dp(2), dp(4), dp(2));
                    line.addView(b, lp);
                }
                nav.addView(line);
            }
        }
        nav.setVisibility(page == INTRO ? View.GONE : View.VISIBLE);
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
    }

    private int tabTitle(int p) {
        switch (p) {
            case OVERVIEW: return R.string.diag_overview;
            case QUICK: return R.string.diag_tab_quick;
            case PATHS: return R.string.diag_tab_paths;
            case DEBLOAT: return R.string.diag_tab_debloat;
            case PROFILE: return R.string.diag_tab_profile;
            case HEALTH: return R.string.diag_tab_health;
            case CRASHES: return R.string.diag_crashes;
            case USAGE: return R.string.diag_usage;
            default: return R.string.diag_settings;
        }
    }

    private void resetPageRefs() {
        statusBox = null; lastCleanBox = null; trendBox = null; capsBox = null; circuitBox = null;
        watchBox = null; auditBox = null; debloatSummary = null; dnsLabel = null; afrLabel = null;
        rootMasterBtn = rootFallbackBtn = readOnlyBtn = null;
        thermalLabel = null; netLabel = null; syslogLabel = null; gateBox = null;
        debloatExtra = null; profilesArea = null; storageArea = null; sysLogsArea = null;
        for (int i = 0; i < 4; i++) { metricValues[i] = null; charts[i] = null; }
    }

    private boolean isZh() { return activity.getResources().getConfiguration().locale.getLanguage().startsWith("zh"); }

    // ---------------- OVERVIEW ----------------
    private void renderOverview() {
        // High-density home dashboard: key functions live on page 1 in bordered sections, not buried in sub-pages.
        statusBox = label("", DesignTokens.BODY_SP, DesignTokens.TEXT);
        statusBox.setPadding(dp(DesignTokens.MD), dp(DesignTokens.SM), dp(DesignTokens.MD), dp(DesignTokens.SM));
        statusBox.setBackground(boxBg(DesignTokens.CARD, 0xFF3A5A78, DesignTokens.CARD_RADIUS, 1));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(-1, -2);
        sLp.setMargins(0, dp(2), 0, dp(DesignTokens.XS));
        content.addView(statusBox, sLp);

        // 4 metric cards in a single compact row
        int[] names = { R.string.diag_memory, R.string.diag_swap, R.string.diag_temperature, R.string.diag_net_latency };
        boolean trends = preferences(activity).getBoolean("trends", true);
        LinearLayout metricRow = row();
        for (int i = 0; i < 4; i++) {
            LinearLayout card = column();
            card.setPadding(dp(DesignTokens.SM), dp(DesignTokens.SM), dp(DesignTokens.SM), dp(DesignTokens.XS));
            card.setBackground(boxBg(DesignTokens.CARD, 0xFF2A3E52, DesignTokens.CARD_RADIUS, 1));
            card.addView(label(names[i], DesignTokens.SMALL_SP, DesignTokens.MUTED));
            metricValues[i] = label(R.string.diag_unavailable, DesignTokens.BODY_SP, DesignTokens.TEXT);
            card.addView(metricValues[i]);
            charts[i] = new Sparkline(activity, i, activity.getString(R.string.diag_sparkline_empty));
            if (trends) card.addView(charts[i], new LinearLayout.LayoutParams(-1, dp(56)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(dp(3), dp(2), dp(3), dp(2));
            metricRow.addView(card, lp);
        }
        content.addView(metricRow);

        // Section row 1: Dual backend modes | Clean & checkup with honest comparison
        LinearLayout secBackend = sectionCard(R.string.diag_home_sec_backend);
        rootMasterBtn = buildRootMasterBtn();
        secBackend.addView(rootMasterBtn);
        readOnlyBtn = buildReadOnlyBtn();
        rootFallbackBtn = buttonText(onOffText(R.string.diag_root_fallback, FeatureFlags.get(activity, FeatureFlags.ROOT_FALLBACK)), v -> {
            boolean on = !FeatureFlags.get(activity, FeatureFlags.ROOT_FALLBACK);
            FeatureFlags.set(activity, FeatureFlags.ROOT_FALLBACK, on);
            activity.sendCommandFromPanel("sync_backend");
            requestStatusRefresh(null);
        });
        cardRow(secBackend, readOnlyBtn, rootFallbackBtn);
        cardRow(secBackend,
                button(R.string.diag_selftest, v -> runRemote("panel_do_selftest", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); })),
                button(R.string.diag_sim_recover, v -> runRemote("panel_do_sim_clear", "status.json", obj -> requestStatusRefresh(null))));
        cardRow(secBackend,
                button(R.string.diag_hud_toggle, v -> {
                    boolean on = !FeatureFlags.get(activity, FeatureFlags.HUD);
                    activity.setHudShown(on);
                    toast(on ? R.string.diag_hud_on_msg : R.string.diag_hud_off_msg);
                }),
                button(R.string.diag_clear_fallback, v -> runRemote("panel_clear_fallback", "status.json", obj -> requestStatusRefresh(null))));

        LinearLayout secClean = sectionCard(R.string.diag_home_sec_clean);
        cardRow(secClean,
                button(R.string.diag_checkup, v -> runRemote("panel_do_checkup", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); })),
                button(R.string.diag_clean_a, v -> confirm("Stage A", cleanConfirmText(false), activity.getString(R.string.diag_confirm),
                        () -> runRemote("panel_clean_a", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); refreshCleanLabels(obj); }))));
        cardRow(secClean,
                button(R.string.diag_clean_ab, v -> confirm("Stage A+B", cleanConfirmText(true), activity.getString(R.string.diag_confirm),
                        () -> runRemote("panel_clean_ab", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); refreshCleanLabels(obj); }))),
                button(R.string.diag_stage_c, v -> confirm("Stage C", activity.getString(R.string.diag_ff_high_risk_confirm, activity.getString(R.string.diag_stage_c)),
                        activity.getString(R.string.diag_confirm), () -> runRemote("panel_do_stage_c", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); refreshCleanLabels(obj); }))));
        lastCleanBox = label(R.string.diag_empty, DesignTokens.SMALL_SP, DesignTokens.TEXT);
        secClean.addView(lastCleanBox);
        trendBox = label("", DesignTokens.SMALL_SP, DesignTokens.MUTED);
        secClean.addView(trendBox);
        cardPair(secBackend, secClean);

        // Section row 2: Network & thermal | Safety gates, circuit breaker & snapshots
        LinearLayout secNet = sectionCard(R.string.diag_home_sec_net);
        thermal = label(R.string.diag_thermal_unknown, DesignTokens.SMALL_SP, DesignTokens.TEXT);
        secNet.addView(thermal);
        netLabel = label(R.string.diag_unavailable, DesignTokens.SMALL_SP, DesignTokens.TEXT);
        secNet.addView(netLabel);
        dnsLabel = label(R.string.diag_unavailable, DesignTokens.SMALL_SP, DesignTokens.MUTED);
        secNet.addView(dnsLabel);
        cardRow(secNet,
                button(R.string.diag_net_probe, v -> runRemote("panel_network", "network.json", obj -> renderNetwork(obj))),
                button(R.string.diag_thermal_btn, v -> runRemote("panel_thermal", "action.json", obj -> {
                    String extra = obj.optString("extra", "");
                    int patrol = 60;
                    try { if (extra.startsWith("patrolSec=")) patrol = Integer.parseInt(extra.substring(9).trim()); } catch (Exception ignored) {}
                    homeNetThermalNote.setText(activity.getString(R.string.diag_thermal_patrol_fmt, 0, patrol));
                    toast(obj.optString("message", "OK").isEmpty() ? R.string.diag_unavailable : R.string.diag_last_result);
                })));
        cardRow(secNet,
                button(R.string.diag_dns_set_btn, v -> showDnsEditor()),
                button(R.string.diag_home_more_health, v -> go(HEALTH)));
        homeNetThermalNote = label(R.string.diag_sample_note, DesignTokens.SMALL_SP, DesignTokens.MUTED);
        secNet.addView(homeNetThermalNote);

        LinearLayout secGate = sectionCard(R.string.diag_home_sec_gate);
        homeSafetyBox = label(R.string.diag_unavailable, DesignTokens.SMALL_SP, DesignTokens.TEXT);
        secGate.addView(homeSafetyBox);
        homeCircuitWatchBox = label("", DesignTokens.SMALL_SP, DesignTokens.MUTED);
        secGate.addView(homeCircuitWatchBox);
        cardRow(secGate,
                button(R.string.diag_gate_selfcheck, v -> runRemote("panel_debloat_gates", "gates.json", obj -> {
                    JSONArray arr = obj.optJSONArray("items");
                    int pass = 0, block = 0;
                    if (arr != null) for (int i = 0; i < arr.length(); i++) {
                        JSONObject it = arr.optJSONObject(i);
                        if (it != null && it.optBoolean("allowed")) pass++; else block++;
                    }
                    gateSummaryText = activity.getString(R.string.diag_home_gate_probe_fmt, pass, block);
                    refreshHomeStatus(lastStatus != null ? lastStatus : new JSONObject());
                })),
                button(R.string.diag_debloat_restore_all, v -> confirm(activity.getString(R.string.diag_debloat_restore_all),
                        activity.getString(R.string.diag_restore_all_confirm_msg), activity.getString(R.string.diag_confirm),
                        () -> runRemote("panel_debloat_restore_all", "action.json", obj -> { showActionDialog(obj); requestStatusRefresh(null); }))));
        cardRow(secGate,
                button(R.string.diag_home_more_debloat, v -> go(DEBLOAT)),
                button(R.string.diag_home_more_paths, v -> go(PATHS)));
        cardPair(secNet, secGate);

        // Section row 3: System logs & AFR | App profiles & storage
        LinearLayout secLog = sectionCard(R.string.diag_home_sec_log_afr);
        homeSyslogBox = label(R.string.diag_crash_vs_syslog, DesignTokens.SMALL_SP, DesignTokens.MUTED);
        secLog.addView(homeSyslogBox);
        afrLabel = label(R.string.diag_unavailable, DesignTokens.SMALL_SP, DesignTokens.TEXT);
        secLog.addView(afrLabel);
        cardRow(secLog,
                button(R.string.diag_syslog_btn, v -> runRemote("panel_syslogs", "syslogs.json", obj -> {
                    homeSyslogBox.setText(activity.getString(R.string.diag_syslog_fmt, obj.optInt("fatal"), obj.optInt("anr"),
                            obj.optInt("lmk"), obj.optInt("amKill"), obj.optInt("tvguardTag"), obj.optInt("afterClean")));
                })),
                button(R.string.diag_afr_detect, v -> runRemote("panel_afr", "afr.json", obj -> renderAfr(obj))));
        cardRow(secLog,
                button(R.string.diag_afr_set_entry, v -> showAfrChooser()),
                button(R.string.diag_home_more_health, v -> go(HEALTH)));

        LinearLayout secGov = sectionCard(R.string.diag_home_sec_govern);
        homeProfileBox = label(R.string.diag_unavailable, DesignTokens.SMALL_SP, DesignTokens.TEXT);
        secGov.addView(homeProfileBox);
        homeStorageBox = label(R.string.diag_unavailable, DesignTokens.SMALL_SP, DesignTokens.TEXT);
        secGov.addView(homeStorageBox);
        cardRow(secGov,
                button(R.string.diag_profile_scan, v -> {
                    if (!FeatureFlags.get(activity, FeatureFlags.APP_PROFILES)) {
                        confirm(activity.getString(R.string.diag_tab_profile),
                                activity.getString(R.string.diag_ff_high_risk_confirm, activity.getString(R.string.diag_profile_scan)),
                                activity.getString(R.string.diag_on), () -> {
                                    FeatureFlags.set(activity, FeatureFlags.APP_PROFILES, true);
                                    activity.sendCommandFromPanel("sync_backend");
                                    runRemote("panel_profiles", "profiles.json", obj -> homeProfileBox.setText(activity.getString(R.string.diag_home_profile_fmt,
                                            obj.optJSONArray("items") == null ? 0 : obj.optJSONArray("items").length())));
                                });
                    } else runRemote("panel_profiles", "profiles.json", obj -> homeProfileBox.setText(activity.getString(R.string.diag_home_profile_fmt,
                            obj.optJSONArray("items") == null ? 0 : obj.optJSONArray("items").length())));
                }),
                button(R.string.diag_storage_scan, v -> {
                    if (!FeatureFlags.get(activity, FeatureFlags.STORAGE_SCAN)) {
                        FeatureFlags.set(activity, FeatureFlags.STORAGE_SCAN, true);
                        activity.sendCommandFromPanel("sync_backend");
                    }
                    runRemote("panel_storage", "storage.json", obj -> {
                        String base = activity.getString(R.string.diag_home_storage_fmt,
                                obj.optLong("freeMiB"), obj.optLong("cacheSumMiB"), obj.optInt("residueCount"));
                        if (!obj.optBoolean("statsAvailable", true)) base += "\n" + activity.getString(R.string.diag_home_storage_limited);
                        homeStorageBox.setText(base);
                    });
                }));
        cardRow(secGov,
                button(R.string.diag_home_more_profile, v -> go(PROFILE)),
                button(R.string.diag_home_more_settings, v -> go(SETTINGS)));
        cardPair(secLog, secGov);

        // Bottom safety & export strip (full-width segmented box)
        LinearLayout strip = sectionCard(R.string.diag_home_sec_safety);
        cardRow(strip,
                button(R.string.diag_export_private, v -> activity.exportDiagnosticsToPrivate()),
                button(R.string.diag_export_saf, v -> export()));
        cardRow(strip,
                button(R.string.diag_home_more_crashes, v -> go(CRASHES)),
                button(R.string.diag_home_more_quick, v -> go(QUICK)));
        cardRow(strip,
                button(R.string.diag_open_emergency, v -> confirmEmergency()),
                button(R.string.diag_exit_read_only, v -> confirmExitReadOnly()));
        LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(-1, -2);
        stripLp.setMargins(0, dp(DesignTokens.XS), 0, dp(DesignTokens.MD));
        content.addView(strip, stripLp);

        updateMetrics();
        refreshCleanLabels(null);
        requestStatusRefresh(this::refreshHomeStatus);
    }

    private String gateSummaryText = "";
    private TextView homeNetThermalNote;

    private void refreshHomeStatus(JSONObject s) {
        if (s != null) lastStatus = s;
        if (page != OVERVIEW || closed || s == null) return;
        renderPathsStatus(s);
        if (homeSafetyBox != null) {
            StringBuilder sb = new StringBuilder(activity.getString(R.string.diag_home_gate_fmt,
                    s.optInt("circuitOpen"), s.optInt("restorableCount")));
            if (!gateSummaryText.isEmpty()) sb.append('\n').append(gateSummaryText);
            homeSafetyBox.setText(sb.toString());
        }
        if (homeCircuitWatchBox != null) {
            homeCircuitWatchBox.setText(activity.getString(R.string.diag_watchdog_fmt, s.optLong("heartbeatAgeSec", -1L),
                    s.optInt("watchdogRestarts1h"), yesNo(s.optBoolean("watchdogAuto"))));
        }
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
        card.setPadding(dp(DesignTokens.MD), dp(DesignTokens.SM), dp(DesignTokens.MD), dp(DesignTokens.SM));
        card.setBackground(boxBg(DesignTokens.CARD, 0xFF2D465E, DesignTokens.CARD_RADIUS, 1));
        LinearLayout head = row();
        View bar = new View(activity);
        bar.setBackgroundColor(DesignTokens.ACCENT);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(4), dp(16));
        blp.setMargins(0, dp(4), dp(DesignTokens.SM), dp(4));
        head.addView(bar, blp);
        TextView title = label(titleRes, DesignTokens.BODY_SP, DesignTokens.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(head);
        View div = new View(activity);
        div.setBackgroundColor(0xFF223648);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, dp(1));
        dlp.setMargins(0, dp(2), 0, dp(6));
        card.addView(div, dlp);
        return card;
    }

    private void cardRow(LinearLayout card, View a, View b) {
        LinearLayout r = row();
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, -2, 1);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, -2, 1);
        lp1.setMargins(0, dp(2), dp(4), dp(2));
        lp2.setMargins(dp(4), dp(2), 0, dp(2));
        r.addView(a, lp1);
        r.addView(b, lp2);
        card.addView(r, new LinearLayout.LayoutParams(-1, -2));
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

    private Button buildRootMasterBtn() {
        Button b = buttonText(onOffText(R.string.diag_root_master, FeatureFlags.get(activity, FeatureFlags.ROOT_ENABLED)), null);
        b.setTag("root_master_btn");
        b.setOnClickListener(v -> {
            boolean cur = FeatureFlags.get(activity, FeatureFlags.ROOT_ENABLED);
            if (!cur) {
                confirm(activity.getString(R.string.diag_root_master), activity.getString(R.string.diag_root_confirm_msg),
                        activity.getString(R.string.diag_confirm), () -> runRemote("panel_root_on", "status.json", obj -> requestStatusRefresh(null)));
            } else {
                FeatureFlags.set(activity, FeatureFlags.ROOT_ENABLED, false);
                activity.sendCommandFromPanel("sync_backend");
                runRemote("panel_root_off", "status.json", obj -> requestStatusRefresh(null));
            }
        });
        return b;
    }

    private Button buildReadOnlyBtn() {
        return buttonText(onOffText(R.string.diag_read_only_sw, FeatureFlags.get(activity, FeatureFlags.READ_ONLY_KEY)), v -> {
            boolean on = !FeatureFlags.get(activity, FeatureFlags.READ_ONLY_KEY);
            String cmd = on ? "panel_readonly_on" : "panel_readonly_off";
            if (on) confirm(activity.getString(R.string.diag_read_only_sw), activity.getString(R.string.diag_confirm_generic),
                    activity.getString(R.string.diag_confirm), () -> runRemote(cmd, "status.json", obj -> requestStatusRefresh(null)));
            else runRemote(cmd, "status.json", obj -> requestStatusRefresh(null));
        });
    }

    private void addActionRow(View a, View b) {
        LinearLayout r = row();
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, -2, 1);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, -2, 1);
        lp1.setMargins(dp(2), dp(2), dp(4), dp(2)); lp2.setMargins(dp(4), dp(2), dp(2), dp(2));
        r.addView(a, lp1); r.addView(b, lp2);
        content.addView(r);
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
        content.addView(label(R.string.diag_quick_intro, DesignTokens.SMALL_SP, DesignTokens.MUTED));
        if (!FeatureFlags.get(activity, FeatureFlags.REMOTE_SHORTCUTS)) {
            content.addView(label(R.string.diag_quick_flags_off, DesignTokens.BODY_SP, DesignTokens.WARN));
        }
        addActionRow(button(R.string.diag_checkup, v -> runRemote("panel_do_checkup", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); })),
                button(R.string.diag_clean_a, v -> confirm("Stage A", cleanConfirmText(false), activity.getString(R.string.diag_confirm),
                        () -> runRemote("panel_clean_a", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); refreshCleanLabels(obj); }))));
        addActionRow(button(R.string.diag_clean_ab, v -> confirm("Stage A+B", cleanConfirmText(true), activity.getString(R.string.diag_confirm),
                        () -> runRemote("panel_clean_ab", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); refreshCleanLabels(obj); }))),
                button(R.string.diag_stage_c, v -> confirm("Stage C", activity.getString(R.string.diag_ff_high_risk_confirm, activity.getString(R.string.diag_stage_c)),
                        activity.getString(R.string.diag_confirm), () -> runRemote("panel_do_stage_c", "action.json", obj -> {
                            if (!FeatureFlags.get(activity, FeatureFlags.STAGE_C_TRIM)) toast(R.string.diag_quick_flags_off);
                            showActionToast(obj); requestStatusRefresh(null);
                        }))));
        addActionRow(button(R.string.diag_selftest, v -> runRemote("panel_do_selftest", "action.json", obj -> { showActionToast(obj); requestStatusRefresh(null); })),
                button(R.string.diag_hud_toggle, v -> {
                    boolean on = !FeatureFlags.get(activity, FeatureFlags.HUD);
                    activity.setHudShown(on);
                    toast(on ? R.string.diag_hud_on_msg : R.string.diag_hud_off_msg);
                }));
        addActionRow(button(R.string.diag_open_emergency, v -> confirmEmergency()),
                button(R.string.diag_exit_read_only, v -> confirmExitReadOnly()));
        lastCleanBox = label(R.string.diag_unavailable, DesignTokens.SMALL_SP, DesignTokens.TEXT);
        lastCleanBox.setBackground(round(DesignTokens.CARD, DesignTokens.CARD_RADIUS));
        content.addView(lastCleanBox);
        trendBox = label("", DesignTokens.SMALL_SP, DesignTokens.TEXT);
        trendBox.setBackground(round(DesignTokens.CARD, DesignTokens.CARD_RADIUS));
        content.addView(trendBox);
        content.addView(label(R.string.diag_honesty_explain, DesignTokens.SMALL_SP, DesignTokens.MUTED));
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
        content.addView(label(R.string.diag_paths_title, DesignTokens.TITLE_SP, DesignTokens.TEXT));
        statusBox = label("", DesignTokens.BODY_SP, DesignTokens.TEXT);
        statusBox.setBackground(round(DesignTokens.CARD, DesignTokens.CARD_RADIUS));
        content.addView(statusBox);
        capsBox = label("", DesignTokens.SMALL_SP, DesignTokens.TEXT);
        content.addView(capsBox);

        rootMasterBtn = buttonText(onOffText(R.string.diag_root_master, FeatureFlags.get(activity, FeatureFlags.ROOT_ENABLED)), null);
        rootMasterBtn.setTag("root_master_btn");
        rootMasterBtn.setOnClickListener(v -> {
            boolean cur = FeatureFlags.get(activity, FeatureFlags.ROOT_ENABLED);
            if (!cur) {
                confirm(activity.getString(R.string.diag_root_master), activity.getString(R.string.diag_root_confirm_msg),
                        activity.getString(R.string.diag_confirm), () -> runRemote("panel_root_on", "status.json", obj -> requestStatusRefresh(null)));
            } else {
                // Turning Root OFF takes effect immediately and cancels active Root processes.
                FeatureFlags.set(activity, FeatureFlags.ROOT_ENABLED, false);
                activity.sendCommandFromPanel("sync_backend");
                runRemote("panel_root_off", "status.json", obj -> requestStatusRefresh(null));
            }
        });
        content.addView(rootMasterBtn);
        rootFallbackBtn = buttonText(onOffText(R.string.diag_root_fallback, FeatureFlags.get(activity, FeatureFlags.ROOT_FALLBACK)), v -> {
            boolean on = !FeatureFlags.get(activity, FeatureFlags.ROOT_FALLBACK);
            FeatureFlags.set(activity, FeatureFlags.ROOT_FALLBACK, on);
            activity.sendCommandFromPanel("sync_backend");
            requestStatusRefresh(null);
        });
        content.addView(rootFallbackBtn);
        readOnlyBtn = buttonText(onOffText(R.string.diag_read_only_sw, FeatureFlags.get(activity, FeatureFlags.READ_ONLY_KEY)), v -> {
            boolean on = !FeatureFlags.get(activity, FeatureFlags.READ_ONLY_KEY);
            String cmd = on ? "panel_readonly_on" : "panel_readonly_off";
            if (on) confirm(activity.getString(R.string.diag_read_only_sw), activity.getString(R.string.diag_confirm_generic),
                    activity.getString(R.string.diag_confirm), () -> runRemote(cmd, "status.json", obj -> requestStatusRefresh(null)));
            else runRemote(cmd, "status.json", obj -> requestStatusRefresh(null));
        });
        content.addView(readOnlyBtn);
        content.addView(label(R.string.diag_root_off_safe, DesignTokens.SMALL_SP, DesignTokens.MUTED));
        addActionRow(button(R.string.diag_exit_read_only, v -> confirmExitReadOnly()),
                button(R.string.diag_clear_fallback, v -> runRemote("panel_clear_fallback", "status.json", obj -> requestStatusRefresh(null))));

        content.addView(label(R.string.diag_sim_section, DesignTokens.BODY_SP, DesignTokens.WARN));
        addActionRow(button(R.string.diag_sim_l2, v -> runRemote("panel_do_sim_l2", "status.json", obj -> requestStatusRefresh(this::renderPathsStatus))),
                button(R.string.diag_l2_policy_probe, v -> runRemote("panel_l2_probe", "action.json", obj -> showActionDialog(obj))));
        addActionRow(button(R.string.diag_sim_l3, v -> runRemote("panel_do_sim_l3", "status.json", obj -> requestStatusRefresh(this::renderPathsStatus))),
                button(R.string.diag_sim_recover, v -> runRemote("panel_do_sim_clear", "status.json", obj -> requestStatusRefresh(this::renderPathsStatus))));

        circuitBox = label("", DesignTokens.SMALL_SP, DesignTokens.TEXT);
        content.addView(circuitBox);
        watchBox = label("", DesignTokens.SMALL_SP, DesignTokens.TEXT);
        content.addView(watchBox);
        content.addView(label(R.string.diag_audit_title, DesignTokens.BODY_SP, DesignTokens.MUTED));
        LinearLayout auditList = column();
        auditBox = label("", DesignTokens.SMALL_SP, DesignTokens.MUTED);
        auditList.addView(auditBox);
        content.addView(auditList);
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
            statusBox.setTextColor(s.optBoolean("readOnly") || s.optString("level").startsWith("L3") ? DesignTokens.WARN : DesignTokens.OK);
        }
        if (capsBox != null) {
            capsBox.setText(activity.getString(R.string.diag_level_caps_fmt, s.optString("level"), s.optInt("uid"),
                    yesNo(s.optBoolean("am")), yesNo(s.optBoolean("pm")), yesNo(s.optBoolean("dumpsys")),
                    yesNo(s.optBoolean("ping")), yesNo(s.optBoolean("logcat")), yesNo(s.optBoolean("settings")),
                    s.optString("detail") + " | transport=" + s.optString("transport")));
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
            auditBox.setText(ab.length() == 0 ? activity.getString(R.string.diag_empty) : ab.toString());
        }
    }

    private void postFocusByTag(String tag) {
        View v = root != null ? root.findViewWithTag(tag) : null;
        if (v != null) v.requestFocus();
    }

    private String yesNo(boolean v) { return activity.getString(v ? R.string.diag_on : R.string.diag_off); }

    // ---------------- DEBLOAT ----------------
    private void renderDebloat() {
        content.addView(label(R.string.diag_debloat_intro, DesignTokens.SMALL_SP, DesignTokens.MUTED));
        content.addView(buttonText(onOffText(R.string.diag_tab_debloat, FeatureFlags.get(activity, FeatureFlags.DEBLOAT_REVIEW)), v -> {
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
        }));
        addActionRow(button(R.string.diag_debloat_scan, v -> runRemote("panel_debloat_scan", "debloat.json", obj -> renderDebloatResults(obj))),
                button(R.string.diag_gate_selfcheck, v -> runRemote("panel_debloat_gates", "gates.json", obj -> renderGateResults(obj))));
        addActionRow(button(R.string.diag_debloat_deny, v -> showDenyEditor()),
                button(R.string.diag_debloat_restore_all, v -> confirm(activity.getString(R.string.diag_debloat_restore_all),
                        activity.getString(R.string.diag_restore_all_confirm_msg),
                        activity.getString(R.string.diag_confirm), () -> runRemote("panel_debloat_restore_all", "action.json", obj -> {
                            showActionDialog(obj); runRemote("panel_debloat_scan", "debloat.json", d -> renderDebloatResults(d));
                        }))));
        gateBox = label("", DesignTokens.SMALL_SP, DesignTokens.TEXT);
        gateBox.setBackground(round(DesignTokens.CARD, DesignTokens.CARD_RADIUS));
        gateBox.setVisibility(View.GONE);
        content.addView(gateBox);
        debloatSummary = label(R.string.diag_debloat_flag_off_hint, DesignTokens.SMALL_SP, DesignTokens.WARN);
        content.addView(debloatSummary);
        debloatExtra = column();
        content.addView(debloatExtra);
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
        LinearLayout box = column();
        box.setPadding(dp(16), dp(8), dp(16), dp(8));
        box.addView(label(activity.getString(R.string.diag_item_state_fmt, d.label, d.pkg,
                d.gateOk ? activity.getString(R.string.diag_gate_pass) : activity.getString(R.string.diag_gate_block) + ":" + d.gate,
                d.lastUsed > 0 ? String.valueOf(d.lastUsed) : activity.getString(R.string.diag_never_used)), DesignTokens.BODY_SP, DesignTokens.TEXT));
        AlertDialog.Builder b = new AlertDialog.Builder(activity).setTitle(d.label).setView(box)
                .setNegativeButton(R.string.diag_cancel, null);
        if (d.enabled && d.gateOk && flagOn) {
            b.setPositiveButton(R.string.diag_confirm, (dlg, w) -> confirm(d.pkg,
                    activity.getString(R.string.diag_debloat_confirm_msg, d.pkg),
                    activity.getString(R.string.diag_confirm), () -> runRemote("panel_debloat_disable:" + d.pkg, "action.json", o -> {
                        showActionDialog(o); runRemote("panel_debloat_scan", "debloat.json", this::renderDebloatResults);
                    })));
        }
        AlertDialog dialog = b.create();
        dialog.setOnShowListener(x -> dialog.getButton(AlertDialog.BUTTON_NEGATIVE).post(() -> dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()));
        dialog.show();
    }

    private void showDenyEditor() {
        final EditText et = new EditText(activity);
        et.setSingleLine(false); et.setTextColor(DesignTokens.TEXT); et.setTextSize(DesignTokens.BODY_SP);
        et.setHint(R.string.diag_debloat_deny_hint);
        runRemote("panel_debloat_scan", "debloat.json", obj -> main.post(() -> {
            et.setText(obj.optString("customDeny", "")); et.setSelection(et.getText().length());
        }));
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(R.string.diag_debloat_deny)
                .setMessage(R.string.diag_debloat_deny_hint).setView(et)
                .setPositiveButton(R.string.diag_confirm, (d, w) -> {
                    String b64 = android.util.Base64.encodeToString(et.getText().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
                    runRemote("panel_debloat_deny:" + b64, "action.json", o -> {
                        toast(R.string.diag_debloat_deny_saved); runRemote("panel_debloat_scan", "debloat.json", this::renderDebloatResults);
                    });
                }).setNegativeButton(R.string.diag_cancel, null).create();
        dialog.setOnShowListener(x -> dialog.getButton(AlertDialog.BUTTON_NEGATIVE).post(() -> dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()));
        dialog.show();
    }

    // ---------------- PROFILE & STORAGE ----------------
    private void renderProfile() {
        content.addView(label(R.string.diag_profile_intro, DesignTokens.SMALL_SP, DesignTokens.MUTED));
        addActionRow(button(R.string.diag_profile_scan, v -> {
            if (!FeatureFlags.get(activity, FeatureFlags.APP_PROFILES)) {
                confirm(activity.getString(R.string.diag_tab_profile),
                        activity.getString(R.string.diag_ff_high_risk_confirm, activity.getString(R.string.diag_profile_scan)),
                        activity.getString(R.string.diag_on), () -> {
                            FeatureFlags.set(activity, FeatureFlags.APP_PROFILES, true);
                            activity.sendCommandFromPanel("sync_backend");
                            runRemote("panel_profiles", "profiles.json", obj -> renderProfileResults(obj, null));
                        });
            } else runRemote("panel_profiles", "profiles.json", obj -> renderProfileResults(obj, null));
        }), button(R.string.diag_storage_scan, v -> {
            if (!FeatureFlags.get(activity, FeatureFlags.STORAGE_SCAN)) {
                FeatureFlags.set(activity, FeatureFlags.STORAGE_SCAN, true);
                activity.sendCommandFromPanel("sync_backend");
            }
            runRemote("panel_storage", "storage.json", obj -> renderProfileResults(null, obj));
        }));
        profilesArea = column(); content.addView(profilesArea);
        storageArea = column(); content.addView(storageArea);
    }

    private void renderProfileResults(JSONObject prof, JSONObject st) {
        if (prof != null && profilesArea != null) {
            profilesArea.removeAllViews();
            final JSONArray arr = prof.optJSONArray("items");
            final int n = arr == null ? 0 : arr.length();
            if (!prof.optBoolean("enabled") || n == 0) {
                profilesArea.addView(label(prof.optString("note", "").equals("feature_flag_off") ? activity.getString(R.string.diag_quick_flags_off) : activity.getString(R.string.diag_empty),
                        DesignTokens.BODY_SP, DesignTokens.MUTED));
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
                    String pkg = p.optString("pkg");
                    AlertDialog.Builder b = new AlertDialog.Builder(activity).setTitle(p.optString("label"))
                            .setMessage(activity.getString(R.string.diag_profile_row_fmt, pkg, p.optString("tags"),
                                    p.optString("action"), p.optInt("procs"), p.optInt("fgSvc"), p.optInt("cacheMiB")))
                            .setNegativeButton(R.string.diag_cancel, null);
                    if (FeatureFlags.get(activity, FeatureFlags.BG_LIMIT_ADVICE)) {
                        b.setPositiveButton(R.string.diag_bg_limit_action, (d, w) -> confirm(activity.getString(R.string.diag_bg_limit_action),
                                activity.getString(R.string.diag_bg_limit_confirm, pkg), activity.getString(R.string.diag_confirm),
                                () -> runRemote("panel_bg_limit:" + pkg, "action.json", o -> showActionDialog(o))));
                    }
                    AlertDialog dlg = b.create();
                    dlg.setOnShowListener(x -> dlg.getButton(AlertDialog.BUTTON_NEGATIVE).post(() -> dlg.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()));
                    dlg.show();
                });
                profilesArea.addView(lv, new LinearLayout.LayoutParams(-1, dp(300)));
            }
        }
        if (st != null && storageArea != null) {
            storageArea.removeAllViews();
            storageArea.addView(label(activity.getString(R.string.diag_storage_summary_fmt,
                    st.optLong("freeMiB"), st.optLong("totalMiB"), st.optLong("cacheSumMiB"),
                    st.optInt("residueCount"), st.optInt("denied")), DesignTokens.BODY_SP, DesignTokens.TEXT));
            final JSONArray arr = st.optJSONArray("items");
            final int n = arr == null ? 0 : arr.length();
            if (n == 0) storageArea.addView(label(R.string.diag_empty, DesignTokens.BODY_SP, DesignTokens.MUTED));
            else {
                ListView lv = buildRowList(n, position -> {
                    JSONObject it = arr.optJSONObject(position);
                    return activity.getString(R.string.diag_storage_row_fmt, it.optString("label"),
                            it.optLong("cacheMiB"), it.optLong("dataMiB"), it.optLong("apkMiB"));
                }, position -> { });
                storageArea.addView(lv, new LinearLayout.LayoutParams(-1, dp(260)));
            }
        }
    }

    // ---------------- HEALTH ----------------
    private void renderHealth() {
        content.addView(label(R.string.diag_health_intro, DesignTokens.SMALL_SP, DesignTokens.MUTED));
        content.addView(button(R.string.diag_net_probe, v -> runRemote("panel_network", "network.json", obj -> renderNetwork(obj))));
        netLabel = label(R.string.diag_unavailable, DesignTokens.BODY_SP, DesignTokens.TEXT);
        content.addView(netLabel);
        dnsLabel = label(R.string.diag_unavailable, DesignTokens.BODY_SP, DesignTokens.MUTED);
        content.addView(dnsLabel);
        content.addView(button(R.string.diag_dns_set_btn, v -> showDnsEditor()));

        content.addView(button(R.string.diag_thermal_btn, v -> runRemote("panel_thermal", "action.json", obj -> {
            String extra = obj.optString("extra", "");
            int patrol = 60;
            try { if (extra.startsWith("patrolSec=")) patrol = Integer.parseInt(extra.substring(9).trim()); } catch (Exception ignored) {}
            thermalLabel.setText(activity.getString(R.string.diag_two_lines, obj.optString("message"), activity.getString(R.string.diag_thermal_patrol_fmt, 0, patrol)));
        })));
        thermalLabel = label("", DesignTokens.SMALL_SP, DesignTokens.TEXT);
        content.addView(thermalLabel);

        content.addView(button(R.string.diag_syslog_btn, v -> runRemote("panel_syslogs", "syslogs.json", obj -> renderSyslogs(obj))));
        syslogLabel = label(R.string.diag_crash_vs_syslog, DesignTokens.SMALL_SP, DesignTokens.MUTED);
        content.addView(syslogLabel);
        sysLogsArea = column(); content.addView(sysLogsArea);

        addActionRow(button(R.string.diag_afr_detect, v -> runRemote("panel_afr", "afr.json", obj -> renderAfr(obj))),
                button(R.string.diag_afr_set_entry, v -> showAfrChooser()));
        afrLabel = label("", DesignTokens.SMALL_SP, DesignTokens.TEXT);
        content.addView(afrLabel);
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
        et.setSingleLine(true); et.setTextColor(DesignTokens.TEXT); et.setHint(R.string.diag_dns_dialog_hint);
        et.setText(R.string.diag_dns_off_value); et.setSelection(et.getText().length());
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(R.string.diag_dns_set_btn)
                .setMessage(R.string.diag_dns_dialog_hint).setView(et)
                .setPositiveButton(R.string.diag_confirm, (d, w) -> {
                    String v = et.getText().toString().trim();
                    confirm(activity.getString(R.string.diag_dns_set_btn), activity.getString(R.string.diag_dns_confirm_fmt, v),
                            activity.getString(R.string.diag_confirm), () -> {
                                String b64 = android.util.Base64.encodeToString(v.getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
                                runRemote("panel_dns_set:" + b64, "action.json", o -> { showActionDialog(o); runRemote("panel_network", "network.json", this::renderNetwork); });
                            });
                }).setNegativeButton(R.string.diag_cancel, null).create();
        dialog.setOnShowListener(x -> dialog.getButton(AlertDialog.BUTTON_NEGATIVE).post(() -> dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()));
        dialog.show();
    }

    private void renderSyslogs(JSONObject obj) {
        if (syslogLabel == null || sysLogsArea == null) return;
        syslogLabel.setText(activity.getString(R.string.diag_syslog_fmt, obj.optInt("fatal"), obj.optInt("anr"),
                obj.optInt("lmk"), obj.optInt("amKill"), obj.optInt("tvguardTag"), obj.optInt("afterClean")));
        sysLogsArea.removeAllViews();
        JSONArray lines = obj.optJSONArray("lines");
        final int n = lines == null ? 0 : lines.length();
        if (n == 0) { sysLogsArea.addView(label(R.string.diag_empty, DesignTokens.SMALL_SP, DesignTokens.MUTED)); return; }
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
            LinearLayout box = column(); box.setPadding(dp(20), dp(12), dp(20), dp(12));
            box.addView(label(R.string.diag_afr_choose, DesignTokens.BODY_SP, DesignTokens.TEXT));
            AlertDialog dlg = new AlertDialog.Builder(activity).setTitle(R.string.diag_afr_set_entry)
                    .setView(box).setNegativeButton(R.string.diag_cancel, null).create();
            for (int m = 0; m <= 2; m++) {
                final int mode = m;
                Button b = buttonText(activity.getString(R.string.diag_afr_mode_btn_fmt, m), v -> {
                    dlg.dismiss();
                    confirm(activity.getString(R.string.diag_afr_set_entry),
                            activity.getString(R.string.diag_afr_set_confirm, mode, cur),
                            activity.getString(R.string.diag_confirm), () -> runRemote("panel_afr_set:" + mode, "action.json", o -> {
                                showActionDialog(o); runRemote("panel_afr", "afr.json", this::renderAfr);
                            }));
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.setMargins(0, dp(4), 0, dp(4));
                box.addView(b, lp);
            }
            dlg.setOnShowListener(x -> dlg.getButton(AlertDialog.BUTTON_NEGATIVE).post(() -> dlg.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()));
            dlg.show();
        });
    }

    // ---------------- CRASHES / USAGE / INTRO (preserved & restyled) ----------------
    private void renderCrashes() {
        content.addView(label(R.string.diag_crash_vs_syslog, DesignTokens.SMALL_SP, DesignTokens.MUTED));
        content.addView(label(R.string.diag_export_desc, DesignTokens.BODY_SP, DesignTokens.MUTED));
        addActionRow(button(R.string.diag_export_saf, v -> export()),
                button(R.string.diag_export_private, v -> activity.exportDiagnosticsToPrivate()));
        content.addView(button(R.string.diag_clear, v -> new AlertDialog.Builder(activity)
                .setMessage(R.string.diag_clear_confirm).setNegativeButton(R.string.diag_cancel, null)
                .setPositiveButton(R.string.diag_confirm, (d, which) -> worker.execute(() -> {
                    boolean cleared = CrashJournal.clear(activity.getApplicationContext());
                    main.post(() -> { if (!closed) { toast(cleared ? R.string.diag_clear_done : R.string.diag_action_error); if (page == CRASHES) renderPage(); } });
                })).show()));
        LinearLayout list = column(); content.addView(list);
        worker.execute(() -> {
            List<File> files = CrashJournal.records(activity.getApplicationContext());
            if (!files.isEmpty()) CrashJournal.markSeen(activity.getApplicationContext(), files.get(files.size() - 1).getName());
            main.post(() -> {
                if (closed || page != CRASHES) return;
                if (files.isEmpty()) list.addView(label(R.string.diag_empty, DesignTokens.BODY_SP, DesignTokens.MUTED));
                for (int i = files.size() - 1; i >= 0; i--) {
                    final File f = files.get(i);
                    Button b = buttonText(activity.getString(R.string.diag_pair, activity.getString(R.string.diag_record),
                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(new Date(recordTime(f)))), v -> showRecord(f));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.setMargins(0, dp(2), 0, dp(2));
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
                    TextView body = label(text, DesignTokens.SMALL_SP, DesignTokens.TEXT);
                    body.setTypeface(Typeface.MONOSPACE); body.setTextIsSelectable(true);
                    body.setPadding(dp(DesignTokens.LG), dp(DesignTokens.LG), dp(DesignTokens.LG), dp(DesignTokens.LG));
                    scroller.addView(body);
                    new AlertDialog.Builder(activity).setTitle(R.string.diag_crashes).setView(scroller)
                            .setNegativeButton(R.string.diag_close, null)
                            .setNeutralButton(R.string.diag_copy_id, (d, which) -> {
                                String name = file.getName();
                                if (name.length() > 24) {
                                    ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                                    if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("TVGuard event", name.substring(20, name.length() - 4)));
                                }
                            }).show();
                });
            } catch (Exception ignored) { main.post(() -> { if (!closed) toast(R.string.diag_action_error); }); }
        });
    }

    private void renderUsage() {
        if (!preferences(activity).getBoolean("usage", false)) {
            content.addView(label(R.string.diag_usage_disabled, DesignTokens.BODY_SP, DesignTokens.MUTED));
            content.addView(button(R.string.diag_usage_settings, v -> go(SETTINGS)));
            return;
        }
        content.addView(label(R.string.diag_usage_loading, DesignTokens.BODY_SP, DesignTokens.MUTED));
        final int token = generation;
        worker.execute(() -> {
            AppUsageReader.Result result = AppUsageReader.read(activity.getApplicationContext());
            main.post(() -> {
                if (closed || page != USAGE || generation != token) return;
                content.removeAllViews();
                if (!result.available || result.items.isEmpty()) {
                    content.addView(label(result.available ? R.string.diag_empty : R.string.diag_usage_unavailable,
                            DesignTokens.BODY_SP, DesignTokens.MUTED));
                    return;
                }
                content.addView(label(R.string.diag_usage_note, DesignTokens.SMALL_SP, DesignTokens.MUTED));
                ListView list = buildRowList(result.items.size(), position -> {
                    AppUsageReader.Item item = result.items.get(position);
                    String date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(item.lastUsed));
                    String detail = activity.getString(R.string.diag_usage_last, date, Math.max(0L, item.foregroundMs / 60000L));
                    boolean review = System.currentTimeMillis() - item.lastUsed >= 7 * AppUsageReader.DAY;
                    return activity.getString(review ? R.string.diag_usage_row_review : R.string.diag_usage_row,
                            review ? new Object[]{item.label, detail, activity.getString(R.string.diag_usage_review)} : new Object[]{item.label, detail});
                }, position -> { });
                content.addView(list, new LinearLayout.LayoutParams(-1, dp(420)));
                list.requestFocus();
            });
        });
    }

    private void renderIntro() {
        int[] titles = { R.string.diag_intro_title1, R.string.diag_intro_title2, R.string.diag_intro_title3 };
        int[] bodies = { R.string.diag_intro_body1, R.string.diag_intro_body2, R.string.diag_intro_body3 };
        content.addView(label(activity.getString(R.string.diag_step, step), DesignTokens.SMALL_SP, DesignTokens.MUTED));
        content.addView(label(titles[step - 1], DesignTokens.TITLE_SP, DesignTokens.TEXT));
        content.addView(label(bodies[step - 1], DesignTokens.BODY_SP, DesignTokens.MUTED));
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
        search.setTextColor(DesignTokens.TEXT); search.setHintTextColor(DesignTokens.MUTED);
        search.setHint(R.string.diag_search); search.setText(query); search.setSelection(search.getText().length());
        content.addView(search);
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
        if (!any) groups.addView(label(R.string.diag_no_match, DesignTokens.BODY_SP, DesignTokens.MUTED));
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
        groups.addView(label(desc, DesignTokens.SMALL_SP, DesignTokens.MUTED));
    }

    private String[] flagsInGroup(int g) {
        switch (g) {
            case 0: return new String[]{FeatureFlags.ROOT_ENABLED, FeatureFlags.ROOT_FALLBACK};
            case 1: return new String[]{FeatureFlags.STAGE_C_TRIM, FeatureFlags.SCHED_MAINT, FeatureFlags.MAINT_DEEP, FeatureFlags.STANDBY_MAINT, FeatureFlags.WATCHDOG_RESTART};
            case 2: return new String[]{FeatureFlags.DEBLOAT_REVIEW, FeatureFlags.APP_PROFILES, FeatureFlags.BG_LIMIT_ADVICE, FeatureFlags.STORAGE_SCAN};
            case 3: return new String[]{FeatureFlags.NETWORK_HEALTH, FeatureFlags.THERMAL_FALLBACK, FeatureFlags.LOG_ATTRIBUTION, FeatureFlags.AFR_ASSIST};
            default: return new String[]{FeatureFlags.HUD, FeatureFlags.REMOTE_SHORTCUTS, FeatureFlags.FOCUS_GLOW};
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
        groups.addView(label(isZh() ? f.descZh : f.descEn, DesignTokens.SMALL_SP, DesignTokens.MUTED));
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
        if (FeatureFlags.HUD.equals(key)) activity.setHudShown(FeatureFlags.get(activity, FeatureFlags.HUD));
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
        String fb = activity.lastFeedbackMessage();
        if (s.optBoolean("readOnly")) statusBanner.setText(R.string.diag_read_only_on_hint);
        else if (fb != null && !fb.isEmpty()) statusBanner.setText(fb);
        if (page == OVERVIEW) refreshHomeStatus(s);
    }

    private void runRemote(String cmd, String resultFile, JsonCallback cb) {
        final int pageAt = page;
        setBanner(R.string.diag_working);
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
                        main.post(() -> { if (!closed) statusBanner.setText(fb); });
                    }
                    if (f.isFile()) {
                        String text = readFileText(f);
                        if (text != null && text.length() > 2) {
                            JSONObject o = new JSONObject(text);
                            if (o.optLong("ts", 0L) >= since) {
                                main.post(() -> { if (!closed) { cb.onResult(o); } });
                                return;
                            }
                        }
                    }
                    Thread.sleep(350L);
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                catch (Throwable ignored) {}
            }
            main.post(() -> { if (!closed && page == pageAt) setBanner(R.string.diag_timeout_wait); });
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

    private void showActionToast(JSONObject obj) {
        String msg = obj.optString("message", "");
        statusBanner.setText(msg.isEmpty() ? obj.optString("code") : msg);
        toast(msg.isEmpty() ? R.string.diag_action_error : R.string.diag_last_result);
    }

    private void showActionDialog(JSONObject obj) {
        String extra = obj.optString("extra", "");
        String msg = obj.optString("message", "");
        if (!obj.optString("errorClass", "").isEmpty()) msg += "\nErrorClass: " + obj.optString("errorClass");
        if (!extra.isEmpty()) msg += "\n" + extra;
        TextView body = label(msg, DesignTokens.BODY_SP, obj.optBoolean("ok") ? DesignTokens.TEXT : DesignTokens.WARN);
        ScrollView sv = new ScrollView(activity); sv.addView(body);
        AlertDialog dlg = new AlertDialog.Builder(activity).setTitle(R.string.diag_last_result).setView(sv)
                .setPositiveButton(R.string.diag_close, null).create();
        dlg.show();
    }

    private void confirm(String title, String msg, String okLabel, ConfirmCallback cb) {
        AlertDialog d = new AlertDialog.Builder(activity).setTitle(title).setMessage(msg)
                .setPositiveButton(okLabel, (a, w) -> cb.onConfirm())
                .setNegativeButton(R.string.diag_cancel, null).create();
        // Default focus on Cancel so an accidental double-click on TV remote never triggers a risky action.
        d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_NEGATIVE).post(() -> d.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()));
        d.show();
    }

    private void setBanner(int res) { if (statusBanner != null) statusBanner.setText(res); }

    private interface RowBinder { String bind(int position); }
    private interface RowClick { void click(int position); }

    private ListView buildRowList(int count, RowBinder binder, RowClick click) {
        ListView lv = new ListView(activity);
        lv.setDivider(new ColorDrawable(DesignTokens.FOCUS)); lv.setDividerHeight(dp(2));
        lv.setBackground(round(DesignTokens.CARD, DesignTokens.CARD_RADIUS));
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
        row.setTextSize(DesignTokens.BODY_SP); row.setTextColor(DesignTokens.TEXT);
        row.setPadding(dp(DesignTokens.MD), dp(DesignTokens.SM), dp(DesignTokens.MD), dp(DesignTokens.SM));
        row.setFocusable(true); row.setClickable(true);
        row.setBackground(rowBackground());
        row.setOnFocusChangeListener((v, f) -> { scaleButton(v, f ? DesignTokens.FOCUS_SCALE : 1f); if (f) scrollIntoView(v); });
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

    private StateListDrawable rowBackground() {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, round(DesignTokens.FOCUS_PRESSED, DesignTokens.CARD_RADIUS));
        states.addState(new int[]{android.R.attr.state_focused}, focusDrawable());
        states.addState(new int[]{}, round(DesignTokens.CARD, DesignTokens.CARD_RADIUS));
        return states;
    }

    private android.graphics.drawable.Drawable focusDrawable() {
        GradientDrawable inner = round(DesignTokens.FOCUS, DesignTokens.PILL_RADIUS);
        inner.setStroke(dp(DesignTokens.FOCUS_RING_DP), DesignTokens.ACCENT);
        if (!glowEnabled) return inner;
        // Layered halo ring: no software layer / offscreen bitmap required.
        GradientDrawable halo = round(0x2269d7ff, DesignTokens.PILL_RADIUS + 4);
        halo.setStroke(dp(DesignTokens.HALO_RING_DP), 0x6669d7ff);
        LayerDrawable layers = new LayerDrawable(new android.graphics.drawable.Drawable[]{halo, inner});
        int inset = dp(4);
        layers.setLayerInset(1, inset, inset, inset, inset);
        return layers;
    }

    private Button button(int text, View.OnClickListener listener) { return buttonText(activity.getString(text), listener); }

    private Button buttonText(String text, View.OnClickListener listener) {
        Button b = new Button(activity);
        b.setText(text); b.setTextSize(DesignTokens.BODY_SP); b.setTextColor(DesignTokens.TEXT);
        b.setAllCaps(false); b.setMinHeight(dp(DesignTokens.MIN_TOUCH_DP)); b.setFocusable(true); b.setClickable(true);
        b.setStateListAnimator(null);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, round(DesignTokens.FOCUS_PRESSED, DesignTokens.PILL_RADIUS));
        states.addState(new int[]{android.R.attr.state_focused}, focusDrawable());
        GradientDrawable sel = round(DesignTokens.FOCUS, DesignTokens.PILL_RADIUS);
        sel.setStroke(dp(1), DesignTokens.ACCENT);
        states.addState(new int[]{android.R.attr.state_selected}, sel);
        states.addState(new int[]{}, boxBg(0xFF1F3144, 0xFF314B63, DesignTokens.PILL_RADIUS, 1));
        b.setBackground(states);
        b.setOnFocusChangeListener((v, focus) -> { scaleButton(v, focus ? DesignTokens.FOCUS_SCALE : 1f); if (focus) scrollIntoView(v); });
        b.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) scaleButton(v, DesignTokens.PRESS_SCALE);
            else if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL)
                scaleButton(v, v.isFocused() ? DesignTokens.FOCUS_SCALE : 1f);
            return false;
        });
        b.setOnKeyListener((v, key, e) -> {
            if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) scaleButton(v, DesignTokens.PRESS_SCALE);
                else if (e.getAction() == KeyEvent.ACTION_UP) scaleButton(v, v.isFocused() ? DesignTokens.FOCUS_SCALE : 1f);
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
        private DiagnosticMetrics.Sample[] samples = new DiagnosticMetrics.Sample[0];
        Sparkline(Context c, int kind, String placeholder) {
            super(c); this.kind = kind; this.placeholder = placeholder == null ? "" : placeholder;
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            placeholderPaint.setColor(DesignTokens.MUTED);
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
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2f); paint.setColor(DesignTokens.ACCENT);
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

package com.kmdgc.c2guard;

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.display.DisplayManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.RouteInfo;
import android.os.Build;
import android.os.PowerManager;
import android.view.Display;

import java.io.BufferedReader;
import java.io.FileReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Android-side read-only collectors for network health, thermal fallback, system log attribution and AFR. */
final class SystemInsights {
    static final class NetworkReport {
        NetworkHealth.Summary summary;
        String note = "";
        long elapsedAt;
        String toJson() { return summary == null ? "{}" : summary.toJson(); }
    }

    static final class AfrInfo {
        double screenFps = Double.NaN, contentFps = Double.NaN;
        String afrMode = "unavailable", verdict = "NO_CONTENT_FPS";
        String toJson() {
            return JsonLite.object().putNumber("screenFps", screenFps).putNumber("contentFps", contentFps)
                    .put("afrMode", afrMode).put("verdict", verdict).finish();
        }
    }

    private static volatile float lastKnownNetworkMs = Float.NaN;

    static float lastKnownNetworkMs() { return lastKnownNetworkMs; }

    static NetworkReport probeNetwork(Context context, BackendCoordinator bc) {
        Context app = context.getApplicationContext();
        NetworkReport out = new NetworkReport();
        if (!FeatureFlags.get(app, FeatureFlags.NETWORK_HEALTH)) {
            out.note = "feature_flag_off"; return out;
        }
        String gw = gatewayAddress(app);
        NetworkHealth.PingStat gs = new NetworkHealth.PingStat(), ds = new NetworkHealth.PingStat();
        if (gw != null && gw.length() > 0) {
            CommandTypes.CmdResult pr = bc.execute(new CommandTypes.CommandRequest(CommandTypes.Op.PING_HOST, gw, "", 4, 12000L, 0));
            if (pr.ok() || pr.out.length() > 0) gs = NetworkHealth.parsePing(pr.out);
            else out.note = "gateway_ping_via_backend_failed:" + pr.errorClass.name() + " ";
        } else out.note = "gateway_not_found ";
        String dnsHost = "223.5.5.5";
        CommandTypes.CmdResult dr = bc.execute(new CommandTypes.CommandRequest(CommandTypes.Op.PING_HOST, dnsHost, "", 4, 12000L, 0));
        if (dr.ok() || dr.out.length() > 0) ds = NetworkHealth.parsePing(dr.out);

        // Read-only fallback for DNS reachability when ADB ping is unavailable; clearly marked as TCP fallback.
        if (!ds.ok()) {
            float tcp = tcpProbeMs(dnsHost, 53, 1500);
            if (!Float.isNaN(tcp)) { ds.avgMs = tcp; ds.jitterMs = 0f; ds.lossPct = 0f; out.note += "dns_tcp_fallback "; }
        }
        long d0 = System.currentTimeMillis();
        try { InetAddress.getByName("www.qq.com"); } catch (Exception ignored) {}
        float dnsResolve = System.currentTimeMillis() - d0;
        float bestJit = Float.isNaN(gs.jitterMs) ? ds.jitterMs : (Float.isNaN(ds.jitterMs) ? gs.jitterMs : Math.max(gs.jitterMs, ds.jitterMs));
        float worstLoss = Float.isNaN(gs.lossPct) ? ds.lossPct : (Float.isNaN(ds.lossPct) ? gs.lossPct : Math.max(gs.lossPct, ds.lossPct));
        String verdict = NetworkHealth.verdict(gs.avgMs, ds.avgMs, bestJit, worstLoss);
        out.summary = new NetworkHealth.Summary(gs.avgMs, ds.avgMs, bestJit, worstLoss, dnsResolve, verdict);
        out.elapsedAt = android.os.SystemClock.elapsedRealtime();
        float metric = !Float.isNaN(gs.avgMs) ? gs.avgMs : ds.avgMs;
        lastKnownNetworkMs = metric;
        app.getSharedPreferences("tvguard_backend_state", Context.MODE_PRIVATE).edit()
                .putInt("net_lat_bits", Float.floatToRawIntBits(metric)).putString("net_last_json", out.summary.toJson())
                .putLong("net_last_at", System.currentTimeMillis()).apply();
        try {
            new KeyValueFile(new java.io.File(app.getFilesDir(), "diagnostics"), "runtime_flags.properties").set("net_ms", Float.toString(metric));
            CrossProcessLock.atomicWrite(new java.io.File(app.getFilesDir(), "diagnostics/network_last.json"), out.summary.toJson());
        } catch (Throwable ignored) {}
        return out;
    }

    static String lastNetworkSummaryJson(Context c) {
        try {
            java.io.File f = new java.io.File(c.getApplicationContext().getFilesDir(), "diagnostics/network_last.json");
            if (f.isFile()) {
                byte[] b = new byte[(int) Math.min(65536L, f.length())];
                try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                    int n = in.read(b); if (n > 0) return new String(b, 0, n, java.nio.charset.StandardCharsets.UTF_8);
                }
            }
        } catch (Throwable ignored) {}
        return c.getSharedPreferences("tvguard_backend_state", Context.MODE_PRIVATE).getString("net_last_json", "");
    }

    private static float tcpProbeMs(String host, int port, int timeoutMs) {
        long t0 = System.currentTimeMillis();
        try (Socket s = new Socket()) { s.connect(new InetSocketAddress(host, port), timeoutMs); return (float) (System.currentTimeMillis() - t0); }
        catch (Exception e) { return Float.NaN; }
    }

    static String gatewayAddress(Context app) {
        try {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null && Build.VERSION.SDK_INT >= 23) {
                Network n = cm.getActiveNetwork();
                LinkProperties lp = n == null ? null : cm.getLinkProperties(n);
                if (lp != null) for (RouteInfo r : lp.getRoutes()) {
                    if (r.getGateway() != null && r.getGateway() instanceof Inet4Address && (r.getDestination() == null || r.getDestination().getPrefixLength() == 0))
                        return r.getGateway().getHostAddress();
                }
            }
        } catch (Throwable ignored) {}
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/net/route"))) {
            String line; while ((line = br.readLine()) != null) {
                String[] p = line.trim().split("\\s+");
                if (p.length > 3 && "00000000".equals(p[1])) {
                    long v = Long.parseLong(p[2], 16);
                    return (v & 255) + "." + ((v >> 8) & 255) + "." + ((v >> 16) & 255) + "." + ((v >> 24) & 255);
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    static String thermalFallbackSummary(Context context, BackendCoordinator bc) {
        Context app = context.getApplicationContext();
        StringBuilder sb = new StringBuilder();
        int status = -1;
        try {
            PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
            if (pm != null && Build.VERSION.SDK_INT >= 29) status = pm.getCurrentThermalStatus();
        } catch (Throwable ignored) {}
        sb.append("PowerManager thermalStatus=").append(status);
        boolean enabled = FeatureFlags.get(app, FeatureFlags.THERMAL_FALLBACK);
        if (enabled) {
            CommandTypes.CmdResult r = bc.execute(new CommandTypes.CommandRequest(CommandTypes.Op.DUMP_THERMAL, "", "", 0, 7000L, 0));
            if (r.ok() && !r.out.contains("Can't find service")) {
                Matcher st = Pattern.compile("Thermal Status:\\s*(\\d+)").matcher(r.out);
                if (st.find()) sb.append(" | thermalservice.status=").append(st.group(1));
                Matcher hal = Pattern.compile("HAL Ready:\\s*(\\w+)").matcher(r.out);
                if (hal.find()) sb.append(" | HAL=").append(hal.group(1));
                sb.append(" | thermalservice fallback OK");
            } else sb.append(" | thermalservice fallback unavailable: ").append(r.errorClass.name());
        } else sb.append(" | thermalservice fallback switch OFF");
        return sb.toString();
    }

    static SystemLogFilter.Result collectSystemLogs(Context context, BackendCoordinator bc) {
        Context app = context.getApplicationContext();
        CommandTypes.CmdResult r = bc.execute(new CommandTypes.CommandRequest(CommandTypes.Op.LOGCAT_SYSTEM, "", "", 0, 10000L, 0));
        String raw = r.ok() ? r.out : "";
        if (raw.length() == 0) {
            AtomicRefProcess a = new AtomicRefProcess();
            ProcessRunner.Run run = ProcessRunner.run(Arrays.asList("logcat", "-d", "-v", "threadtime", "-t", "500"), 8000L, 300000, a.ref);
            raw = run.out;
            bc.audit.record(new CommandAudit.Entry("local_logcat_fallback", "logcat.read", "local logcat fallback", 8000L, 0, 1,
                    run.code, run.durationMs, run.timedOut, run.code == 0 ? CommandTypes.ErrorClass.NONE : CommandTypes.ErrorClass.NON_ZERO_EXIT, "fallback_app_uid"));
        }
        CleanReportStore.Entry latest = bc.cleanReports.latest();
        long lastClean = latest == null ? 0L : latest.ts;
        SystemLogFilter.Result res = SystemLogFilter.filter(raw, lastClean, System.currentTimeMillis());
        if (!app.getSharedPreferences(FeatureFlags.PREFS_NAME, Context.MODE_PRIVATE).getBoolean(FeatureFlags.LOG_ATTRIBUTION, true)) {
            // Flag only suppresses attribution analysis in UI/export; key filtered log lines remain bounded.
        }
        return res;
    }

    private static final class AtomicRefProcess {
        final java.util.concurrent.atomic.AtomicReference<Process> ref = new java.util.concurrent.atomic.AtomicReference<>();
    }

    static AfrInfo afrInfo(Context context, BackendCoordinator bc) {
        AfrInfo info = new AfrInfo();
        Context app = context.getApplicationContext();
        try {
            DisplayManager dm = (DisplayManager) app.getSystemService(Context.DISPLAY_SERVICE);
            Display[] ds = dm == null ? null : dm.getDisplays();
            if (ds != null && ds.length > 0) info.screenFps = ds[0].getRefreshRate();
        } catch (Throwable ignored) {}
        CommandTypes.CmdResult d = bc.execute(new CommandTypes.CommandRequest(CommandTypes.Op.DUMP_DISPLAY, "", "", 0, 9000L, 0));
        if (d.ok()) {
            Matcher m = Pattern.compile("mActiveSfDisplayMode=DisplayMode\\{[^}]*?refreshRate=([0-9.]+)").matcher(d.out);
            if (m.find()) info.screenFps = Double.parseDouble(m.group(1));
            else {
                Matcher m2 = Pattern.compile("refreshRate=([0-9.]+)").matcher(d.out);
                if (m2.find()) info.screenFps = Double.parseDouble(m2.group(1));
            }
        }
        CommandTypes.CmdResult mp = bc.execute(new CommandTypes.CommandRequest(CommandTypes.Op.DUMP_MEDIA_PLAYER, "", "", 0, 9000L, 0));
        if (mp.ok()) {
            Matcher m = Pattern.compile("(?:frame-rate|framerate|frameRate|fps|mFrameRate)[^0-9]{0,10}([0-9]+(?:\\.[0-9]+)?)", Pattern.CASE_INSENSITIVE).matcher(mp.out);
            while (m.find()) {
                try { double v = Double.parseDouble(m.group(1)); if (v >= 5.0 && v <= 240.0) { info.contentFps = v; break; } } catch (Exception ignored) {}
            }
        }
        DebloatManager dm = new DebloatManager(app, bc);
        info.afrMode = dm.readAfrMode();
        info.verdict = DisplayAfr.assess(info.contentFps, info.screenFps);
        return info;
    }

    private SystemInsights() {}
}

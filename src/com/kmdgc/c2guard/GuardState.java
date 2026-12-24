package com.kmdgc.c2guard;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 不可变状态快照：引擎线程一次生成，UI 线程只读。
 */
final class GuardState implements java.io.Serializable {
    private static final long serialVersionUID = 1L;
    final Map<String, String> kv;
    final List<float[]> history;

    GuardState(Map<String, String> kv, List<float[]> history) {
        this.kv = Collections.unmodifiableMap(new HashMap<>(kv));
        this.history = Collections.unmodifiableList(history);
    }

    String get(String key, String def) {
        String v = kv.get(key);
        return v == null || v.length() == 0 ? def : v;
    }

    long num(String key, long def) {
        try { return Long.parseLong(get(key, String.valueOf(def)).trim()); } catch (Exception e) { return def; }
    }

    static String commandLabel(String command) {
        if ("refresh".equals(command)) return "立即刷新";
        if ("shz_selftest".equals(command)) return "Shizuku 自检";
        if ("bt_connect".equals(command)) return "连接音箱";
        if ("pause".equals(command)) return "暂停守护";
        if ("resume".equals(command)) return "恢复守护";
        if ("bt_auto_on".equals(command) || "bt_auto_off".equals(command)) return "切换自动回连";
        if ("release".equals(command)) return "内存体检";
        if ("clean_cached".equals(command)) return "去清后台";
        if ("reload".equals(command)) return "重读参数";
        if ("report".equals(command)) return "生成报告";
        if ("restart_guard".equals(command)) return "重载巡检";
        return command;
    }

    static String signedMiB(float dkb) {
        long mib = Math.round(Math.abs(dkb) / 1024.0);
        if (mib == 0L) return "±0 MiB";
        return (dkb > 0f ? "+" : "-") + mib + " MiB";
    }

    static String signedShortMb(long mb) {
        if (mb == 0) return "±0 MiB";
        return (mb > 0 ? "+" : "") + mb + " MiB";
    }

    static String c2StateLabel(String s) {
        if ("running".equals(s)) return "运行中";
        if ("restarting".equals(s)) return "重启中";
        if ("stopped".equals(s)) return "已停止";
        return s;
    }

    static String shortApp(String p) {
        if (p == null || p.length() == 0 || "unknown".equals(p) || "none".equals(p)) return "桌面";
        if (p.contains("c2guard")) return "流畅守护面板";
        if (p.contains("orchard")) return "Aerial 屏保";
        if (p.contains("airplay")) return "AirPlay 投屏";
        if (p.contains("hpplay")) return "乐播投屏";
        if (p.contains("mediashell")) return "Chromecast 投屏";
        if (p.contains("kodi")) return "Kodi";
        if (p.contains("netflix")) return "Netflix";
        if (p.contains("youtube")) return "YouTube";
        if (p.contains("filmlytv")) return "Filmly";
        if (p.contains("dangbei")) return "当贝";
        if (p.contains("himovceie") || p.contains("huawei")) return "华为投屏";
        if (p.contains("mytv.dv")) return "myDV";
        if (p.contains("vending")) return "Play商店";
        if (p.contains("miguvideo")) return "咪咕视频";
        if (p.contains("anime")) return "Animeko";
        if (p.contains("bili")) return "B 站";
        if (p.contains("launcher") || p.contains("tv.launcher")) return "电视桌面";
        return p.length() > 10 ? p.substring(0, 10) : p;
    }

    static boolean isBtTerminal(String r) {
        return "connected".equals(r) || "already_connected".equals(r) || "connect_timeout".equals(r)
                || "connect_rejected".equals(r) || "speaker_not_bonded".equals(r)
                || "bluetooth_off_or_unavailable".equals(r) || "a2dp_proxy_failed".equals(r)
                || (r != null && r.startsWith("connect_error"));
    }

    static String btDoneLabel(String r) {
        if ("connected".equals(r) || "already_connected".equals(r)) return "蓝牙音箱已连接";
        if ("connect_timeout".equals(r)) return "音箱连接超时，请确认音箱已开机";
        if ("connect_rejected".equals(r)) return "音箱拒绝了连接请求";
        if ("speaker_not_bonded".equals(r)) return "音箱尚未在电视系统蓝牙里配对";
        if ("bluetooth_off_or_unavailable".equals(r)) return "蓝牙未开启或不可用";
        if ("a2dp_proxy_failed".equals(r)) return "A2DP 音频服务不可用";
        return "音箱连接失败，请稍后重试";
    }

    static String btResultLabel(String r) {
        if (r == null || r.length() == 0) return "";
        if (r.equals("connected") || r.equals("already_connected")) return "上次回连：已连接";
        if (r.equals("connect_requested")) return "正在连接…";
        if (r.equals("connect_timeout")) return "连接超时";
        if (r.equals("connect_rejected")) return "连接被拒绝";
        if (r.equals("speaker_not_bonded")) return "音箱未配对";
        if (r.equals("bluetooth_off_or_unavailable")) return "蓝牙不可用";
        if (r.equals("a2dp_proxy_failed")) return "A2DP 不可用";
        if (r.startsWith("connect_error")) return "连接失败";
        return r;
    }

    static String actionLabel(String a) {
        if ("boot".equals(a)) return "启动巡检";
        if ("audit".equals(a)) return "内存体检";
        if ("goto_sys_clean".equals(a)) return "清理引导";
        if ("pressure_remind".equals(a)) return "承压提醒";
        if ("clean_cached".equals(a)) return "清理引导";
        if ("bluetooth_connect".equals(a)) return "连接音箱";
        if ("bt_pick".equals(a)) return "选择音箱";
        if ("paused".equals(a)) return "暂停提醒";
        if ("resumed".equals(a)) return "恢复提醒";
        if ("refreshed".equals(a)) return "刷新数据";
        if ("set_cfg".equals(a)) return "更新参数";
        if ("reloaded".equals(a)) return "重读参数";
        if ("report".equals(a)) return "生成报告";
        if ("shz_clean".equals(a)) return "Shizuku 清理";
        if ("shz_auth".equals(a)) return "Shizuku 授权";
        if ("restart_guard".equals(a)) return "重载巡检";
        if ("release_refused".equals(a)) return "体验保护";
        if ("release_deferred".equals(a)) return "延后提醒";
        if ("release_skipped".equals(a)) return "后台干净";
        if ("bt_auto_on".equals(a)) return "开启自动回连";
        if ("bt_auto_off".equals(a)) return "关闭自动回连";
        return a;
    }

    static String resultLabel(String r) {
        if (r == null || r.length() == 0) return "";
        if (r.equals("monitoring")) return "监测中";
        if (r.equals("auto_reclaim_paused")) return "承压自动提醒已暂停";
        if (r.equals("auto_reclaim_enabled")) return "承压自动提醒已开启";
        if (r.equals("metrics_updated")) return "实时指标已更新";
        if (r.equals("report_ready")) return "诊断报告已生成";
        if (r.equals("shz_ok")) return "Shizuku 通道自检正常（UID 2000）";
        if (r.equals("shz_pipe_err")) return "Shizuku shell 管道异常";
        if (r.equals("shz_req_sent")) return "已发送 Shizuku 授权弹窗";
        if (r.equals("shz_req_fail")) return "Shizuku 授权发起失败";
        if (r.equals("shz_not_running")) return "Shizuku 服务未运行";
        if (r.startsWith("avail_")) return "实测内存变化已记录";
        if (r.equals("cfg_saved")) return "参数已保存并生效";
        if (r.equals("config_reloaded")) return "本地参数已重读";
        if (r.equals("restart_exec")) return "巡检引擎已重载运行";
        if (r.equals("active_media_protected")) return "播放或投屏中，已保护体验免打扰";
        if (r.equals("suggest_clean")) return "内存/Swap 承压，建议去清后台";
        if (r.equals("audit_done")) return "已定位后台占存大户";
        if (r.equals("open_app_details")) return "已打开系统详情页（请点强行停止）";
        if (r.equals("no_reclaimable_owner")) return "后台很干净，没有明显占存大户";
        if (r.equals("playback_reconnect_enabled")) return "播放时自动回连已开启";
        if (r.equals("playback_reconnect_disabled")) return "播放时自动回连已关闭";
        if (r.equals("bluetooth_connect_sent")) return "蓝牙连接请求已发送";
        if (r.startsWith("avail_")) {
            try {
                String[] q = r.split("_");
                if (q.length >= 4) {
                    long before = Long.parseLong(q[1]);
                    long after = Long.parseLong(q[3]);
                    long d = after - before;
                    String sign = d >= 0 ? "+" : "";
                    return String.format(Locale.US, "可用 %.2f→%.2f GiB（%s%d MiB）", before / 1048576f, after / 1048576f, sign, d / 1024);
                }
            } catch (Exception ignored) {}
        }
        return r.replace('_', ' ');
    }

    static String cfgErrorLabel(String code) {
        if ("emerg_lt_mem".equals(code)) return "紧急线必须小于承压提醒线，已保留原值";
        if ("range_memth".equals(code)) return "承压提醒线允许范围：96–2048 MiB";
        if ("range_emerg".equals(code)) return "紧急线允许范围：48–1536 MiB";
        if ("range_swap".equals(code)) return "交换警戒线允许范围：0–95%";
        if ("range_gain".equals(code)) return "最小回收门限允许范围：16–400 MiB";
        if ("range_cooldown".equals(code)) return "冷却时间允许范围：30–900 秒";
        if ("range_interval".equals(code)) return "巡检间隔允许范围：30–300 秒";
        if ("bad_wl_chars".equals(code)) return "包名含非法字符，已安全拦截";
        if ("bad_wl_long".equals(code)) return "白名单过长（上限 1200 字符），已拒绝";
        if ("unknown_key".equals(code) || "unknown_val".equals(code)) return "不支持的参数键或取值，未修改";
        if ("timeout".equals(code)) return "保存响应超时，请重试";
        if (code != null && code.startsWith("range_")) return "数值超出该参数的安全范围，已保留原值";
        return "未通过安全校验，已保留原值";
    }
}

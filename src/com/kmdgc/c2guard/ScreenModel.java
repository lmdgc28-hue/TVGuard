package com.kmdgc.c2guard;

import java.util.List;
import java.util.Locale;

/**
 * SHIELD 专版主界面预格式化视图模型：只在状态/设置变化时重建。
 */
final class ScreenModel {
    final String availNumText, availPctText, availSubText, availDeltaText;
    final int availDeltaKind;
    final String dmaNumText, dmaCountText, dmaDeltaText;
    final long[] stackVals = new long[4];
    final long stackTotal;

    final String[] ownerVal = new String[4];
    final String[] ownerSub = new String[4];
    final boolean[] ownerHot = new boolean[4];

    final boolean btConnected, btAutoOn, paused, statusOk;
    final String btStatusText, btDescText, btResultText;

    final String subtitleText, statusText, statusRight;
    final String legendAvail, legendDma, trendMeta, trendScaleText, lastActionLine;
    final float availAxis, dmaAxis;
    final List<float[]> history;
    final int windowN, windowStart;
    final String scaleShortText;

    final String[] diagVal = new String[4];
    final String[] diagBig = new String[4];
    final String[] diagSub = new String[4];
    final String detailLineLeft, detailLineRight;
    final String[] btnLabel = new String[8];

    static final int C_AVAIL = 0, C_DMA = 1, C_CPU = 2, C_GPU = 3, C_CPU_LOAD = 4, C_GPU_LOAD = 5, C_AERIAL = 6, C_C2 = 7, CARD_TYPES = 8;
    /** 交换已用 MiB 文本：小占用保留小数，避免 ZRAM 空闲页少时四舍/截断成 0 造成「一直为 0」错觉。 */
    static String swapUsedText(long usedKb) {
        if (usedKb <= 0L) return "0";
        if (usedKb < 1024L) return String.format(Locale.US, "%.2f", usedKb / 1024.0);
        if (usedKb < 10240L) return String.format(Locale.US, "%.1f", usedKb / 1024.0);
        return String.valueOf(Math.round(usedKb / 1024f));
    }

    static String swapPctSubText(long usedKb, long totalKb) {
        if (totalKb <= 0L) return "未启用 ZRAM";
        if (usedKb <= 0L) return "0% 已用";
        double pct = usedKb * 100.0 / totalKb;
        if (pct < 0.1) return "<0.1% 已用";
        if (pct < 10.0) return String.format(Locale.US, "%.1f%% 已用", pct);
        return Math.round(pct) + "% 已用";
    }

    static final String[] CARD_CATALOG = {"可用内存", "交换占用", "CPU 温度", "GPU 温度", "CPU 利用率", "后台占存", "屏保内存", "后台缓存数"};
    final long cpuC10, gpuC10, socC10, npuC10, cpuMhz, gpuMhz;
    final int cpuPct, gpuPct;
    final String load1Text;
    private float ratio, swR;
    private boolean swTotKbPos;
    private String coreCountText = "4 核";
    final CardData[] cards = new CardData[4];

    static final class CardData {
        final String label, val, unit, rightTop, sub;
        final float ratio;
        final int barKind, glyph;
        CardData(String label, String val, String unit, String rightTop, String sub, float ratio, int barKind, int glyph) {
            this.label = label; this.val = val; this.unit = unit; this.rightTop = rightTop; this.sub = sub;
            this.ratio = ratio; this.barKind = barKind; this.glyph = glyph;
        }
    }

    ScreenModel(GuardState st, AppSettings prefs, Palette pal, boolean detail, long nowMs) {
        history = st.history;
        int winMinutes = prefs.trendMinutes > 0 ? prefs.trendMinutes : 80;
        long avail = st.num("avail", 0L);
        long dma = st.num("dmabuf", 0L); // ZRAM 交换已用 kB（趋势副线）
        long totalKb = Math.max(1L, st.num("total_mem_kb", 3016424L));
        long swTotKb = st.num("swap_total_mb", 512L) * 1024L;
        float ratio = Colors.clamp01(avail / (float) totalKb);
        float avRatio = ratio;
        availNumText = String.format(Locale.US, "%.2f", avail / 1048576f);
        availPctText = Math.round(ratio * 100f) + "%";
        availSubText = String.format(Locale.US, "可用 %s GiB，已用 %.2f GiB", availNumText, Math.max(0L, totalKb - avail) / 1048576f);
        dmaNumText = String.valueOf(Math.round(dma / 1024f));

        int n = history.size();
        int wStart = 0;
        long nowSec = nowMs / 1000L;
        boolean hasTs = n > 0 && history.get(n - 1).length > 2 && history.get(n - 1)[2] > 0f;
        if (hasTs) {
            float cutoff = (float) (nowSec - winMinutes * 60L);
            while (wStart < n - 1 && history.get(wStart)[2] < cutoff) wStart++;
        } else {
            wStart = Math.max(0, n - Math.max(2, winMinutes * 60 / (int) Math.max(30L, st.num("interval", 60L))));
        }
        windowStart = wStart;
        windowN = Math.max(0, n - wStart);

        if (n >= 2) {
            float[] cur = history.get(n - 1);
            int backIdx = n - 1;
            if (hasTs) {
                float targetTs = cur[2] - 600f;
                while (backIdx > 0 && history.get(backIdx - 1)[2] >= targetTs) backIdx--;
            } else {
                backIdx = Math.max(0, n - 1 - Math.min(n - 1, 10));
            }
            float[] prev = history.get(backIdx);
            long spanSec = hasTs ? Math.max(0L, (long) (cur[2] - prev[2])) : Math.max(60L, st.num("interval", 60L)) * (n - 1 - backIdx);
            String dTag = spanSec >= 480L ? "10min " : ("近" + Math.max(1L, Math.round(spanSec / 60f)) + "min ");
            long dAvMb = Math.round((cur[0] - prev[0]) / 1024f);
            long dDmMb = Math.round((cur[1] - prev[1]) / 1024f);
            if (Math.abs(dAvMb) < 8) { availDeltaText = dTag + "平稳"; availDeltaKind = 0; }
            else { availDeltaText = dTag + GuardState.signedShortMb(dAvMb); availDeltaKind = dAvMb > 0 ? 1 : 2; }
            dmaDeltaText = Math.abs(dDmMb) < 4 ? "" : dTag + "Swap " + GuardState.signedShortMb(dDmMb);
        } else {
            availDeltaText = "趋势积累中"; availDeltaKind = 0; dmaDeltaText = "";
        }

        long swapMb = st.num("zram_mb", Math.round(dma / 1024f));
        long swapPct = st.num("zram_pct", 0L);
        final long swapUsedKbExact = st.num("dmabuf", swapMb * 1024L);
        final String swapValText = swapUsedText(swapUsedKbExact);
        final String swapSubText = swapPctSubText(swapUsedKbExact, swTotKb);
        long cleanMb = st.num("cleanable_mb", 0L);
        long airMb = st.num("aerial_mb", 0L);
        long cachedCnt = st.num("cached_cnt", 0L);
        long procCnt = st.num("procs_cnt", 0L);
        long cleanPkgs = st.num("cleanable_pkgs", 0L);
        stackVals[0] = airMb; stackVals[1] = cleanMb; stackVals[2] = Math.round(avail / 1024f); stackVals[3] = swapMb;
        stackTotal = Math.max(1L, stackVals[2]);

        ownerVal[0] = String.valueOf(airMb); ownerSub[0] = airMb > 0 ? "屏保驻留" : "未运行"; ownerHot[0] = false;
        ownerVal[1] = String.valueOf(cleanMb); ownerSub[1] = cleanPkgs + " 个非保护包"; ownerHot[1] = cleanMb > 400;
        ownerVal[2] = String.valueOf(Math.round(avail / 1024f)); ownerSub[2] = availPctText + " 可用"; ownerHot[2] = avail < st.num("emergth", 409600L);
        ownerVal[3] = swapValText; ownerSub[3] = swTotKb > 0 ? "已用 " + swapSubText.replace(" 已用", "") : "未启用交换"; ownerHot[3] = swTotKb > 0 && swapPct >= st.num("swapth", 85L);
        dmaCountText = swTotKb > 0 ? swapPct + "% 已用" : "未启用";

        String bts = st.get("bt_state", "UNKNOWN");
        btConnected = "CONNECTED".equals(bts);
        btAutoOn = st.num("bt_auto", 0L) == 1L;
        btStatusText = btConnected ? "已连接" : ("CONNECTING".equals(bts) ? "正在连接…" : "当前未连接");
        btDescText = btAutoOn
                ? (btConnected ? "空闲时允许断开，播放开始后自动回连" : "播放开始后自动回连，也可手动连接")
                : "自动回连已关闭，可手动连接音箱";
        btResultText = GuardState.btResultLabel(st.get("result", ""));

        paused = st.num("paused", 0L) == 1L;
        String pm = st.get("perf_mode", "balanced");
        String pmLabel = pm.equals("eco") ? "省电" : pm.equals("turbo") ? "灵敏" : "均衡";
        String exp = st.get("exp_mode", "protect");
        String expLabel = exp.equals("active") ? "积极提醒" : exp.equals("balanced") ? "均衡提醒" : "体验优先";
        subtitleText = expLabel + "，" + pmLabel + "模式，每 " + st.num("interval", 60L) + " 秒巡检";

        float availAx = Math.max(524288f, totalKb * 0.75f), dmaAx = Math.max(262144f, swTotKb);
        if (n > 0) {
            int start = windowStart;
            float maxAv = avail, maxDma = dma;
            for (int i = start; i < n; i++) {
                float[] v = history.get(i);
                if (v[0] > maxAv) maxAv = v[0];
                if (v[1] > maxDma) maxDma = v[1];
            }
            availAx = Math.max(1048576f, (float) Math.ceil(maxAv * 1.25f / 524288f) * 524288f);
            dmaAx = Math.max(524288f, (float) Math.ceil(maxDma * 1.2f / 262144f) * 262144f);
            String la = String.format(Locale.US, "可用 %.2f GiB", avail / 1048576f);
            String ld = String.format(Locale.US, "Swap %d MiB", Math.round(dma / 1024f));
            if (n - start > 1) {
                float[] first = history.get(start);
                float[] last = history.get(n - 1);
                la += " (" + GuardState.signedMiB(last[0] - first[0]) + ")";
            }
            legendAvail = la;
            legendDma = ld;
            trendScaleText = String.format(Locale.US, "可用 0–%.2f GiB，Swap 0–%d MiB，近 %d 分钟", availAx / 1048576f, Math.round(dmaAx / 1024f), winMinutes);
        } else {
            legendAvail = String.format(Locale.US, "可用内存 %.2f GiB", avail / 1048576f);
            legendDma = String.format(Locale.US, "Swap %d MiB", Math.round(dma / 1024f));
            trendScaleText = String.format(Locale.US, "刻度 可用 0–%.1fG，Swap 0–%dM", availAx / 1048576f, Math.round(dmaAx / 1024f));
        }
        availAxis = availAx;
        dmaAxis = dmaAx;
        scaleShortText = String.format(Locale.US, "近 %d 分钟，可用 0–%.2fG / Swap 0–%dM",
                winMinutes, availAx / 1048576f, Math.round(dmaAx / 1024f));

        String mediaTag = (st.num("scrcpy_est", 0L) > 0L) ? "投屏活跃保护中" : (st.num("playing", 0L) == 1L ? "媒体播放中" : "当前空闲未播放");
        trendMeta = "前台 " + GuardState.shortApp(st.get("top_app", "unknown")) + "，" + mediaTag;
        lastActionLine = "最近  " + GuardState.actionLabel(st.get("last_action", "boot")) + "：" + GuardState.resultLabel(st.get("last_result", "monitoring"));

        long memth = st.num("memth", 716800L) / 1024L;
        long swapth = st.num("swapth", 85L);
        long minGain = st.num("min_gain_mb", 120L);
        long emergth = st.num("emergth", 409600L) / 1024L;
        boolean shzOn = st.num("shz_granted", 0L) == 1L;
        diagVal[0] = "可用 <" + memth + " MiB";
        diagVal[1] = "Swap ≥ " + swapth + "%";
        diagVal[2] = "可用 < " + emergth + " MiB";
        diagVal[3] = String.format(Locale.US, "%.2f%%", st.num("guard_cpu_x100", 0L) / 100.0);
        diagBig[0] = memth + " MiB";
        diagSub[0] = shzOn ? "可用低于此线，两轮自动清" : "可用低于此线，两轮提醒";
        diagBig[1] = (swapth == 0 ? "已关闭" : swapth + "%");
        diagSub[1] = (swTotKb > 0 ? "可用偏低联动，门限 " : "无 ZRAM，自动忽略") + (swTotKb > 0 ? minGain + "M" : "");
        diagBig[2] = emergth + " MiB";
        diagSub[2] = "可用告急，免两轮确认";
        diagBig[3] = String.format(Locale.US, "%.2f%%", st.num("guard_cpu_x100", 0L) / 100.0);
        diagSub[3] = "采集开销，冷却 " + st.num("cooldown", 180L) + "s";

        detailLineLeft = shzOn ? "Shizuku 真实清理已启用，白名单与媒体会话永保" : "未启用 Shizuku，体检定位与系统强停";
        detailLineRight = "冷却 " + st.num("cooldown", 180L) + "s，门限 " + minGain + " MiB";

        // 精简 6 项 Dock（连接音箱/回连开关保留在设置中心「蓝牙音箱」分类，业务能力不变）
        btnLabel[0] = shzOn ? "立即清理" : "去清后台";
        btnLabel[1] = shzOn ? (paused ? "恢复守护" : "暂停守护") : (paused ? "恢复提醒" : "暂停提醒");
        btnLabel[2] = "诊断中心";
        btnLabel[3] = "设置中心";
        btnLabel[4] = "外观壁纸";

        cpuC10 = st.num("cpu_c10", 0L);
        gpuC10 = st.num("gpu_c10", 0L);
        socC10 = st.num("soc_c10", cpuC10);
        npuC10 = 0L;
        cpuMhz = 0L; gpuMhz = 0L;
        cpuPct = (int) Math.max(0, Math.min(100, st.num("cpu_pct", 0L)));
        gpuPct = (int) Math.max(0, Math.min(100, st.num("gpu_pct", 0L))); // thermal status
        load1Text = st.get("load1", "0.00");

        final float swTotMbF = Math.max(1f, swTotKb / 1024f);
        final float avR = avRatio, cpuR = cpuPct / 100f, swRLocal = swTotKb > 0 ? Colors.clamp01(swapUsedKbExact / (float) swTotKb) : 0f;
        this.ratio = ratio; this.swR = swRLocal; this.swTotKbPos = swTotKb > 0;
        this.coreCountText = st.num("cpu_cores", 4L) + " 核";
        final String subSwPct = String.valueOf(swapPct);
        final long swMbFinal = swapMb, cleanMbFinal = cleanMb, airMbFinal = airMb;
        cntCachedField = cachedCnt;
        final long cleanPkgsFinal = cleanPkgs, cachedCntFinal = cachedCnt, procCntFinal = procCnt;
        final long cpuC10Final = cpuC10, gpuC10Final = gpuC10, loadFinal = 0L;
        long age = nowMs / 1000L - st.num("ts", 0L);
        long hwAge = nowSec - st.num("hw_ts", 0L);
        boolean fresh = (age >= -30L && age <= 20L) && (hwAge >= -30L && hwAge <= 20L);
        if (!st.kv.containsKey("ts")) {
            statusText = "正在同步"; statusRight = "…"; statusOk = false;
        } else if (!st.kv.containsKey("bg_active")) {
            statusText = "后台守护未运行"; statusRight = "服务未启动"; statusOk = false;
        } else if (st.num("bg_active", 0L) != 1L) {
            statusText = "后台守护未运行"; statusRight = "打开后自动恢复"; statusOk = false;
        } else if (paused) {
            statusText = shzOn ? "自动清理已暂停" : "承压提醒已暂停"; statusRight = "暂停"; statusOk = false;
        } else if (!fresh) {
            statusText = "数据刷新中"; statusRight = "…"; statusOk = false;
        } else if (st.num("mem_pressure", 0L) == 1L) {
            if (shzOn) {
                statusText = avail < st.num("memth", 460800L) ? "内存承压，自动守护中" : ("Swap " + swapPct + "%，自动守护中");
                statusRight = "Shizuku";
            } else if (st.num("perm_dump", 0L) != 1L) {
                statusText = "内存承压，点立即清理"; statusRight = "只读提醒";
            } else {
                statusText = avail < st.num("memth", 460800L) ? "内存承压，建议清后台" : ("Swap " + swapPct + "%，建议清后台");
                statusRight = "承压";
            }
            statusOk = false;
        } else if (!shzOn && st.num("perm_dump", 0L) != 1L) {
            statusText = "基础监测中，只读"; statusRight = "免 Root"; statusOk = true;
        } else {
            statusText = "流畅守护中"; statusRight = shzOn ? "Shizuku" : "实时"; statusOk = true;
        }

        for (int i = 0; i < 4; i++) {
            switch (prefs.homeCards[i]) {
                case C_DMA:
                    cards[i] = new CardData("交换占用", swTotKb > 0 ? swapValText : "--", swTotKb > 0 ? "MiB" : "",
                            swapSubText,
                            dmaDeltaText.length() > 0 ? dmaDeltaText : "ZRAM 交换分区压力", swRLocal, 1, Icons.CHIP);
                    break;
                case C_CPU: {
                    int bk = cpuC10Final >= 800 ? 2 : 0;
                    cards[i] = new CardData("CPU 温度", fmtC(cpuC10Final), "°C", bk == 2 ? "偏热注意" : "温度正常",
                            "CPU 实时占用 " + cpuPct + "%", Colors.clamp01(cpuC10Final / 850f), bk, Icons.GAUGE);
                    break;
                }
                case C_GPU: {
                    int bk = gpuC10Final >= 800 ? 2 : 0;
                    String stLabel = gpuPct <= 0 ? "散热正常" : (gpuPct == 1 ? "轻微温升" : "偏热注意");
                    cards[i] = new CardData("GPU 温度", fmtC(gpuC10Final), "°C", stLabel,
                            "HAL 实时传感器温度", Colors.clamp01(gpuC10Final / 850f), bk, Icons.CHIP);
                    break;
                }
                case C_CPU_LOAD:
                    cards[i] = new CardData("CPU 利用率", String.valueOf(cpuPct), "%", st.num("cpu_cores", 4L) + " 核",
                            "CPU " + fmtC(cpuC10Final) + "°C，Swap " + subSwPct + "%", cpuR, 0, Icons.SPEED);
                    break;
                case C_GPU_LOAD:
                    cards[i] = new CardData("后台占存", String.valueOf(cleanMbFinal), "MiB", cleanPkgsFinal + " 个非保护包",
                            "非白名单缓存 PSS 合计", Colors.clamp01(cleanMbFinal / 512f), 1, Icons.SHIELD);
                    break;
                case C_AERIAL:
                    cards[i] = new CardData("屏保内存", String.valueOf(airMbFinal), "MiB", "屏保",
                            airMbFinal > 0 ? "屏保进程驻留 PSS" : "屏保当前未运行", Colors.clamp01(airMbFinal / 512f), 1, Icons.PALETTE);
                    break;
                case C_C2:
                    cards[i] = new CardData("后台缓存数", String.valueOf(cachedCntFinal), "个", "adj≥900",
                            "系统进程共 " + procCntFinal + " 个", Colors.clamp01(cachedCntFinal / 40f), 0, Icons.BOLT);
                    break;
                default:
                    cards[i] = new CardData("可用内存", availNumText, "GiB", availPctText + " 可用", availSubText, avR, 0, Icons.SHIELD);
                    break;
            }
        }
    }

    CardData cardForType(int type) {
        float avR = this.ratio;
        switch (type) {
            case C_DMA:
                return new CardData("交换占用", swTotKbPos ? dmaNumText : "--", swTotKbPos ? "MiB" : "", dmaCountText, "ZRAM 交换分区压力", swR, 1, Icons.CHIP);
            case C_CPU: {
                int bk = cpuC10 >= 800 ? 2 : 0;
                return new CardData("CPU 温度", fmtC(cpuC10), "°C", bk == 2 ? "偏热注意" : "温度正常",
                        "CPU 实时占用 " + cpuPct + "%", Colors.clamp01(cpuC10 / 850f), bk, Icons.GAUGE);
            }
            case C_GPU: {
                int bk = gpuC10 >= 800 ? 2 : 0;
                String stLabel = gpuPct <= 0 ? "散热正常" : (gpuPct == 1 ? "轻微温升" : "偏热注意");
                return new CardData("GPU 温度", fmtC(gpuC10), "°C", stLabel, "HAL 实时传感器温度", Colors.clamp01(gpuC10 / 850f), bk, Icons.CHIP);
            }
            case C_CPU_LOAD:
                return new CardData("CPU 利用率", String.valueOf(cpuPct), "%", coreCountText, "CPU " + fmtC(cpuC10) + "°C，Swap " + dmaCountText, cpuPct / 100f, 0, Icons.SPEED);
            case C_GPU_LOAD:
                return new CardData("后台占存", String.valueOf(stackVals[1]), "MiB", stackVals[1] + " MiB", "非白名单缓存 PSS 合计", Colors.clamp01(stackVals[1] / 512f), 1, Icons.SHIELD);
            case C_AERIAL:
                return new CardData("屏保内存", String.valueOf(stackVals[0]), "MiB", "屏保", stackVals[0] > 0 ? "屏保进程驻留 PSS" : "屏保当前未运行", Colors.clamp01(stackVals[0] / 512f), 1, Icons.PALETTE);
            case C_C2:
                return new CardData("后台缓存数", String.valueOf(cntCachedField), "个", "adj≥900", "空闲缓存进程数", Colors.clamp01(cntCachedField / 40f), 0, Icons.BOLT);
            default:
                return new CardData("可用内存", availNumText, "GiB", availPctText + " 可用", availSubText, avR, 0, Icons.SHIELD);
        }
    }

    private long cntCachedField = 0L;

    private static String fmtC(long c10) {
        if (c10 <= 0L) return "--";
        return String.format(Locale.US, "%.1f", c10 / 10.0);
    }
}

package com.kmdgc.c2guard;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FilenameFilter;
import java.util.Locale;

/**
 * 电视硬件三档识别：内存档（约 1G / 2–3G / 4G+）与芯片算力档（低 / 中 / 强）。
 * 综合档位取两者较低者：内存够大但芯片弱（或反之）都不适合做激进策略。
 * 只读系统公开接口与 /proc/cpuinfo、cpufreq 节点，不执行任何命令、不申请权限。
 */
final class HardwareTier {
    // 档位编号统一：0=低档, 1=中档, 2=强档
    static final String[] TIER_KEYS = {"low", "mid", "high"};
    static final String[] TIER_NAMES = {"低档", "中档", "强档"};

    static final class Info {
        long totalRamKb;        // 内核可见物理内存 kB
        int ramTier = 1;        // 内存档位 0/1/2
        int cpuTier = 1;        // 芯片档位 0/1/2
        int autoTier = 1;       // min(ramTier, cpuTier)
        String socLabel = "";   // 展示用芯片名
        int cores = 4;          // CPU 核数
        int maxFreqMhz = 0;     // 最大频率 MHz（0 表示未能读取）
    }

    static Info detect(Context ctx) {
        Info in = new Info();
        // ---- 1. 物理内存 ----
        long totalBytes = 0L;
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                totalBytes = mi.totalMem;
            }
        } catch (Throwable ignored) {}
        long memInfoKb = memTotalFromProc();
        if (memInfoKb > totalBytes / 1024L) totalBytes = memInfoKb * 1024L;
        in.totalRamKb = totalBytes > 0 ? totalBytes / 1024L : 2 * 1048576L;
        // 阈值留出内核/显存预留余量：1G/1.5G 级 < 1.62 GiB；2–3G 级 < 3.48 GiB；4G+ 级 >= 3.48 GiB
        in.ramTier = in.totalRamKb < 1700000L ? 0 : (in.totalRamKb < 3650000L ? 1 : 2);

        // ---- 2. 芯片型号与频率 ----
        String socModel = "";
        if (Build.VERSION.SDK_INT >= 31) {
            try { socModel = Build.SOC_MODEL == null ? "" : Build.SOC_MODEL; } catch (Throwable ignored) {}
        }
        String hw = safe(Build.HARDWARE) + " " + safe(Build.BOARD) + " " + safe(Build.DEVICE) + " " + safe(Build.PRODUCT);
        String cpuHw = cpuInfoValue("Hardware");
        String cpuPart = cpuPartValues();
        String all = (socModel + " " + hw + " " + cpuHw).toLowerCase(Locale.US);
        in.socLabel = pickSocLabel(socModel, hw, cpuHw);

        in.cores = Math.max(1, Runtime.getRuntime().availableProcessors());
        in.maxFreqMhz = readMaxFreqMhz();

        // 芯片档位判定：显式型号表优先，其次按 ARM CPU part 与频率/核数兜底
        if (containsAny(all, "rk3588", "s922x", "s928x", "s929x", "a311d2", "mt9679", "pentonic 1000", "pentonic1000", "pentonic 2000")) {
            in.cpuTier = 2;
        } else if (containsAny(all, "s905x3", "s905x4", "s905y4", "s905y5", "s905x5", "s905d", "rk3318", "rk3328",
                "rk3566", "rk3568", "h616", "h618", "mt9632", "mt9638", "mt9629", "mt9669", "mt9652", "tegra", "x1")) {
            in.cpuTier = 1;
        } else if (containsAny(all, "s905l", "s905x", "s905w", "s805", "rk3228", "rk3229", "rk3128", "mt8695", "mt8697")
                || containsWord(all, "h3") || containsWord(all, "h6")) {
            in.cpuTier = 0;
        } else if (cpuPartHasAny(cpuPart, "0xd0b", "0xd0d", "0xd41", "0xd44", "0xd4b", "0xd49")) {
            // 含 Cortex-A76 / A77 / A78 大核
            in.cpuTier = (in.maxFreqMhz == 0 || in.maxFreqMhz >= 1700) ? 2 : 1;
        } else if (cpuPartHasAny(cpuPart, "0xd08", "0xd09")) {
            // 含 Cortex-A72 / A73：4 核及以上且频率 >=1.8GHz 算强，其余主流算中
            in.cpuTier = (in.cores >= 4 && (in.maxFreqMhz == 0 || in.maxFreqMhz >= 1800)) ? 2 : 1;
        } else if (in.maxFreqMhz > 0) {
            // 主流纯小核方案（A35/A53/A55）按主频粗分
            in.cpuTier = in.maxFreqMhz >= 1500 ? 1 : 0;
        } else {
            in.cpuTier = in.cores <= 4 ? 0 : 1;
        }

        in.autoTier = Math.min(in.ramTier, in.cpuTier);
        return in;
    }

    static int tierFromKey(String key) {
        if ("low".equals(key)) return 0;
        if ("high".equals(key)) return 2;
        return 1;
    }

    static String keyFromTier(int tier) {
        if (tier <= 0) return TIER_KEYS[0];
        if (tier >= 2) return TIER_KEYS[2];
        return TIER_KEYS[1];
    }

    /** 预设联动参数数组：{MEM_TH MiB, EMERG_TH MiB, SWAP_TH %, MIN_GAIN_MB MiB, COOLDOWN s, INTERVAL s} */
    static int[] presetFor(int tier) {
        if (tier <= 0) return new int[]{220, 120, 80, 40, 150, 90};
        if (tier == 1) return new int[]{450, 240, 88, 72, 180, 60};
        return new int[]{700, 360, 92, 120, 210, 45};
    }

    static int maxTargetsFor(int tier) { return tier <= 0 ? 12 : (tier == 1 ? 20 : 28); }
    static int maxForceStopFor(int tier) { return tier <= 0 ? 5 : (tier == 1 ? 8 : 12); }
    static int minFsMbFor(int tier) { return tier <= 0 ? 28 : (tier == 1 ? 40 : 56); }

    private static String pickSocLabel(String socModel, String hw, String cpuHw) {
        String best = socModel.trim().length() > 0 && !"UNKNOWN".equalsIgnoreCase(socModel) ? socModel.trim() : "";
        if (best.length() == 0) {
            java.util.regex.Matcher mm = java.util.regex.Pattern.compile("(?i)(tegra\\w*|mt\\d{4}\\w*|rk\\d{4}\\w*|s9\\d{3}\\w*|h616|h618)").matcher(hw);
            if (mm.find()) best = mm.group(1);
            else {
                for (String part : hw.trim().split("\\s+")) {
                    if (part.matches("(?i)(amlogic\\w*|sun\\w*|darcy|mstar\\w*)")) { best = part; break; }
                }
            }
            if (best.length() == 0) {
                String cp = cpuHw.trim();
                if (cp.length() > 0) best = cp.split("\\s+")[0];
            }
            if (best.length() == 0) best = Build.MODEL;
        }
        if ("darcy".equalsIgnoreCase(best) || "tegra".equalsIgnoreCase(best)) best = "Tegra X1";
        if (best.length() > 12) best = best.substring(0, 12);
        return best;
    }

    private static long memTotalFromProc() {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader("/proc/meminfo"));
            String ln;
            while ((ln = br.readLine()) != null) {
                if (ln.startsWith("MemTotal:")) {
                    String[] p = ln.trim().split("\\s+");
                    if (p.length >= 2) return Long.parseLong(p[1]);
                    break;
                }
            }
        } catch (Exception ignored) {} finally {
            if (br != null) try { br.close(); } catch (Exception ignored) {}
        }
        return 0L;
    }

    private static String cpuInfoValue(String key) {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader("/proc/cpuinfo"));
            String ln;
            while ((ln = br.readLine()) != null) {
                int idx = ln.indexOf(':');
                if (idx > 0 && ln.substring(0, idx).trim().equals(key)) return ln.substring(idx + 1).trim();
            }
        } catch (Exception ignored) {} finally {
            if (br != null) try { br.close(); } catch (Exception ignored) {}
        }
        return "";
    }

    /** 收集所有 CPU part（大小核异构芯片各簇 part 不同，不能只读第一行）。 */
    private static String cpuPartValues() {
        java.util.LinkedHashSet<String> parts = new java.util.LinkedHashSet<>();
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader("/proc/cpuinfo"));
            String ln;
            while ((ln = br.readLine()) != null) {
                int idx = ln.indexOf(':');
                if (idx > 0 && "CPU part".equals(ln.substring(0, idx).trim())) parts.add(ln.substring(idx + 1).trim());
            }
        } catch (Exception ignored) {} finally {
            if (br != null) try { br.close(); } catch (Exception ignored) {}
        }
        StringBuilder sb = new StringBuilder();
        for (String p : parts) { if (sb.length() > 0) sb.append(' '); sb.append(p); }
        return sb.toString();
    }

    private static boolean cpuPartHasAny(String s, String... parts) {
        if (s == null) return false;
        String low = s.toLowerCase(Locale.US);
        for (String p : parts) if (low.contains(p.toLowerCase(Locale.US))) return true;
        return false;
    }

    private static int readMaxFreqMhz() {
        int maxKhz = 0;
        try {
            File base = new File("/sys/devices/system/cpu");
            File[] cpus = base.listFiles(new FilenameFilter() {
                @Override public boolean accept(File dir, String name) { return name.matches("cpu\\d+"); }
            });
            if (cpus != null) {
                for (File cpu : cpus) {
                    long k = readLongFile(new File(cpu, "cpufreq/cpuinfo_max_freq"));
                    if (k > maxKhz) maxKhz = (int) Math.min(Integer.MAX_VALUE, k);
                }
            }
        } catch (Throwable ignored) {}
        return maxKhz > 0 ? (int) (maxKhz / 1000L) : 0;
    }

    private static long readLongFile(File f) {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader(f));
            String s = br.readLine();
            if (s != null) return Long.parseLong(s.trim());
        } catch (Exception ignored) {} finally {
            if (br != null) try { br.close(); } catch (Exception ignored) {}
        }
        return 0L;
    }

    private static boolean containsAny(String hay, String... needles) {
        for (String n : needles) if (hay.contains(n)) return true;
        return false;
    }

    private static boolean containsWord(String hay, String word) {
        return hay.matches("(?s).*\\b" + word + "\\b.*");
    }

    private static String safe(String s) { return s == null ? "" : s; }

    private HardwareTier() {}
}

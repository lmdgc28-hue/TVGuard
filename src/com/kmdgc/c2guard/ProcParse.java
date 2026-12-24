package com.kmdgc.c2guard;

import java.util.regex.Pattern;

/**
 * 纯 Java 系统输出解析规则（无 Android 依赖，可在桌面 JVM 直接单元测试）。
 */
final class ProcParse {
    static final Pattern HDR = Pattern.compile("(?:trm|t):\\s+\\d+\\s+(\\d+):([^\\s/]+)/([^\\s)]+)");
    static final Pattern HDR_ADJ = Pattern.compile("\\boomAdj=(-?\\d+)");
    static final Pattern CACHED_MIN = Pattern.compile("(\\d+)\\s*:\\s*CACHED_APP_MIN_ADJ");
    static final Pattern CUR = Pattern.compile("\\bcur=(-?\\d+)");
    static final Pattern PSS = Pattern.compile("lastPss=([0-9.]+)(KB|MB|GB)");
    static final Pattern TEMP = Pattern.compile("Temperature\\{mValue=([0-9.]+),\\s*mType=(\\d+),\\s*mName=([^,]+),");
    static final Pattern THERMAL_STATUS = Pattern.compile("Thermal Status:\\s+(\\d+)");
    static final Pattern RESUME = Pattern.compile("u\\d+\\s+([A-Za-z0-9_.]+)/([A-Za-z0-9_.$]+)");
    private static final Pattern UID_A = Pattern.compile("u(\\d+)a(\\d+)");

    /**
     * 将 dumpsys activity oom 的 uid 字段解析为 Linux UID。
     * u0a158 表示 user 0、应用序号 158，真实 UID = 0*100000 + 10000 + 158 = 10158。
     * 解析失败返回 -1（调用方把负数 UID 视为受保护，绝不清理）。
     */
    static long uidFromOomToken(String token) {
        if (token == null) return -1L;
        String u = token.trim();
        java.util.regex.Matcher m = UID_A.matcher(u);
        if (m.matches()) {
            try {
                long userId = Long.parseLong(m.group(1));
                long appOffset = Long.parseLong(m.group(2));
                return userId * 100000L + 10000L + appOffset;
            } catch (Exception e) {
                return -1L;
            }
        }
        try { return Long.parseLong(u); } catch (Exception e) { return -1L; }
    }

    static long pssToKb(double value, String unit) {
        double kb = "GB".equals(unit) ? value * 1048576.0 : ("MB".equals(unit) ? value * 1024.0 : value);
        return (long) kb;
    }

    private ProcParse() {}
}

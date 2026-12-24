package com.kmdgc.c2guard;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Dynamic safety gate for disabling packages. Pure policy logic separated from Android probes. */
final class SafetyGate {
    static final String DEFAULT_DENY = "moe.shizuku.privileged.api com.kmdgc.c2guard "
            + "io.github.jqssun.airplay com.google.android.apps.mediashell";

    static final class Result {
        final boolean allowed;
        final String code, detail;
        Result(boolean allowed, String code, String detail) { this.allowed = allowed; this.code = code; this.detail = detail; }
    }

    static Set<String> parseDenyList(String text) {
        Set<String> out = new HashSet<>();
        if (text == null) return out;
        for (String token : text.split("[\\s,，;；]+")) if (CommandPolicy.isPackage(token)) out.add(token);
        return out;
    }

    static Result disableGate(String pkg, String currentLauncher, int remainingHomeCount, boolean targetIsLauncher,
                              String currentIme, boolean networkAvailable, Set<String> userDeny) {
        if ("android".equals(pkg)) return new Result(false, "SYSTEM_CORE", "framework android package must stay enabled");
        if (!CommandPolicy.isPackage(pkg)) return new Result(false, "BAD_PACKAGE", "invalid package name");
        if (!networkAvailable) return new Result(false, "NETWORK_UNAVAILABLE", "network is not available; refusing package disable");
        String p = pkg.toLowerCase(Locale.ROOT);
        if (pkg.equals("com.kmdgc.c2guard") || pkg.equals("moe.shizuku.privileged.api"))
            return new Result(false, "SELF_OR_BRIDGE", "TVGuard or Shizuku bridge is protected");
        if (pkg.equals(currentLauncher) || currentLauncher != null && currentLauncher.equals(pkg))
            return new Result(false, "CURRENT_LAUNCHER", "current HOME launcher must remain enabled");
        if (targetIsLauncher && remainingHomeCount < 1)
            return new Result(false, "NO_LAUNCHER_LEFT", "at least one enabled launcher must remain");
        if (currentIme != null && currentIme.startsWith(pkg + "/"))
            return new Result(false, "CURRENT_IME", "current input method is in use");
        if (userDeny != null && userDeny.contains(pkg)) return new Result(false, "USER_DENYLIST", "user denylist entry");

        String[] blockedPrefixes = { "android.", "com.android.", "android.hardware.", "vendor.", "com.qualcomm.",
                "com.rockchip.", "com.google.android.gsf", "com.google.android.gms" };
        for (String pre : blockedPrefixes) if (p.startsWith(pre)) return new Result(false, "SYSTEM_CORE", "system, network, HAL or framework package");

        String[] coreFragments = { "wifi", "networkstack", "connectivity", "inputmethod", ".ime", "hal.",
                "packageinstaller", "permissioncontroller", "systemui", "bluetooth", "telephony" };
        for (String frag : coreFragments) if (p.contains(frag)) return new Result(false, "CORE_COMPONENT", "input method, network, Wi-Fi, HAL or installer component");

        String[] castFragments = { "airplay", "airscreen", "hpplay", "mediashell", "miracast", "castreceiver",
                "screenmirror", "lelink", "happyplay" };
        for (String frag : castFragments) if (p.contains(frag)) return new Result(false, "CAST_RECEIVER", "screen casting receiver protection");

        return new Result(true, "PASS", "safety gate passed");
    }

    private SafetyGate() {}
}

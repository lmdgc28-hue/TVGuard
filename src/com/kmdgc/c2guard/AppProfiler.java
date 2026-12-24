package com.kmdgc.c2guard;

import java.util.ArrayList;
import java.util.List;

/** Pure behavior tagger. Only suggestions are emitted; no automatic action is selected. */
final class AppProfiler {
    static final long DAY = 24L * 60 * 60 * 1000L;
    static final long CACHE_BLOAT_BYTES = 150L * 1024 * 1024;

    static final class Input {
        String pkg, label;
        long lastUsed, foregroundMs, cacheBytes, dataBytes, apkBytes;
        int processCount, fgServiceCount, lmkOrAmKillCount;
        boolean bootReceiver;
        Input(String pkg) { this.pkg = pkg; this.label = pkg; }
    }

    static final class Profile {
        final String pkg, label, suggestedAction;
        final List<String> tags;
        final Input input;
        Profile(Input in, List<String> tags, String action) {
            this.pkg = in.pkg; this.label = in.label; this.input = in; this.tags = tags; this.suggestedAction = action;
        }
        String tagText() {
            StringBuilder sb = new StringBuilder();
            for (String t : tags) { if (sb.length() > 0) sb.append(", "); sb.append(t); }
            return sb.toString();
        }

        String toJson() {
            JsonLite arr = JsonLite.array(); for (String t : tags) arr.addString(t);
            return JsonLite.object().put("pkg", pkg).put("lastUsed", input.lastUsed).put("foregroundMs", input.foregroundMs)
                    .put("cacheBytes", input.cacheBytes).put("dataBytes", input.dataBytes).put("apkBytes", input.apkBytes)
                    .put("processCount", input.processCount).put("fgServiceCount", input.fgServiceCount)
                    .put("lmkOrAmKillCount", input.lmkOrAmKillCount).put("bootReceiver", input.bootReceiver)
                    .put("suggestedAction", suggestedAction).putRaw("tags", arr.finish()).finish();
        }
    }

    static Profile classify(Input in, long now) {
        List<String> tags = new ArrayList<>();
        if (in.lastUsed > 0L && now - in.lastUsed >= 7L * DAY) tags.add("UNUSED_7D");
        else if (in.lastUsed <= 0L) tags.add("NO_USAGE_RECORD");
        if (in.processCount > 0 && in.foregroundMs < 60_000L) tags.add("BACKGROUND_RESIDENT");
        if (in.lmkOrAmKillCount >= 2 && in.processCount > 0) tags.add("LMK_RESTART_LOOP");
        if (in.cacheBytes >= CACHE_BLOAT_BYTES) tags.add("CACHE_BLOAT");
        if (in.fgServiceCount > 0) tags.add("FG_SERVICE_HELD");
        if (in.bootReceiver || in.lmkOrAmKillCount >= 3) tags.add("RESTART_OR_BOOT_SIGNAL");

        String action = "MONITOR_ONLY";
        if (tags.contains("CACHE_BLOAT")) action = "REVIEW_CACHE";
        if (tags.contains("FG_SERVICE_HELD")) action = "REVIEW_BG_LIMIT";
        if (tags.contains("UNUSED_7D") || tags.contains("NO_USAGE_RECORD") && in.processCount == 0) action = "REVIEW_DISABLE";
        return new Profile(in, tags, action);
    }

    private AppProfiler() {}
}

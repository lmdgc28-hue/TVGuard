package com.kmdgc.c2guard;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Runs on a desktop JVM without an Android device (android.jar is only on the compile classpath). */
public final class DiagnosticTests {
    private static int checks;
    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    public static final class SleepMain {
        public static void main(String[] args) throws Exception { Thread.sleep(15000L); }
    }

    /** Fake in-memory backend for testing BackendSelector routing without any shell or Android runtime. */
    private static final class FakeBackend implements Backend {
        final String id;
        final CommandTypes.Capabilities caps = new CommandTypes.Capabilities();
        CommandTypes.CmdResult nextResult = new CommandTypes.CmdResult(0, "ok", "", 5L, 1, false, CommandTypes.ErrorClass.NONE, "fake", null, "");
        int probes, execs, cancels;
        CommandTypes.Op lastOp;
        FakeBackend(String id, CommandTypes.Level level) {
            this.id = id; caps.level = level; caps.transport = id; caps.transportReady = level != CommandTypes.Level.L3_READ_ONLY;
            caps.am = caps.pm = caps.dumpsys = caps.ping = caps.logcat = caps.settings = caps.cmd = true; caps.granted = true; caps.uid = 2000;
        }
        @Override public String id() { return id; }
        @Override public CommandTypes.Capabilities probe(boolean force) { probes++; return caps; }
        @Override public boolean supports(CommandTypes.Op op) { return caps.supports(op) && BackendStateMachine.allowedAtLevel(caps.level, op); }
        @Override public CommandTypes.CmdResult execute(CommandTypes.CommandRequest r) {
            execs++; lastOp = r.op;
            return new CommandTypes.CmdResult(nextResult.code, nextResult.out, nextResult.err, nextResult.durationMs,
                    nextResult.attempts, nextResult.timedOut, nextResult.errorClass, id, nextResult.fallbackFrom, nextResult.detail);
        }
        @Override public void cancelActive() { cancels++; }
    }

    public static void main(String[] args) throws Exception {
        File tmpRoot = Files.createTempDirectory("tvguard-tests-").toFile();
        try {
            testCrashText();
            testMetricsHistory();
            testRedaction();
            testCommandPolicy();
            testStateMachine();
            testSelector();
            testCircuitBreaker();
            testCleanReports(tmpRoot);
            testAudit(tmpRoot);
            testSnapshots(tmpRoot);
            testSafetyGate();
            testProfiler();
            testNetwork();
            testSyslogs();
            testWatchdog();
            testAfrAndRender();
            testProcessRunner(tmpRoot);
            testArchive();
            testKvAndLock(tmpRoot);
            testFeatureFlagDefaults();
        } finally {
            deleteRec(tmpRoot);
        }
        System.out.println("PASS: " + checks + " checks");
    }

    private static void testCrashText() {
        Throwable first = new IllegalStateException("private message /home/alice/file");
        Throwable second = new RuntimeException("secret");
        first.initCause(second); second.initCause(first);
        first.setStackTrace(new StackTraceElement[]{ new StackTraceElement("example.Screen", "draw", "/private/alice.java", 42) });
        String text = DiagnosticText.crash(first, "event-1", 123L, "6.2", "ui", "main#1", "TV", "APP_START");
        check(text.contains("schemaVersion=1") && text.contains("eventId=event-1"), "header");
        check(text.contains("example.Screen.draw:42"), "stack frame");
        check(text.contains("java.lang.RuntimeException"), "cause");
        check(!text.contains("private") && !text.contains("alice") && !text.contains("secret"), "omit messages and paths");
        check(text.length() <= DiagnosticText.MAX_CHARS, "bounded text");
        StackTraceElement[] frames = new StackTraceElement[500];
        Arrays.fill(frames, new StackTraceElement("example." + repeat('x', 1000), "method", "file", 1));
        Throwable large = new RuntimeException(); large.setStackTrace(frames);
        check(DiagnosticText.crash(large, "e", 0, "v", "p", "t", "d", "").length() <= DiagnosticText.MAX_CHARS, "large stack bounded");
    }

    private static void testMetricsHistory() {
        DiagnosticMetrics.History history = new DiagnosticMetrics.History();
        check(history.snapshot().length == 0, "empty history");
        for (int i = 0; i < 80; i++) history.add(new DiagnosticMetrics.Sample(i, i, Float.NaN, 30, -1, 2.5f));
        DiagnosticMetrics.Sample[] samples = history.snapshot();
        check(samples.length == DiagnosticMetrics.CAPACITY, "ring capacity");
        check(samples[0].time == 20 && samples[59].time == 79, "chronological ring");
        check(Float.isNaN(samples[0].value(DiagnosticMetrics.SWAP)), "missing data preserved");
        check(samples[0].value(DiagnosticMetrics.TEMPERATURE) == 30, "temperature value");
        check(samples[0].value(DiagnosticMetrics.NETWORK) == 2.5f, "network sample value");
        check(Float.isNaN(new DiagnosticMetrics.Sample(1, 1, 2, 3, 0).value(DiagnosticMetrics.NETWORK)), "legacy 5-arg sample network NaN");
        check(DiagnosticMetrics.parseKb("SwapFree:    1024 kB") == 1024, "parse memory line");
        check(DiagnosticMetrics.parseKb("SwapFree: bad") == -1, "invalid memory line");
        check(DiagnosticMetrics.parseKb("") == -1, "empty memory line");
    }

    private static void testRedaction() {
        String s = "ip=192.168.50.193 mac=AA:BB:CC:DD:EE:FF android_id=0123456789abcdef ssid=\"MyHomeSecretWifi\" mail=a@b.com path=/Users/alice/x";
        String r = Redaction.redact(s);
        check(!r.contains("192.168.50.193"), "IP redacted");
        check(!r.toLowerCase(java.util.Locale.ROOT).contains("aa:bb:cc:dd:ee:ff"), "MAC redacted");
        check(!r.contains("0123456789abcdef"), "android id redacted");
        check(!r.contains("MyHomeSecretWifi"), "quoted SSID redacted");
        check(!r.contains("a@b.com") && !r.contains("alice"), "email and user path redacted");
        check(r.contains("h:"), "hash tag used");
        String longStr = repeat('a', 12000);
        check(Redaction.redact(longStr).length() == longStr.length(), "Redaction never truncates long JSON/text");
        check(Redaction.hashToken("abc").equals(Redaction.hashToken("abc")) && Redaction.hashToken("abc").startsWith("h:"), "hash deterministic");
        check(!Redaction.hashToken("abc").equals(Redaction.hashToken("abd")), "hash differs");
        String netJson = "{\"gatewayMs\":null,\"dnsMs\":16.350000381469727,\"jitterMs\":0.7333323359489441,\"lossPct\":0.0}";
        check(netJson.equals(Redaction.redact(netJson)), "Redaction preserves 16-digit float fractions in metrics JSON");
        check(!Redaction.redact("bare hex deadbeef01234567").contains("deadbeef01234567"), "bare 16-char hex ID with letters still redacted");
        check(!Redaction.redact("{\"androidId\":\"1234567890123456\"}").contains("1234567890123456"), "numeric Android ID JSON field still redacted");
    }

    private static void testCommandPolicy() {
        check("empty_request".equals(CommandPolicy.validate(null)), "null request rejected");
        check(CommandPolicy.validate(CommandTypes.CommandRequest.of(CommandTypes.Op.KILL_BG, "com.a.b; reboot")) != null, "semicolon injection rejected");
        check(CommandPolicy.validate(CommandTypes.CommandRequest.of(CommandTypes.Op.FORCE_STOP, "com.a.b$(id)")) != null, "subshell injection rejected");
        check(CommandPolicy.validate(new CommandTypes.CommandRequest(CommandTypes.Op.PING_HOST, "1.1.1.1|id", "", 4, 5000, 0)) != null, "pipe injection rejected");
        check(CommandPolicy.validate(new CommandTypes.CommandRequest(CommandTypes.Op.PING_HOST, "1.1.1.1", "", 0, 5000, 0)) != null, "ping intArg zero rejected");
        check(CommandPolicy.validate(new CommandTypes.CommandRequest(CommandTypes.Op.APPOPS_SET, "com.a.b", "deny", 0, 5000, 0)) != null, "appops mode whitelist");
        check(CommandPolicy.validate(CommandTypes.CommandRequest.withInt(CommandTypes.Op.TRIM_CACHES, 4, 8000)) != null, "trim min bound");
        check(CommandPolicy.validate(CommandTypes.CommandRequest.withInt(CommandTypes.Op.TRIM_CACHES, 512, 8000)) == null, "trim 512M valid");

        CommandTypes.CommandRequest pl = CommandTypes.CommandRequest.simple(CommandTypes.Op.PACKAGE_LIST);
        check(CommandPolicy.validate(pl) == null && CommandPolicy.shellLine(CommandPolicy.argv(pl)).equals("pm list packages -U"), "package list -U flag allowed");
        check(CommandPolicy.shellLine(CommandPolicy.argv(CommandTypes.CommandRequest.of(CommandTypes.Op.DISABLE_USER, "com.example.x"))).equals("pm disable-user --user 0 com.example.x"), "disable argv exact");
        check(CommandPolicy.shellLine(CommandPolicy.argv(CommandTypes.CommandRequest.of(CommandTypes.Op.ENABLE_PACKAGE, "com.example.x"))).equals("pm enable --user 0 com.example.x"), "enable argv exact");
        check(CommandPolicy.shellLine(CommandPolicy.argv(CommandTypes.CommandRequest.withInt(CommandTypes.Op.TRIM_CACHES, 512, 8000))).equals("pm trim-caches 512M"), "trim argv exact");
        check(CommandPolicy.safeToken(";") == false && CommandPolicy.safeToken("&&") == false && CommandPolicy.safeToken("`id`") == false
                && CommandPolicy.safeToken("a\nb") == false && CommandPolicy.safeToken("-z") == false && CommandPolicy.safeToken("-U"), "safeToken strict");
        boolean threw = false;
        try { CommandPolicy.shellLine(Arrays.asList("ls", ";reboot")); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "shellLine throws on unsafe token");

        check(CommandPolicy.classify(0, false, "", "") == CommandTypes.ErrorClass.NONE, "classify 0");
        check(CommandPolicy.classify(1, false, "", "") == CommandTypes.ErrorClass.NON_ZERO_EXIT, "classify exit 1");
        check(CommandPolicy.classify(-4, true, "TIMEOUT", "") == CommandTypes.ErrorClass.TIMEOUT, "classify timeout");
        check(CommandPolicy.classify(1, false, "java.lang.SecurityException: Permission denial", "") == CommandTypes.ErrorClass.PERMISSION_DENIED, "classify perm");
        check(CommandPolicy.classify(127, false, "sh: no: inaccessible or not found", "") == CommandTypes.ErrorClass.COMMAND_MISSING, "classify missing cmd");
        check(CommandPolicy.classify(-1, false, "shizuku_not_granted", "") == CommandTypes.ErrorClass.CHANNEL_UNAVAILABLE, "classify channel");

        CommandTypes.CommandRequest clamped = new CommandTypes.CommandRequest(CommandTypes.Op.SHELL_ID, null, null, 0, 100L, 99);
        check(clamped.timeoutMs == 500L && clamped.retries == 2 && "".equals(clamped.target), "CommandRequest clamps timeout/retries");
        check(CommandTypes.isMutating(CommandTypes.Op.FORCE_STOP) && CommandTypes.isMutating(CommandTypes.Op.SET_PRIVATE_DNS)
                && CommandTypes.isMutating(CommandTypes.Op.KILL_BG) && !CommandTypes.isMutating(CommandTypes.Op.DUMP_OOM) && !CommandTypes.isMutating(CommandTypes.Op.SHELL_ID), "mutating table");
        CommandTypes.CmdResult okR = new CommandTypes.CmdResult(0, "", "", 1, 1, false, CommandTypes.ErrorClass.NONE, "a", null, "");
        check(okR.ok(), "CmdResult ok requires code 0 and NONE");
        check(!new CommandTypes.CmdResult(0, "", "", 1, 1, false, CommandTypes.ErrorClass.SAFETY_GATE, "a", null, "").ok(), "code 0 with SAFETY_GATE not ok");
    }

    private static CommandTypes.CmdResult timeoutRes() {
        return CommandTypes.CmdResult.failure(-4, CommandTypes.ErrorClass.TIMEOUT, "adb", "TIMEOUT", 900L);
    }
    private static CommandTypes.CmdResult okCmd() {
        return new CommandTypes.CmdResult(0, "1", "", 10, 1, false, CommandTypes.ErrorClass.NONE, "adb", null, "");
    }

    private static void testStateMachine() {
        BackendStateMachine m = new BackendStateMachine();
        check(m.level() == CommandTypes.Level.L3_READ_ONLY, "initial L3 before probe");
        m.onProbe(true, true, true, true);
        check(m.level() == CommandTypes.Level.L1_FULL, "first healthy probe L1");
        m.onResult(timeoutRes());
        check(m.level() == CommandTypes.Level.L2_DEGRADED, "L1 timeout -> L2");
        check(BackendStateMachine.allowedAtLevel(CommandTypes.Level.L2_DEGRADED, CommandTypes.Op.KILL_BG), "L2 allows am kill");
        check(!BackendStateMachine.allowedAtLevel(CommandTypes.Level.L2_DEGRADED, CommandTypes.Op.FORCE_STOP), "L2 blocks force-stop");
        check(!BackendStateMachine.allowedAtLevel(CommandTypes.Level.L2_DEGRADED, CommandTypes.Op.DISABLE_USER), "L2 blocks disable-user");
        check(!BackendStateMachine.allowedAtLevel(CommandTypes.Level.L2_DEGRADED, CommandTypes.Op.TRIM_CACHES), "L2 blocks trim-caches");
        check(!BackendStateMachine.allowedAtLevel(CommandTypes.Level.L2_DEGRADED, CommandTypes.Op.SET_PRIVATE_DNS), "L2 blocks DNS config");
        check(!BackendStateMachine.allowedAtLevel(CommandTypes.Level.L3_READ_ONLY, CommandTypes.Op.KILL_BG), "L3 blocks kill");
        m.onProbe(true, true, true, true);
        check(m.level() == CommandTypes.Level.L2_DEGRADED, "single healthy probe does not erase L2");
        m.onProbe(true, true, true, true);
        check(m.level() == CommandTypes.Level.L1_FULL, "two consecutive healthy probes recover L2->L1");
        m.onResult(timeoutRes());
        m.onResult(okCmd());
        m.onResult(okCmd());
        check(m.level() == CommandTypes.Level.L1_FULL, "two ok commands clear consecutive failure and recover");
        m.onResult(timeoutRes()); // L2
        m.onResult(timeoutRes()); // L3 (consecutive 2, in L2)
        check(m.level() == CommandTypes.Level.L3_READ_ONLY, "repeated timeout L2 -> L3");
        m.onProbe(true, true, true, true);
        check(m.level() == CommandTypes.Level.L3_READ_ONLY, "L3 requires explicit 2-probe reconnect");
        m.onProbe(true, true, true, true);
        check(m.level() == CommandTypes.Level.L1_FULL, "L3 reconnect after 2 healthy probes -> L1");
        m.onProbe(true, false, false, false);
        check(m.level() == CommandTypes.Level.L3_READ_ONLY, "permission revoked -> L3");
        m.simulateTransportFailure(false);
        check(m.level() == CommandTypes.Level.L3_READ_ONLY, "simulate disconnect -> L3");
    }

    private static void testSelector() {
        FakeBackend adb = new FakeBackend("adb_fake", CommandTypes.Level.L1_FULL);
        FakeBackend root = new FakeBackend("root_fake", CommandTypes.Level.L1_FULL);
        root.caps.rootModeEnabled = true;
        List<String> audits = new ArrayList<>();
        BackendSelector sel = new BackendSelector(adb, root, (req, r) -> audits.add(r.errorClass.name()));
        check(!sel.isRootEnabled(), "Root default off in selector");
        CommandTypes.CmdResult r = sel.execute(CommandTypes.CommandRequest.of(CommandTypes.Op.KILL_BG, "com.example.a"));
        check(r.ok() && adb.execs == 1 && root.execs == 0 && root.probes == 0, "ADB primary, Root never probed or executed when off");

        // ADB fails with timeout, Root still off -> returns ADB failure, never falls back to Root.
        adb.nextResult = timeoutRes();
        r = sel.execute(CommandTypes.CommandRequest.of(CommandTypes.Op.FORCE_STOP, "com.example.a"));
        check(!r.ok() && r.errorClass == CommandTypes.ErrorClass.TIMEOUT && root.execs == 0 && root.probes == 0, "Root off never fallback");

        // L2 policy block must NOT bypass via Root even when Root master and fallback are explicitly ON.
        sel.setRootEnabled(true); sel.setRootFallbackEnabled(true);
        int rootExecBefore = root.execs;
        adb.caps.level = CommandTypes.Level.L2_DEGRADED;
        adb.nextResult = okCmd();
        r = sel.execute(CommandTypes.CommandRequest.of(CommandTypes.Op.FORCE_STOP, "com.example.a"));
        check(!r.ok() && r.errorClass == CommandTypes.ErrorClass.SAFETY_GATE, "L2 policy block returns SAFETY_GATE");
        check(root.execs == rootExecBefore && root.probes == 0 && sel.lastUsedFallback() == false, "L2 block never bypassed by Root");
        r = sel.execute(CommandTypes.CommandRequest.of(CommandTypes.Op.DISABLE_USER, "com.example.a"));
        check(!r.ok() && r.errorClass == CommandTypes.ErrorClass.SAFETY_GATE && root.execs == rootExecBefore, "L2 disable blocked without Root");

        // L2 allows am kill.
        r = sel.execute(CommandTypes.CommandRequest.of(CommandTypes.Op.KILL_BG, "com.example.a"));
        check(r.ok() && adb.lastOp == CommandTypes.Op.KILL_BG, "L2 allows am kill on ADB");

        // L3 or capability gap -> explicit Root fallback works and is visible, then disabled cleanly.
        adb.caps.level = CommandTypes.Level.L3_READ_ONLY;
        root.caps.granted = true; root.caps.uid = 0; root.caps.am = true;
        r = sel.execute(CommandTypes.CommandRequest.of(CommandTypes.Op.KILL_BG, "com.example.a"));
        check(r.ok() && "adb".equals(r.fallbackFrom) && sel.lastUsedFallback() && sel.lastFallbackReason().length() > 0, "L3 capability gap falls back to Root visibly");

        // Turning Root off cancels active Root and immediately stops fallback.
        sel.setRootEnabled(false);
        check(root.cancels > 0 && !sel.lastUsedFallback(), "Root off cancels active work and clears fallback flag");
        int rootExec2 = root.execs;
        r = sel.execute(CommandTypes.CommandRequest.of(CommandTypes.Op.KILL_BG, "com.example.a"));
        int rootProbes2 = root.probes;
        check(!r.ok() && root.execs == rootExec2 && root.probes == rootProbes2, "after Root off no more Root exec or probe");

        // Read-only mode blocks mutations but allows read-only; recovery bypass for ENABLE_PACKAGE only.
        adb.caps.level = CommandTypes.Level.L1_FULL;
        sel.setReadOnlyMode(true);
        int adbExecBefore = adb.execs;
        r = sel.execute(CommandTypes.CommandRequest.of(CommandTypes.Op.FORCE_STOP, "com.example.a"));
        check(!r.ok() && r.errorClass == CommandTypes.ErrorClass.READ_ONLY && adb.execs == adbExecBefore, "readOnly blocks FORCE_STOP on selector");
        r = sel.execute(CommandTypes.CommandRequest.simple(CommandTypes.Op.SHELL_ID));
        check(r.ok(), "readOnly allows SHELL_ID read");
        r = sel.executeRecovery(CommandTypes.CommandRequest.of(CommandTypes.Op.ENABLE_PACKAGE, "com.example.a"));
        check(r.ok(), "executeRecovery ENABLE_PACKAGE works during readOnly emergency restore");
        r = sel.executeRecovery(CommandTypes.CommandRequest.withInt(CommandTypes.Op.TRIM_CACHES, 512, 8000));
        check(!r.ok() && r.errorClass == CommandTypes.ErrorClass.READ_ONLY, "executeRecovery cannot trim-caches during readOnly");
        check(!audits.isEmpty(), "selector rejection audit hook invoked");
    }

    private static void testCircuitBreaker() {
        CircuitBreaker cb = new CircuitBreaker(3);
        String pkg = "com.example.failapp";
        check(cb.allow(pkg), "circuit initially closed");
        cb.record(pkg, false, "NON_ZERO_EXIT"); cb.record(pkg, false, "TIMEOUT");
        check(cb.allow(pkg) && cb.openCount() == 0, "2 failures below threshold still allowed");
        cb.record(pkg, false, "TIMEOUT");
        check(!cb.allow(pkg) && cb.openCount() == 1 && cb.describe(pkg).contains("open"), "3 consecutive failures trip breaker");
        cb.record(pkg, false, "TIMEOUT");
        check(cb.openCount() == 1, "open breaker stays open without inflating count");
        String ser = cb.serialize();
        CircuitBreaker restored = new CircuitBreaker(3);
        restored.restore(ser);
        check(!restored.allow(pkg), "circuit serialize/restore persists open state");
        cb.record(pkg, true, "");
        check(cb.allow(pkg) && cb.openCount() == 0, "success resets failure counter");
        cb.record(pkg, false, "A"); cb.record(pkg, false, "B"); cb.record(pkg, false, "C");
        check(cb.resetForManualCheckup() == 1 && cb.allow(pkg) && cb.openCount() == 0, "manual checkup reopens/reincludes tripped apps");
    }

    private static void testCleanReports(File dir) throws Exception {
        CleanReportStore.Entry noTarget = new CleanReportStore.Entry();
        noTarget.targets = 0;
        check("NO_TARGETS".equals(noTarget.honestyCode()), "honesty NO_TARGETS");
        CleanReportStore.Entry verifyLimited = new CleanReportStore.Entry();
        verifyLimited.verifyOk = false; verifyLimited.targets = 5; verifyLimited.cleaned = 5;
        check("VERIFY_LIMITED".equals(verifyLimited.honestyCode()), "honesty VERIFY_LIMITED");
        CleanReportStore.Entry below = new CleanReportStore.Entry();
        below.targets = 5; below.cleaned = 5; below.expectedMb = 100; below.freedPssMb = 10;
        check("BELOW_EXPECTED".equals(below.honestyCode()), "honesty BELOW_EXPECTED");
        CleanReportStore.Entry failed = new CleanReportStore.Entry();
        failed.targets = 3; failed.cleaned = 0; failed.failedCommands = 2; failed.freedPssMb = 0;
        check("COMMAND_FAILED".equals(failed.honestyCode()), "honesty COMMAND_FAILED");
        CleanReportStore.Entry good = new CleanReportStore.Entry();
        good.targets = 5; good.cleaned = 4; good.expectedMb = 100; good.freedPssMb = 80;
        good.beforeAvailKb = 1024000; good.afterAvailKb = 1124000;
        check("RECLAIMED".equals(good.honestyCode()), "honesty RECLAIMED");
        check(good.toJson().contains("\"honestyCode\":\"RECLAIMED\"") && good.toJson().contains("expectedReleaseMiB"), "report JSON fields");
        CleanReportStore.Entry rt = CleanReportStore.Entry.fromLine(good.toLine());
        check(rt != null && rt.expectedMb == good.expectedMb && rt.afterAvailKb == good.afterAvailKb, "report TSV roundtrip");
        CleanReportStore.Entry cLow = new CleanReportStore.Entry();
        cLow.stage = "C"; cLow.beforeAvailKb = 1000; cLow.afterAvailKb = 2000;
        check("NO_EFFECT".equals(cLow.honestyCode()), "Stage C small delta honest NO_EFFECT");
        cLow.afterAvailKb = 1000 + 20 * 1024;
        check("RECLAIMED".equals(cLow.honestyCode()), "Stage C clear delta RECLAIMED");
        check(CleanReportStore.estimateReleaseMb(0) == 0 && CleanReportStore.estimateReleaseMb(1024 * 100) == 45
                && CleanReportStore.estimateReleaseMb(1024L * 1024 * 100) == 4096, "estimateReleaseMb 45% bounded");

        File storeDir = new File(dir, "cleanstore");
        CleanReportStore store = new CleanReportStore(storeDir);
        store.append(good); store.append(failed);
        String ex = store.exportJson();
        check(ex.contains("\"trend24h\"") && ex.contains("\"trend7d\"") && ex.contains("\"latest\""), "clean store export trend fields");
        check(store.load(10).size() == 2 && store.latest() != null && store.latest().failedCommands == 2, "clean store persistence order");
    }

    private static void testAudit(File dir) {
        CommandAudit audit = new CommandAudit(new File(dir, "audit"), 2048L, 3);
        for (int i = 0; i < 60; i++) {
            audit.record(new CommandAudit.Entry(i % 2 == 0 ? "adb" : "root_su", "clean.kill", "KILL_BG target=com.example.a ip=10.20.30.40", 8000, 1, 1, i % 3, 20L, false,
                    i % 3 == 0 ? CommandTypes.ErrorClass.NON_ZERO_EXIT : CommandTypes.ErrorClass.NONE, "ok"));
        }
        File ad = new File(dir, "audit");
        File[] files = ad.listFiles((d, name) -> name.startsWith("audit") && name.endsWith(".jsonl"));
        check(files != null && files.length <= 3, "audit rotation bounded file count");
        String recent = audit.recentJsonl(50);
        check(recent.contains("\"exitCode\"") && recent.contains("\"errorClass\"") && !recent.contains("10.20.30.40"), "audit JSONL fields and redacted IP");
    }

    private static void testSnapshots(File dir) {
        SnapshotStore store = new SnapshotStore(new File(dir, "snaps"));
        SnapshotStore.Snap s = new SnapshotStore.Snap();
        s.id = "s1"; s.kind = "disable_user"; s.target = "com.example.dummy"; s.priorValue = "enabled"; s.ts = System.currentTimeMillis(); s.ok = true;
        store.record(s);
        SnapshotStore second = new SnapshotStore(new File(dir, "snaps"));
        check(store.restorable().size() == 1 && second.restorable().size() == 1, "snapshot restorable visible cross instance");
        SnapshotStore.Snap failEv = new SnapshotStore.Snap();
        failEv.id = "r-fail"; failEv.kind = s.kind; failEv.target = s.target; failEv.restoreEvent = true; failEv.ok = false; failEv.ts = System.currentTimeMillis();
        second.record(failEv);
        check(store.restorable().size() == 1, "failed restore keeps snapshot restorable for retry");
        SnapshotStore.Snap okEv = new SnapshotStore.Snap();
        okEv.id = "r-ok"; okEv.kind = s.kind; okEv.target = s.target; okEv.restoreEvent = true; okEv.ok = true; okEv.ts = System.currentTimeMillis();
        store.record(okEv);
        check(store.restorable().isEmpty(), "successful restore closes pending snapshot");
        check(store.exportJson().contains("\"snapshots\""), "snapshot export JSON");
    }

    private static void testSafetyGate() {
        Set<String> empty = new HashSet<>();
        String ime = "com.android.inputmethod.latin/.LatinIME";
        check(SafetyGate.disableGate("app.orchard.tv", "app.orchard.tv", 1, true, ime, true, empty).code.equals("CURRENT_LAUNCHER"), "gate blocks current launcher");
        check(SafetyGate.disableGate("android", "app.orchard.tv", 1, true, ime, true, empty).code.equals("SYSTEM_CORE"), "gate blocks android framework package");
        check(SafetyGate.disableGate("app.orchard.tv", "other.launcher", 0, true, ime, true, empty).code.equals("NO_LAUNCHER_LEFT"), "gate keeps at least one launcher");
        check(SafetyGate.disableGate("com.android.inputmethod.latin", "app.orchard.tv", 1, false, ime, true, empty).code.equals("CURRENT_IME"), "gate blocks current IME");
        check(!SafetyGate.disableGate("com.android.wifi", "app.orchard.tv", 1, false, ime, true, empty).allowed, "gate blocks Wi-Fi core");
        check(!SafetyGate.disableGate("com.example.wifiservice", "app.orchard.tv", 1, false, ime, true, empty).allowed, "gate blocks wifi fragment");
        check(!SafetyGate.disableGate("vendor.example.hardware.test", "app.orchard.tv", 1, false, ime, true, empty).allowed && !SafetyGate.disableGate("com.example.hal.audio", "app.orchard.tv", 1, false, ime, true, empty).allowed, "gate blocks vendor/HAL");
        check(!SafetyGate.disableGate("org.example.airplayrecv", "app.orchard.tv", 1, false, ime, true, empty).allowed, "gate blocks cast receiver fragment");
        check(SafetyGate.disableGate("com.example.player", "app.orchard.tv", 1, false, ime, false, empty).code.equals("NETWORK_UNAVAILABLE"), "gate requires network availability");
        check(SafetyGate.disableGate("com.kmdgc.c2guard", "app.orchard.tv", 1, false, ime, true, empty).code.equals("SELF_OR_BRIDGE"), "gate protects TVGuard");
        check(SafetyGate.disableGate("moe.shizuku.privileged.api", "app.orchard.tv", 1, false, ime, true, empty).code.equals("SELF_OR_BRIDGE"), "gate protects Shizuku");
        Set<String> userDeny = SafetyGate.parseDenyList("com.foo.bar, com.a.b;evil com.baz.qux $(reboot)");
        boolean allPkgs = true; for (String u : userDeny) if (!CommandPolicy.isPackage(u)) allPkgs = false;
        check(userDeny.contains("com.foo.bar") && userDeny.contains("com.baz.qux") && !userDeny.contains("evil") && allPkgs, "deny parser keeps only valid package tokens");
        check(SafetyGate.disableGate("com.foo.bar", "app.orchard.tv", 1, false, ime, true, userDeny).code.equals("USER_DENYLIST"), "user denylist respected");
        SafetyGate.Result pass = SafetyGate.disableGate("com.example.player", "app.orchard.tv", 1, false, ime, true, userDeny);
        check(pass.allowed && "PASS".equals(pass.code), "ordinary third-party package passes gate");
    }

    private static void testProfiler() {
        long now = System.currentTimeMillis();
        AppProfiler.Input unused = new AppProfiler.Input("com.example.old");
        unused.lastUsed = now - 8L * AppProfiler.DAY; unused.processCount = 0;
        AppProfiler.Profile p1 = AppProfiler.classify(unused, now);
        check(p1.tags.contains("UNUSED_7D") && "REVIEW_DISABLE".equals(p1.suggestedAction), "unused 7d -> review disable advice");

        AppProfiler.Input bloat = new AppProfiler.Input("com.example.cache");
        bloat.lastUsed = now - 3600000L; bloat.cacheBytes = AppProfiler.CACHE_BLOAT_BYTES + 1;
        check("REVIEW_CACHE".equals(AppProfiler.classify(bloat, now).suggestedAction), "cache bloat advice");

        AppProfiler.Input fg = new AppProfiler.Input("com.example.svc");
        fg.lastUsed = now - 3600000L; fg.fgServiceCount = 2; fg.processCount = 1;
        AppProfiler.Profile p3 = AppProfiler.classify(fg, now);
        check(p3.tags.contains("FG_SERVICE_HELD") && "REVIEW_BG_LIMIT".equals(p3.suggestedAction), "foreground service advice");

        AppProfiler.Input active = new AppProfiler.Input("com.example.active");
        active.lastUsed = now - 60000L;
        check("MONITOR_ONLY".equals(AppProfiler.classify(active, now).suggestedAction), "active app monitor only");
    }

    private static void testNetwork() {
        String ping = "64 bytes from 192.168.50.1: icmp_seq=1 ttl=64 time=2.1 ms\n"
                + "64 bytes from 192.168.50.1: icmp_seq=2 ttl=64 time=2.5 ms\n"
                + "64 bytes from 192.168.50.1: icmp_seq=3 ttl=64 time=2.4 ms\n"
                + "64 bytes from 192.168.50.1: icmp_seq=4 ttl=64 time=2.0 ms\n"
                + "4 packets transmitted, 4 received, 0% packet loss, time 3005ms\n"
                + "rtt min/avg/max/mdev = 2.000/2.250/2.500/0.180 ms\n";
        NetworkHealth.PingStat ps = NetworkHealth.parsePing(ping);
        check(ps.ok() && Math.abs(ps.avgMs - 2.25f) < 0.05f && ps.lossPct == 0f && ps.sent == 4, "parsePing parses latency and loss");
        NetworkHealth.PingStat dead = NetworkHealth.parsePing("4 packets transmitted, 0 received, 100% packet loss, time 3010ms\n");
        check(!dead.ok() || dead.lossPct >= 50f, "100% loss ping not ok");
        check("4K_READY".equals(NetworkHealth.verdict(3f, 10f, 2f, 0f)), "verdict 4K");
        check("HD_1080".equals(NetworkHealth.verdict(50f, 60f, 10f, 1f)), "verdict 1080p");
        check("OFFLINE".equals(NetworkHealth.verdict(Float.NaN, Float.NaN, 0f, 0f)), "verdict offline");
        check("CHECK_NETWORK".equals(NetworkHealth.verdict(20f, 20f, 50f, 0f)), "verdict high jitter check network");
        NetworkHealth.Ring ring = new NetworkHealth.Ring();
        for (int i = 0; i < 70; i++) ring.add(i);
        check(ring.snapshot().length == 60 && ring.snapshot()[59] == 69f, "NetworkHealth ring capacity");
    }

    private static void testSyslogs() {
        long base = System.currentTimeMillis() - 3600000L;
        String raw = "05-20 12:00:00.000  100  101 E AndroidRuntime: FATAL EXCEPTION: main\n"
                + "05-20 12:00:01.000  100  101 I ActivityManager: ANR in com.example.app\n"
                + "05-20 12:00:02.000  100  101 I lowmemorykiller: Kill 'com.example.other' (ip=192.168.9.9)\n"
                + "05-20 12:00:03.000  100  101 I TVGuard: clean done\n"
                + "05-20 12:00:04.000  100  101 D RandomNoise: ordinary line ignored\n";
        SystemLogFilter.Result r = SystemLogFilter.filter(raw, 0L, System.currentTimeMillis());
        check(r.fatal == 1 && r.anr == 1 && r.lmk == 1 && r.tvguardTag == 1 && r.matched.size() == 4, "SystemLogFilter counts categories only");
        check(!r.textFile().contains("192.168.9.9"), "SystemLogFilter redacts IP in text file");
        check(r.summaryJson(0L).contains("system_logcat_filtered_not_crash_journal"), "SystemLogFilter summary distinguishes from crash journal");
        check(SystemLogFilter.isWithinTwoMinutesAfter(1000000L, 900000L), "2-min window start inclusive");
        check(SystemLogFilter.isWithinTwoMinutesAfter(1000000L + 120000L, 1000000L), "2-min window end inclusive");
        check(!SystemLogFilter.isWithinTwoMinutesAfter(1000000L + 120001L, 1000000L), "outside 2-min window excluded");
        check(!SystemLogFilter.isWithinTwoMinutesAfter(999999L, 1000000L), "event before clean excluded");
        check(base > 0L, "base sanity");
    }

    private static void testWatchdog() {
        long now = 10_000_000L;
        check(WatchdogPolicy.decide(now, now - 60000L, false, true, true, new long[0], 0) == WatchdogPolicy.Action.HEALTHY, "manual stop respected by watchdog");
        check(WatchdogPolicy.decide(now, now - 10000L, true, false, true, new long[0], 0) == WatchdogPolicy.Action.HEALTHY, "fresh heartbeat healthy");
        check(WatchdogPolicy.decide(now, now - 60000L, true, false, false, new long[0], 0) == WatchdogPolicy.Action.RECORD_ONLY, "autoRestart off -> record only");
        check(WatchdogPolicy.decide(now, now - 60000L, true, false, true, new long[0], 0) == WatchdogPolicy.Action.RECOVER, "stale + enabled -> recover");
        long[] threeRecent = {now - 10000L, now - 60000L, now - 120000L};
        check(WatchdogPolicy.decide(now, now - 60000L, true, false, true, threeRecent, 3) == WatchdogPolicy.Action.COOLDOWN, "max 3 per hour cooldown");
        long[] oneRecent = {now - 60000L};
        check(WatchdogPolicy.decide(now, now - 60000L, true, false, true, oneRecent, 1) == WatchdogPolicy.Action.COOLDOWN, "5min cooldown after recent restart");
        long[] old = {now - 2L * WatchdogPolicy.WINDOW_MS};
        check(WatchdogPolicy.decide(now, now - 60000L, true, false, true, old, 1) == WatchdogPolicy.Action.RECOVER, "old restart outside window allows recovery");
        check(WatchdogPolicy.stretchedIntervalSec(60L, 0) == 60L && WatchdogPolicy.stretchedIntervalSec(60L, 2) == 120L
                && WatchdogPolicy.stretchedIntervalSec(60L, 3) == 180L && WatchdogPolicy.stretchedIntervalSec(5L, 1) == 15L, "thermal patrol stretch rules");
    }

    private static void testAfrAndRender() {
        check("MATCH".equals(DisplayAfr.assess(24.0, 96.0)) && "MATCH".equals(DisplayAfr.assess(50.0, 100.0)), "AFR integer multiple matches");
        check("MISMATCH".equals(DisplayAfr.assess(24.0, 100.0)), "AFR non-multiple mismatch");
        check("NO_CONTENT_FPS".equals(DisplayAfr.assess(Double.NaN, 100.0)), "AFR no content fps");
        check("SCREEN_FPS_UNKNOWN".equals(DisplayAfr.assess(24.0, Double.NaN)), "AFR unknown screen fps");
        check(!RenderPolicy.animationAllowed(true, true) && !RenderPolicy.animationAllowed(true, false), "reduced motion disables animations");
        check(RenderPolicy.durationMs(true, true) == 0L && RenderPolicy.durationMs(true, false) <= 150L
                && RenderPolicy.durationMs(false, false) <= 150L && RenderPolicy.durationMs(false, true) <= 150L, "transitions always <=150ms");
        check(DesignTokens.FOCUS_SCALE >= 1.04f && DesignTokens.FOCUS_SCALE <= 1.06f && Math.abs(DesignTokens.PRESS_SCALE - 0.98f) < 0.001f, "focus 1.04-1.06 and press 0.98 tokens");
    }

    private static void testProcessRunner(File dir) throws Exception {
        String javaBin = new File(System.getProperty("java.home"), "bin/java" + (System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win") ? ".exe" : "")).getAbsolutePath();
        AtomicReference<Process> slot = new AtomicReference<>();
        ProcessRunner.Run r = ProcessRunner.run(Arrays.asList(javaBin, "-version"), 10000L, 4096, slot);
        check(r.code == 0 && !r.timedOut && r.out.length() > 0, "ProcessRunner executes direct argv with exit code");
        check(slot.get() == null, "ProcessRunner clears active process slot after exit");
        String cp = new File(DiagnosticTests.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getAbsolutePath();
        long t0 = System.currentTimeMillis();
        ProcessRunner.Run t = ProcessRunner.run(Arrays.asList(javaBin, "-cp", cp, "com.kmdgc.c2guard.DiagnosticTests$SleepMain"), 700L, 1024, slot);
        long cost = System.currentTimeMillis() - t0;
        check(t.timedOut && t.code == -4 && cost < 5000L, "ProcessRunner hard timeout returns timedOut within budget");
    }

    private static void testArchive() throws Exception {
        check(DiagnosticArchive.sanitize("../../etc/passwd").indexOf("..") < 0 && !DiagnosticArchive.sanitize("/abs").startsWith("/"), "archive entry sanitize traversal");
        check(DiagnosticArchive.sanitize(repeat('a', 300)).length() <= 120, "archive entry name length bound");
        List<DiagnosticArchive.Entry> entries = new ArrayList<>();
        entries.add(new DiagnosticArchive.Entry("logcat.txt", "line from 10.1.2.3 ok"));
        entries.add(new DiagnosticArchive.Entry("device.json", "{\"schemaVersion\":1}"));
        entries.add(new DiagnosticArchive.Entry("huge.txt", repeat('x', 600 * 1024)));
        byte[] zip = DiagnosticArchive.toZipBytes(entries);
        List<String> names = new ArrayList<>();
        StringBuilder firstEntry = new StringBuilder();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                names.add(e.getName());
                if (names.size() == 1) {
                    byte[] buf = new byte[4096]; int n;
                    java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                    while ((n = in.read(buf)) != -1) b.write(buf, 0, n);
                    firstEntry.append(new String(b.toByteArray(), StandardCharsets.UTF_8));
                }
            }
        }
        check(names.size() == 2 && names.contains("logcat.txt") && names.contains("device.json"), "archive skips >512KiB entry and keeps valid ZIP");
        check(!firstEntry.toString().contains("10.1.2.3") && firstEntry.toString().contains("h:"), "archive entry text redacted");

        String netJson = "{\"jitterMs\":0.7333323359489441,\"verdict\":\"4K_READY\"}";
        String ssidJson = JsonLite.object().put("ssid", "MyHomeSecretWifi").put("jitterMs", "0.7333323359489441").finish();
        List<DiagnosticArchive.Entry> jsonEntries = new ArrayList<>();
        jsonEntries.add(DiagnosticArchive.Entry.structuredJson("network_health_last.json", netJson));
        jsonEntries.add(DiagnosticArchive.Entry.structuredJson("field_redacted.json", ssidJson));
        String netOut = null, fieldOut = null;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(DiagnosticArchive.toZipBytes(jsonEntries)))) {
            ZipEntry ze;
            while ((ze = in.getNextEntry()) != null) {
                java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[1024]; int n;
                while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
                if ("network_health_last.json".equals(ze.getName())) netOut = new String(b.toByteArray(), StandardCharsets.UTF_8);
                if ("field_redacted.json".equals(ze.getName())) fieldOut = new String(b.toByteArray(), StandardCharsets.UTF_8);
            }
        }
        check(netJson.equals(netOut), "structuredJson archive keeps float JSON byte-identical");
        check(fieldOut != null && !fieldOut.contains("MyHomeSecretWifi") && fieldOut.contains("h:"), "structuredJson field-level SSID redaction preserved");
    }

    private static void testKvAndLock(File dir) throws Exception {
        File kvDir = new File(dir, "kv");
        KeyValueFile a = new KeyValueFile(kvDir, "flags.properties");
        KeyValueFile b = new KeyValueFile(kvDir, "flags.properties");
        a.set("root", "1");
        check("1".equals(b.get("root")), "KeyValueFile cross-instance immediate visibility");
        b.set("root", "0");
        check("0".equals(a.get("root")), "KeyValueFile overwrite visible");
        a.set("bad", "line1\nkey2=injected");
        check(b.get("bad").indexOf('\n') < 0 && b.get("bad").indexOf('=') < 0, "KeyValueFile sanitizes value separators");

        int threads = 4, perThread = 15;
        Thread[] ts = new Thread[threads];
        for (int t = 0; t < threads; t++) {
            final int idx = t;
            ts[t] = new Thread(() -> {
                for (int i = 0; i < perThread; i++) a.set("t" + idx + "_" + i, String.valueOf(i));
            });
            ts[t].start();
        }
        for (Thread t : ts) t.join(5000L);
        int found = 0;
        for (int t = 0; t < threads; t++) for (int i = 0; i < perThread; i++) if (b.get("t" + t + "_" + i) != null) found++;
        check(found == threads * perThread, "cross-process locked KeyValueFile loses no concurrent writes");
    }

    private static void testFeatureFlagDefaults() {
        String[] mustBeOff = {FeatureFlags.ROOT_ENABLED, FeatureFlags.STAGE_C_TRIM, FeatureFlags.DEBLOAT_REVIEW,
                FeatureFlags.APP_PROFILES, FeatureFlags.BG_LIMIT_ADVICE, FeatureFlags.STORAGE_SCAN, FeatureFlags.SCHED_MAINT,
                FeatureFlags.MAINT_DEEP, FeatureFlags.STANDBY_MAINT, FeatureFlags.WATCHDOG_RESTART, FeatureFlags.HUD};
        for (String k : mustBeOff) {
            check(!FeatureFlags.defaultFor(k), "risky flag default off: " + k);
            check(FeatureFlags.isKnown(k), "flag known: " + k);
        }
        check(FeatureFlags.ALL.length == 18, "18 feature flags catalog");
        check(!FeatureFlags.isKnown("not_a_flag") && FeatureFlags.defaultFor("not_a_flag") == false, "unknown flag conservative default");
        check(FeatureFlags.defaultFor(FeatureFlags.ROOT_FALLBACK), "Root fallback sub-switch true but inert while master off");
    }

    private static String repeat(char ch, int count) {
        char[] chars = new char[count]; java.util.Arrays.fill(chars, ch); return new String(chars);
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRec(k);
        f.delete();
    }
}

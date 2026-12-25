# TVGuard (TV 流畅守护)

**English overview** — [中文说明](README.md)

A lightweight, root-free memory guardian for **Android TV and TV boxes**. It monitors real-time available RAM, ZRAM swap, CPU load/thermal and background PSS hogs, and can perform **real two-stage background cleanup** via [Shizuku](https://github.com/RikkaApps/Shizuku) — without ever interrupting video playback, casting, or your screensaver.

## Highlights

- **Real cleanup via Shizuku (no root)**:
  - Stage A: `am kill` on non-protected background cache packages (`adj >= 900`).
  - Stage B: optional `am force-stop` on stubborn large apps that keep background services / decoder buffers alive after Stage A.
  - Reports verified process kills and before/after `MemAvailable` deltas — never fakes results. On 3 GB NVIDIA SHIELD it freed ~153 MiB PSS (+96 MiB available RAM) in ~2.6s silently.
- **Three-tier hardware auto-profiles (Low / Mid / High)**:
  - RAM tier (~1G class, 2–3G class, 4G+ class) × CPU tier (SoC model table + ARM core part IDs + max clock + core count).
  - Effective tier is the lower of the two, adjusting pressure thresholds, emergency lines, cooldowns, polling interval and cleanup batch limits. Auto or manual override in Settings.
- **Experience guardrails**:
  - Never cleans the foreground app, active system screensaver (auto-detected via `screensaver_components`), Shizuku itself, core/system/vendor services, IMEs, installers, media sessions, casting receivers or your whitelist.
  - Three media protection modes (`protect`, `balanced`, `active`). Silent background cleanup is allowed while the screensaver is in front.
- **Smart ZRAM & no-ZRAM support**: swap pressure only counts when `MemAvailable` is also below 1.5× the pressure threshold (prevents false pressure when Android swapped cold pages). Devices without ZRAM ignore swap thresholds cleanly.
- **Tiny background footprint**: UI runs in a separate `:ui` process that is destroyed and terminated when backgrounded; the daemon service process stays around **9–14 MiB PSS**.
- **Works without Shizuku too**: live metrics, read-only audit of memory hogs, and one-click jump to the system App Details page to force-stop manually. Never claims fake cleanups.
- **Privacy**: zero cloud telemetry or ads. A local HTTP server runs **only** while the QR-code wallpaper upload page is open, protected by a per-session random 64-bit token (requests without a valid `?t=` token get HTTP 403), with CORS wildcard removed and `X-Frame-Options: DENY` / CSP headers set. Bluetooth permission is requested only when you actually use speaker features. 20 bundled iPadOS/macOS-style wallpapers (trademarks and artwork belong to their respective owners) plus procedural gradients and custom uploads.
- **v6.2 reliability upgrades**:
  - Self-healing background service after package replacement (`MY_PACKAGE_REPLACED` + `GuardApplication`), accurate "background guard not running" status instead of zombie cached processes, and a read-only **Shizuku pipeline & timeout self-test** button in Settings → 回收策略.
  - `ShizukuBridge` no longer holds a lock across blocking pipe reads; watchdogs destroy the remote process immediately so `readLine` wakes up, and per-command exit codes are returned via `ShellBatch` instead of masking failures behind the last command's `$?`.
  - Cleanup refuses to run on stale process snapshots and only reports packages whose force-stop exit code was 0.

- **v6.3 unified UI & transition engine**:
  - Diagnostic Center now runs directly on the same Canvas list/page engine as Settings Center (`PAGE_DIAG`): identical selection pill interpolation, smooth scrolling, switch animations, and 240ms push/pop transitions across 1/2/3-level pages (legacy View dialog version removed).
  - Home background renders the sharp official or custom wallpaper first; new **Wallpaper Blur** slider (0–100%, default 20%) under Settings → Appearance with full-screen live preview and sample cards.
  - Smoother GPU composition (baked overlay veil, single-pass glass tint, cached font/text measurement), bundled NotoSansSC weights restored, and touch-navigation transition fixes.

## Installation

1. Install the APK from **GitHub Releases** (or build from source below).
2. (Recommended for real cleanup) Install official [Shizuku](https://github.com/RikkaApps/Shizuku/releases) matching your TV's CPU ABI, then start it over ADB:
   - Windows: `tools\start-shizuku-windows.bat <TV_IP>:5555`
   - macOS / Linux: `./tools/start-shizuku-unix.sh <TV_IP>:5555`
3. On the TV open **TV 流畅守护 → 设置中心 → 回收策略 → 申请 / 检测 Shizuku 授权** and choose **Always allow**.

> **Reboot caveat (non-root)**: Shizuku exits when the TV reboots. Re-run the tiny launcher script once after each reboot; TVGuard reconnects and resumes within seconds without re-granting permission.

## Build from source (no Gradle required)

Requirements: JDK 17 (or 11+), Android SDK Platform (API 30+) and Build-Tools.

```bash
export ANDROID_SDK_ROOT=/path/to/Android/sdk   # or write sdk.dir=... in local.properties
bash build.sh
```

Output: `c2guard-v6.3-universal.apk` (signed with your `~/.android/debug.keystore` by default; pass `OUT_DIR` to output elsewhere, `DEBUGGABLE=1` for a debuggable build). For custom release signing pass `KEYSTORE`, `KEYSTORE_PASS`, `KEY_ALIAS`, `KEY_PASS`. Prebuilt GitHub Release APKs (`c2guard-v6.3-universal-release.apk`) use a dedicated release keystore and will not update-over self-built debug APKs; upgrading from `v6.1` / `v6.2` Release with `adb install -r` keeps all settings.

## License

Apache License 2.0 — see [LICENSE](LICENSE) and [NOTICE](NOTICE). Uses Shizuku client libraries (`dev.rikka.shizuku` 13.1.5, Apache-2.0) and does not redistribute Shizuku itself.

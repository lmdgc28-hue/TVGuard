#!/usr/bin/env bash
# Start Shizuku (ADB mode) on Android TV from macOS / Linux.
# Usage: ./start-shizuku-unix.sh 192.168.1.50:5555
set -euo pipefail

ADB_BIN="${ADB:-adb}"
if [ $# -ge 1 ]; then
    DEV="$1"
else
    DEV="${DEV:-}"
fi

# If no target specified, auto-pick when exactly one online device is connected
if [ -z "$DEV" ]; then
    mapfile -t ONLINE < <("$ADB_BIN" devices | awk 'NR>1 && $2=="device" {print $1}')
    if [ "${#ONLINE[@]}" -eq 1 ]; then
        DEV="${ONLINE[0]}"
    else
        echo "Usage: $0 <TV_IP>:5555   (or set DEV env var / ADB env var)" >&2
        exit 1
    fi
fi

"$ADB_BIN" connect "$DEV" >/dev/null 2>&1 || true

if "$ADB_BIN" -s "$DEV" shell "pidof shizuku_server >/dev/null 2>&1"; then
    echo "Shizuku is already running on $DEV"
    exit 0
fi

if ! "$ADB_BIN" -s "$DEV" shell "pm path moe.shizuku.privileged.api >/dev/null 2>&1"; then
    echo "FAILED: Shizuku manager is not installed on $DEV."
    echo "Install it from https://github.com/RikkaApps/Shizuku/releases first."
    exit 1
fi

echo "Starting Shizuku on $DEV (auto arm64 / arm / x86_64) ..."
"$ADB_BIN" -s "$DEV" shell 'APK=$(pm path moe.shizuku.privileged.api | head -n 1 | cut -d: -f2); BASE=$(dirname "$APK"); SO=$(ls "$BASE"/lib/*/libshizuku.so 2>/dev/null | head -n 1); if [ -n "$SO" ]; then nohup "$SO" --apk="$APK" >/data/local/tmp/sz_start.log 2>&1 & fi'
sleep 3

if "$ADB_BIN" -s "$DEV" shell "pidof shizuku_server >/dev/null 2>&1"; then
    echo "Shizuku started successfully. TVGuard will reconnect automatically."
else
    echo "FAILED to start. Check network ADB is enabled and authorized."
    exit 1
fi

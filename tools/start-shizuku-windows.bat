@echo off
setlocal
REM Start Shizuku (ADB mode) on Android TV / TV box from Windows.
REM Usage:
REM   1) Edit DEV below, then double-click; or
REM   2) Run: start-shizuku-windows.bat 192.168.1.50:5555
REM Optional: set ADB environment variable to full path of adb.exe if adb is not in PATH.

if not "%~1"=="" (
    set "DEV=%~1"
) else (
    if "%DEV%"=="" set "DEV=192.168.1.100:5555"
)
if "%ADB%"=="" set "ADB=adb"

echo Target: %DEV%  (use: start-shizuku-windows.bat ^<TV_IP^>:5555 to specify)
"%ADB%" connect %DEV% >nul 2>&1

"%ADB%" -s %DEV% shell "pidof shizuku_server >/dev/null 2>&1"
if %errorlevel%==0 (
    echo Shizuku is already running.
    exit /b 0
)

REM Verify Shizuku manager is installed
"%ADB%" -s %DEV% shell "pm path moe.shizuku.privileged.api >/dev/null 2>&1"
if not %errorlevel%==0 (
    echo FAILED: Shizuku manager is not installed on the TV.
    echo Please install Shizuku from https://github.com/RikkaApps/Shizuku/releases first.
    pause
    exit /b 1
)

echo Starting Shizuku via bundled native library (auto arm64 / arm / x86_64) ...
"%ADB%" -s %DEV% shell "APK=$(pm path moe.shizuku.privileged.api | head -n 1 | cut -d: -f2); BASE=$(dirname $APK); SO=$(ls $BASE/lib/*/libshizuku.so 2>/dev/null | head -n 1); if [ x = x$SO ]; then echo NO_STARTER_LIB; else nohup $SO --apk=$APK >/data/local/tmp/sz_start.log 2>&1 & fi"
ping -n 5 127.0.0.1 >nul

"%ADB%" -s %DEV% shell "pidof shizuku_server >/dev/null 2>&1"
if %errorlevel%==0 (
    echo Shizuku started successfully. TVGuard will reconnect within a few seconds.
) else (
    echo FAILED to start. Check Wireless/Network ADB is enabled and authorized for this PC.
    echo Debug log on TV: adb -s %DEV% shell cat /data/local/tmp/sz_start.log
    pause
)
endlocal

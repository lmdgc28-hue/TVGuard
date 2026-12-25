#!/usr/bin/env bash
# TV 流畅守护（TVGuard）跨平台无 Gradle 构建脚本
# 支持：Windows（Git Bash / MSYS2）、macOS、Linux
# 可选环境变量：
#   ANDROID_SDK_ROOT / ANDROID_HOME   Android SDK 路径（也可写入 local.properties: sdk.dir=...）
#   JAVA_HOME                         JDK 11+ 路径
#   BUILD_TOOLS_VERSION               build-tools 版本（默认自动取最新已安装版本）
#   ANDROID_JAR                       指定 android.jar 路径（默认取最新 platforms/android-*）
#   VER                               版本名（默认读取 AndroidManifest.xml 的 versionName）
#   OUT_DIR / OUTPUT_NAME             输出目录与文件名（默认输出到项目根目录 c2guard-v<VER>.apk）
#   DEBUGGABLE=1                      给 APK 加 android:debuggable=true（仅建议调试用）
#   KEYSTORE / KEYSTORE_PASS / KEY_PASS / KEY_ALIAS  自定义发布签名；默认使用 ~/.android/debug.keystore
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$HERE"

# ---------- 平台与路径工具 ----------
IS_WIN=0
case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) IS_WIN=1 ;;
esac

to_native() {
    if [ "$IS_WIN" -eq 1 ] && command -v cygpath >/dev/null 2>&1; then
        cygpath -m "$1"
    else
        echo "$1"
    fi
}

BT_EXT=""
if [ "$IS_WIN" -eq 1 ]; then BT_EXT=".bat"; fi

# ---------- SDK 定位 ----------
SDK_DIR="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-${SDK:-}}}"
if [ -z "$SDK_DIR" ] && [ -f "$HERE/local.properties" ]; then
    SDK_DIR="$(sed -n 's/^sdk\.dir=//p' "$HERE/local.properties" | head -n 1 | tr -d '\r')"
fi
if [ -z "$SDK_DIR" ] || [ ! -d "$SDK_DIR" ]; then
    echo "ERROR: 未找到 Android SDK。请设置 ANDROID_SDK_ROOT 环境变量，或在 local.properties 写入 sdk.dir=/path/to/sdk" >&2
    exit 1
fi
SDK_DIR="$(to_native "$SDK_DIR")"

# ---------- build-tools / android.jar ----------
if [ -z "${BUILD_TOOLS_VERSION:-}" ]; then
    BT_DIR="$(ls -d "$SDK_DIR"/build-tools/* 2>/dev/null | sort -V | tail -n 1)"
else
    BT_DIR="$SDK_DIR/build-tools/$BUILD_TOOLS_VERSION"
fi
if [ -z "$BT_DIR" ] || [ ! -d "$BT_DIR" ]; then
    echo "ERROR: SDK 中未找到 build-tools，请先安装 Android SDK Build-Tools。" >&2
    exit 1
fi

ANDROID_JAR_PATH="${ANDROID_JAR:-}"
if [ -z "$ANDROID_JAR_PATH" ]; then
    ANDROID_JAR_PATH="$(ls "$SDK_DIR"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -n 1)"
fi
if [ -z "$ANDROID_JAR_PATH" ] || [ ! -f "$ANDROID_JAR_PATH" ]; then
    echo "ERROR: SDK 中未找到 platforms/android-*/android.jar（建议安装 API 30 或更高平台）。" >&2
    exit 1
fi

# ---------- JDK 定位 ----------
JHOME="${JAVA_HOME:-}"
if [ -z "$JHOME" ] || [ ! -x "$JHOME/bin/javac" ]; then
    if [ -x "$SDK_DIR/jdk-17/bin/javac" ]; then JHOME="$SDK_DIR/jdk-17"; fi
fi
if [ -z "$JHOME" ] || [ ! -x "$JHOME/bin/javac" ]; then
    if command -v javac >/dev/null 2>&1; then
        JAVAC_BIN="$(command -v javac)"
        JHOME="$(cd "$(dirname "$JAVAC_BIN")/.." && pwd)"
    fi
fi
if [ -z "$JHOME" ] || [ ! -x "$JHOME/bin/javac" ]; then
    echo "ERROR: 未找到 JDK（javac）。请安装 JDK 17 并设置 JAVA_HOME。" >&2
    exit 1
fi

# 统一转换为原生工具可识别的路径（Windows javac 需要盘符路径）
HERE_N="$(to_native "$HERE")"
SDK_N="$(to_native "$SDK_DIR")"
BT_N="$(to_native "$BT_DIR")"
ANDROID_N="$(to_native "$ANDROID_JAR_PATH")"
JHOME_N="$(to_native "$JHOME")"
JBIN="$JHOME_N/bin"
export JAVA_HOME="$(to_native "$JHOME")"
if [ "$IS_WIN" -eq 1 ]; then export JAVA_HOME="$(cygpath -w "$JHOME")"; fi

VER="${VER:-}"
if [ -z "$VER" ]; then
    VER="$(sed -n 's/.*versionName="\([^"]*\)".*/\1/p' "$HERE/AndroidManifest.xml" | head -n 1)"
fi
VER="${VER:-6.3-universal}"
OUT_APK="${OUTPUT_NAME:-c2guard-v${VER}.apk}"
OUT_DIR="${OUT_DIR:-$HERE_N}"
mkdir -p "$OUT_DIR"
OUT_DIR="$(to_native "$OUT_DIR")"

BUILD="$HERE_N/.build-work"
rm -rf "$BUILD"
trap 'rm -rf "$BUILD"' EXIT
mkdir -p "$BUILD/classes" "$BUILD/dex"

# ---------- 签名 keystore（首次自动生成 debug 签名） ----------
KS="${KEYSTORE:-$HOME/.android/debug.keystore}"
KS_PASS="${KEYSTORE_PASS:-android}"
KEY_PASS="${KEY_PASS:-$KS_PASS}"
KEY_ALIAS="${KEY_ALIAS:-androiddebugkey}"
if [ ! -f "$KS" ]; then
    echo "Generating debug keystore at $KS ..."
    mkdir -p "$(dirname "$KS")"
    "$JBIN/keytool" -genkeypair -v -keystore "$KS" -alias "$KEY_ALIAS" \
        -keyalg RSA -keysize 2048 -validity 10950 \
        -storepass "$KS_PASS" -keypass "$KEY_PASS" \
        -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
KS_N="$(to_native "$KS")"

# ---------- 编译与打包 ----------
echo "[1/6] Compiling resources with aapt2 ..."
"$BT_N/aapt2" compile --dir "$HERE_N/res" -o "$BUILD/compiled.zip"
LINK_EXTRA=()
if [ "${DEBUGGABLE:-0}" = "1" ]; then LINK_EXTRA+=(--debug-mode); fi
"$BT_N/aapt2" link -o "$BUILD/unsigned.apk" -I "$ANDROID_N" -A "$HERE_N/assets" \
    --manifest "$HERE_N/AndroidManifest.xml" --java "$BUILD/generated" "${LINK_EXTRA[@]}" "$BUILD/compiled.zip"

echo "[2/6] Compiling Java sources ..."
SOURCES=("$HERE_N"/src/com/kmdgc/c2guard/*.java)
CP_SEP=":"
if [ "$IS_WIN" -eq 1 ]; then CP_SEP=";"; fi
LIBS_CP="$HERE_N/libs/api-13.1.5.jar${CP_SEP}$HERE_N/libs/shared-13.1.5.jar${CP_SEP}$HERE_N/libs/aidl-13.1.5.jar${CP_SEP}$HERE_N/libs/provider-13.1.5.jar"
"$JBIN/javac" -encoding UTF-8 -source 8 -target 8 -Xlint:-options,-classfile \
    -classpath "$ANDROID_N$CP_SEP$LIBS_CP" -d "$BUILD/classes" "${SOURCES[@]}" "$BUILD/generated/com/kmdgc/c2guard/R.java"
"$JBIN/jar" cf "$BUILD/classes.jar" -C "$BUILD/classes" .

echo "[3/6] Dexing with d8 ..."
"$BT_N/d8$BT_EXT" --release --min-api 21 --lib "$ANDROID_N" --output "$BUILD/dex" \
    "$BUILD/classes.jar" \
    "$HERE_N/libs/api-13.1.5.jar" "$HERE_N/libs/shared-13.1.5.jar" \
    "$HERE_N/libs/aidl-13.1.5.jar" "$HERE_N/libs/provider-13.1.5.jar"

"$JBIN/jar" uf "$BUILD/unsigned.apk" -C "$BUILD/dex" classes.dex

# 兼容部分工具在 zip 中写入反斜杠的情况（有 python3/python 时归一化为正斜杠）
PY_BIN=""
if command -v python3 >/dev/null 2>&1; then PY_BIN="python3"; elif command -v python >/dev/null 2>&1; then PY_BIN="python"; fi
if [ -n "$PY_BIN" ]; then
    "$PY_BIN" - "$BUILD/unsigned.apk" <<'EOF'
import sys, struct
p = sys.argv[1]
b = bytearray(open(p, 'rb').read())
eocd = b.rfind(b'PK\x05\x06')
if eocd < 0:
    sys.exit(0)
cd_n = struct.unpack('<H', b[eocd+10:eocd+12])[0]
pos = struct.unpack('<I', b[eocd+16:eocd+20])[0]
for _ in range(cd_n):
    if b[pos:pos+4] != b'PK\x01\x02':
        break
    lho = struct.unpack('<I', b[pos+42:pos+46])[0]
    cd_fnl = struct.unpack('<H', b[pos+28:pos+30])[0]
    lfh_fnl = struct.unpack('<H', b[lho+26:lho+28])[0]
    for i in range(lho + 30, lho + 30 + lfh_fnl):
        if b[i] == 0x5C:
            b[i] = 0x2F
    for i in range(pos + 46, pos + 46 + cd_fnl):
        if b[i] == 0x5C:
            b[i] = 0x2F
    pos += 46 + cd_fnl + struct.unpack('<H', b[pos+30:pos+32])[0] + struct.unpack('<H', b[pos+32:pos+34])[0]
open(p, 'wb').write(b)
EOF
fi

echo "[4/6] Aligning ..."
"$BT_N/zipalign" -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

echo "[5/6] Signing ..."
"$BT_N/apksigner$BT_EXT" sign --ks "$KS_N" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KEY_PASS" \
    --ks-key-alias "$KEY_ALIAS" --out "$OUT_DIR/$OUT_APK" "$BUILD/aligned.apk"

echo "[6/6] Verifying ..."
"$BT_N/apksigner$BT_EXT" verify --print-certs "$OUT_DIR/$OUT_APK"
rm -f "$OUT_DIR/$OUT_APK.idsig"
"$BT_N/aapt" dump badging "$OUT_DIR/$OUT_APK" | grep -E "^package:|application-label:" || true
echo "BUILT: $OUT_DIR/$OUT_APK"

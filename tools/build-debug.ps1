param(
    [string]$Sdk = $env:ANDROID_SDK_ROOT,
    [string]$BuildTools = '34.0.0',
    [string]$Platform = 'android-33',
    [string]$Key = (Join-Path $HOME '.android\debug.keystore')
)
$ErrorActionPreference = 'Stop'
if (-not $Sdk) { throw 'Set ANDROID_SDK_ROOT or pass -Sdk.' }
$root = Split-Path $PSScriptRoot -Parent
$jdk = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { Join-Path $Sdk 'jdk-17' }
$bin = Join-Path $jdk 'bin'; $tools = Join-Path $Sdk "build-tools\$BuildTools"
$android = Join-Path $Sdk "platforms\$Platform\android.jar"
$base = Join-Path $root '.build-work'
$run = Join-Path $base ('run-' + (Get-Date -Format 'yyyyMMdd-HHmmss-ffff'))
foreach ($part in @('classes','dex','generated')) { New-Item -ItemType Directory -Path (Join-Path $run $part) -Force | Out-Null }
$env:JAVA_HOME = $jdk
function Invoke-Step([string]$Name, [scriptblock]$Command) {
    Write-Output "--- $Name ---"
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try { & $Command 2>&1 | ForEach-Object { $_.ToString() } } finally { $ErrorActionPreference = $prevEap }
    $code = $LASTEXITCODE
    if ($code -ne 0) { throw "$Name failed with exit code $code" }
}
$compiled = Join-Path $run 'resources.zip'; $unsigned = Join-Path $run 'unsigned.apk'
$classes = Join-Path $run 'classes'; $dex = Join-Path $run 'dex'; $generated = Join-Path $run 'generated'
Invoke-Step 'Compile resources' { & (Join-Path $tools 'aapt2.exe') compile --dir (Join-Path $root 'res') -o $compiled }
Invoke-Step 'Link resources' { & (Join-Path $tools 'aapt2.exe') link -o $unsigned -I $android -A (Join-Path $root 'assets') --manifest (Join-Path $root 'AndroidManifest.xml') --java $generated --debug-mode $compiled }
$libs = @('api-13.1.5.jar','shared-13.1.5.jar','aidl-13.1.5.jar','provider-13.1.5.jar') | ForEach-Object { Join-Path (Join-Path $root 'libs') $_ }
$classpath = (@($android) + @($libs)) -join ';'
$sources = @(Get-ChildItem -LiteralPath (Join-Path $root 'src\com\kmdgc\c2guard') -Filter '*.java' -File | ForEach-Object FullName)
$sources += Join-Path $generated 'com\kmdgc\c2guard\R.java'
Invoke-Step 'Compile Java' { & (Join-Path $bin 'javac.exe') -encoding UTF-8 -source 8 -target 8 -Xlint:-options -classpath $classpath -d $classes @sources }
$jar = Join-Path $run 'classes.jar'
Invoke-Step 'Package classes' { & (Join-Path $bin 'jar.exe') cf $jar -C $classes . }
Invoke-Step 'Dex' { & (Join-Path $tools 'd8.bat') --release --min-api 21 --lib $android --output $dex $jar @libs }
Invoke-Step 'Add dex' { & (Join-Path $bin 'jar.exe') uf $unsigned -C $dex classes.dex }
$aligned = Join-Path $run 'aligned.apk'; $key = $Key; $apk = Join-Path $base 'TVGuard-debug.apk'
Invoke-Step 'Align' { & (Join-Path $tools 'zipalign.exe') -f 4 $unsigned $aligned }
if (-not (Test-Path -LiteralPath $key)) {
    $keyDir = Split-Path $key -Parent
    if ($keyDir -and -not (Test-Path -LiteralPath $keyDir)) { New-Item -ItemType Directory -Path $keyDir -Force | Out-Null }
    Invoke-Step 'Create debug key' { & (Join-Path $bin 'keytool.exe') -genkeypair -keystore $key -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 3650 -storepass android -keypass android -dname 'CN=Android Debug,O=Android,C=US' }
}
Invoke-Step 'Sign debug APK' { & (Join-Path $tools 'apksigner.bat') sign --ks $key --ks-pass pass:android --key-pass pass:android --ks-key-alias androiddebugkey --out $apk $aligned }
Invoke-Step 'Verify signature' { & (Join-Path $tools 'apksigner.bat') verify $apk }
Write-Output "APK: $apk"

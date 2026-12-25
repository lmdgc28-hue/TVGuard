param([string]$Sdk = $env:ANDROID_SDK_ROOT)
$ErrorActionPreference = 'Stop'
if (-not $Sdk) { throw 'Set ANDROID_SDK_ROOT or pass -Sdk.' }
$root = Split-Path $PSScriptRoot -Parent
$base = Join-Path $root '.build-work'
$run = Get-ChildItem -LiteralPath $base -Directory -Filter 'run-*' | Sort-Object Name -Descending | Select-Object -First 1
if (-not $run) { throw 'Run build-debug.ps1 first.' }
$stage = Join-Path $base ('lint-' + (Get-Date -Format 'yyyyMMdd-HHmmss-ffff'))
$src = Join-Path $stage 'src\com\kmdgc\c2guard'
foreach ($dir in @($src, (Join-Path $stage 'res\values'), (Join-Path $stage 'res\values-en'))) {
    New-Item -ItemType Directory -Path $dir -Force | Out-Null
}
$checkFiles = @(
    'DiagnosticPanel.java','DiagTheme.java','UiTokens.java','OverlayScaffold.java','SkeletonView.java','IosDialog.java','SettingsSearch.java','MinimalHud.java','MainActivity.java','DiagnosticExporter.java',
    'DiagnosticShareProvider.java','DiagnosticMetrics.java','DesignTokens.java','RenderPolicy.java',
    'Redaction.java','FeatureFlags.java'
)
foreach ($name in $checkFiles) {
    Copy-Item -LiteralPath (Join-Path $root "src\com\kmdgc\c2guard\$name") -Destination $src
}
foreach ($locale in @('values','values-en')) {
    Get-ChildItem -LiteralPath (Join-Path $root "res\$locale") -Filter '*.xml' -File | ForEach-Object {
        Copy-Item -LiteralPath $_.FullName -Destination (Join-Path $stage "res\$locale")
    }
}
$manifest = '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.kmdgc.c2guard"><uses-sdk android:minSdkVersion="21" android:targetSdkVersion="33"/><application android:label="@string/app_name"/></manifest>'
[IO.File]::WriteAllText((Join-Path $stage 'AndroidManifest.xml'), $manifest)
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = Join-Path $Sdk 'jdk-17' }
$env:ANDROID_SDK_ROOT = $Sdk
$libs = @('api-13.1.5.jar','shared-13.1.5.jar','aidl-13.1.5.jar','provider-13.1.5.jar') | ForEach-Object { Join-Path $root "libs\$_" }
$cp = (@((Join-Path $run.FullName 'classes')) + $libs) -join ';'
$report = Join-Path $stage 'report.txt'
$lintBat = Join-Path $Sdk 'cmdline-tools\latest\bin\lint.bat'
$prevEap = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
& $lintBat --sdk-home $Sdk --compile-sdk-version 33 `
    --sources (Join-Path $stage 'src') --resources (Join-Path $stage 'res') --classpath $cp `
    --check 'NewApi,InlinedApi,DrawAllocation,HardcodedText,SetTextI18n,ObsoleteSdkInt' --exitcode --text $report $stage 2>&1 | ForEach-Object { $_.ToString() }
$code = $LASTEXITCODE
$ErrorActionPreference = $prevEap
if (Test-Path -LiteralPath $report) { Get-Content -LiteralPath $report }
if ($code -ne 0) { throw "Lint failed ($code). See $report" }
Write-Output "Lint report: $report"

param([string]$Sdk = $env:ANDROID_SDK_ROOT)
$ErrorActionPreference = 'Stop'
if (-not $Sdk) { throw 'Set ANDROID_SDK_ROOT or pass -Sdk.' }
$root = Split-Path $PSScriptRoot -Parent
$run = Get-ChildItem -LiteralPath (Join-Path $root '.build-work') -Directory -Filter 'run-*' -ErrorAction SilentlyContinue |
    Where-Object { Test-Path (Join-Path $_.FullName 'classes\com\kmdgc\c2guard\ShieldEngine.class') } |
    Sort-Object Name -Descending | Select-Object -First 1
if (-not $run) { throw 'Run build-debug.ps1 first so Android classes are available on the test classpath.' }
$out = Join-Path $PSScriptRoot '.diagnostic-test-work'
if (Test-Path -LiteralPath $out) { Remove-Item -LiteralPath $out -Recurse -Force }
$emptySrc = Join-Path $out 'empty-src'
New-Item -ItemType Directory -Path $emptySrc -Force | Out-Null
$jdkHome = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { Join-Path $Sdk 'jdk-17' }
$javac = Join-Path $jdkHome 'bin\javac.exe'
$java = Join-Path $jdkHome 'bin\java.exe'
$android = Join-Path $Sdk 'platforms\android-33\android.jar'
$libs = @('api-13.1.5.jar','shared-13.1.5.jar','aidl-13.1.5.jar','provider-13.1.5.jar') | ForEach-Object { Join-Path $root "libs\$_" }
$cp = (@($android, (Join-Path $run.FullName 'classes')) + $libs) -join ';'
$src = Join-Path $root 'src\com\kmdgc\c2guard'
$names = @(
    'DiagnosticText.java', 'DiagnosticMetrics.java', 'Redaction.java', 'JsonLite.java',
    'CommandTypes.java', 'CommandPolicy.java', 'CommandExecutor.java', 'Backend.java', 'BackendSelector.java',
    'BackendStateMachine.java', 'CircuitBreaker.java', 'CleanReportStore.java', 'SnapshotStore.java',
    'CommandAudit.java', 'SafetyGate.java', 'AppProfiler.java', 'NetworkHealth.java', 'SystemLogFilter.java',
    'DisplayAfr.java', 'RenderPolicy.java', 'DesignTokens.java', 'WatchdogPolicy.java', 'ProcessRunner.java',
    'DiagnosticArchive.java', 'CrossProcessLock.java', 'KeyValueFile.java', 'FeatureFlags.java'
)
$sources = @($names | ForEach-Object { Join-Path $src $_ })
$sources += (Join-Path $root 'tests\DiagnosticTests.java')
$prevEap = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
& $javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -classpath $cp -sourcepath $emptySrc -d $out $sources 2>&1 | ForEach-Object { $_.ToString() }
$compileCode = $LASTEXITCODE
$ErrorActionPreference = $prevEap
if ($compileCode -ne 0) { throw 'Test compilation failed.' }
$prevEap = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
& $java -classpath "$out;$cp" com.kmdgc.c2guard.DiagnosticTests 2>&1 | ForEach-Object { $_.ToString() }
$runCode = $LASTEXITCODE
$ErrorActionPreference = $prevEap
if ($runCode -ne 0) { throw 'Tests failed.' }

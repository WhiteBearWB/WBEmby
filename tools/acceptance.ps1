param(
    [ValidateSet('debug', 'release')] [string]$Variant = 'release',
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'env.ps1')

$report = [ordered]@{}
function Step($name, $block) {
    Write-Host ("== " + $name) -ForegroundColor Cyan
    try { $r = & $block; $report[$name] = "OK"; return $r }
    catch { $report[$name] = "FAIL: $($_.Exception.Message)"; throw }
}

if (-not $SkipBuild) {
    Step 'build' { & (Join-Path $PSScriptRoot 'build.ps1') -Variant $Variant | Select-Object -Last 3 | Out-Host }
}

Step 'device' { & $WbAdb devices | Out-Host }

$apk = if ($Variant -eq 'release') {
    Join-Path $WbProject 'app\build\outputs\apk\release\app-release.apk'
} else {
    Join-Path $WbProject 'app\build\outputs\apk\debug\app-debug.apk'
}
if (-not (Test-Path $apk)) { throw "APK missing: $apk" }
$report['apk'] = "{0} ({1:N2} MB)" -f (Split-Path -Leaf $apk), ((Get-Item $apk).Length / 1MB)

if ($Variant -eq 'release') {
    # release is signed with the local keystore: a debug build with the same applicationId must go first.
    & $WbAdb uninstall $WbPackage 2>&1 | Out-Null
}

Step 'install' { & (Join-Path $PSScriptRoot 'install.ps1') -Variant $Variant | Out-Host }
Start-Sleep -Seconds 5
Step 'screenshot' { & (Join-Path $PSScriptRoot 'shot.ps1') -Name ("accept_" + $Variant) | Out-Host }

$pid = (& $WbAdb shell pidof $WbPackage).Trim()
$report['pid'] = if ($pid) { $pid } else { 'NOT RUNNING' }

$crashes = & $WbAdb logcat -d -t 600 *:E 2>&1 | Select-String -Pattern 'FATAL EXCEPTION|AndroidRuntime: .*com.whitebear.emby'
$report['crashLines'] = if ($crashes) { $crashes.Count } else { 0 }
if ($crashes) { $crashes | Select-Object -First 20 | ForEach-Object { $_.Line } }

Write-Host ''
Write-Host '==== acceptance summary ====' -ForegroundColor Green
$report.GetEnumerator() | ForEach-Object { "{0,-12} {1}" -f $_.Key, $_.Value }
if ($report['crashLines'] -ne 0) { exit 2 }

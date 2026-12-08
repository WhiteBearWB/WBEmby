param(
    [ValidateSet('debug', 'release')] [string]$Variant = 'debug',
    [switch]$NoLaunch
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'env.ps1')

$apk = if ($Variant -eq 'release') {
    Join-Path $WbProject 'app\build\outputs\apk\release\app-release.apk'
} else {
    Join-Path $WbProject 'app\build\outputs\apk\debug\app-debug.apk'
}
if (-not (Test-Path $apk)) { throw "APK not found: $apk (run tools\build.ps1 first)" }

$mutex = New-Object System.Threading.Mutex($false, 'Global\WhiteBearEmbyDevice')
if (-not $mutex.WaitOne([TimeSpan]::FromMinutes(10))) { throw 'timed out waiting for the device mutex' }
try {
    & $WbAdb shell svc power stayon true | Out-Null
    & $WbAdb install -r -d $apk
    if ($LASTEXITCODE -ne 0) { throw 'adb install failed' }
    if (-not $NoLaunch) {
        & $WbAdb shell input keyevent KEYCODE_WAKEUP | Out-Null
        & $WbAdb shell wm dismiss-keyguard | Out-Null
        & $WbAdb shell am force-stop $WbPackage | Out-Null
        & $WbAdb shell am start -W -n $WbActivity | Out-Null
    }
} finally {
    $mutex.ReleaseMutex()
    $mutex.Dispose()
}

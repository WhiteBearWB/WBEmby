param([string]$Version = '1.0.0')
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'env.ps1')

& (Join-Path $PSScriptRoot 'build.ps1') -Variant release | Select-Object -Last 4 | Out-Host

$apk = Join-Path $WbProject 'app\build\outputs\apk\release\app-release.apk'
if (-not (Test-Path $apk)) { throw "release APK missing: $apk" }

$dist = Join-Path $WbProject 'dist'
New-Item -ItemType Directory -Force $dist | Out-Null
$target = Join-Path $dist ("WBEmby-{0}.apk" -f $Version)
Copy-Item $apk $target -Force
"packaged: $target ({0:N2} MB)" -f ((Get-Item $target).Length / 1MB)

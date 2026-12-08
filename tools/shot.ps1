param([string]$Name = 'shot')
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'env.ps1')

$dir = Join-Path $WbProject 'shots'
New-Item -ItemType Directory -Force $dir | Out-Null
$out = Join-Path $dir ("{0}.png" -f $Name)
# Two-step: device-side PNG then pull. 'exec-out > file' is unreliable through PowerShell.
& $WbAdb shell screencap -p /sdcard/_wb_shot.png | Out-Null
& $WbAdb pull /sdcard/_wb_shot.png $out | Out-Null
if (-not (Test-Path $out) -or (Get-Item $out).Length -lt 1000) { throw "screenshot failed: $out" }
"OK {0} ({1} bytes)" -f $out, (Get-Item $out).Length

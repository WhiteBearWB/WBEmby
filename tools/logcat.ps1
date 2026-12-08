param([int]$Lines = 200, [switch]$Clear)
. (Join-Path $PSScriptRoot 'env.ps1')
if ($Clear) { & $WbAdb logcat -c }
& $WbAdb logcat -d -t $Lines *:E

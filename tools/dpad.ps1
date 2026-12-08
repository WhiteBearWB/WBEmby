param(
    [Parameter(Mandatory = $true)][string]$Key,
    [int]$Repeat = 1,
    [int]$DelayMs = 180
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'env.ps1')

$map = @{
    up = '19'; down = '20'; left = '21'; right = '22'; ok = '23'; center = '23'
    back = '4'; home = '3'; menu = '82'; play = '126'; pause = '127'
    playpause = '85'; next = '87'; prev = '88'; ff = '90'; rew = '89'
}
$codes = @()
foreach ($k in $Key.Split(',')) {
    $name = $k.Trim().ToLowerInvariant()
    if (-not $map.ContainsKey($name)) { throw "unknown key: $name" }
    $codes += $map[$name]
}
for ($i = 0; $i -lt $Repeat; $i++) {
    foreach ($c in $codes) {
        & $WbAdb shell input keyevent $c
        Start-Sleep -Milliseconds $DelayMs
    }
}

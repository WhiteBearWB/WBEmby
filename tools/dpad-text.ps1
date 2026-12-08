param([Parameter(Mandatory = $true)][string]$Text)
# Sends literal text to the focused field. Device IMEs may repeat characters, so prefer the on-screen keyboard for deterministic input.
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'env.ps1')
foreach ($ch in $Text.ToCharArray()) {
    $code = [int][char]$ch
    & $WbAdb shell input keyevent $code
    Start-Sleep -Milliseconds 120
}

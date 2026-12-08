# Starts the mock Emby server as a detached process so it outlives any agent shell.
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$server = Join-Path $here 'server.js'
$pidFile = Join-Path $here 'state\server.pid'
New-Item -ItemType Directory -Force (Split-Path $pidFile) | Out-Null

$existing = Get-CimInstance Win32_Process -Filter "Name='node.exe'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -like '*mock-emby*server.js*' }
if ($existing) {
    "already running (pid $($existing.ProcessId -join ','))"
    exit 0
}

$p = Start-Process -FilePath 'node' -ArgumentList @($server) -WorkingDirectory $here -WindowStyle Hidden -PassThru
$p.Id | Set-Content -Path $pidFile -Encoding ascii
Start-Sleep -Seconds 2
try {
    $r = Invoke-WebRequest 'http://127.0.0.1:8096/System/Info/Public' -UseBasicParsing -TimeoutSec 8
    "started pid $($p.Id), /System/Info/Public -> $($r.StatusCode)"
} catch {
    "started pid $($p.Id) but probe failed: $($_.Exception.Message)"
}
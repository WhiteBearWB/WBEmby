$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $PSScriptRoot
$pidFile = Join-Path $here 'state\server.pid'
$procs = Get-CimInstance Win32_Process -Filter "Name='node.exe'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -like '*mock-emby*server.js*' }
if (-not $procs) { 'not running'; exit 0 }
foreach ($p in $procs) { Stop-Process -Id $p.ProcessId -Force }
Remove-Item $pidFile -ErrorAction SilentlyContinue
"stopped $($procs.ProcessId -join ',')"

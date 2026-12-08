param(
    [ValidateSet('debug', 'release')] [string]$Variant = 'debug',
    [string]$Task = '',
    [switch]$SkipTests
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'env.ps1')

if (-not $Task) { $Task = if ($Variant -eq 'release') { ':app:assembleRelease' } else { ':app:assembleDebug' } }

# Several agents share one Gradle project; serialise builds to avoid lock fights.
$mutex = New-Object System.Threading.Mutex($false, 'Global\WhiteBearEmbyGradle')
if (-not $mutex.WaitOne([TimeSpan]::FromMinutes(25))) { throw 'timed out waiting for the Gradle mutex' }
try {
    & $WbGradle -p $WbProject $Task --console=plain
    $code = $LASTEXITCODE
} finally {
    $mutex.ReleaseMutex()
    $mutex.Dispose()
}
exit $code

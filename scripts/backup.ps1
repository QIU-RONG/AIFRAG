param(
    [string]$OutDir = "",
    [ValidateSet("docker", "local")][string]$Mode = "docker",
    [string]$PgBin = "",
    [string]$DbHost = "",
    [int]$DbPort = 0,
    [string]$DbName = "",
    [string]$DbUser = "",
    [string]$DbPassword = "",
    [string]$StorageRoot = ""
)

# Backup PostgreSQL (custom format), uploaded files and manifest.json.
# Wrapper around scripts/backup.mjs (Node.js 20+).
# Docker Compose mode (default):
#   .\scripts\backup.ps1
# Local PostgreSQL mode:
#   .\scripts\backup.ps1 -Mode local -PgBin "D:\PostgreSQL\bin" -DbHost 127.0.0.1 -DbPort 5432 `
#       -DbName aifrag -DbUser aifrag -DbPassword aifrag
# See scripts/backup.mjs --help or README "备份与恢复".
$ErrorActionPreference = "Stop"
$root = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
if (-not (Get-Command node -ErrorAction SilentlyContinue)) { throw "Node.js 20+ is required" }

$nodeArgs = @((Join-Path $PSScriptRoot "backup.mjs"), "--mode", $Mode)
if ($OutDir) { $nodeArgs += @("--out", $OutDir) }
if ($PgBin) { $nodeArgs += @("--pg-bin", $PgBin) }
if ($DbHost) { $nodeArgs += @("--db-host", $DbHost) }
if ($DbPort -gt 0) { $nodeArgs += @("--db-port", "$DbPort") }
if ($DbName) { $nodeArgs += @("--db-name", $DbName) }
if ($DbUser) { $nodeArgs += @("--db-user", $DbUser) }
if ($PSBoundParameters.ContainsKey("DbPassword")) { $nodeArgs += @("--db-password", $DbPassword) }
if ($StorageRoot) { $nodeArgs += @("--storage-root", $StorageRoot) }

Push-Location $root
try {
    & node @nodeArgs
    $code = $LASTEXITCODE
} finally {
    Pop-Location
}
exit $code

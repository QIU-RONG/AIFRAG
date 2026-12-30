param(
    [Parameter(Mandatory = $true)][string]$BackupDir,
    [ValidateSet("", "docker", "local")][string]$Mode = "",
    [string]$TargetDb = "",
    [string]$TargetStorageRoot = "",
    [string]$PgBin = "",
    [string]$DbHost = "",
    [int]$DbPort = 0,
    [string]$DbUser = "",
    [string]$DbPassword = "",
    [switch]$Force,
    [switch]$SkipFiles,
    [string]$Report = ""
)

# Verify and restore a backup created by scripts/backup.ps1 / backup.mjs.
# Wrapper around scripts/restore.mjs (Node.js 20+).
#
# Safe defaults (local mode): restores into a NEW database <source>_restored and
# extracts files into <backup>\restored-files; live DB/storage are not touched.
# Docker mode restores IN PLACE into the compose database - stop the backend first.
#
# Drill example (local PostgreSQL):
#   .\scripts\restore.ps1 -BackupDir backups\20261230-180000 -Mode local -PgBin "D:\PostgreSQL\bin" `
#       -DbHost 127.0.0.1 -DbPort 5432 -DbUser aifrag -DbPassword aifrag
# In-place restore example: add -TargetDb aifrag -TargetStorageRoot backend\data\files -Force
# See scripts/restore.mjs --help or README "备份与恢复".
$ErrorActionPreference = "Stop"
$root = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
if (-not (Get-Command node -ErrorAction SilentlyContinue)) { throw "Node.js 20+ is required" }

$nodeArgs = @((Join-Path $PSScriptRoot "restore.mjs"), "--backup", $BackupDir)
if ($Mode) { $nodeArgs += @("--mode", $Mode) }
if ($TargetDb) { $nodeArgs += @("--target-db", $TargetDb) }
if ($TargetStorageRoot) { $nodeArgs += @("--target-storage-root", $TargetStorageRoot) }
if ($PgBin) { $nodeArgs += @("--pg-bin", $PgBin) }
if ($DbHost) { $nodeArgs += @("--db-host", $DbHost) }
if ($DbPort -gt 0) { $nodeArgs += @("--db-port", "$DbPort") }
if ($DbUser) { $nodeArgs += @("--db-user", $DbUser) }
if ($PSBoundParameters.ContainsKey("DbPassword")) { $nodeArgs += @("--db-password", $DbPassword) }
if ($Force) { $nodeArgs += "--force" }
if ($SkipFiles) { $nodeArgs += "--skip-files" }
if ($Report) { $nodeArgs += @("--report", $Report) }

Push-Location $root
try {
    & node @nodeArgs
    $code = $LASTEXITCODE
} finally {
    Pop-Location
}
exit $code

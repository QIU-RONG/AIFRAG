param([string]$OutDir = "")

# Backup PostgreSQL (custom format) and uploaded files. Requires Docker Compose.
# Usage: .\scripts\backup.ps1 [-OutDir backups\20261227-120000]
$ErrorActionPreference = "Stop"
$root = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
Push-Location $root
try {
    if (-not $OutDir) { $OutDir = Join-Path "backups" (Get-Date -Format "yyyyMMdd-HHmmss") }
    New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

    & docker compose exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc -f /tmp/aifrag.dump'
    if ($LASTEXITCODE -ne 0) { throw "pg_dump failed" }
    & docker compose cp "postgres:/tmp/aifrag.dump" (Join-Path $OutDir "aifrag.dump")
    if ($LASTEXITCODE -ne 0) { throw "docker compose cp failed" }
    & docker compose exec -T postgres rm -f /tmp/aifrag.dump

    $filesDir = if ($env:KB_STORAGE_ROOT) { $env:KB_STORAGE_ROOT } else { "backend\data\files" }
    if (Test-Path -LiteralPath $filesDir) {
        $source = (Resolve-Path -LiteralPath $filesDir).Path
        Compress-Archive -Path (Join-Path $source "*") -DestinationPath (Join-Path $OutDir "files.zip") -Force
        Write-Host "files archived from $source"
    } else {
        Write-Host "No storage directory at $filesDir; skipped uploaded files"
    }
    Write-Host "Backup written to $OutDir"
} finally {
    Pop-Location
}

#!/usr/bin/env bash
# Backup PostgreSQL (custom format) and uploaded files. Requires Docker Compose.
# Usage: ./scripts/backup.sh [output_dir]
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
OUT="${1:-backups/$(date +%Y%m%d-%H%M%S)}"
mkdir -p "$OUT"

docker compose exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc -f /tmp/aifrag.dump'
docker compose cp postgres:/tmp/aifrag.dump "$OUT/aifrag.dump"
docker compose exec -T postgres rm -f /tmp/aifrag.dump

FILES_DIR="${KB_STORAGE_ROOT:-backend/data/files}"
if [ -d "$FILES_DIR" ]; then
  tar -czf "$OUT/files.tar.gz" -C "$(dirname "$FILES_DIR")" "$(basename "$FILES_DIR")"
  echo "files archived from $FILES_DIR"
else
  echo "No storage directory at $FILES_DIR; skipped uploaded files"
fi
echo "Backup written to $OUT"

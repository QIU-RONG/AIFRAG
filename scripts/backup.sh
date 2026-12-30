#!/usr/bin/env bash
# Backup PostgreSQL (custom format), uploaded files and manifest.json.
# Thin wrapper around scripts/backup.mjs (Node.js 20+).
#
# Docker Compose mode (default):
#   ./scripts/backup.sh
# Local PostgreSQL mode:
#   KB_BACKUP_MODE=local KB_PG_BIN=/path/to/postgres/bin \
#     KB_DB_HOST=127.0.0.1 KB_DB_PORT=5432 KB_DB_NAME=aifrag KB_DB_USER=aifrag KB_DB_PASSWORD=aifrag \
#     ./scripts/backup.sh [output_dir]
# See scripts/backup.mjs --help or README "备份与恢复".
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v node >/dev/null 2>&1 || { echo "Node.js 20+ is required" >&2; exit 1; }

# Backwards compatible: a single positional argument is the output directory.
if [ $# -eq 1 ] && [[ "$1" != --* ]]; then
  exec node "$ROOT/scripts/backup.mjs" --out "$1"
fi
exec node "$ROOT/scripts/backup.mjs" "$@"

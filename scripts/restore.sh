#!/usr/bin/env bash
# Verify and restore a backup created by scripts/backup.sh / backup.mjs.
# Thin wrapper around scripts/restore.mjs (Node.js 20+).
#
# Safe defaults (local mode): restores into a NEW database <source>_restored and
# extracts files into <backup>/restored-files; live DB/storage are not touched.
# Docker mode restores IN PLACE into the compose database - stop the backend first.
#
# Drill example (local PostgreSQL):
#   KB_RESTORE_MODE=local KB_PG_BIN=/path/to/postgres/bin \
#     KB_DB_HOST=127.0.0.1 KB_DB_PORT=5432 KB_DB_USER=aifrag KB_DB_PASSWORD=aifrag \
#     ./scripts/restore.sh backups/20261230-180000
# In-place restore: append --target-db aifrag --target-storage-root backend/data/files --force
# See scripts/restore.mjs --help or README "备份与恢复".
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v node >/dev/null 2>&1 || { echo "Node.js 20+ is required" >&2; exit 1; }

if [ $# -eq 1 ] && [[ "$1" != --* ]]; then
  exec node "$ROOT/scripts/restore.mjs" --backup "$1"
fi
exec node "$ROOT/scripts/restore.mjs" "$@"

#!/usr/bin/env node
/**
 * Backup PostgreSQL (custom format) + uploaded files + manifest.
 *
 *   node scripts/backup.mjs [--mode docker|local] [--out backups/<timestamp>]
 *     [--pg-bin <postgres bin dir>] [--db-host 127.0.0.1] [--db-port 5432]
 *     [--db-name aifrag] [--db-user aifrag] [--db-password ...]
 *     [--storage-root backend/data/files]
 *
 * Modes:
 *   docker (default, same as before): pg_dump inside the `postgres` compose service,
 *                                    files archived from the host KB_STORAGE_ROOT.
 *   local:                           direct pg_dump/psql against a local PostgreSQL
 *                                    (use --pg-bin when pg_dump is not on PATH).
 *
 * Output: aifrag.dump, files.tar.gz (unless the storage dir is missing),
 * manifest.json (checksums + row counts + per-table fingerprints).
 * Secrets (.env, KB_JWT_SECRET, DB password) are never written to the manifest.
 *
 * Run the backup with the backend stopped (or at least quiet) for a consistent
 * file archive; DB and files are not snapshotted in one transaction.
 */
import fs from 'node:fs'
import path from 'node:path'
import {
  REPO_ROOT,
  STATS_SQL,
  TABLE_NAMES,
  TAR_TOOL,
  dockerCompose,
  localStamp,
  parseCli,
  parseJson,
  pgTool,
  querySql,
  resolveDb,
  resolvePgBin,
  run,
  sha256File,
  str,
  walkFiles,
  writeJson,
} from './backup-common.mjs'

const USAGE = `Usage: node scripts/backup.mjs [options]
  --mode docker|local        docker = compose postgres service (default); local = direct pg_dump
  --out <dir>                output dir (default backups/<timestamp>)
  --pg-bin <dir>             directory containing pg_dump/psql (local mode; or set KB_PG_BIN)
  --db-host/--db-port/--db-name/--db-user/--db-password
                             local mode connection (or KB_DB_HOST/PORT/NAME/USER/PASSWORD)
  --storage-root <dir>       uploaded files dir (default KB_STORAGE_ROOT or backend/data/files)
  --help`

function fail(message) {
  console.error(`[backup] ERROR: ${message}`)
  process.exit(1)
}

let o
try {
  o = parseCli(process.argv.slice(2))
  if (o.help) {
    console.log(USAGE)
    process.exit(0)
  }
  const mode = str(o.mode) || process.env.KB_BACKUP_MODE || 'docker'
  if (!['docker', 'local'].includes(mode)) fail(`unsupported --mode "${mode}" (use docker or local)`)

  const outDir = path.resolve(REPO_ROOT, str(o.out) || path.join('backups', localStamp()))
  if (fs.existsSync(path.join(outDir, 'manifest.json')) || fs.existsSync(path.join(outDir, 'aifrag.dump'))) {
    fail(`backup output already exists in ${outDir}; choose a new --out directory`)
  }
  fs.mkdirSync(outDir, { recursive: true })
  const dumpPath = path.join(outDir, 'aifrag.dump')

  const db = resolveDb(o)
  const pgBin = resolvePgBin(o)
  let stats
  let databaseMeta

  if (mode === 'local') {
    console.log(`[backup] pg_dump ${db.user}@${db.host}:${db.port}/${db.name} -> ${dumpPath}`)
    run(
      pgTool('pg_dump', pgBin),
      ['-h', db.host, '-p', String(db.port), '-U', db.user, '-d', db.name, '-Fc', '-f', dumpPath],
      { env: { PGPASSWORD: db.password }, label: 'pg_dump' },
    )
    stats = parseJson(querySql('local', db, pgBin, STATS_SQL, { database: db.name }), 'database stats')
    databaseMeta = { host: db.host, port: db.port, name: stats.database || db.name, user: db.user }
  } else {
    console.log('[backup] pg_dump inside docker compose postgres service ...')
    dockerCompose(['exec', '-T', 'postgres', 'sh', '-c', 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc -f /tmp/aifrag.dump'])
    try {
      dockerCompose(['cp', 'postgres:/tmp/aifrag.dump', dumpPath], { label: 'docker compose cp' })
    } finally {
      dockerCompose(['exec', '-T', 'postgres', 'rm', '-f', '/tmp/aifrag.dump'], { label: 'docker compose rm' })
    }
    stats = parseJson(querySql('docker', db, pgBin, STATS_SQL), 'database stats')
    databaseMeta = { mode: 'docker', name: stats.database }
  }

  // Uploaded files: archive the contents of the storage root (paths relative to it).
  const storageRoot = path.resolve(REPO_ROOT, str(o['storage-root']) || process.env.KB_STORAGE_ROOT || path.join('backend', 'data', 'files'))
  let filesMeta = null
  if (fs.existsSync(storageRoot) && fs.statSync(storageRoot).isDirectory()) {
    const archived = walkFiles(storageRoot)
    const totalBytes = archived.reduce((sum, f) => sum + f.size, 0)
    const archivePath = path.join(outDir, 'files.tar.gz')
    run(TAR_TOOL, ['-czf', archivePath, '-C', storageRoot, '.'], { label: 'tar (files archive)' })
    filesMeta = {
      archive: 'files.tar.gz',
      bytes: fs.statSync(archivePath).size,
      sha256: sha256File(archivePath),
      fileCount: archived.length,
      totalBytes,
      sourceRoot: storageRoot,
    }
    console.log(`[backup] archived ${archived.length} files (${totalBytes} bytes) from ${storageRoot}`)
  } else {
    console.log(`[backup] no storage directory at ${storageRoot}; uploaded files skipped (manifest.files = null)`)
  }

  const manifest = {
    formatVersion: 1,
    createdAt: new Date().toISOString(),
    mode,
    database: databaseMeta,
    dump: {
      file: 'aifrag.dump',
      bytes: fs.statSync(dumpPath).size,
      sha256: sha256File(dumpPath),
    },
    files: filesMeta,
    db: stats,
    notes: [
      '不包含 .env、KB_JWT_SECRET、数据库密码等密钥；请单独妥善保管。',
      '数据库为 custom-format 逻辑备份；上传文件为 tar.gz 归档。两者不是同一事务的快照，建议停止后端写入后备份。',
      '恢复请使用 scripts/restore.mjs（或 restore.ps1 / restore.sh）并核对 manifest 中的校验和、行数与指纹。',
    ],
  }
  writeJson(path.join(outDir, 'manifest.json'), manifest)

  console.log(`[backup] Backup written to ${outDir}`)
  console.log(`[backup]   aifrag.dump: ${manifest.dump.bytes} bytes, sha256=${manifest.dump.sha256.slice(0, 16)}...`)
  if (filesMeta) {
    console.log(`[backup]   files.tar.gz: ${filesMeta.fileCount} files, ${filesMeta.bytes} bytes, sha256=${filesMeta.sha256.slice(0, 16)}...`)
  }
  console.log(`[backup]   tables: ${TABLE_NAMES.map((t) => `${t}=${stats.counts[t]}`).join(', ')}`)
  console.log('[backup] OK')
} catch (e) {
  fail(String(e?.message || e))
}

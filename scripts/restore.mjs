#!/usr/bin/env node
/**
 * Verify + restore an AIFRAG backup created by scripts/backup.mjs.
 *
 *   node scripts/restore.mjs --backup backups/<timestamp> [options]
 *
 * What it does:
 *   1. verifies SHA-256 of aifrag.dump (and files.tar.gz) against manifest.json;
 *   2. restores the database:
 *        - local: into a new database (default <source>_restored) via createdb +
 *          pg_restore --no-owner --no-privileges --exit-on-error;
 *        - docker: in place into the compose postgres database via
 *          pg_restore --clean --if-exists (stop the backend first!);
 *   3. compares row counts and per-table fingerprints with the manifest;
 *   4. checks extensions, HNSW index validity and that child chunks have embeddings;
 *   5. extracts files.tar.gz and verifies every active document's file exists and
 *      its MD5 matches kb_document.file_md5;
 *   6. writes restore-report.json into the backup directory (override with --report).
 *
 * Defaults are safe for a drill: local mode restores to a new database and to
 * <backup>/restored-files (never overwrites the live DB/storage). To restore in
 * place pass --target-db/--target-storage-root explicitly (and --force to replace
 * an existing target). Docker mode restores in place by design.
 *
 * Options:
 *   --backup <dir> (required)   backup directory with manifest.json
 *   --mode docker|local         default: manifest.mode
 *   --target-db <name>          local only; default <source>_restored
 *   --target-storage-root <dir> local default <backup>/restored-files;
 *                               docker default KB_STORAGE_ROOT or backend/data/files
 *   --pg-bin <dir>              directory with psql/pg_restore/createdb/dropdb (or KB_PG_BIN)
 *   --db-host/--db-port/--db-name/--db-user/--db-password  local connection
 *   --force                     drop/replace existing target DB and non-empty storage target
 *   --skip-files                do not extract/verify uploaded files
 *   --report <file>             report path (default <backup>/restore-report.json)
 */
import fs from 'node:fs'
import path from 'node:path'
import {
  ACTIVE_DOCS_SQL,
  INVARIANT_SQL,
  REPO_ROOT,
  STATS_SQL,
  TABLE_NAMES,
  TAR_TOOL,
  dockerCompose,
  md5File,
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

const USAGE = `Usage: node scripts/restore.mjs --backup <dir> [options]
  --mode docker|local          default: manifest.mode
  --target-db <name>           local: default <source>_restored
  --target-storage-root <dir>  local default <backup>/restored-files; docker default KB_STORAGE_ROOT
  --pg-bin <dir>               directory with psql/pg_restore/createdb/dropdb (or KB_PG_BIN)
  --db-host/--db-port/--db-name/--db-user/--db-password   local connection
  --force                      replace existing target DB / non-empty storage target
  --skip-files                 skip uploaded files extraction/verification
  --report <file>              default <backup>/restore-report.json
  --help`

function fail(message) {
  console.error(`[restore] ERROR: ${message}`)
  process.exit(1)
}

try {
  const o = parseCli(process.argv.slice(2))
  if (o.help) {
    console.log(USAGE)
    process.exit(0)
  }
  const backupArg = str(o.backup) || (o._[0] ? String(o._[0]) : '')
  if (!backupArg) fail('missing --backup <dir>')
  const backupDir = path.resolve(REPO_ROOT, backupArg)
  const manifestPath = path.join(backupDir, 'manifest.json')
  if (!fs.existsSync(manifestPath)) fail(`manifest.json not found in ${backupDir}`)
  const manifest = parseJson(fs.readFileSync(manifestPath, 'utf8'), 'manifest.json')
  if (manifest.formatVersion !== 1) fail(`unsupported manifest formatVersion ${manifest.formatVersion}`)
  if (!manifest.dump || !manifest.db) fail('manifest is missing dump/db sections')

  const mode = str(o.mode) || process.env.KB_RESTORE_MODE || manifest.mode || 'docker'
  if (!['docker', 'local'].includes(mode)) fail(`unsupported --mode "${mode}" (use docker or local)`)
  const force = o.force === true
  const skipFiles = o['skip-files'] === true
  const pgBin = resolvePgBin(o)
  const db = resolveDb(o)
  const warnings = []

  if (manifest.mode && manifest.mode !== mode) {
    warnings.push(`backup was created in ${manifest.mode} mode but is being restored in ${mode} mode`)
  }

  // ---- 1. checksums --------------------------------------------------------
  const dumpPath = path.join(backupDir, manifest.dump.file || 'aifrag.dump')
  if (!fs.existsSync(dumpPath)) fail(`dump file not found: ${dumpPath}`)
  const dumpSha = sha256File(dumpPath)
  if (dumpSha !== String(manifest.dump.sha256).toLowerCase()) {
    fail(`aifrag.dump SHA-256 mismatch: manifest=${manifest.dump.sha256} actual=${dumpSha}`)
  }
  let archivePath = null
  let archiveSha = null
  if (manifest.files) {
    archivePath = path.join(backupDir, manifest.files.archive || 'files.tar.gz')
    if (!fs.existsSync(archivePath)) fail(`files archive not found: ${archivePath}`)
    archiveSha = sha256File(archivePath)
    if (archiveSha !== String(manifest.files.sha256).toLowerCase()) {
      fail(`${manifest.files.archive} SHA-256 mismatch: manifest=${manifest.files.sha256} actual=${archiveSha}`)
    }
  }
  console.log(`[restore] checksums OK: aifrag.dump sha256=${dumpSha.slice(0, 16)}...${archiveSha ? `, files archive sha256=${archiveSha.slice(0, 16)}...` : ''}`)

  // ---- 2. restore database -------------------------------------------------
  let targetDbName
  const pgEnv = { PGPASSWORD: db.password }
  if (mode === 'local') {
    targetDbName = str(o['target-db']) || `${manifest.database?.name || db.name}_restored`
    if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(targetDbName)) fail(`invalid --target-db "${targetDbName}"`)
    const exists = querySql('local', db, pgBin, `SELECT 1 FROM pg_database WHERE datname = '${targetDbName}'`, { database: 'postgres' }).trim() === '1'
    if (exists) {
      if (!force) fail(`target database "${targetDbName}" already exists; choose another name or pass --force to drop and recreate it`)
      console.log(`[restore] dropping existing target database ${targetDbName} (--force) ...`)
      run(pgTool('dropdb', pgBin), ['-h', db.host, '-p', String(db.port), '-U', db.user, '--force', '--if-exists', targetDbName], { env: pgEnv, label: 'dropdb' })
    }
    run(pgTool('createdb', pgBin), ['-h', db.host, '-p', String(db.port), '-U', db.user, '-E', 'UTF8', targetDbName], { env: pgEnv, label: 'createdb' })
    console.log(`[restore] pg_restore -> ${db.user}@${db.host}:${db.port}/${targetDbName} ...`)
    run(
      pgTool('pg_restore', pgBin),
      ['-h', db.host, '-p', String(db.port), '-U', db.user, '-d', targetDbName, '--no-owner', '--no-privileges', '--exit-on-error', dumpPath],
      { env: pgEnv, label: 'pg_restore' },
    )
  } else {
    console.log('[restore] restoring in place into the docker compose postgres database (stop the backend first!) ...')
    dockerCompose(['cp', dumpPath, 'postgres:/tmp/aifrag.dump'], { label: 'docker compose cp' })
    try {
      dockerCompose(
        ['exec', '-T', 'postgres', 'sh', '-c',
          'pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --clean --if-exists --no-owner --no-privileges --exit-on-error /tmp/aifrag.dump'],
        { label: 'pg_restore (docker compose)' },
      )
    } finally {
      dockerCompose(['exec', '-T', 'postgres', 'rm', '-f', '/tmp/aifrag.dump'], { label: 'docker compose rm' })
    }
  }

  // ---- 3. verify database --------------------------------------------------
  const targetDatabase = mode === 'local' ? targetDbName : undefined
  const restored = parseJson(querySql(mode, db, pgBin, STATS_SQL, { database: targetDatabase }), 'restored database stats')
  const invariants = parseJson(querySql(mode, db, pgBin, INVARIANT_SQL, { database: targetDatabase }), 'restored invariants')
  if (mode === 'docker') targetDbName = restored.database

  const tables = TABLE_NAMES.map((table) => ({
    table,
    sourceCount: manifest.db.counts?.[table] ?? null,
    restoredCount: restored.counts?.[table] ?? null,
    countMatch: String(manifest.db.counts?.[table]) === String(restored.counts?.[table]),
    sourceFingerprint: manifest.db.fingerprints?.[table] ?? null,
    restoredFingerprint: restored.fingerprints?.[table] ?? null,
    fingerprintMatch: manifest.db.fingerprints?.[table] === restored.fingerprints?.[table],
  }))
  const countsMatch = tables.every((t) => t.countMatch)
  const fingerprintsMatch = tables.every((t) => t.fingerprintMatch)
  const extensionsPresent = Boolean(restored.extensions?.vector && restored.extensions?.pg_trgm)
  const extensionVersionsMatch =
    manifest.db.extensions?.vector === restored.extensions?.vector &&
    manifest.db.extensions?.pg_trgm === restored.extensions?.pg_trgm
  const invariantsOk =
    invariants.nullChildEmbeddings === 0 &&
    invariants.hnswIndexCount >= 1 &&
    invariants.hnswValid === true &&
    (invariants.sampleVectorDims == null || invariants.sampleVectorDims === 1024)

  if (!extensionVersionsMatch) {
    warnings.push(
      `extension versions differ: source vector=${manifest.db.extensions?.vector} pg_trgm=${manifest.db.extensions?.pg_trgm}, ` +
      `restored vector=${restored.extensions?.vector} pg_trgm=${restored.extensions?.pg_trgm}`,
    )
  }

  // ---- 4. files ------------------------------------------------------------
  let filesResult
  if (!manifest.files) {
    filesResult = { skipped: true, reason: 'backup manifest has no files archive' }
  } else if (skipFiles) {
    filesResult = { skipped: true, reason: '--skip-files' }
  } else {
    const defaultStorage = mode === 'local'
      ? path.join(backupDir, 'restored-files')
      : (process.env.KB_STORAGE_ROOT
        ? path.resolve(REPO_ROOT, process.env.KB_STORAGE_ROOT)
        : path.join(REPO_ROOT, 'backend', 'data', 'files'))
    const targetRoot = path.resolve(REPO_ROOT, str(o['target-storage-root']) || defaultStorage)
    if (targetRoot === path.parse(targetRoot).root) fail(`refusing to use filesystem root as --target-storage-root: ${targetRoot}`)
    let existingEntries = []
    if (fs.existsSync(targetRoot)) {
      existingEntries = fs.readdirSync(targetRoot)
      if (existingEntries.length > 0 && !force) {
        fail(`target storage ${targetRoot} is not empty; pass --force to replace it (or --skip-files)`)
      }
      if (existingEntries.length > 0) {
        if (targetRoot === REPO_ROOT || targetRoot === backupDir) fail(`refusing to replace protected directory ${targetRoot}`)
        console.log(`[restore] clearing existing target storage ${targetRoot} (--force) ...`)
        fs.rmSync(targetRoot, { recursive: true, force: true })
      }
    }
    fs.mkdirSync(targetRoot, { recursive: true })
    run(TAR_TOOL, ['-xzf', archivePath, '-C', targetRoot], { label: 'tar (extract files)' })
    const extracted = walkFiles(targetRoot)
    const activeDocs = parseJson(querySql(mode, db, pgBin, ACTIVE_DOCS_SQL, { database: targetDatabase }), 'active documents')
    const missing = []
    const md5Mismatch = []
    const invalidPaths = []
    let checked = 0
    for (const doc of activeDocs) {
      const rel = String(doc.storagePath || '').replace(/\\/g, '/')
      if (!rel || rel.startsWith('/') || /^[A-Za-z]:/.test(rel) || rel.split('/').includes('..')) {
        invalidPaths.push(rel)
        continue
      }
      const file = path.join(targetRoot, ...rel.split('/'))
      if (!fs.existsSync(file) || !fs.statSync(file).isFile()) {
        missing.push(rel)
        continue
      }
      checked++
      const actual = md5File(file)
      if (actual !== String(doc.md5).toLowerCase()) {
        md5Mismatch.push({ path: rel, expected: doc.md5, actual })
      }
    }
    const archiveFileCountMatch = extracted.length === manifest.files.fileCount
    const filesPassed = missing.length === 0 && md5Mismatch.length === 0 && invalidPaths.length === 0 && archiveFileCountMatch
    filesResult = {
      skipped: false,
      targetRoot,
      archiveFileCount: extracted.length,
      manifestFileCount: manifest.files.fileCount,
      archiveFileCountMatch,
      activeDocuments: activeDocs.length,
      filesChecked: checked,
      missing,
      md5Mismatch,
      invalidPaths,
      passed: filesPassed,
    }
    console.log(
      `[restore] files -> ${targetRoot}: extracted=${extracted.length} (manifest=${manifest.files.fileCount}), ` +
      `activeDocs=${activeDocs.length}, checked=${checked}, missing=${missing.length}, md5Mismatch=${md5Mismatch.length}`,
    )
  }

  // ---- 5. report -----------------------------------------------------------
  const dbPassed = countsMatch && fingerprintsMatch && extensionsPresent && invariantsOk
  const filesPassed = filesResult.skipped ? true : filesResult.passed
  const passed = dbPassed && filesPassed
  if (mode === 'docker') warnings.push('docker mode restores the compose database and storage in place; the backend must be stopped first')
  if (filesResult.skipped) warnings.push(`file verification skipped: ${filesResult.reason}`)

  const report = {
    formatVersion: 1,
    restoredAt: new Date().toISOString(),
    backupDir,
    mode,
    passed,
    checks: {
      dumpSha256: true,
      filesArchiveSha256: manifest.files ? true : null,
      countsMatch,
      fingerprintsMatch,
      extensionsPresent,
      extensionVersionsMatch,
      invariantsOk,
      files: filesResult.skipped ? null : filesResult.passed,
    },
    target: {
      database: targetDbName,
      storageRoot: filesResult.skipped ? null : filesResult.targetRoot,
    },
    tables,
    database: {
      source: {
        serverVersion: manifest.db.serverVersion,
        database: manifest.database?.name || manifest.db.database,
        extensions: manifest.db.extensions,
      },
      restored: {
        serverVersion: restored.serverVersion,
        database: restored.database,
        extensions: restored.extensions,
      },
    },
    invariants,
    files: filesResult,
    warnings,
  }
  const reportPath = path.resolve(REPO_ROOT, str(o.report) || path.join(backupDir, 'restore-report.json'))
  writeJson(reportPath, report)

  console.log(
    `[restore] counts ${countsMatch ? 'MATCH' : 'MISMATCH'}; fingerprints ${fingerprintsMatch ? 'MATCH' : 'MISMATCH'}; ` +
    `extensions present=${extensionsPresent} versionsMatch=${extensionVersionsMatch}; invariants=${invariantsOk ? 'OK' : 'FAILED'}`,
  )
  if (!countsMatch || !fingerprintsMatch) {
    for (const t of tables) {
      if (!t.countMatch) console.log(`[restore]   ${t.table}: source=${t.sourceCount}, restored=${t.restoredCount}`)
      if (!t.fingerprintMatch) console.log(`[restore]   ${t.table}: fingerprint differs`)
    }
  }
  console.log(`[restore] report: ${reportPath}`)
  console.log(passed ? `[restore] RESTORE VERIFICATION PASSED (database ${targetDbName})` : '[restore] RESTORE VERIFICATION FAILED')
  process.exitCode = passed ? 0 : 1
} catch (e) {
  fail(String(e?.message || e))
}

/**
 * Shared helpers for scripts/backup.mjs and scripts/restore.mjs.
 *
 * Design notes:
 *  - `manifest.json` records SHA-256 checksums, table row counts and a logical
 *    fingerprint per table so a restore can be verified, not just attempted.
 *  - psql sessions use UTC + ISO datestyle so timestamptz text (part of the
 *    fingerprints) is stable across backup and restore.
 *  - The chunk fingerprint hashes content/metadata/embedding per row instead of
 *    aggregating full 1024-dim vector text, keeping verification practical.
 */
import { spawnSync } from 'node:child_process'
import crypto from 'node:crypto'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

export const REPO_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
export const TABLE_NAMES = ['sys_user', 'kb_space', 'kb_document', 'kb_document_chunk', 'chat_session', 'chat_message']

// On Windows, spawning plain `tar` from Git Bash can pick up GNU tar, which
// treats "D:\..." as a remote host ("Cannot connect to D: resolve failed").
// Always use the Windows bsdtar for archives when it is available.
export const TAR_TOOL = process.platform === 'win32' && fs.existsSync('C:\\Windows\\System32\\tar.exe')
  ? 'C:\\Windows\\System32\\tar.exe'
  : 'tar'

const FINGERPRINT_EXPR = {
  kb_document_chunk:
    "concat_ws('|', x.id, x.kb_id, x.doc_id, x.parent_chunk_id, x.chunk_type, x.chunk_index, x.token_count, md5(x.content), md5(coalesce(x.embedding::text, '')), md5(x.metadata::text), x.created_at::text)",
}

function fingerprintSql(table) {
  const expr = FINGERPRINT_EXPR[table] || 'x::text'
  return `'${table}', (SELECT md5(coalesce(string_agg(${expr}, E'\\n' ORDER BY x.id), '')) FROM ${table} x)`
}

export const STATS_SQL =
  `SELECT json_build_object(` +
  `'serverVersion', current_setting('server_version'), ` +
  `'database', current_database(), ` +
  `'extensions', json_build_object(` +
  `'vector', (SELECT extversion FROM pg_extension WHERE extname = 'vector'), ` +
  `'pg_trgm', (SELECT extversion FROM pg_extension WHERE extname = 'pg_trgm')), ` +
  `'counts', json_build_object(${TABLE_NAMES.map((t) => `'${t}', (SELECT count(*) FROM ${t})`).join(', ')}), ` +
  `'fingerprints', json_build_object(${TABLE_NAMES.map(fingerprintSql).join(', ')}))`

export const ACTIVE_DOCS_SQL =
  `SELECT coalesce(json_agg(json_build_object('storagePath', storage_path, 'md5', file_md5, 'fileName', file_name) ORDER BY id), '[]'::json) ` +
  `FROM kb_document WHERE deleted = 0`

export const INVARIANT_SQL =
  `SELECT json_build_object(` +
  `'childChunks', (SELECT count(*) FROM kb_document_chunk WHERE chunk_type = 1), ` +
  `'nullChildEmbeddings', (SELECT count(*) FROM kb_document_chunk WHERE chunk_type = 1 AND embedding IS NULL), ` +
  `'hnswIndexCount', (SELECT count(*) FROM pg_indexes WHERE indexname = 'idx_chunk_embedding_hnsw'), ` +
  `'hnswValid', coalesce((SELECT indisvalid FROM pg_index WHERE indexrelid = to_regclass('idx_chunk_embedding_hnsw')), false), ` +
  `'sampleVectorDims', (SELECT vector_dims(embedding) FROM kb_document_chunk WHERE embedding IS NOT NULL LIMIT 1))`

export function parseCli(argv) {
  const out = { _: [] }
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i]
    if (a === '--') {
      out._.push(...argv.slice(i + 1))
      break
    }
    if (a.startsWith('--') && a.length > 2) {
      const key = a.slice(2)
      const next = argv[i + 1]
      if (next === undefined || (next.startsWith('--') && next.length > 2)) {
        out[key] = true
      } else {
        out[key] = next
        i++
      }
    } else {
      out._.push(a)
    }
  }
  return out
}

export function str(value) {
  if (value === undefined || value === null || value === true || value === false) return ''
  return String(value)
}

export function tail(text, limit = 2500) {
  const value = String(text || '')
  return value.length <= limit ? value : value.slice(value.length - limit)
}

export function run(cmd, args, { input, env, cwd, label } = {}) {
  const res = spawnSync(cmd, args, {
    cwd: cwd || REPO_ROOT,
    env: { ...process.env, ...(env || {}) },
    input,
    encoding: 'utf8',
    maxBuffer: 512 * 1024 * 1024,
  })
  if (res.error) {
    throw new Error(`${label || cmd} failed to start: ${res.error.message}`)
  }
  if (res.status !== 0) {
    const detail = [res.stderr, res.stdout].map((s) => (s || '').trim()).filter(Boolean).join('\n')
    throw new Error(`${label || cmd} exited with code ${res.status}${detail ? `\n${tail(detail)}` : ''}`)
  }
  return res
}

export function resolveDb(o) {
  const portRaw = str(o['db-port']) || process.env.KB_DB_PORT || '5432'
  const port = Number(portRaw)
  if (!Number.isInteger(port) || port <= 0) throw new Error(`invalid --db-port: ${portRaw}`)
  return {
    host: str(o['db-host']) || process.env.KB_DB_HOST || '127.0.0.1',
    port,
    name: str(o['db-name']) || process.env.KB_DB_NAME || 'aifrag',
    user: str(o['db-user']) || process.env.KB_DB_USER || 'aifrag',
    password: o['db-password'] !== undefined && o['db-password'] !== true
      ? String(o['db-password'])
      : (process.env.KB_DB_PASSWORD ?? 'aifrag'),
  }
}

export function resolvePgBin(o) {
  return str(o['pg-bin']) || process.env.KB_PG_BIN || ''
}

export function pgTool(name, pgBin) {
  if (!pgBin) return name
  const candidates = process.platform === 'win32'
    ? [path.join(pgBin, `${name}.exe`), path.join(pgBin, name)]
    : [path.join(pgBin, name), path.join(pgBin, `${name}.exe`)]
  for (const candidate of candidates) {
    if (fs.existsSync(candidate)) return candidate
  }
  return candidates[0]
}

export function dockerCompose(args, opts = {}) {
  return run('docker', ['compose', ...args], { ...opts, label: opts.label || 'docker compose' })
}

/**
 * Runs a SQL statement returning one row/column and returns trimmed stdout.
 * Local mode uses --pg-bin/PATH + DB credentials; docker mode uses the compose
 * postgres service's POSTGRES_USER/POSTGRES_DB inside the container.
 */
export function querySql(mode, db, pgBin, sql, { database } = {}) {
  if (mode === 'docker') {
    const res = run(
      'docker',
      ['compose', 'exec', '-T', 'postgres', 'sh', '-c',
        'PGTZ=UTC PGDATESTYLE=\'ISO, MDY\' psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -tA -f -'],
      { input: sql, label: 'psql (docker compose)' },
    )
    return res.stdout.trim()
  }
  const res = run(
    pgTool('psql', pgBin),
    ['-h', String(db.host), '-p', String(db.port), '-U', db.user, '-d', database || db.name, '-tA', '-f', '-'],
    { input: sql, env: { PGPASSWORD: db.password, PGTZ: 'UTC', PGDATESTYLE: 'ISO, MDY' }, label: 'psql' },
  )
  return res.stdout.trim()
}

export function parseJson(text, label) {
  try {
    return JSON.parse(text)
  } catch (e) {
    throw new Error(`cannot parse ${label} as JSON: ${String(text).slice(0, 300)}`)
  }
}

export function sha256File(file) {
  return crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex')
}

export function md5File(file) {
  return crypto.createHash('md5').update(fs.readFileSync(file)).digest('hex')
}

export function walkFiles(root) {
  const out = []
  if (!fs.existsSync(root)) return out
  const stack = ['']
  while (stack.length) {
    const rel = stack.pop()
    const dir = rel ? path.join(root, rel) : root
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      const childRel = rel ? `${rel}/${entry.name}` : entry.name
      if (entry.isDirectory()) {
        stack.push(childRel)
      } else if (entry.isFile()) {
        out.push({ rel: childRel, size: fs.statSync(path.join(root, childRel)).size })
      }
    }
  }
  return out
}

export function writeJson(file, value) {
  fs.mkdirSync(path.dirname(file), { recursive: true })
  fs.writeFileSync(file, JSON.stringify(value, null, 2) + '\n', 'utf8')
}

export function localStamp(date = new Date()) {
  const pad = (n) => String(n).padStart(2, '0')
  return `${date.getFullYear()}${pad(date.getMonth() + 1)}${pad(date.getDate())}-${pad(date.getHours())}${pad(date.getMinutes())}${pad(date.getSeconds())}`
}

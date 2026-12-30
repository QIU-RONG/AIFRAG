#!/usr/bin/env node
/**
 * CI-only deterministic OpenAI-compatible embedding server.
 * It has no semantic understanding: token-hash bag-of-features vectors with the
 * configured dimension. Used by the integration-test job so Maven verify can
 * run against PostgreSQL/pgvector + Redis without a real model service.
 *
 *   node scripts/fake-embedding-server.mjs --port 18080 --dim 1024
 *
 * Optional `--delay-ms 1000` delays every embedding response to simulate a slow
 * model; useful for deterministic document-queue stress tests. CI leaves it at 0.
 */
import http from 'node:http'

const args = process.argv.slice(2)
function arg(name, fallback) {
  const i = args.indexOf(`--${name}`)
  return i >= 0 && args[i + 1] ? args[i + 1] : fallback
}
const PORT = Number(arg('port', process.env.FAKE_EMBEDDING_PORT || 18080))
const DIM = Number(arg('dim', process.env.FAKE_EMBEDDING_DIM || 1024))
const DELAY_MS = Number(arg('delay-ms', process.env.FAKE_EMBEDDING_DELAY_MS || 0))

function features(text) {
  const s = String(text ?? '').toLowerCase()
  const out = []
  for (const m of s.matchAll(/[a-z0-9_]+(?:[._-][a-z0-9_]+)*/g)) out.push(m[0])
  for (const m of s.matchAll(/[\u3400-\u9fff]+/g)) {
    const seg = m[0]
    for (let i = 0; i < seg.length; i++) {
      out.push(seg[i])
      if (i + 1 < seg.length) out.push(seg.slice(i, i + 2))
    }
  }
  return out
}

function hashToken(token) {
  let h = 2166136261
  for (let i = 0; i < token.length; i++) {
    h ^= token.charCodeAt(i)
    h = Math.imul(h, 16777619)
  }
  return h >>> 0
}

function embed(text) {
  const vector = new Array(DIM).fill(0)
  let count = 0
  for (const token of features(text)) {
    const h = hashToken(token)
    const index = h % DIM
    const sign = (h & 0x100) === 0 ? 1 : -1
    vector[index] += sign * (token.length > 8 ? 2.0 : 1.0)
    count++
  }
  let norm = 0
  for (const v of vector) norm += v * v
  norm = Math.sqrt(norm)
  if (norm === 0) {
    vector[0] = 1
    norm = 1
  }
  for (let i = 0; i < DIM; i++) vector[i] = Number((vector[i] / norm).toFixed(8))
  return { vector, count }
}

function sendJson(res, status, payload) {
  const body = JSON.stringify(payload)
  res.writeHead(status, { 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(body) })
  res.end(body)
}

const server = http.createServer((req, res) => {
  const url = (req.url || '').split('?')[0]
  if (req.method === 'GET' && url === '/health') {
    sendJson(res, 200, { status: 'UP', dimension: DIM, server: 'fake-embedding' })
    return
  }
  if (req.method !== 'POST' || (url !== '/v1/embeddings' && url !== '/embeddings')) {
    sendJson(res, 404, { error: { message: `fake embedding server: unsupported ${req.method} ${url}` } })
    return
  }
  const chunks = []
  req.on('data', (c) => chunks.push(c))
  req.on('end', () => {
    const respond = () => {
      try {
        const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}')
        const inputs = Array.isArray(body.input) ? body.input : [body.input]
        let total = 0
        const data = inputs.map((input, index) => {
          const text = typeof input === 'string' ? input : JSON.stringify(input ?? '')
          const { vector, count } = embed(text)
          total += count
          return { object: 'embedding', index, embedding: vector }
        })
        sendJson(res, 200, {
          object: 'list',
          data,
          model: body.model || 'fake-embedding',
          usage: { prompt_tokens: total, total_tokens: total },
        })
      } catch (e) {
        sendJson(res, 400, { error: { message: e.message } })
      }
    }
    if (DELAY_MS > 0) setTimeout(respond, DELAY_MS)
    else respond()
  })
})

server.listen(PORT, '127.0.0.1', () => {
  console.log(`fake embedding server on http://127.0.0.1:${PORT} dimension=${DIM} delayMs=${DELAY_MS} (CI/testing only)`)
})

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => server.close(() => process.exit(0)))
}

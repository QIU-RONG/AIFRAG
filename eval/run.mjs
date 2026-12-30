#!/usr/bin/env node
/**
 * Small-sample evaluation harness for the RAG project.
 *
 * Usage:
 *   node eval/run.mjs --mode vector
 *   node eval/run.mjs --mode hybrid --full
 *   node eval/run.mjs --mode hybrid-rerank --full --base http://127.0.0.1:8080
 *
 * The backend must be started with KB_EVAL_ENABLED=true for /api/eval/retrieve.
 * A new evaluation user and knowledge base are created on every run.
 * Results are written to eval/reports/.
 */
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const args = process.argv.slice(2)
function arg(name, fallback = null) {
  const i = args.indexOf(`--${name}`)
  if (i < 0) return fallback
  return args[i + 1] && !args[i + 1].startsWith('--') ? args[i + 1] : true
}
const BASE = String(arg('base', process.env.EVAL_BASE || 'http://127.0.0.1:8080')).replace(/\/$/, '')
const MODE = String(arg('mode', 'hybrid'))
const FULL = args.includes('--full')
const LIMIT = arg('limit') ? Number(arg('limit')) : Infinity
const OUT_DIR = path.join(__dirname, 'reports')
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

async function call(apiPath, { method = 'GET', token, body, form } = {}) {
  const headers = {}
  if (token) headers.Authorization = `Bearer ${token}`
  let payload
  if (form) {
    payload = form
  } else if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
    payload = JSON.stringify(body)
  }
  const res = await fetch(BASE + apiPath, { method, headers, body: payload })
  const text = await res.text()
  let data = null
  try {
    data = text ? JSON.parse(text) : null
  } catch {
    data = text
  }
  if (!res.ok) {
    throw new Error(`${method} ${apiPath} -> ${res.status}: ${text.slice(0, 300)}`)
  }
  return data && Object.prototype.hasOwnProperty.call(data, 'data') ? data.data : data
}

async function stream(apiPath, token, body, signal) {
  const res = await fetch(BASE + apiPath, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${token}`,
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
    },
    body: JSON.stringify(body),
    signal,
  })
  if (!res.ok) throw new Error(`stream -> ${res.status}: ${await res.text()}`)
  const reader = res.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  const events = []
  const t0 = performance.now()
  const handle = (block) => {
    let event = 'message'
    const data = []
    for (const raw of block.split('\n')) {
      const line = raw.replace(/\r$/, '')
      if (!line || line.startsWith(':')) continue
      if (line.startsWith('event:')) event = line.slice(6).trim()
      else if (line.startsWith('data:')) data.push(line.slice(5).trimStart())
    }
    if (!data.length) return
    try {
      events.push({ event, atMs: Math.round(performance.now() - t0), payload: JSON.parse(data.join('\n')) })
    } catch {
      // ignore malformed event
    }
  }
  while (true) {
    const { value, done } = await reader.read()
    if (done) break
    buffer += decoder.decode(value, { stream: true })
    let idx
    while ((idx = buffer.indexOf('\n\n')) >= 0) {
      handle(buffer.slice(0, idx))
      buffer = buffer.slice(idx + 2)
    }
  }
  if (buffer.trim()) handle(buffer)
  return { events, elapsedMs: Math.round(performance.now() - t0) }
}

function percentile(values, p) {
  if (!values.length) return null
  const sorted = [...values].sort((a, b) => a - b)
  return sorted[Math.min(sorted.length - 1, Math.max(0, Math.ceil(p * sorted.length) - 1))]
}

function mean(values) {
  if (!values.length) return null
  return values.reduce((a, b) => a + b, 0) / values.length
}

const dataset = fs
  .readFileSync(path.join(__dirname, 'dataset.jsonl'), 'utf8')
  .split(/\r?\n/)
  .filter((line) => line.trim())
  .map((line) => JSON.parse(line))
  .slice(0, LIMIT)
const fixtureDir = path.join(__dirname, 'fixtures')
const fixtures = fs.readdirSync(fixtureDir).filter((f) => /\.(md|txt)$/i.test(f)).sort()

const suffix = `${Date.now()}_${Math.floor(Math.random() * 10000)}`
const auth = await call('/api/auth/register', {
  method: 'POST',
  body: { username: `eval_${suffix}`, password: 'evalpass123', displayName: 'Eval' },
})
const token = auth.token
const kb = await call('/api/kbs', { method: 'POST', token, body: { name: `Eval-${MODE}-${suffix}`, description: 'eval fixtures' } })
const kbIds = [kb.id]
console.log(`user=${auth.user.username} kb=${kb.id} mode=${MODE} full=${FULL} questions=${dataset.length}`)

for (const file of fixtures) {
  const form = new FormData()
  const content = fs.readFileSync(path.join(fixtureDir, file))
  form.append('file', new Blob([content], { type: 'text/markdown' }), file)
  await call(`/api/kbs/${kb.id}/documents`, { method: 'POST', token, form })
}
// Wait until all fixture documents finish parsing.
for (let attempt = 0; attempt < 180; attempt++) {
  const docs = await call(`/api/kbs/${kb.id}/documents`, { token })
  if (docs.length >= fixtures.length && docs.every((d) => d.parseStatus === 2 || d.parseStatus === 3)) {
    const failed = docs.filter((d) => d.parseStatus !== 2)
    if (failed.length) throw new Error('Fixture parsing failed: ' + JSON.stringify(failed.map((d) => ({ file: d.fileName, error: d.errorMsg }))))
    console.log(`indexed ${docs.length} documents, chunks=${docs.reduce((a, d) => a + d.chunkCount, 0)}`)
    break
  }
  if (attempt === 179) throw new Error('Timed out waiting for fixture parsing')
  await sleep(500)
}

const results = []

// Warm up the chat model before timed questions so cold-start model loading does
// not get attributed to the first retrieval mode. The warm-up turn is discarded.
if (FULL) {
  const warmSession = await call('/api/chat/sessions', { method: 'POST', token, body: { title: `Eval-warmup-${MODE}`, kbIds } })
  const warmStart = performance.now()
  try {
    await stream(`/api/chat/sessions/${warmSession.id}/messages/stream`, token, { question: 'AIFRAG 后端默认监听哪个端口？', mode: MODE }, AbortSignal.timeout(180000))
    console.log(`warm-up chat completed in ${Math.round(performance.now() - warmStart)} ms (discarded)`)
  } catch (e) {
    console.warn('warm-up failed (continuing):', e.message)
  }
  await call(`/api/chat/sessions/${warmSession.id}`, { method: 'DELETE', token }).catch(() => {})
}

for (const item of dataset) {
  const started = performance.now()
  const retrieval = await call('/api/eval/retrieve', {
    method: 'POST',
    token,
    body: { question: item.question, kbIds, mode: MODE },
  })
  const top5 = (retrieval.candidates || []).slice(0, 5)
  const recallHit = item.expectedMarker ? top5.some((c) => (c.content || '').includes(item.expectedMarker)) : null
  const retrievalMs = Math.round(performance.now() - started)
  const data = {
    id: item.id,
    type: item.type,
    question: item.question,
    expectedDoc: item.expectedDoc,
    expectedMarker: item.expectedMarker,
    recallAt5: recallHit,
    retrievalRefused: retrieval.refused,
    refusalReason: retrieval.refusalReason,
    effectiveMode: retrieval.effectiveMode,
    rerankApplied: retrieval.rerankApplied,
    rewrittenQuery: retrieval.rewrittenQuery,
    keywords: retrieval.keywords,
    retrievalLatencyMs: retrievalMs,
    top5: top5.map((c) => ({
      chunkId: c.chunkId,
      docId: c.docId,
      parentChunkId: c.parentChunkId,
      vecRank: c.vecRank,
      kwRank: c.kwRank,
      vecScore: c.vecScore,
      kwScore: c.kwScore,
      rrfScore: c.rrfScore,
      rerankScore: c.rerankScore,
      markerHit: item.expectedMarker ? (c.content || '').includes(item.expectedMarker) : null,
    })),
    citations: (retrieval.citations || []).map((c) => ({ index: c.index, docName: c.docName, headingPath: c.headingPath, excerpt: c.excerpt })),
  }
  if (FULL) {
    try {
      // Each question is an independent single-turn request: a fresh session
      // avoids one question's context/history affecting the next one.
      const qSession = await call('/api/chat/sessions', { method: 'POST', token, body: { title: `Eval-${item.id}`, kbIds } })
      const streamResult = await stream(`/api/chat/sessions/${qSession.id}/messages/stream`, token, { question: item.question, mode: MODE }, AbortSignal.timeout(240000))
      const citationsEvent = streamResult.events.find((e) => e.event === 'citations')
      const doneEvent = streamResult.events.find((e) => e.event === 'done')
      const deltas = streamResult.events.filter((e) => e.event === 'delta')
      const answer = deltas.map((e) => e.payload.delta || '').join('')
      const citations = citationsEvent?.payload?.citations || []
      data.chat = {
        sessionId: qSession.id,
        refused: citationsEvent?.payload?.refused ?? null,
        firstDeltaMs: deltas.length ? deltas[0].atMs : null,
        firstTokenMs: doneEvent?.payload?.firstTokenMs ?? null,
        totalMs: doneEvent?.payload?.totalMs ?? streamResult.elapsedMs,
        status: doneEvent?.payload?.status ?? null,
        answer,
        answerChars: answer.length,
        citationCount: citations.length,
        citationMarkerHit: item.expectedMarker ? citations.some((c) => (c.excerpt || '').includes(item.expectedMarker)) : null,
        promptTokens: doneEvent?.payload?.promptTokens ?? null,
        completionTokens: doneEvent?.payload?.completionTokens ?? null,
        totalTokens: doneEvent?.payload?.totalTokens ?? null,
      }
      await call(`/api/chat/sessions/${qSession.id}`, { method: 'DELETE', token }).catch(() => {})
    } catch (e) {
      data.chat = { error: e.message }
    }
  }
  results.push(data)
  const mark = data.recallAt5 === null ? (data.retrievalRefused ? 'refused' : 'not-refused') : data.recallAt5 ? 'hit' : 'miss'
  console.log(`${item.id} ${item.type.padEnd(12)} ${mark} ${FULL ? `chat=${data.chat?.status || data.chat?.error || '-'} ` : ''}${item.question}`)
}

const answerable = results.filter((r) => r.expectedMarker)
const unanswerable = results.filter((r) => r.type === 'unanswerable')
const keywordOnlyHits = answerable.filter((r) => (r.top5 || []).some((c) => c.markerHit && c.kwRank != null && (c.vecRank == null || c.vecRank === 0)))
const summary = {
  runAt: new Date().toISOString(),
  modelConfig: 'see backend config',
  base: BASE,
  mode: MODE,
  full: FULL,
  questions: results.length,
  answerableQuestions: answerable.length,
  unanswerableQuestions: unanswerable.length,
  recallAt5: mean(answerable.map((r) => (r.recallAt5 ? 1 : 0))),
  recallAt5Hits: answerable.filter((r) => r.recallAt5).length,
  keywordOnlyMarkerHits: keywordOnlyHits.length,
  keywordOnlyMarkerHitIds: keywordOnlyHits.map((r) => r.id),
}

if (FULL) {
  const chatOk = results.filter((r) => r.chat && !r.chat.error)
  const nonRefused = chatOk.filter((r) => r.chat.refused === false)
  const withMarker = chatOk.filter((r) => r.expectedMarker)
  const correctRefusal = chatOk.filter((r) => (r.type === 'unanswerable' ? r.chat.refused === true : r.chat.refused === false))
  summary.chatCompletions = chatOk.length
  summary.chatErrors = results.filter((r) => r.chat?.error).length
  summary.refusalAccuracy = chatOk.length ? correctRefusal.length / chatOk.length : null
  summary.refusalCorrect = correctRefusal.length
  summary.falseRefusals = withMarker.filter((r) => r.chat.refused === true).map((r) => r.id)
  summary.falseAccepts = chatOk.filter((r) => r.type === 'unanswerable' && r.chat.refused === false).map((r) => r.id)
  summary.citationMarkerHitRate = withMarker.length
    ? withMarker.filter((r) => r.chat.citationMarkerHit).length / withMarker.length
    : null
  summary.citationMarkerHits = withMarker.filter((r) => r.chat.citationMarkerHit).length
  summary.ttftMsP50 = percentile(nonRefused.map((r) => r.chat.firstTokenMs ?? r.chat.firstDeltaMs).filter((v) => v != null), 0.5)
  summary.ttftMsP95 = percentile(nonRefused.map((r) => r.chat.firstTokenMs ?? r.chat.firstDeltaMs).filter((v) => v != null), 0.95)
  summary.totalLatencyMsP50 = percentile(chatOk.map((r) => r.chat.totalMs).filter((v) => v != null), 0.5)
  summary.totalLatencyMsP95 = percentile(chatOk.map((r) => r.chat.totalMs).filter((v) => v != null), 0.95)
  summary.rerankApplied = results.some((r) => r.rerankApplied)
}

fs.mkdirSync(OUT_DIR, { recursive: true })
const stamp = new Date().toISOString().replace(/[:.]/g, '-')
const stem = `${MODE}${FULL ? '-full' : '-retrieval'}-${stamp}`
fs.writeFileSync(path.join(OUT_DIR, `${stem}.json`), JSON.stringify({ summary, results }, null, 2))
const md = [
  `# Evaluation report — ${MODE}${FULL ? ' (full chat)' : ' (retrieval only)'}`,
  '',
  `- Run at: ${summary.runAt}`,
  `- Backend: ${BASE}`,
  `- Questions: ${summary.questions} (answerable ${summary.answerableQuestions}, unanswerable ${summary.unanswerableQuestions})`,
  `- Recall@5: ${summary.recallAt5Hits}/${summary.answerableQuestions} = ${(summary.recallAt5 * 100).toFixed(1)}%`,
  `- Keyword-branch-only marker hits in top5: ${summary.keywordOnlyMarkerHits}${summary.keywordOnlyMarkerHitIds.length ? ' (' + summary.keywordOnlyMarkerHitIds.join(', ') + ')' : ''}`,
  FULL
    ? `- Refusal accuracy: ${summary.refusalCorrect}/${summary.chatCompletions} = ${(summary.refusalAccuracy * 100).toFixed(1)}%`
    : '- Refusal accuracy: not measured (use --full)',
  FULL ? `- Citation marker hit rate: ${summary.citationMarkerHits}/${summary.answerableQuestions} = ${(summary.citationMarkerHitRate * 100).toFixed(1)}%` : '',
  FULL ? `- TTFT P50/P95: ${summary.ttftMsP50} / ${summary.ttftMsP95} ms` : '',
  FULL ? `- Total latency P50/P95: ${summary.totalLatencyMsP50} / ${summary.totalLatencyMsP95} ms` : '',
  FULL ? `- False refusals: ${summary.falseRefusals.join(', ') || 'none'}; false accepts: ${summary.falseAccepts.join(', ') || 'none'}` : '',
  FULL ? `- Rerank applied: ${summary.rerankApplied}` : '',
  '',
  'Small internal sample; thresholds are not universal conclusions. See README for metric definitions.',
  '',
].filter((line) => line !== '')
fs.writeFileSync(path.join(OUT_DIR, `${stem}.md`), md.join('\n'))
console.log('\nSUMMARY', JSON.stringify(summary, null, 2))
console.log(`reports: eval/reports/${stem}.json and .md`)

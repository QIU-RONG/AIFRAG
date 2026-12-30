#!/usr/bin/env node
/**
 * Real-stack stress & recovery probe for AIFRAG.
 *
 *   node scripts/stress.mjs --base http://127.0.0.1:8080
 *
 * Phases (each creates its own user/knowledge base and cleans up afterwards):
 *   1. concurrent-sse            N sessions answer at the same time (citations first, done=success, facts, persistence)
 *   2. cancel-under-load         M long answers cancelled after the first delta (partial content + cancelled status persisted)
 *   3. same-session-conflict     a second stream on a busy session gets HTTP 409 without orphan rows; slot is released after cancel
 *   4. concurrent-duplicate-upload  same content uploaded concurrently -> exactly one document, the rest dedupe
 *   5. upload-burst-queue-recovery  burst uploads; with a small worker queue some submissions are rejected and must be
 *                                   picked up later by the recovery scanner. Pass --expect-queue-overflow (plus
 *                                   --backend-log <file captured from the backend process>) to assert that the queue
 *                                   really overflowed and that recovery resubmitted the rejected documents.
 *
 * The script never edits the database. For the overflow phase start the backend with small queue settings, e.g.:
 *   java -jar target/aifrag-backend-1.0.0.jar \
 *     --kb.document.worker-core-size=1 --kb.document.worker-max-size=1 --kb.document.worker-queue-capacity=1 \
 *     --kb.document.pending-resubmit-delay-seconds=2 --kb.document.retry-scan-interval-ms=1500
 *
 * Results are written to stress/reports/stress-<timestamp>.json and .md.
 */
import fs from 'node:fs'
import path from 'node:path'

const args = process.argv.slice(2)
function arg(name, fallback) {
  const i = args.indexOf(`--${name}`)
  return i >= 0 && args[i + 1] ? args[i + 1] : fallback
}
function flag(name) {
  return args.includes(`--${name}`)
}

const BASE = (arg('base', process.env.KB_BASE_URL || 'http://127.0.0.1:8080')).replace(/\/$/, '')
const SSE_CONCURRENCY = Number(arg('sse', '6'))
const CANCEL_CONCURRENCY = Number(arg('cancel', '2'))
const DUP_UPLOADS = Number(arg('dup', '6'))
const BURST_UPLOADS = Number(arg('uploads', '8'))
const EXPECT_QUEUE_OVERFLOW = flag('expect-queue-overflow')
const BACKEND_LOG = arg('backend-log', '')
const DOC_TIMEOUT_MS = Number(arg('doc-timeout', '240000'))
const SSE_TIMEOUT_MS = Number(arg('sse-timeout', '240000'))
const REPORT_DIR = path.resolve(arg('report-dir', 'stress/reports'))
const MODE = arg('mode', '')
const NOTE = arg('note', '')
const TAG = Date.now().toString(36).toUpperCase()
const LONG_QUESTION =
  '请用不少于 500 字，逐条总结知识库中关于端口、健康检查、错误码 ERR_STRESS_4021 和重试策略的全部事实，并为每条给出排查步骤。'
const QUESTIONS = [
  { text: 'AIFRAG 后端默认监听哪个端口？请只回答端口号。', expect: '8080' },
  { text: '错误码 ERR_STRESS_4021 表示 Embedding 服务返回什么 HTTP 状态？请只回答数字。', expect: '429' },
  { text: 'AIFRAG 的健康检查地址是什么？请只回答路径。', expect: '/actuator/health' },
  { text: 'ERR_STRESS_4021 需要采用什么策略处理？请用一句话回答。', expect: /退避|重试/ },
]

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
const round1 = (n) => (Number.isFinite(n) ? Math.round(n) : null)

function percentile(values, p) {
  if (!values.length) return null
  const sorted = [...values].sort((a, b) => a - b)
  const idx = Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1))
  return round1(sorted[idx])
}

function latencySummary(values) {
  const clean = values.filter((v) => Number.isFinite(v))
  return { count: clean.length, p50: percentile(clean, 50), p95: percentile(clean, 95), min: clean.length ? round1(Math.min(...clean)) : null, max: clean.length ? round1(Math.max(...clean)) : null }
}

function matches(text, expect) {
  if (!text) return false
  return expect instanceof RegExp ? expect.test(text) : text.includes(expect)
}

async function call(apiPath, { method = 'GET', token, body, form } = {}) {
  const headers = {}
  if (token) headers.Authorization = `Bearer ${token}`
  let payload
  if (form) payload = form
  else if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
    payload = JSON.stringify(body)
  }
  const res = await fetch(BASE + apiPath, { method, headers, body: payload })
  const text = await res.text()
  let json = null
  try {
    json = text ? JSON.parse(text) : null
  } catch {
    json = null
  }
  if (!res.ok) {
    const err = new Error(`${method} ${apiPath} -> ${res.status}: ${text.slice(0, 300)}`)
    err.status = res.status
    err.body = json ?? text
    throw err
  }
  return json && Object.prototype.hasOwnProperty.call(json, 'data') ? json.data : json
}

async function postRaw(apiPath, token, body) {
  const res = await fetch(BASE + apiPath, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json', Accept: 'application/json, text/event-stream' },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(30000),
  })
  const text = await res.text()
  let json = null
  try {
    json = text ? JSON.parse(text) : null
  } catch {
    json = null
  }
  return { status: res.status, json, text: text.slice(0, 300) }
}

async function uploadDoc(kbId, token, fileName, content) {
  const form = new FormData()
  form.append('file', new Blob([content], { type: 'text/markdown' }), fileName)
  const res = await fetch(`${BASE}/api/kbs/${kbId}/documents`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}` },
    body: form,
  })
  const text = await res.text()
  let json = null
  try {
    json = text ? JSON.parse(text) : null
  } catch {
    json = null
  }
  const data = json && Object.prototype.hasOwnProperty.call(json, 'data') ? json.data : json
  return { status: res.status, data, text: text.slice(0, 300) }
}

async function listDocs(kbId, token) {
  return call(`/api/kbs/${kbId}/documents`, { token })
}

function countStatuses(docs) {
  const counts = { pending: 0, parsing: 0, completed: 0, failed: 0, total: docs.length }
  for (const d of docs) {
    if (d.parseStatus === 0) counts.pending++
    else if (d.parseStatus === 1) counts.parsing++
    else if (d.parseStatus === 2) counts.completed++
    else if (d.parseStatus === 3) counts.failed++
  }
  return counts
}

async function waitForDocs(kbId, token, done, timeoutMs) {
  const deadline = Date.now() + timeoutMs
  let docs = []
  for (;;) {
    docs = await listDocs(kbId, token)
    if (done(docs)) return docs
    if (Date.now() > deadline) {
      throw new Error(`timeout waiting for documents; last=${JSON.stringify(countStatuses(docs))}`)
    }
    await sleep(500)
  }
}

/**
 * Reads one POST SSE response. Returns parsed events plus client/server timings.
 * The optional onEvent callback is invoked synchronously for every parsed event
 * (used to trigger conflict/cancel requests while the stream is still open).
 */
async function readChat({ sessionId, token, question, timeoutMs = SSE_TIMEOUT_MS, onEvent = null }) {
  const startedAt = performance.now()
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeoutMs)
  const events = []
  let buffer = ''
  let ttftClientMs = null
  let httpStatus = 0
  let errorText = null
  let aborted = false

  const dispatch = (block) => {
    let name = 'message'
    const data = []
    for (const raw of block.split('\n')) {
      const line = raw.replace(/\r$/, '')
      if (!line || line.startsWith(':')) continue
      if (line.startsWith('event:')) name = line.slice(6).trim()
      else if (line.startsWith('data:')) data.push(line.slice(5).trimStart())
    }
    if (!data.length) return
    let payload
    try {
      payload = JSON.parse(data.join('\n'))
    } catch {
      return
    }
    const ev = { event: name, payload }
    events.push(ev)
    if (ev.event === 'delta' && ttftClientMs == null) ttftClientMs = Math.round(performance.now() - startedAt)
    if (onEvent) {
      try {
        onEvent(ev)
      } catch {
        // ignore callback errors; the phase asserts on its own captured state
      }
    }
  }

  const finish = (extra = {}) => {
    const donePayload = events.find((e) => e.event === 'done')?.payload || null
    const errorEvent = events.find((e) => e.event === 'error')?.payload || null
    const citations = events.find((e) => e.event === 'citations')?.payload || null
    return {
      httpStatus,
      errorText,
      events,
      done: donePayload,
      errorEvent,
      citations,
      answer: events.filter((e) => e.event === 'delta').map((e) => e.payload.delta || '').join(''),
      firstEvent: events[0]?.event || null,
      ttftMs: donePayload?.firstTokenMs ?? ttftClientMs,
      clientTtftMs: ttftClientMs,
      totalMs: donePayload?.totalMs ?? Math.round(performance.now() - startedAt),
      clientTotalMs: Math.round(performance.now() - startedAt),
      aborted,
      ...extra,
    }
  }

  try {
    const payload = MODE ? { question, mode: MODE } : { question }
    const res = await fetch(`${BASE}/api/chat/sessions/${sessionId}/messages/stream`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json', Accept: 'text/event-stream' },
      body: JSON.stringify(payload),
      signal: controller.signal,
    })
    httpStatus = res.status
    if (!res.ok) {
      errorText = await res.text()
      return finish({ ok: false })
    }
    const reader = res.body.getReader()
    const decoder = new TextDecoder()
    for (;;) {
      const { value, done: streamDone } = await reader.read()
      if (streamDone) break
      buffer += decoder.decode(value, { stream: true })
      let idx
      while ((idx = buffer.indexOf('\n\n')) >= 0) {
        dispatch(buffer.slice(0, idx))
        buffer = buffer.slice(idx + 2)
      }
    }
    buffer += decoder.decode()
    if (buffer.trim()) dispatch(buffer)
    return finish({ ok: true })
  } catch (e) {
    aborted = e?.name === 'AbortError'
    if (!errorText) errorText = aborted ? `timeout after ${timeoutMs}ms` : String(e?.message || e)
    return finish({ ok: false })
  } finally {
    clearTimeout(timer)
  }
}

async function waitForAssistant(sessionId, messageId, token, timeoutMs = 20000) {
  const deadline = Date.now() + timeoutMs
  for (;;) {
    const messages = await call(`/api/chat/sessions/${sessionId}/messages`, { token })
    const message = messages.find((m) => String(m.id) === String(messageId))
    if (message && message.status !== 'generating') return { message, messages }
    if (Date.now() > deadline) return { message: message || null, messages }
    await sleep(250)
  }
}

function baseDoc(name) {
  if (name === 'ports.md') {
    return (
      '# 部署与运行\n\n' +
      '## 服务端口\n' +
      'AIFRAG 后端默认监听 8080 端口，前端开发服务器监听 5173 端口。\n\n' +
      '## 健康检查\n' +
      '健康检查地址是 /actuator/health，正常时返回 UP。\n'
    )
  }
  return (
    '# 故障排查\n\n' +
    '## 错误码 ERR_STRESS_4021\n' +
    '错误码 ERR_STRESS_4021 表示 Embedding 服务返回 HTTP 429，需要做有限次数的指数退避重试。\n\n' +
    '## 重试策略\n' +
    '自动重试达到上限后，需要人工调用重试接口。\n'
  )
}

function burstDoc(index) {
  const sections = []
  for (let s = 0; s < 30; s++) {
    sections.push(
      `## 第 ${s + 1} 节 BURST_${TAG}_${index}_${s}\n\n` +
      `压力测试文档 BURST_${TAG}_${index} 在第 ${s + 1} 节记录了一段用于触发异步入库与向量化的中文内容：` +
      '系统会在上传后异步切分、批量计算向量并写入数据库。这一节只属于本次压力测试，不包含真实业务事实。',
    )
  }
  return `# 压力测试文档 BURST_${TAG}_${index}\n\n` + sections.join('\n\n') + '\n'
}

function readBackendLog(logPath) {
  try {
    const buf = fs.readFileSync(logPath)
    const text = buf.includes(0) ? buf.toString('utf16le') : buf.toString('utf8')
    const queueFull = (text.match(/queue is full/g) || []).length
    const recoveryLines = text.split(/\r?\n/).filter((l) => l.includes('Document recovery resubmitted'))
    let resubmitted = 0
    for (const line of recoveryLines) {
      const m = line.match(/Document recovery resubmitted (\d+) document/)
      if (m) resubmitted += Number(m[1])
    }
    return { available: true, queueFull, recoveryRounds: recoveryLines.length, resubmitted, path: logPath }
  } catch (e) {
    return { available: false, error: String(e?.message || e), path: logPath }
  }
}

const startedAtDate = new Date()
const ctx = { token: null, userId: null, kbId: null, sessionIds: [], kbIds: [], warmupSessionId: null }
const phaseResults = []
const failures = []

async function runPhase(name, fn) {
  const startedAt = performance.now()
  try {
    const detail = await fn()
    const durationMs = Math.round(performance.now() - startedAt)
    phaseResults.push({ name, ok: true, durationMs, ...detail })
    console.log(`[PASS] ${name} (${durationMs} ms)`)
  } catch (e) {
    const durationMs = Math.round(performance.now() - startedAt)
    const message = String(e?.message || e)
    failures.push(`${name}: ${message}`)
    phaseResults.push({ name, ok: false, durationMs, error: message })
    console.log(`[FAIL] ${name} (${durationMs} ms): ${message}`)
  }
}

function expect(condition, message) {
  if (!condition) throw new Error(message)
}

// ---------------------------------------------------------------------------
// 1. Setup: user + knowledge base + factual documents
// ---------------------------------------------------------------------------
await runPhase('setup', async () => {
  const username = `stress_${TAG.toLowerCase()}`
  const auth = await call('/api/auth/register', {
    method: 'POST',
    body: { username, password: 'testpass123', displayName: 'Stress' },
  })
  ctx.token = auth.token
  ctx.userId = auth.user?.id
  const kb = await call('/api/kbs', {
    method: 'POST',
    token: ctx.token,
    body: { name: `压力测试-${TAG}`, description: 'stress & recovery' },
  })
  ctx.kbId = kb.id
  ctx.kbIds.push(kb.id)

  const uploaded = []
  for (const name of ['ports.md', 'errors.md']) {
    const r = await uploadDoc(kb.id, ctx.token, name, baseDoc(name))
    expect(r.status === 200, `upload ${name} -> ${r.status}: ${r.text}`)
    uploaded.push(r.data.document.id)
  }
  const docs = await waitForDocs(
    kb.id,
    ctx.token,
    (list) => list.length === 2 && list.every((d) => d.parseStatus === 2 || d.parseStatus === 3),
    DOC_TIMEOUT_MS,
  )
  const failed = docs.filter((d) => d.parseStatus !== 2)
  expect(failed.length === 0, `base documents failed: ${failed.map((d) => `${d.fileName}:${d.errorMsg}`).join(', ')}`)
  return { username, kbId: kb.id, baseChunks: docs.reduce((n, d) => n + d.chunkCount, 0) }
})

if (ctx.kbId) {
  // Warm up the model and embedding path once, outside the measured phases.
  await runPhase('warmup', async () => {
    const s = await call('/api/chat/sessions', {
      method: 'POST',
      token: ctx.token,
      body: { title: '热身', kbIds: [ctx.kbId] },
    })
    ctx.warmupSessionId = s.id
    ctx.sessionIds.push(s.id)
    // A cold local model can spend >100s loading before the first answer, which
    // may exceed the backend model read timeout. Retry once: the second request
    // usually runs on the already-loaded model.
    const attempts = []
    for (let attempt = 1; attempt <= 2; attempt++) {
      const r = await readChat({ sessionId: s.id, token: ctx.token, question: QUESTIONS[0].text, timeoutMs: 300000 })
      attempts.push({
        attempt,
        http: r.httpStatus,
        done: r.done?.status || null,
        error: r.errorText || r.errorEvent?.message || null,
        ms: r.clientTotalMs,
      })
      if (r.ok && r.done?.status === 'success') {
        return { doneStatus: r.done.status, answerChars: r.answer.length, attempts }
      }
    }
    throw new Error(`warmup failed after ${attempts.length} attempt(s): ${JSON.stringify(attempts)}`)
  })

  // -------------------------------------------------------------------------
  // 2. Concurrent SSE across independent sessions
  // -------------------------------------------------------------------------
  await runPhase('concurrent-sse', async () => {
    const sessions = []
    for (let i = 0; i < SSE_CONCURRENCY; i++) {
      const s = await call('/api/chat/sessions', {
        method: 'POST',
        token: ctx.token,
        body: { title: `并发-${i}`, kbIds: [ctx.kbId] },
      })
      sessions.push(s.id)
      ctx.sessionIds.push(s.id)
    }
    const startedAt = performance.now()
    const results = await Promise.all(
      sessions.map((sessionId, i) => {
        const q = QUESTIONS[i % QUESTIONS.length]
        return readChat({ sessionId, token: ctx.token, question: q.text }).then((r) => ({ ...r, question: q.text, expect: q.expect, sessionId }))
      }),
    )
    const durationMs = Math.round(performance.now() - startedAt)
    const problems = []
    const persisted = await Promise.all(sessions.map((id) => call(`/api/chat/sessions/${id}/messages`, { token: ctx.token })))
    results.forEach((r, i) => {
      const tag = `session#${i}`
      if (!r.ok || r.httpStatus !== 200) {
        problems.push(`${tag} http=${r.httpStatus} ${String(r.errorText || '').slice(0, 120)}`)
        return
      }
      if (r.firstEvent !== 'citations') problems.push(`${tag} firstEvent=${r.firstEvent}`)
      if (!r.done || r.done.status !== 'success') {
        problems.push(`${tag} done=${r.done?.status || 'missing'} error=${r.errorEvent?.message || r.errorText || ''}`)
      }
      if (!r.citations || r.citations.refused || !r.citations.citations?.length) problems.push(`${tag} refused or no citations`)
      if (!matches(r.answer, r.expect)) problems.push(`${tag} answer missing ${r.expect}: ${r.answer.slice(0, 80)}`)
      const assistant = persisted[i].find((m) => m.role === 'assistant')
      if (!assistant || assistant.status !== 'success') problems.push(`${tag} persisted status=${assistant?.status || 'missing'}`)
      if (assistant && assistant.content !== r.answer) problems.push(`${tag} persisted content differs from streamed answer`)
    })
    const summary = {
      requests: results.length,
      succeeded: results.filter((r) => r.ok && r.done?.status === 'success').length,
      wallMs: durationMs,
      ttftMs: latencySummary(results.map((r) => r.ttftMs)),
      totalMs: latencySummary(results.map((r) => r.totalMs)),
      answers: results.map((r, i) => ({
        session: i,
        chars: r.answer.length,
        done: r.done?.status || null,
        refused: Boolean(r.citations?.refused),
        citations: r.citations?.citations?.length || 0,
      })),
    }
    expect(problems.length === 0, problems.slice(0, 6).join('; '))
    return summary
  })

  // -------------------------------------------------------------------------
  // 3. Cancel long generations while they are running concurrently
  // -------------------------------------------------------------------------
  await runPhase('cancel-under-load', async () => {
    const sessions = []
    for (let i = 0; i < CANCEL_CONCURRENCY; i++) {
      const s = await call('/api/chat/sessions', {
        method: 'POST',
        token: ctx.token,
        body: { title: `取消-${i}`, kbIds: [ctx.kbId] },
      })
      sessions.push(s.id)
      ctx.sessionIds.push(s.id)
    }
    const results = await Promise.all(
      sessions.map(async (sessionId) => {
        let messageId = null
        let cancelPromise = null
        let partialChars = 0
        const r = await readChat({
          sessionId,
          token: ctx.token,
          question: LONG_QUESTION,
          onEvent: (ev) => {
            if (ev.event === 'citations') messageId = ev.payload.messageId
            if (ev.event === 'delta') {
              partialChars += (ev.payload.delta || '').length
              // Wait for a meaningful partial answer before cancelling; cancelling
              // after the very first token would only prove a 1-2 char snapshot.
              if (!cancelPromise && messageId && partialChars >= 24) {
                cancelPromise = call(`/api/chat/messages/${messageId}/cancel`, { method: 'POST', token: ctx.token })
              }
            }
          },
        })
        let cancelView = null
        try {
          cancelView = cancelPromise ? await cancelPromise : null
        } catch (e) {
          cancelView = { error: String(e?.message || e) }
        }
        let persisted = null
        if (messageId) {
          const waited = await waitForAssistant(sessionId, messageId, ctx.token)
          persisted = waited.message
        }
        return {
          sessionId,
          messageId,
          streamDone: r.done?.status || null,
          firstDeltaChars: r.answer.length,
          cancelView,
          persistedStatus: persisted?.status || null,
          contentChars: persisted?.content?.length || 0,
          citations: persisted?.citations?.length || 0,
        }
      }),
    )
    const problems = []
    results.forEach((x, i) => {
      if (!x.messageId) problems.push(`cancel#${i} no citations/messageId`)
      if (x.cancelView?.error) problems.push(`cancel#${i} request failed: ${x.cancelView.error}`)
      else if (x.cancelView?.status !== 'cancelled') problems.push(`cancel#${i} returned status ${x.cancelView?.status}`)
      if (x.persistedStatus !== 'cancelled') problems.push(`cancel#${i} persisted status ${x.persistedStatus}`)
      if (!(x.contentChars > 0)) problems.push(`cancel#${i} no partial content persisted`)
      if (!(x.citations > 0)) problems.push(`cancel#${i} citations snapshot missing`)
    })
    expect(problems.length === 0, problems.slice(0, 6).join('; '))
    return {
      cancellations: results.length,
      persistedContentChars: results.map((x) => x.contentChars),
      citations: results.map((x) => x.citations),
    }
  })

  // -------------------------------------------------------------------------
  // 4. Same-session concurrent request -> 409; slot released after cancel; follow-up works
  // -------------------------------------------------------------------------
  await runPhase('same-session-conflict', async () => {
    const s = await call('/api/chat/sessions', {
      method: 'POST',
      token: ctx.token,
      body: { title: '同会话并发', kbIds: [ctx.kbId] },
    })
    ctx.sessionIds.push(s.id)
    let messageId = null
    let conflictPromise = null
    let cancelPromise = null
    let partialChars = 0
    const first = await readChat({
      sessionId: s.id,
      token: ctx.token,
      question: LONG_QUESTION,
      onEvent: (ev) => {
        if (ev.event === 'citations') {
          messageId = ev.payload.messageId
          if (!conflictPromise) {
            conflictPromise = postRaw(`/api/chat/sessions/${s.id}/messages/stream`, ctx.token, {
              question: '同一会话可以同时提问吗？',
            })
          }
        }
        if (ev.event === 'delta') {
          partialChars += (ev.payload.delta || '').length
          if (!cancelPromise && conflictPromise && messageId && partialChars >= 24) {
            cancelPromise = conflictPromise.then(() =>
              call(`/api/chat/messages/${messageId}/cancel`, { method: 'POST', token: ctx.token }),
            )
          }
        }
      },
    })
    const conflict = conflictPromise ? await conflictPromise : null
    const cancelView = cancelPromise ? await cancelPromise : null
    const problems = []
    if (!conflict) problems.push('second request was never sent')
    else {
      if (conflict.status !== 409) problems.push(`second request expected HTTP 409, got ${conflict.status}: ${conflict.text}`)
      if (conflict.json && conflict.json.code !== 409) problems.push(`409 body code=${conflict.json.code}`)
    }
    if (!cancelView || cancelView.status !== 'cancelled') problems.push(`cancel returned ${cancelView?.status || 'nothing'}`)
    const waited = messageId ? await waitForAssistant(s.id, messageId, ctx.token) : { message: null, messages: [] }
    const firstAssistant = waited.message
    if (!firstAssistant || firstAssistant.status !== 'cancelled') problems.push(`first answer status=${firstAssistant?.status || 'missing'}`)
    if (!(firstAssistant?.content?.length > 0)) problems.push('cancelled answer has no partial content')
    if (waited.messages.length !== 2) problems.push(`history after conflict+cancel should be 2 rows, got ${waited.messages.length}`)

    const follow = await readChat({ sessionId: s.id, token: ctx.token, question: QUESTIONS[0].text })
    const history = await call(`/api/chat/sessions/${s.id}/messages`, { token: ctx.token })
    if (!follow.ok || follow.done?.status !== 'success') problems.push(`follow-up failed: ${follow.done?.status || follow.errorText || ''}`)
    if (!follow.answer.includes('8080')) problems.push(`follow-up answer missing 8080: ${follow.answer.slice(0, 80)}`)
    if (history.length !== 4) problems.push(`history after follow-up should be 4 rows, got ${history.length}`)
    expect(problems.length === 0, problems.slice(0, 6).join('; '))
    return {
      conflictHttpStatus: conflict?.status ?? null,
      firstStreamDone: first.done?.status || null,
      cancelStatus: cancelView?.status || null,
      followUpStatus: follow.done?.status || null,
      historyRows: history.length,
    }
  })

  // -------------------------------------------------------------------------
  // 5. Concurrent upload of identical content -> exactly one document
  // -------------------------------------------------------------------------
  await runPhase('concurrent-duplicate-upload', async () => {
    const kb = await call('/api/kbs', {
      method: 'POST',
      token: ctx.token,
      body: { name: `并发去重-${TAG}`, description: 'stress' },
    })
    ctx.kbIds.push(kb.id)
    const content = `# 并发去重\n\n并发上传去重标记 DUP_STRESS_${TAG}，用于验证唯一索引与幂等分支。\n`
    const startedAt = performance.now()
    const responses = await Promise.all(
      Array.from({ length: DUP_UPLOADS }, (_, i) => uploadDoc(kb.id, ctx.token, `dup-${i}.md`, content)),
    )
    const durationMs = Math.round(performance.now() - startedAt)
    const problems = []
    responses.forEach((r, i) => {
      if (r.status !== 200) problems.push(`upload#${i} http=${r.status}: ${r.text}`)
    })
    const ids = responses.map((r) => r.data?.document?.id).filter(Boolean)
    const created = responses.filter((r) => r.data?.action === 'created')
    const deduped = responses.filter((r) => r.data?.deduped === true)
    if (new Set(ids).size !== 1) problems.push(`expected one document id, got ${new Set(ids).size}`)
    if (created.length !== 1) problems.push(`expected exactly 1 created response, got ${created.length}`)
    if (deduped.length !== DUP_UPLOADS - 1) problems.push(`expected ${DUP_UPLOADS - 1} deduped responses, got ${deduped.length}`)
    const docs = await waitForDocs(
      kb.id,
      ctx.token,
      (list) => list.length === 1 && (list[0].parseStatus === 2 || list[0].parseStatus === 3),
      DOC_TIMEOUT_MS,
    )
    if (docs.length !== 1) problems.push(`expected 1 stored document, got ${docs.length}`)
    if (docs[0]?.parseStatus !== 2) problems.push(`deduped document parseStatus=${docs[0]?.parseStatus}: ${docs[0]?.errorMsg}`)
    expect(problems.length === 0, problems.slice(0, 6).join('; '))
    return {
      uploads: DUP_UPLOADS,
      created: created.length,
      deduped: deduped.length,
      actions: responses.map((r) => r.data?.action || `http-${r.status}`),
      documentId: ids[0] || null,
      storedDocuments: docs.length,
      durationMs,
    }
  })

  // -------------------------------------------------------------------------
  // 6. Upload burst -> queue overflow -> recovery scanner drains pending docs
  // -------------------------------------------------------------------------
  await runPhase('upload-burst-queue-recovery', async () => {
    const kb = await call('/api/kbs', {
      method: 'POST',
      token: ctx.token,
      body: { name: `队列压力-${TAG}`, description: 'stress' },
    })
    ctx.kbIds.push(kb.id)
    const startedAt = performance.now()
    const responses = await Promise.all(
      Array.from({ length: BURST_UPLOADS }, (_, i) => uploadDoc(kb.id, ctx.token, `burst-${i}.md`, burstDoc(i))),
    )
    const problems = []
    responses.forEach((r, i) => {
      if (r.status !== 200) problems.push(`upload#${i} http=${r.status}: ${r.text}`)
    })
    const ids = responses.map((r) => r.data?.document?.id).filter(Boolean)
    if (new Set(ids).size !== BURST_UPLOADS) problems.push(`expected ${BURST_UPLOADS} distinct documents, got ${new Set(ids).size}`)

    const initialDocs = await listDocs(kb.id, ctx.token)
    const initial = countStatuses(initialDocs)
    const samples = []
    let finalDocs = initialDocs
    const deadline = Date.now() + DOC_TIMEOUT_MS
    for (;;) {
      finalDocs = await listDocs(kb.id, ctx.token)
      const counts = countStatuses(finalDocs)
      samples.push({ atMs: Math.round(performance.now() - startedAt), ...counts })
      if (counts.pending + counts.parsing === 0) break
      if (Date.now() > deadline) {
        problems.push(`timeout waiting for burst documents; last=${JSON.stringify(counts)}`)
        break
      }
      await sleep(400)
    }
    const totalMs = Math.round(performance.now() - startedAt)
    const final = countStatuses(finalDocs)
    if (final.completed !== BURST_UPLOADS) {
      const failedDocs = finalDocs.filter((d) => d.parseStatus === 3).map((d) => `${d.fileName}:${d.errorMsg}`)
      problems.push(`completed ${final.completed}/${BURST_UPLOADS}; failed=${failedDocs.join(', ') || 'none'}`)
    }
    let logEvidence = null
    if (BACKEND_LOG) {
      logEvidence = readBackendLog(BACKEND_LOG)
      if (!logEvidence.available) problems.push(`cannot read backend log: ${logEvidence.error}`)
    }
    if (EXPECT_QUEUE_OVERFLOW) {
      if (!BACKEND_LOG) problems.push('--expect-queue-overflow requires --backend-log <file>')
      else if (logEvidence?.available) {
        if (!(logEvidence.queueFull > 0)) problems.push('backend log has no "queue is full" rejection')
        if (!(logEvidence.resubmitted > 0)) problems.push('backend log has no recovery resubmission')
      }
      if (!(initial.pending + initial.parsing >= 1)) problems.push(`no pending/parsing docs immediately after burst (${JSON.stringify(initial)})`)
    }
    expect(problems.length === 0, problems.slice(0, 6).join('; '))
    return {
      uploads: BURST_UPLOADS,
      documentIds: ids,
      initialCounts: initial,
      finalCounts: final,
      totalMs,
      samples: samples.length > 80 ? samples.filter((_, i) => i % Math.ceil(samples.length / 80) === 0) : samples,
      expectedQueueOverflow: EXPECT_QUEUE_OVERFLOW,
      backendLog: logEvidence,
    }
  })
}

// ---------------------------------------------------------------------------
// Cleanup (best effort) and report
// ---------------------------------------------------------------------------
const cleanup = { sessions: 0, knowledgeBases: 0, errors: [] }
if (ctx.token) {
  for (const id of ctx.sessionIds) {
    try {
      await call(`/api/chat/sessions/${id}`, { method: 'DELETE', token: ctx.token })
      cleanup.sessions++
    } catch (e) {
      cleanup.errors.push(`session ${id}: ${e.message}`)
    }
  }
  for (const id of ctx.kbIds) {
    try {
      await call(`/api/kbs/${id}`, { method: 'DELETE', token: ctx.token })
      cleanup.knowledgeBases++
    } catch (e) {
      cleanup.errors.push(`kb ${id}: ${e.message}`)
    }
  }
}

const timestamp = new Date().toISOString().replace(/[:.]/g, '-')
const report = {
  base: BASE,
  startedAt: startedAtDate.toISOString(),
  finishedAt: new Date().toISOString(),
  config: {
    sseConcurrency: SSE_CONCURRENCY,
    cancelConcurrency: CANCEL_CONCURRENCY,
    duplicateUploads: DUP_UPLOADS,
    burstUploads: BURST_UPLOADS,
    expectQueueOverflow: EXPECT_QUEUE_OVERFLOW,
    mode: MODE || '(backend default)',
    note: NOTE || null,
    backendLog: BACKEND_LOG || null,
  },
  passed: failures.length === 0,
  failures,
  phases: phaseResults,
  cleanup,
}
fs.mkdirSync(REPORT_DIR, { recursive: true })
const jsonFile = path.join(REPORT_DIR, `stress-${timestamp}.json`)
const mdFile = path.join(REPORT_DIR, `stress-${timestamp}.md`)
fs.writeFileSync(jsonFile, JSON.stringify(report, null, 2) + '\n', 'utf8')

const md = []
  md.push(`# AIFRAG 压力与恢复测试报告（${report.startedAt}）`, '')
  md.push(`- 后端：${BASE}`, `- 检索模式：${report.config.mode}`, `- 结论：**${report.passed ? '通过' : '未通过'}**`, '')
  if (NOTE) md.push(`- 环境备注：${NOTE}`)
  md.push('')
md.push('| 阶段 | 结果 | 耗时 (ms) | 摘要 |', '| :--- | :--- | ---: | :--- |')
for (const phase of phaseResults) {
  let summary = ''
  if (phase.name === 'concurrent-sse') summary = `${phase.succeeded}/${phase.requests} 成功；TTFT P50/P95 ${phase.ttftMs.p50}/${phase.ttftMs.p95} ms；总时延 P50/P95 ${phase.totalMs.p50}/${phase.totalMs.p95} ms`
  else if (phase.name === 'cancel-under-load') summary = `${phase.cancellations} 路同时取消，均落库 cancelled 且保留半截内容`
  else if (phase.name === 'same-session-conflict') summary = `并发请求 HTTP ${phase.conflictHttpStatus}；取消后追问 ${phase.followUpStatus}；历史 ${phase.historyRows} 条`
  else if (phase.name === 'concurrent-duplicate-upload') summary = `${phase.uploads} 并发上传同内容 → created ${phase.created}、deduped ${phase.deduped}、落库 ${phase.storedDocuments} 篇`
  else if (phase.name === 'upload-burst-queue-recovery') summary = `${phase.uploads} 篇突发上传，初始 ${JSON.stringify(phase.initialCounts)}，最终 ${phase.finalCounts.completed}/${phase.uploads} 完成` + (phase.backendLog?.available ? `；日志 queue-full ${phase.backendLog.queueFull} 次、恢复重提 ${phase.backendLog.resubmitted} 篇` : '')
  else if (phase.name === 'setup') summary = `基础切片 ${phase.baseChunks}`
  else if (phase.name === 'warmup') summary = `done=${phase.doneStatus}`
  md.push(`| ${phase.name} | ${phase.ok ? 'PASS' : 'FAIL'} | ${phase.durationMs} | ${summary || (phase.error || '')} |`)
}
md.push('')
if (failures.length) md.push('## 失败项', '', ...failures.map((f) => `- ${f}`), '')
md.push('## 说明', '')
  md.push('- 使用 `scripts/stress.mjs` 对运行中的后端执行；脚本自动创建并清理测试用户、知识库与会话。聊天模型、Embedding 服务、是否启用 Reranker 由后端启动配置决定，运行环境以「环境备注」或 README 记录为准。')
md.push('- `upload-burst-queue-recovery` 需要后端以较小队列启动（`--kb.document.worker-queue-capacity=1`、单 worker）；`--expect-queue-overflow` 时通过后端日志确认确实发生了队列拒绝与恢复扫描重提，而不是仅凭最终状态推断。')
md.push('- 指标只代表本机本次运行，不代表跨机器或生产容量结论。')
md.push('')
fs.writeFileSync(mdFile, md.join('\n'), 'utf8')

console.log('')
for (const phase of phaseResults) {
  if (phase.name === 'concurrent-sse') {
    console.log(`concurrent-sse: ${phase.succeeded}/${phase.requests} ok; TTFT P50/P95=${phase.ttftMs.p50}/${phase.ttftMs.p95} ms; total P50/P95=${phase.totalMs.p50}/${phase.totalMs.p95} ms`)
  } else if (phase.name === 'upload-burst-queue-recovery' && phase.ok) {
    console.log(`upload-burst: initial=${JSON.stringify(phase.initialCounts)} final=${JSON.stringify(phase.finalCounts)} totalMs=${phase.totalMs}`)
    if (phase.backendLog?.available) console.log(`backend log: queueFull=${phase.backendLog.queueFull} recoveryRounds=${phase.backendLog.recoveryRounds} resubmitted=${phase.backendLog.resubmitted}`)
  }
}
console.log(`cleanup: sessions=${cleanup.sessions} kbs=${cleanup.knowledgeBases} errors=${cleanup.errors.length}`)
console.log(`reports: ${path.relative(process.cwd(), jsonFile)} and ${path.relative(process.cwd(), mdFile)}`)
console.log(failures.length === 0 ? 'STRESS PASSED' : 'STRESS FAILED')
process.exitCode = failures.length === 0 ? 0 : 1

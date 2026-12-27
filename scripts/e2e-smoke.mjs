#!/usr/bin/env node
/**
 * End-to-end smoke test against a running backend + real PostgreSQL/pgvector,
 * Redis and an OpenAI-compatible chat/embedding endpoint.
 *
 *   node scripts/e2e-smoke.mjs [--base http://127.0.0.1:8080]
 *
 * Covers: upload -> async parse -> MD5 dedupe -> permission isolation ->
 * POST SSE (citations first, then deltas) -> history -> multi-turn rewrite ->
 * user abort / backend cancellation -> partial answer persistence.
 */
const args = process.argv.slice(2)
const baseIndex = args.indexOf('--base')
const BASE = (baseIndex >= 0 ? args[baseIndex + 1] : process.env.KB_BASE_URL || 'http://127.0.0.1:8080').replace(/\/$/, '')
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

function assert(condition, message) {
  if (!condition) throw new Error('ASSERTION FAILED: ' + message)
}

async function call(apiPath, { method = 'GET', token, body, form, expectStatus } = {}) {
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
  let data = null
  try {
    data = text ? JSON.parse(text) : null
  } catch {
    data = text
  }
  if (expectStatus) {
    assert(res.status === expectStatus, `${method} ${apiPath}: expected ${expectStatus}, got ${res.status}: ${text.slice(0, 200)}`)
    return data
  }
  if (!res.ok) throw new Error(`${method} ${apiPath} -> ${res.status}: ${text.slice(0, 300)}`)
  return data && Object.prototype.hasOwnProperty.call(data, 'data') ? data.data : data
}

async function openStream(sessionId, token, question, signal) {
  const res = await fetch(`${BASE}/api/chat/sessions/${sessionId}/messages/stream`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json', Accept: 'text/event-stream' },
    body: JSON.stringify({ question }),
    signal,
  })
  if (!res.ok) throw new Error(`stream -> ${res.status}: ${await res.text()}`)
  const reader = res.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  const events = []
  const onEvent = (event) => {
    if (typeof eventSink === 'function') eventSink(event)
  }
  let eventSink = null
  const parser = {
    set sink(fn) {
      eventSink = fn
    },
    async readAll() {
      while (true) {
        const { value, done } = await reader.read()
        if (done) break
        buffer += decoder.decode(value, { stream: true })
        let idx
        while ((idx = buffer.indexOf('\n\n')) >= 0) {
          dispatch(buffer.slice(0, idx))
          buffer = buffer.slice(idx + 2)
        }
      }
      if (buffer.trim()) dispatch(buffer)
      return events
    },
  }
  function dispatch(block) {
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
    onEvent(ev)
  }
  return parser
}

const username = 'e2e_' + Date.now()
const auth = await call('/api/auth/register', {
  method: 'POST',
  body: { username, password: 'testpass123', displayName: 'E2E' },
})
const token = auth.token
console.log('1. registered', username)

const kb = await call('/api/kbs', { method: 'POST', token, body: { name: 'E2E 知识库', description: 'smoke' } })
const kbId = kb.id
const md = `# 部署说明

## 端口配置
AIFRAG 后端默认监听 8080 端口，由 SERVER_PORT 环境变量覆盖。健康检查地址是 /actuator/health。

## 错误码
错误码 ERR_E2E_4021 表示 Embedding 服务返回 HTTP 429，需要做有限次数的指数退避重试。排查时可以查看 embedding 调用日志。
`
const form = new FormData()
form.append('file', new Blob([md], { type: 'text/markdown' }), 'e2e-guide.md')
const uploaded = await call(`/api/kbs/${kbId}/documents`, { method: 'POST', token, form })
const docId = uploaded.document.id
console.log('2. uploaded', docId)

let doc = null
for (let i = 0; i < 120; i++) {
  const docs = await call(`/api/kbs/${kbId}/documents`, { token })
  doc = docs.find((d) => d.id === docId)
  if (doc && (doc.parseStatus === 2 || doc.parseStatus === 3)) break
  await sleep(500)
}
assert(doc && doc.parseStatus === 2, `document parse failed: ${JSON.stringify(doc)}`)
assert(doc.chunkCount >= 1, 'document has chunks')
console.log('3. parsed chunks =', doc.chunkCount)

const duplicateForm = new FormData()
duplicateForm.append('file', new Blob([md], { type: 'text/markdown' }), 'copy-with-another-name.md')
const duplicate = await call(`/api/kbs/${kbId}/documents`, { method: 'POST', token, form: duplicateForm })
assert(duplicate.deduped === true && duplicate.action === 'existing_completed', 'MD5 dedupe branch')
assert(duplicate.document.id === docId, 'dedupe returns the same document id')
console.log('4. MD5 dedupe ok')

const other = await call('/api/auth/register', {
  method: 'POST',
  body: { username: username + '_b', password: 'testpass123', displayName: 'Other' },
})
const denied = await call(`/api/kbs/${kbId}/documents`, { token: other.token, expectStatus: 404 })
assert(denied.code === 404, 'cross-user document list is denied')
const deniedStream = await call(`/api/chat/sessions/${'1'}/messages/stream`, {
  method: 'POST',
  token: other.token,
  body: { question: '端口是多少？' },
  expectStatus: 404,
})
assert(deniedStream.code === 404, 'cross-user session is denied')
console.log('5. permission isolation ok')

const session = await call('/api/chat/sessions', { method: 'POST', token, body: { kbIds: [kbId] } })
const sessionId = session.id

const first = await openStream(sessionId, token, 'ERR_E2E_4021 是什么错误？')
const firstEvents = await first.readAll()
const citationsEvent = firstEvents.find((e) => e.event === 'citations')
const firstDone = firstEvents.find((e) => e.event === 'done')
const firstAnswer = firstEvents.filter((e) => e.event === 'delta').map((e) => e.payload.delta).join('')
assert(firstEvents[0].event === 'citations', 'citations event arrives first')
assert(citationsEvent.payload.citations.length > 0, 'answer has citations')
assert(firstDone.payload.status === 'success', 'first turn succeeded')
assert(firstAnswer.includes('429'), 'model answer uses knowledge base fact: ' + firstAnswer)
console.log('6. SSE stream ok, answer chars =', firstAnswer.length, 'citations =', citationsEvent.payload.citations.length)

const history = await call(`/api/chat/sessions/${sessionId}/messages`, { token })
assert(history.length === 2, 'history persists user and assistant messages')
assert(history[1].citations.length > 0 && history[1].status === 'success', 'history keeps citations and status')

const second = await openStream(sessionId, token, '它需要重试几次？')
const secondEvents = await second.readAll()
const secondCitations = secondEvents.find((e) => e.event === 'citations')
assert(secondCitations.payload.rewrittenQuery !== '它需要重试几次？', 'follow-up question is rewritten with context')
assert(secondEvents.find((e) => e.event === 'done').payload.status === 'success', 'second turn succeeded')
console.log('7. multi-turn rewrite ok:', secondCitations.payload.rewrittenQuery)

// Abort after the first delta. The backend must cancel the model stream and keep the partial answer.
const controller = new AbortController()
const longStream = await openStream(
  sessionId,
  token,
  '请用不少于 600 字，逐条总结知识库中关于端口、向量、切片和错误码的所有事实，并为每条给出排查步骤。',
  controller.signal,
)
let cancelMessageId = null
let partial = ''
longStream.sink = (ev) => {
  if (ev.event === 'citations') cancelMessageId = ev.payload.messageId
  if (ev.event === 'delta') {
    partial += ev.payload.delta || ''
    controller.abort()
  }
}
try {
  await longStream.readAll()
} catch (e) {
  if (e.name !== 'AbortError') throw e
}
assert(cancelMessageId, 'assistant message id is known before abort')
await call(`/api/chat/messages/${cancelMessageId}/cancel`, { method: 'POST', token })
let cancelledMessage = null
for (let i = 0; i < 30; i++) {
  const list = await call(`/api/chat/sessions/${sessionId}/messages`, { token })
  cancelledMessage = list.find((m) => m.id === cancelMessageId)
  if (cancelledMessage && cancelledMessage.status !== 'generating') break
  await sleep(200)
}
assert(cancelledMessage && cancelledMessage.status === 'cancelled', 'cancel persists status cancelled: ' + JSON.stringify(cancelledMessage?.status))
assert(cancelledMessage.content.length > 0, 'partial answer was persisted')
assert(Array.isArray(cancelledMessage.citations), 'citations snapshot exists on cancelled message')
console.log('8. cancellation ok, status =', cancelledMessage.status, 'partial chars =', cancelledMessage.content.length)

const third = await openStream(sessionId, token, 'AIFRAG 后端默认监听哪个端口？')
const thirdEvents = await third.readAll()
const thirdDone = thirdEvents.find((e) => e.event === 'done')
const thirdAnswer = thirdEvents.filter((e) => e.event === 'delta').map((e) => e.payload.delta).join('')
assert(thirdDone.payload.status === 'success', 'session can continue after cancellation')
assert(thirdAnswer.includes('8080'), 'third turn answer contains 8080: ' + thirdAnswer)
console.log('9. post-cancel turn ok')

await call(`/api/documents/${docId}`, { method: 'DELETE', token }).catch(() => {})
await call(`/api/chat/sessions/${sessionId}`, { method: 'DELETE', token }).catch(() => {})
await call(`/api/kbs/${kbId}`, { method: 'DELETE', token }).catch(() => {})
console.log('E2E SMOKE PASSED')

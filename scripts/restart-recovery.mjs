#!/usr/bin/env node
/**
 * Two-step crash/restart recovery probe for AIFRAG.
 *
 *   node scripts/restart-recovery.mjs prepare --base http://127.0.0.1:8080 --state .tools/restart-state.json
 *   # ... wait until state file has "ready": true, then kill the backend process abruptly (e.g. Stop-Process -Force)
 *   # ... start the backend again against the same database, with the SAME KB_JWT_SECRET
 *   node scripts/restart-recovery.mjs verify --base http://127.0.0.1:8080 --state .tools/restart-state.json
 *
 * prepare(): registers a user, creates a KB, uploads a small factual document
 * and a large document whose embedding takes several seconds, then starts a long
 * SSE answer. As soon as the first delta arrives it records "ready": true in the
 * state file so the caller can crash the backend while the answer is streaming
 * and the large document is still being parsed.
 *
 * verify(): after restart, checks that
 *   - the interrupted assistant message was marked failed with the startup error
 *     ("服务重启，生成已中断") and that the user message is still there;
 *   - the document that was mid-parse is recovered (parsed/embedded/chunked) by
 *     startup/periodic recovery and reaches status 2;
 *   - details: a hard process kill loses the in-memory partial answer (content is
 *     only persisted on graceful cancel / completion), while the error/status is
 *     repaired. This is recorded, not hidden.
 *
 * Requires the backend to be started with a fixed KB_JWT_SECRET so the token
 * issued by prepare() is still valid after the restart. For a quick recovery use
 * small stale/backoff settings, e.g.:
 *   --kb.document.stale-task-timeout-seconds=10 --kb.document.pending-resubmit-delay-seconds=2
 *
 * Writes stress/reports/restart-<timestamp>.json/.md on verify().
 */
import fs from 'node:fs'
import path from 'node:path'

const argv = process.argv.slice(2)
const command = argv[0]
function arg(name, fallback) {
  const i = argv.indexOf(`--${name}`)
  return i >= 0 && argv[i + 1] ? argv[i + 1] : fallback
}
const BASE = (arg('base', process.env.KB_BASE_URL || 'http://127.0.0.1:8080')).replace(/\/$/, '')
const STATE_FILE = path.resolve(arg('state', '.tools/restart-state.json'))
const REPORT_DIR = path.resolve(arg('report-dir', 'stress/reports'))
const TAG = Date.now().toString(36).toUpperCase()
const LONG_QUESTION =
  '请用不少于 500 字，逐条总结知识库中关于端口、健康检查、错误码 ERR_STRESS_4021 和重试策略的全部事实，并为每条给出排查步骤。'
const BASE_DOC =
  '# 部署与运行\n\n' +
  '## 服务端口\n' +
  'AIFRAG 后端默认监听 8080 端口，前端开发服务器监听 5173 端口。\n\n' +
  '## 健康检查\n' +
  '健康检查地址是 /actuator/health，正常时返回 UP。\n\n' +
  '# 故障排查\n\n' +
  '## 错误码 ERR_STRESS_4021\n' +
  '错误码 ERR_STRESS_4021 表示 Embedding 服务返回 HTTP 429，需要做有限次数的指数退避重试。\n\n' +
  '## 重试策略\n' +
  '自动重试达到上限后，需要人工调用重试接口。\n'

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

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
    throw err
  }
  return json && Object.prototype.hasOwnProperty.call(json, 'data') ? json.data : json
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
  if (!res.ok) throw new Error(`upload ${fileName} -> ${res.status}: ${text.slice(0, 300)}`)
  return data
}

async function readChat({ sessionId, token, question, onEvent, timeoutMs = 300000 }) {
  const startedAt = performance.now()
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeoutMs)
  const events = []
  let buffer = ''
  let httpStatus = 0
  let errorText = null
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
    if (onEvent) {
      try {
        onEvent(ev)
      } catch {
        // state is asserted in verify()
      }
    }
  }
  const finish = () => {
    const donePayload = events.find((e) => e.event === 'done')?.payload || null
    const errorEvent = events.find((e) => e.event === 'error')?.payload || null
    return {
      ok: httpStatus >= 200 && httpStatus < 300 && !errorText,
      httpStatus,
      errorText,
      done: donePayload,
      errorEvent,
      answer: events.filter((e) => e.event === 'delta').map((e) => e.payload.delta || '').join(''),
      totalMs: donePayload?.totalMs ?? Math.round(performance.now() - startedAt),
    }
  }
  try {
    const res = await fetch(`${BASE}/api/chat/sessions/${sessionId}/messages/stream`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json', Accept: 'text/event-stream' },
      body: JSON.stringify({ question }),
      signal: controller.signal,
    })
    httpStatus = res.status
    if (!res.ok) {
      errorText = await res.text()
      return finish()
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
    return finish()
  } catch (e) {
    if (!errorText) errorText = e?.name === 'AbortError' ? `timeout after ${timeoutMs}ms` : String(e?.message || e)
    return finish()
  } finally {
    clearTimeout(timer)
  }
}

function writeState(state) {
  fs.mkdirSync(path.dirname(STATE_FILE), { recursive: true })
  fs.writeFileSync(STATE_FILE, JSON.stringify(state, null, 2) + '\n', 'utf8')
}

function bigDoc() {
  const sections = []
  for (let s = 0; s < 240; s++) {
    sections.push(
      `## 第 ${s + 1} 节 RESTART_${TAG}_${s}\n\n` +
      `重启恢复测试文档在第 ${s + 1} 节记录了一段中文内容：系统会在上传后异步切分、批量计算向量并写入数据库，` +
      `解析过程中进程被强制终止时，未完成的任务应当由恢复扫描重新执行。本节不包含真实业务事实。`,
    )
  }
  return `# 重启恢复大文档 RESTART_${TAG}\n\n` + sections.join('\n\n') + '\n'
}

async function prepare() {
  const auth = await call('/api/auth/register', {
    method: 'POST',
    body: { username: `restart_${TAG.toLowerCase()}`, password: 'testpass123', displayName: 'Restart' },
  })
  const token = auth.token
  const kb = await call('/api/kbs', {
    method: 'POST',
    token,
    body: { name: `重启恢复-${TAG}`, description: 'restart recovery' },
  })

  const baseUpload = await uploadDoc(kb.id, token, 'base.md', BASE_DOC)
  // Wait for the small document first so it cannot occupy the worker slot.
  for (let i = 0; i < 240; i++) {
    const docs = await call(`/api/kbs/${kb.id}/documents`, { token })
    const baseDoc = docs.find((d) => String(d.id) === String(baseUpload.document.id))
    if (baseDoc && baseDoc.parseStatus === 2) break
    if (baseDoc && baseDoc.parseStatus === 3) throw new Error(`base document failed: ${baseDoc.errorMsg}`)
    await sleep(500)
  }

  const bigUpload = await uploadDoc(kb.id, token, 'big-document.md', bigDoc())
  const session = await call('/api/chat/sessions', {
    method: 'POST',
    token,
    body: { title: '崩溃恢复', kbIds: [kb.id] },
  })

  const state = {
    base: BASE,
    token,
    userId: auth.user?.id,
    kbId: kb.id,
    baseDocId: baseUpload.document.id,
    bigDocId: bigUpload.document.id,
    sessionId: session.id,
    assistantMessageId: null,
    ready: false,
    readyAt: null,
    observedDeltaChars: 0,
    startedAt: new Date().toISOString(),
  }
  writeState(state)
  let partial = ''
  const result = await readChat({
    sessionId: session.id,
    token,
    question: LONG_QUESTION,
    onEvent: (ev) => {
      if (ev.event === 'citations') {
        state.assistantMessageId = ev.payload.messageId
        writeState(state)
      }
      if (ev.event === 'delta') {
        partial += ev.payload.delta || ''
        state.observedDeltaChars = partial.length
        if (!state.ready) {
          state.ready = true
          state.readyAt = new Date().toISOString()
          writeState(state)
          console.log(`READY assistant=${state.assistantMessageId} observedDeltaChars=${state.observedDeltaChars}`)
        }
      }
    },
  })
  state.streamEnd = {
    ok: result.ok,
    httpStatus: result.httpStatus,
    doneStatus: result.done?.status || null,
    error: result.errorText || result.errorEvent?.message || null,
    observedDeltaChars: partial.length,
  }
  state.endedAt = new Date().toISOString()
  writeState(state)
  console.log(`STREAM_ENDED ${JSON.stringify(state.streamEnd)}`)
  if (result.done?.status === 'success') {
    console.log('NOTE: answer completed before the backend was killed; this run did not exercise an interrupted stream.')
  }
}

async function verify() {
  const state = JSON.parse(fs.readFileSync(STATE_FILE, 'utf8'))
  const { token, sessionId, kbId, bigDocId, assistantMessageId } = state
  if (!token || !sessionId || !bigDocId || !assistantMessageId) {
    throw new Error(`state file ${STATE_FILE} is incomplete; run prepare first`)
  }
  let assistant = null
  let messages = []
  for (let i = 0; i < 120; i++) {
    messages = await call(`/api/chat/sessions/${sessionId}/messages`, { token })
    assistant = messages.find((m) => String(m.id) === String(assistantMessageId)) || null
    if (assistant && assistant.status !== 'generating') break
    await sleep(500)
  }
  let big = null
  for (let i = 0; i < 240; i++) {
    const docs = await call(`/api/kbs/${kbId}/documents`, { token })
    big = docs.find((d) => String(d.id) === String(bigDocId)) || null
    if (big && (big.parseStatus === 2 || big.parseStatus === 3)) break
    await sleep(500)
  }
  const problems = []
  if (!assistant) problems.push('interrupted assistant message is missing')
  else {
    if (assistant.status !== 'failed') problems.push(`assistant status=${assistant.status}, expected failed`)
    if (!String(assistant.errorMsg || '').includes('服务重启')) problems.push(`assistant errorMsg=${assistant.errorMsg}`)
  }
  if (!messages.some((m) => m.role === 'user')) problems.push('user message of the interrupted turn is missing')
  if (!big) problems.push('large document is missing')
  else {
    if (big.parseStatus !== 2) problems.push(`large document parseStatus=${big.parseStatus}: ${big.errorMsg}`)
    if (!(big.chunkCount > 0)) problems.push('large document chunkCount=0')
  }

  const report = {
    base: BASE,
    verifiedAt: new Date().toISOString(),
    passed: problems.length === 0,
    problems,
    observed: {
      interruptedAssistant: assistant
        ? {
            status: assistant.status,
            errorMsg: assistant.errorMsg,
            contentChars: assistant.content?.length || 0,
            observedDeltaCharsBeforeKill: state.observedDeltaChars,
            citations: assistant.citations?.length || 0,
          }
        : null,
      streamEnd: state.streamEnd || null,
      bigDocument: big
        ? { parseStatus: big.parseStatus, retryCount: big.retryCount, chunkCount: big.chunkCount, errorMsg: big.errorMsg || null }
        : null,
    },
    notes: [
      '强制终止进程会丢失正在流式生成的内存中半截回答；重启后该消息被标记为 failed（原因：服务重启，生成已中断），已落库内容与引用保留。用户主动取消/连接断开时才保存 cancelled 半截内容。',
      '大文档在解析中被强制终止，重启后由 stale-task 恢复重新入队并完成；retryCount 反映恢复次数。',
    ],
  }
  fs.mkdirSync(REPORT_DIR, { recursive: true })
  const ts = new Date().toISOString().replace(/[:.]/g, '-')
  fs.writeFileSync(path.join(REPORT_DIR, `restart-recovery-${ts}.json`), JSON.stringify(report, null, 2) + '\n', 'utf8')
  const md = [
    `# AIFRAG 崩溃重启恢复报告（${report.verifiedAt}）`,
    '',
    `- 后端：${BASE}`,
    `- 结论：**${report.passed ? '通过' : '未通过'}**`,
    `- 中断消息：status=${report.observed.interruptedAssistant?.status}，errorMsg=${report.observed.interruptedAssistant?.errorMsg}，落库内容字符=${report.observed.interruptedAssistant?.contentChars}（崩溃前已接收 ${report.observed.interruptedAssistant?.observedDeltaCharsBeforeKill} 字符，强制终止丢失内存中半截内容）`,
    `- 大文档：parseStatus=${report.observed.bigDocument?.parseStatus}，retryCount=${report.observed.bigDocument?.retryCount}，chunkCount=${report.observed.bigDocument?.chunkCount}`,
    '',
    ...report.notes.map((n) => `- ${n}`),
    '',
    ...(problems.length ? ['## 失败项', '', ...problems.map((p) => `- ${p}`), ''] : []),
  ].join('\n')
  fs.writeFileSync(path.join(REPORT_DIR, `restart-recovery-${ts}.md`), md, 'utf8')

  // Cleanup (best effort). The interrupted session and KB belong to this probe only.
  try {
    await call(`/api/chat/sessions/${sessionId}`, { method: 'DELETE', token })
  } catch (e) {
    report.problems.push(`cleanup session: ${e.message}`)
  }
  try {
    await call(`/api/kbs/${kbId}`, { method: 'DELETE', token })
  } catch (e) {
    report.problems.push(`cleanup kb: ${e.message}`)
  }
  console.log(JSON.stringify({ passed: report.passed, problems, observed: report.observed }, null, 2))
  console.log(report.passed ? 'RESTART RECOVERY PASSED' : 'RESTART RECOVERY FAILED')
  console.log(`reports: stress/reports/restart-recovery-${ts}.json and .md`)
  process.exitCode = report.passed ? 0 : 1
}

if (command === 'prepare') await prepare()
else if (command === 'verify') await verify()
else {
  console.error('usage: node scripts/restart-recovery.mjs prepare|verify [--base URL] [--state FILE]')
  process.exitCode = 2
}

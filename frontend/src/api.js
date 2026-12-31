const TOKEN_KEY = 'aifrag_token'
const API_BASE = (import.meta.env.VITE_API_BASE || '/api').replace(/\/$/, '')

export function getToken() {
  return localStorage.getItem(TOKEN_KEY) || ''
}

export function setToken(token) {
  if (token) localStorage.setItem(TOKEN_KEY, token)
  else localStorage.removeItem(TOKEN_KEY)
}

export function clearToken() {
  localStorage.removeItem(TOKEN_KEY)
}

export async function apiRequest(path, { method = 'GET', body, form, auth = true } = {}) {
  const headers = { Accept: 'application/json' }
  const token = getToken()
  if (auth && token) headers.Authorization = `Bearer ${token}`
  let payload
  if (form) {
    payload = form
  } else if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
    payload = JSON.stringify(body)
  }
  let res
  try {
    res = await fetch(API_BASE + path, { method, headers, body: payload })
  } catch (e) {
    throw new Error('无法连接后端服务，请确认后端已启动')
  }
  let data = null
  const text = await res.text()
  try {
    data = text ? JSON.parse(text) : null
  } catch {
    data = text
  }
  if (res.status === 401 && auth) {
    clearToken()
    window.dispatchEvent(new Event('aifrag-unauthorized'))
  }
  if (!res.ok) {
    const error = new Error((data && data.message) || `请求失败 (${res.status})`)
    error.status = res.status
    throw error
  }
  return data && Object.prototype.hasOwnProperty.call(data, 'data') ? data.data : data
}

export const apiGet = (path) => apiRequest(path)
export const apiPost = (path, body) => apiRequest(path, { method: 'POST', body })
export const apiPut = (path, body) => apiRequest(path, { method: 'PUT', body })
export const apiPatch = (path, body) => apiRequest(path, { method: 'PATCH', body })
export const apiDelete = (path) => apiRequest(path, { method: 'DELETE' })

/**
 * POST SSE over fetch + ReadableStream. Each SSE event's data is a JSON string.
 */
export async function streamChat(sessionId, question, handlers, signal) {
  const token = getToken()
  const res = await fetch(`${API_BASE}/chat/sessions/${sessionId}/messages/stream`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
      Authorization: `Bearer ${token}`,
    },
    body: JSON.stringify({ question }),
    signal,
  })
  if (!res.ok) {
    const text = await res.text()
    let message = `请求失败 (${res.status})`
    try {
      message = JSON.parse(text).message || message
    } catch {
      // ignore non-JSON error body
    }
    if (res.status === 401) {
      clearToken()
      window.dispatchEvent(new Event('aifrag-unauthorized'))
    }
    throw new Error(message)
  }
  const reader = res.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  const dispatch = (block) => {
    let event = 'message'
    const dataLines = []
    for (const raw of block.split('\n')) {
      const line = raw.replace(/\r$/, '')
      if (!line || line.startsWith(':')) continue
      if (line.startsWith('event:')) event = line.slice(6).trim()
      else if (line.startsWith('data:')) dataLines.push(line.slice(5).trimStart())
    }
    if (!dataLines.length) return
    let payload
    try {
      payload = JSON.parse(dataLines.join('\n'))
    } catch {
      return
    }
    const fn = handlers[event]
    if (typeof fn === 'function') fn(payload)
  }
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })
      let index
      while ((index = buffer.indexOf('\n\n')) >= 0) {
        dispatch(buffer.slice(0, index))
        buffer = buffer.slice(index + 2)
      }
    }
    if (buffer.trim()) dispatch(buffer)
  } finally {
    try {
      reader.releaseLock()
    } catch {
      // ignore
    }
  }
}

export const cancelMessage = (messageId) =>
  apiRequest(`/chat/messages/${messageId}/cancel`, { method: 'POST' })

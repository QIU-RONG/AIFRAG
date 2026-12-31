import type {
  CitationsEventPayload,
  DeltaEventPayload,
  DoneEventPayload,
  ErrorEventPayload,
} from '../types/api'

const TOKEN_KEY = 'aifrag_token'
const API_BASE = ((import.meta.env.VITE_API_BASE as string | undefined) || '/api').replace(/\/$/, '')

export interface ApiError extends Error {
  status?: number
}

export interface ApiRequestOptions {
  method?: string
  body?: unknown
  form?: FormData
  auth?: boolean
}

export interface StreamHandlers {
  citations?: (payload: CitationsEventPayload) => void
  delta?: (payload: DeltaEventPayload) => void
  done?: (payload: DoneEventPayload) => void
  error?: (payload: ErrorEventPayload) => void
}

export function getToken(): string {
  return localStorage.getItem(TOKEN_KEY) || ''
}

export function setToken(token: string): void {
  if (token) localStorage.setItem(TOKEN_KEY, token)
  else localStorage.removeItem(TOKEN_KEY)
}

export function clearToken(): void {
  localStorage.removeItem(TOKEN_KEY)
}

export async function apiRequest<T = any>(
  path: string,
  { method = 'GET', body, form, auth = true }: ApiRequestOptions = {},
): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' }
  const token = getToken()
  if (auth && token) headers.Authorization = `Bearer ${token}`
  let payload: BodyInit | undefined
  if (form) {
    payload = form
  } else if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
    payload = JSON.stringify(body)
  }
  let res: Response
  try {
    res = await fetch(API_BASE + path, { method, headers, body: payload })
  } catch {
    throw new Error('无法连接后端服务，请确认后端已启动')
  }
  let data: any = null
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
    const error: ApiError = new Error((data && data.message) || `请求失败 (${res.status})`)
    error.status = res.status
    throw error
  }
  return (data && Object.prototype.hasOwnProperty.call(data, 'data') ? data.data : data) as T
}

export const apiGet = <T = any>(path: string): Promise<T> => apiRequest<T>(path)
export const apiPost = <T = any>(path: string, body?: unknown): Promise<T> =>
  apiRequest<T>(path, { method: 'POST', body })
export const apiPut = <T = any>(path: string, body?: unknown): Promise<T> =>
  apiRequest<T>(path, { method: 'PUT', body })
export const apiPatch = <T = any>(path: string, body?: unknown): Promise<T> =>
  apiRequest<T>(path, { method: 'PATCH', body })
export const apiDelete = <T = any>(path: string): Promise<T> =>
  apiRequest<T>(path, { method: 'DELETE' })

/**
 * POST SSE over fetch + ReadableStream. Each SSE event's data is a JSON string.
 */
export async function streamChat(
  sessionId: string,
  question: string,
  handlers: StreamHandlers,
  signal?: AbortSignal,
): Promise<void> {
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
  if (!res.body) {
    throw new Error('响应不支持流式读取')
  }
  const reader = res.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  const dispatch = (block: string) => {
    let event = 'message'
    const dataLines: string[] = []
    for (const raw of block.split('\n')) {
      const line = raw.replace(/\r$/, '')
      if (!line || line.startsWith(':')) continue
      if (line.startsWith('event:')) event = line.slice(6).trim()
      else if (line.startsWith('data:')) dataLines.push(line.slice(5).trimStart())
    }
    if (!dataLines.length) return
    let payload: any
    try {
      payload = JSON.parse(dataLines.join('\n'))
    } catch {
      return
    }
    const fn = handlers[event as keyof StreamHandlers] as ((p: any) => void) | undefined
    if (typeof fn === 'function') fn(payload)
  }
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })
      let index: number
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

export const cancelMessage = (messageId: string): Promise<{ messageId: string; status: string }> =>
  apiRequest(`/chat/messages/${messageId}/cancel`, { method: 'POST' })

import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { apiDelete, apiGet, apiPatch, apiPost, cancelMessage, streamChat } from '../api/client'
import type { ChatMessage, ChatSession, Citation, WorkspaceTab } from '../types/api'

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))

export const useChatStore = defineStore('chat', () => {
  const activeTab = ref<WorkspaceTab>('chat')
  const sessions = ref<ChatSession[]>([])
  const activeSessionId = ref<string | null>(null)
  const messages = ref<ChatMessage[]>([])
  const messagesLoading = ref(false)
  const question = ref('')
  const streaming = ref(false)

  const citationsOpen = ref(true)
  const selectedCitations = ref<Citation[]>([])
  const selectedCitationKeywords = ref<string[]>([])
  const selectedCitationMessageId = ref<string | null>(null)
  const activeCitationIndex = ref<number | null>(null)
  const citationHighlightSeq = ref(0)

  let abortController: AbortController | null = null
  let activeMessageId: string | null = null

  const activeSession = computed<ChatSession | null>(
    () => sessions.value.find((s) => s.id === activeSessionId.value) || null,
  )

  const canSend = computed<boolean>(
    () => !!question.value.trim() && !!activeSessionId.value && !streaming.value,
  )

  function clearSelectedCitations(): void {
    selectedCitationMessageId.value = null
    selectedCitations.value = []
    selectedCitationKeywords.value = []
    activeCitationIndex.value = null
  }

  async function loadSessions(preferId: string | null = null): Promise<void> {
    try {
      const list = await apiGet<ChatSession[]>('/chat/sessions')
      sessions.value = list
      const wanted = preferId || activeSessionId.value
      if (wanted && list.some((s) => s.id === wanted)) {
        activeSessionId.value = wanted
      } else if (activeSessionId.value && !list.some((s) => s.id === activeSessionId.value)) {
        activeSessionId.value = list[0]?.id || null
        clearSelectedCitations()
        await loadMessages()
      } else if (!activeSessionId.value && list.length) {
        activeSessionId.value = list[0].id
        await loadMessages()
      } else if (!list.length) {
        activeSessionId.value = null
        messages.value = []
        clearSelectedCitations()
      }
    } catch (e: any) {
      if (e?.status !== 401) ElMessage.error(e?.message || '加载会话失败')
    }
  }

  async function loadMessages(force = false): Promise<void> {
    if (!activeSessionId.value) {
      messages.value = []
      clearSelectedCitations()
      return
    }
    messagesLoading.value = true
    try {
      const list = await apiGet<ChatMessage[]>(`/chat/sessions/${activeSessionId.value}/messages`)
      messages.value = list
      if (!streaming.value || force) {
        const selected = list.find((m) => m.id === selectedCitationMessageId.value)
        if (selected) {
          selectedCitations.value = selected.citations || []
          selectedCitationKeywords.value = selected.keywords || []
        } else {
          const lastAssistant = [...list].reverse().find((m) => m.role === 'assistant')
          if (lastAssistant) {
            selectedCitationMessageId.value = lastAssistant.id
            selectedCitations.value = lastAssistant.citations || []
            selectedCitationKeywords.value = lastAssistant.keywords || []
          } else {
            clearSelectedCitations()
          }
          activeCitationIndex.value = null
        }
      }
    } catch (e: any) {
      if (e?.status !== 401) ElMessage.error(e?.message || '加载消息失败')
    } finally {
      messagesLoading.value = false
    }
  }

  async function selectSession(id: string): Promise<void> {
    if (streaming.value) {
      ElMessage.info('正在生成回答，请先停止生成再切换会话')
      return
    }
    activeTab.value = 'chat'
    if (id === activeSessionId.value) return
    activeSessionId.value = id
    clearSelectedCitations()
    await loadMessages()
  }

  async function createSession(kbIds: string[]): Promise<ChatSession | null> {
    if (streaming.value) {
      ElMessage.info('正在生成回答，请先停止生成')
      return null
    }
    if (!kbIds.length) {
      ElMessage.warning('请先创建或选择至少一个知识库')
      return null
    }
    const session = await apiPost<ChatSession>('/chat/sessions', { kbIds })
    sessions.value.unshift(session)
    activeSessionId.value = session.id
    messages.value = []
    clearSelectedCitations()
    activeTab.value = 'chat'
    return session
  }

  async function renameSession(sessionId: string, title: string): Promise<void> {
    const updated = await apiPatch<ChatSession>(`/chat/sessions/${sessionId}`, { title })
    const idx = sessions.value.findIndex((s) => s.id === sessionId)
    if (idx >= 0) sessions.value[idx] = updated
    ElMessage.success('会话已重命名')
  }

  async function updateSessionKbs(sessionId: string, kbIds: string[]): Promise<void> {
    const updated = await apiPatch<ChatSession>(`/chat/sessions/${sessionId}`, { kbIds })
    const idx = sessions.value.findIndex((s) => s.id === updated.id)
    if (idx >= 0) sessions.value[idx] = updated
    ElMessage.success('会话知识库绑定已更新')
  }

  async function deleteSession(sessionId: string): Promise<void> {
    if (streaming.value && sessionId === activeSessionId.value) {
      ElMessage.info('请先停止当前生成')
      return
    }
    await apiDelete(`/chat/sessions/${sessionId}`)
    if (activeSessionId.value === sessionId) {
      activeSessionId.value = null
      messages.value = []
      clearSelectedCitations()
    }
    await loadSessions()
  }

  function selectCitation(message: ChatMessage, citationIndex: number | null): void {
    if (!message || message.role !== 'assistant') return
    selectedCitationMessageId.value = message.id
    selectedCitations.value = message.citations || []
    selectedCitationKeywords.value = message.keywords || []
    activeCitationIndex.value = citationIndex ?? null
    citationsOpen.value = true
    if (citationIndex != null) {
      citationHighlightSeq.value++
    }
  }

  async function cancelCurrentOnServer(): Promise<void> {
    if (activeMessageId) {
      await cancelMessage(activeMessageId).catch(() => {})
      return
    }
    if (!activeSessionId.value) return
    for (let i = 0; i < 8; i++) {
      await sleep(250)
      try {
        const list = await apiGet<ChatMessage[]>(`/chat/sessions/${activeSessionId.value}/messages`)
        const generating = [...list].reverse().find((m) => m.role === 'assistant' && m.status === 'generating')
        if (generating) {
          await cancelMessage(generating.id).catch(() => {})
          return
        }
      } catch {
        return
      }
    }
  }

  async function sendMessage(overrideText?: string): Promise<void> {
    const q = (overrideText ?? question.value).trim()
    if (!q || streaming.value || !activeSessionId.value) return
    question.value = ''
    const now = new Date().toISOString()
    messages.value.push({
      id: `temp-u-${Date.now()}`,
      role: 'user',
      content: q,
      status: 'success',
      citations: [],
      createdAt: now,
    })
    messages.value.push({
      id: `temp-a-${Date.now()}`,
      role: 'assistant',
      content: '',
      status: 'generating',
      citations: [],
      errorMsg: null,
      createdAt: now,
    })
    const assistant = messages.value[messages.value.length - 1]
    activeMessageId = null
    streaming.value = true
    abortController = new AbortController()
    clearSelectedCitations()

    try {
      await streamChat(
        activeSessionId.value,
        q,
        {
          citations: (payload) => {
            activeMessageId = payload.messageId
            assistant.id = payload.messageId
            assistant.citations = payload.citations || []
            assistant.rewrittenQuery = payload.rewrittenQuery
            assistant.keywords = payload.keywords || []
            assistant.effectiveMode = payload.effectiveMode
            selectedCitationMessageId.value = payload.messageId
            selectedCitations.value = assistant.citations
            selectedCitationKeywords.value = assistant.keywords || []
            if (assistant.citations.length) {
              citationsOpen.value = true
            }
          },
          delta: (payload) => {
            assistant.content += payload.delta || ''
          },
          done: (payload) => {
            assistant.status = payload.status || assistant.status
            assistant.promptTokens = payload.promptTokens
            assistant.completionTokens = payload.completionTokens
            assistant.totalTokens = payload.totalTokens
            assistant.firstTokenMs = payload.firstTokenMs
            assistant.totalMs = payload.totalMs
          },
          error: (payload) => {
            assistant.status = 'failed'
            assistant.errorMsg = payload.message || '生成失败'
            ElMessage.error(payload.message || '生成失败')
          },
        },
        abortController.signal,
      )
      if (assistant.status === 'generating') assistant.status = 'success'
    } catch (e: any) {
      if (e?.name === 'AbortError') {
        assistant.status = 'cancelled'
        await cancelCurrentOnServer()
      } else {
        assistant.status = 'failed'
        assistant.errorMsg = e?.message || '请求失败'
        ElMessage.error(e?.message || '请求失败')
      }
    } finally {
      await sleep(250)
      await loadMessages(true)
      // Refresh sessions so auto-generated first-question title updates in sidebar
      await loadSessions(activeSessionId.value)
      streaming.value = false
      abortController = null
      activeMessageId = null
    }
  }

  function stopGeneration(): void {
    if (!streaming.value) return
    abortController?.abort()
  }

  function reset(): void {
    abortController?.abort()
    abortController = null
    activeMessageId = null
    streaming.value = false
    sessions.value = []
    activeSessionId.value = null
    messages.value = []
    question.value = ''
    clearSelectedCitations()
  }

  return {
    activeTab,
    sessions,
    activeSessionId,
    activeSession,
    messages,
    messagesLoading,
    question,
    streaming,
    canSend,
    citationsOpen,
    selectedCitations,
    selectedCitationKeywords,
    selectedCitationMessageId,
    activeCitationIndex,
    citationHighlightSeq,
    loadSessions,
    loadMessages,
    selectSession,
    createSession,
    renameSession,
    updateSessionKbs,
    deleteSession,
    selectCitation,
    sendMessage,
    stopGeneration,
    reset,
  }
})

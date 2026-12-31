<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  apiDelete,
  apiGet,
  apiPatch,
  apiPost,
  apiPut,
  apiRequest,
  cancelMessage,
  streamChat,
} from '../api'
import KbSidebar from './KbSidebar.vue'
import ChatPane from './ChatPane.vue'
import CitationsPanel from './CitationsPanel.vue'
import CreateKbDialog from './CreateKbDialog.vue'
import SessionKbDialog from './SessionKbDialog.vue'
import DocChunksDialog from './DocChunksDialog.vue'
import { buildExportFilename, downloadMarkdown, formatConversationMarkdown } from '../utils/export'

const props = defineProps({ user: { type: Object, required: true } })
const emit = defineEmits(['logout'])

const kbs = ref([])
const selectedKbId = ref('')
const checkedKbIds = ref([])
const docs = ref([])
const sessions = ref([])
const activeSessionId = ref(null)
const messages = ref([])
const selectedCitations = ref([])
const selectedCitationKeywords = ref([])
const selectedCitationMessageId = ref(null)
const activeCitationIndex = ref(null)
const citationHighlightSeq = ref(0)
const question = ref('')
const streaming = ref(false)
const uploading = ref(false)
const uploadProgress = ref('')
const docsLoading = ref(false)
const messagesLoading = ref(false)
const kbDialogVisible = ref(false)
const editingKb = ref(null)
const savingKb = ref(false)
const sessionKbDialogVisible = ref(false)
const savingSessionKbs = ref(false)
const chunksDialogVisible = ref(false)
const inspectingDoc = ref(null)
const chatPaneRef = ref(null)

let abortController = null
let activeMessageId = null
let pollTimer = null
let kbInitDone = false
let docsRequestSeq = 0

const kbMap = computed(() => Object.fromEntries(kbs.value.map((k) => [k.id, k])))
const activeSession = computed(
  () => sessions.value.find((s) => s.id === activeSessionId.value) || null,
)
const canSend = computed(
  () => !!question.value.trim() && !!activeSessionId.value && !streaming.value,
)
const sessionKbNames = computed(() =>
  (activeSession.value?.kbIds || []).map((id) => kbMap.value[id]?.name || '已删除知识库'),
)

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

async function scrollToBottom() {
  await chatPaneRef.value?.scrollToBottom()
}

async function loadKbs() {
  const list = await apiGet('/kbs')
  kbs.value = list
  checkedKbIds.value = checkedKbIds.value.filter((id) => list.some((k) => k.id === id))
  if (selectedKbId.value && !list.some((k) => k.id === selectedKbId.value)) {
    selectedKbId.value = ''
  }
  if (!selectedKbId.value && list.length) selectedKbId.value = list[0].id
  if (!kbInitDone) {
    if (!checkedKbIds.value.length && list.length) {
      checkedKbIds.value = [selectedKbId.value || list[0].id]
    }
    kbInitDone = true
  }
}

async function loadDocs() {
  const kbId = selectedKbId.value
  if (!kbId) {
    docs.value = []
    return
  }
  const seq = ++docsRequestSeq
  docsLoading.value = true
  try {
    const list = await apiGet(`/kbs/${kbId}/documents`)
    if (seq === docsRequestSeq && kbId === selectedKbId.value) docs.value = list
  } catch (e) {
    if (e.status !== 401) ElMessage.error(e.message || '加载文档失败')
  } finally {
    if (seq === docsRequestSeq) docsLoading.value = false
  }
}

async function loadSessions(preferId = null) {
  try {
    const list = await apiGet('/chat/sessions')
    sessions.value = list
    const wanted = preferId || activeSessionId.value
    if (wanted && list.some((s) => s.id === wanted)) {
      activeSessionId.value = wanted
    } else if (activeSessionId.value && !list.some((s) => s.id === activeSessionId.value)) {
      activeSessionId.value = list[0]?.id || null
      selectedCitationMessageId.value = null
      activeCitationIndex.value = null
      await loadMessages()
    } else if (!activeSessionId.value && list.length) {
      activeSessionId.value = list[0].id
      await loadMessages()
    } else if (!list.length) {
      activeSessionId.value = null
      messages.value = []
      selectedCitations.value = []
      selectedCitationKeywords.value = []
      activeCitationIndex.value = null
    }
  } catch (e) {
    if (e.status !== 401) ElMessage.error(e.message || '加载会话失败')
  }
}

async function loadMessages(force = false) {
  if (!activeSessionId.value) {
    messages.value = []
    selectedCitations.value = []
    activeCitationIndex.value = null
    return
  }
  messagesLoading.value = true
  try {
    const list = await apiGet(`/chat/sessions/${activeSessionId.value}/messages`)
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
          selectedCitationMessageId.value = null
          selectedCitations.value = []
          selectedCitationKeywords.value = []
        }
        activeCitationIndex.value = null
      }
      await scrollToBottom()
    }
  } catch (e) {
    if (e.status !== 401) ElMessage.error(e.message || '加载消息失败')
  } finally {
    messagesLoading.value = false
  }
}

async function selectSession(id) {
  if (streaming.value) {
    ElMessage.info('正在生成回答，请先停止生成再切换会话')
    return
  }
  if (id === activeSessionId.value) return
  activeSessionId.value = id
  selectedCitationMessageId.value = null
  selectedCitations.value = []
  selectedCitationKeywords.value = []
  activeCitationIndex.value = null
  await loadMessages()
}

async function createSession() {
  if (streaming.value) {
    ElMessage.info('正在生成回答，请先停止生成')
    return
  }
  let ids = checkedKbIds.value.slice()
  if (!ids.length && selectedKbId.value) ids = [selectedKbId.value]
  if (!ids.length) {
    ElMessage.warning('请先勾选至少一个知识库')
    return
  }
  try {
    const session = await apiPost('/chat/sessions', { kbIds: ids })
    sessions.value.unshift(session)
    activeSessionId.value = session.id
    messages.value = []
    selectedCitations.value = []
    selectedCitationMessageId.value = null
    activeCitationIndex.value = null
  } catch (e) {
    ElMessage.error(e.message || '创建会话失败')
  }
}

async function deleteSession(session) {
  if (streaming.value && session.id === activeSessionId.value) {
    ElMessage.info('请先停止当前生成')
    return
  }
  try {
    await ElMessageBox.confirm(`删除会话「${session.title}」？`, '删除会话', { type: 'warning' })
  } catch {
    return
  }
  try {
    await apiDelete(`/chat/sessions/${session.id}`)
    if (activeSessionId.value === session.id) {
      activeSessionId.value = null
      messages.value = []
      selectedCitations.value = []
      selectedCitationMessageId.value = null
      activeCitationIndex.value = null
    }
    await loadSessions()
  } catch (e) {
    ElMessage.error(e.message || '删除会话失败')
  }
}

async function renameSession(session) {
  let title
  try {
    const res = await ElMessageBox.prompt('请输入新的会话标题', '重命名会话', {
      inputValue: session.title || '',
      inputPlaceholder: '不超过 200 个字符',
      confirmButtonText: '保存',
      cancelButtonText: '取消',
      inputValidator: (val) => {
        if (!val || !val.trim()) return '标题不能为空'
        if (val.trim().length > 200) return '标题不能超过 200 个字符'
        return true
      },
    })
    title = res.value.trim()
  } catch {
    return
  }
  if (title === session.title) return
  try {
    const updated = await apiPatch(`/chat/sessions/${session.id}`, { title })
    const idx = sessions.value.findIndex((s) => s.id === session.id)
    if (idx >= 0) sessions.value[idx] = updated
    ElMessage.success('会话已重命名')
  } catch (e) {
    ElMessage.error(e.message || '重命名失败')
  }
}

function openCreateKb() {
  editingKb.value = null
  kbDialogVisible.value = true
}

function openEditKb(kb) {
  editingKb.value = kb
  kbDialogVisible.value = true
}

async function saveKb(payload) {
  savingKb.value = true
  try {
    if (payload.id) {
      await apiPut(`/kbs/${payload.id}`, {
        name: payload.name,
        description: payload.description,
      })
      kbDialogVisible.value = false
      editingKb.value = null
      await loadKbs()
      ElMessage.success('知识库已更新')
    } else {
      const kb = await apiPost('/kbs', {
        name: payload.name,
        description: payload.description,
      })
      kbDialogVisible.value = false
      await loadKbs()
      selectedKbId.value = kb.id
      if (!checkedKbIds.value.includes(kb.id)) checkedKbIds.value.push(kb.id)
      await loadDocs()
      ElMessage.success('知识库已创建')
    }
  } catch (e) {
    ElMessage.error(e.message || (payload.id ? '更新知识库失败' : '创建知识库失败'))
  } finally {
    savingKb.value = false
  }
}

async function deleteKb(kb) {
  try {
    await ElMessageBox.confirm(
      `删除知识库「${kb.name}」及其全部文档、切片和向量？历史消息中的引用快照会保留。`,
      '删除知识库',
      { type: 'warning' },
    )
  } catch {
    return
  }
  try {
    await apiDelete(`/kbs/${kb.id}`)
    checkedKbIds.value = checkedKbIds.value.filter((id) => id !== kb.id)
    if (selectedKbId.value === kb.id) selectedKbId.value = ''
    await loadKbs()
    await loadSessions()
    ElMessage.success('知识库已删除')
  } catch (e) {
    ElMessage.error(e.message || '删除知识库失败')
  }
}

function selectKbForDocs(kb) {
  selectedKbId.value = kb.id
}

async function uploadFiles(files) {
  if (!selectedKbId.value) {
    ElMessage.warning('请先选择知识库')
    return
  }
  const list = Array.from(files || [])
  if (!list.length) return
  uploading.value = true
  let okCount = 0
  let infoCount = 0
  const errors = []
  try {
    for (let i = 0; i < list.length; i++) {
      const file = list[i]
      uploadProgress.value = list.length > 1 ? `${i + 1}/${list.length}` : '上传中…'
      try {
        const form = new FormData()
        form.append('file', file)
        const result = await apiRequest(`/kbs/${selectedKbId.value}/documents`, { method: 'POST', form })
        if (list.length === 1) {
          if (result.action === 'failed_requires_retry') {
            ElMessage.warning(result.message || '内容已存在但解析失败，请在文档列表中重试')
          } else if (result.action === 'in_progress') {
            ElMessage.info(result.message || '内容已存在，任务正在进行中')
          } else {
            ElMessage.success(result.message || '上传成功')
          }
        } else if (result.action === 'failed_requires_retry' || result.action === 'in_progress') {
          infoCount++
        } else {
          okCount++
        }
      } catch (e) {
        errors.push(`${file.name}: ${e.message || '上传失败'}`)
      }
    }
    if (list.length > 1) {
      if (errors.length === 0) {
        const extra = infoCount ? `，${infoCount} 个已存在` : ''
        ElMessage.success(`批量上传完成：${okCount} 个已入队${extra}`)
      } else {
        ElMessage.warning(
          `批量上传完成：${okCount} 成功，${errors.length} 失败（${errors[0]}）`,
        )
      }
    } else if (errors.length) {
      ElMessage.error(errors[0])
    }
    await loadDocs()
  } finally {
    uploading.value = false
    uploadProgress.value = ''
  }
}

async function retryDoc({ doc, reparse }) {
  try {
    const result = await apiPost(`/documents/${doc.id}/${reparse ? 'reparse' : 'retry'}`)
    ElMessage.success(result.message || (reparse ? '已重新加入解析队列' : '已重新入队'))
    await loadDocs()
  } catch (e) {
    ElMessage.error(e.message || '操作失败')
  }
}

async function deleteDoc(doc) {
  try {
    await ElMessageBox.confirm(`删除文档「${doc.fileName}」及其切片和向量？`, '删除文档', { type: 'warning' })
  } catch {
    return
  }
  try {
    await apiDelete(`/documents/${doc.id}`)
    ElMessage.success('文档已删除')
    await loadDocs()
  } catch (e) {
    ElMessage.error(e.message || '删除文档失败')
  }
}

function openSessionKbDialog() {
  if (!activeSession.value || streaming.value) return
  sessionKbDialogVisible.value = true
}

function openDocChunks(doc) {
  inspectingDoc.value = doc
  chunksDialogVisible.value = true
}

function exportConversation() {
  if (!activeSession.value || !messages.value.length) return
  const markdown = formatConversationMarkdown({
    session: activeSession.value,
    kbNames: sessionKbNames.value,
    messages: messages.value,
    exportedAt: new Date(),
  })
  const filename = buildExportFilename(activeSession.value.title)
  downloadMarkdown(filename, markdown)
  ElMessage.success(`已导出 ${filename}`)
}

async function saveSessionKbs(kbIds) {
  if (!activeSession.value) return
  savingSessionKbs.value = true
  try {
    const updated = await apiPatch(`/chat/sessions/${activeSession.value.id}`, { kbIds })
    const idx = sessions.value.findIndex((s) => s.id === updated.id)
    if (idx >= 0) sessions.value[idx] = updated
    sessionKbDialogVisible.value = false
    ElMessage.success('会话知识库绑定已更新')
  } catch (e) {
    ElMessage.error(e.message || '更新会话知识库失败')
  } finally {
    savingSessionKbs.value = false
  }
}

function handleSelectCitation({ message, citationIndex }) {
  if (!message || message.role !== 'assistant') return
  selectedCitationMessageId.value = message.id
  selectedCitations.value = message.citations || []
  selectedCitationKeywords.value = message.keywords || []
  activeCitationIndex.value = citationIndex ?? null
  if (citationIndex != null) {
    citationHighlightSeq.value++
  }
}

async function cancelCurrentOnServer() {
  if (activeMessageId) {
    await cancelMessage(activeMessageId).catch(() => {})
    return
  }
  for (let i = 0; i < 8; i++) {
    await sleep(250)
    try {
      const list = await apiGet(`/chat/sessions/${activeSessionId.value}/messages`)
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

async function sendMessage() {
  const q = question.value.trim()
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
  selectedCitations.value = []
  selectedCitationKeywords.value = []
  selectedCitationMessageId.value = null
  activeCitationIndex.value = null
  await scrollToBottom()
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
        },
        delta: (payload) => {
          assistant.content += payload.delta || ''
          scrollToBottom()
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
  } catch (e) {
    if (e.name === 'AbortError') {
      assistant.status = 'cancelled'
      await cancelCurrentOnServer()
    } else {
      assistant.status = 'failed'
      assistant.errorMsg = e.message || '请求失败'
      ElMessage.error(e.message || '请求失败')
    }
  } finally {
    await sleep(250)
    await loadMessages(true)
    streaming.value = false
    abortController = null
    activeMessageId = null
  }
}

function stopGeneration() {
  if (!streaming.value) return
  abortController?.abort()
}

function startDocPolling() {
  pollTimer = window.setInterval(() => {
    if (!selectedKbId.value || docsLoading.value) return
    if (docs.value.some((d) => d.parseStatus === 0 || d.parseStatus === 1)) {
      loadDocs()
    }
  }, 2000)
}

watch(
  () => selectedKbId.value,
  () => {
    docs.value = []
    loadDocs()
  },
)

onMounted(async () => {
  try {
    await loadKbs()
  } catch (e) {
    if (e.status !== 401) ElMessage.error(e.message || '加载知识库失败')
  }
  await loadSessions()
  startDocPolling()
})

onBeforeUnmount(() => {
  if (pollTimer) window.clearInterval(pollTimer)
  abortController?.abort()
})
</script>

<template>
  <div class="app-shell">
    <KbSidebar
      :user="props.user"
      :kbs="kbs"
      :selected-kb-id="selectedKbId"
      v-model:checked-kb-ids="checkedKbIds"
      :docs="docs"
      :uploading="uploading"
      :upload-progress="uploadProgress"
      :sessions="sessions"
      :active-session-id="activeSessionId"
      :streaming="streaming"
      @open-create-kb="openCreateKb"
      @edit-kb="openEditKb"
      @select-kb="selectKbForDocs"
      @delete-kb="deleteKb"
      @upload-files="uploadFiles"
      @inspect-doc="openDocChunks"
      @retry-doc="retryDoc"
      @delete-doc="deleteDoc"
      @create-session="createSession"
      @select-session="selectSession"
      @rename-session="renameSession"
      @delete-session="deleteSession"
      @logout="emit('logout')"
    />

    <ChatPane
      ref="chatPaneRef"
      :active-session="activeSession"
      :session-kb-names="sessionKbNames"
      :messages="messages"
      v-model:question="question"
      :streaming="streaming"
      :can-send="canSend"
      :selected-citation-message-id="selectedCitationMessageId"
      :active-citation-index="activeCitationIndex"
      @send="sendMessage"
      @stop="stopGeneration"
      @select-citation="handleSelectCitation"
      @edit-session-kbs="openSessionKbDialog"
      @export-markdown="exportConversation"
    />

    <CitationsPanel
      :citations="selectedCitations"
      :keywords="selectedCitationKeywords"
      :active-citation-index="activeCitationIndex"
      :highlight-seq="citationHighlightSeq"
      @select-index="activeCitationIndex = $event"
    />
  </div>

  <CreateKbDialog
    v-model="kbDialogVisible"
    :loading="savingKb"
    :initial-kb="editingKb"
    @submit="saveKb"
  />

  <SessionKbDialog
    v-model="sessionKbDialogVisible"
    :loading="savingSessionKbs"
    :kbs="kbs"
    :selected-ids="activeSession?.kbIds || []"
    @submit="saveSessionKbs"
  />

  <DocChunksDialog v-model="chunksDialogVisible" :doc="inspectingDoc" />
</template>

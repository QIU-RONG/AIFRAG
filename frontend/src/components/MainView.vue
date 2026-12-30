<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  apiDelete,
  apiGet,
  apiPost,
  apiRequest,
  cancelMessage,
  streamChat,
} from '../api'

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
const selectedCitationMessageId = ref(null)
const question = ref('')
const streaming = ref(false)
const uploading = ref(false)
const docsLoading = ref(false)
const messagesLoading = ref(false)
const kbDialogVisible = ref(false)
const newKb = reactive({ name: '', description: '' })
const creatingKb = ref(false)
const fileInput = ref(null)
const messagesEl = ref(null)

let abortController = null
let activeMessageId = null
let activeTempAssistant = null
let pollTimer = null
let kbInitDone = false
let docsRequestSeq = 0

const selectedKb = computed(() => kbs.value.find((k) => k.id === selectedKbId.value) || null)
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

function fmtDate(value) {
  if (!value) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  return date.toLocaleString('zh-CN', { hour12: false, month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit' })
}

function docStatus(status) {
  switch (status) {
    case 0:
      return { text: '待解析', type: 'info' }
    case 1:
      return { text: '解析中', type: 'warning' }
    case 2:
      return { text: '已完成', type: 'success' }
    case 3:
      return { text: '失败', type: 'danger' }
    default:
      return { text: '未知', type: 'info' }
  }
}

function messageStatus(status) {
  switch (status) {
    case 'generating':
      return '生成中'
    case 'cancelled':
      return '已停止'
    case 'failed':
      return '失败'
    default:
      return ''
  }
}

async function scrollToBottom() {
  await nextTick()
  const el = messagesEl.value
  if (el) el.scrollTop = el.scrollHeight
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
      await loadMessages()
    } else if (!activeSessionId.value && list.length) {
      activeSessionId.value = list[0].id
      await loadMessages()
    } else if (!list.length) {
      activeSessionId.value = null
      messages.value = []
      selectedCitations.value = []
    }
  } catch (e) {
    if (e.status !== 401) ElMessage.error(e.message || '加载会话失败')
  }
}

async function loadMessages(force = false) {
  if (!activeSessionId.value) {
    messages.value = []
    selectedCitations.value = []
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
      } else {
        const lastAssistant = [...list].reverse().find((m) => m.role === 'assistant')
        if (lastAssistant) {
          selectedCitationMessageId.value = lastAssistant.id
          selectedCitations.value = lastAssistant.citations || []
        } else {
          selectedCitationMessageId.value = null
          selectedCitations.value = []
        }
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
    }
    await loadSessions()
  } catch (e) {
    ElMessage.error(e.message || '删除会话失败')
  }
}

async function createKb() {
  if (!newKb.name.trim()) {
    ElMessage.warning('请输入知识库名称')
    return
  }
  creatingKb.value = true
  try {
    const kb = await apiPost('/kbs', {
      name: newKb.name.trim(),
      description: newKb.description.trim() || undefined,
    })
    kbDialogVisible.value = false
    newKb.name = ''
    newKb.description = ''
    await loadKbs()
    selectedKbId.value = kb.id
    if (!checkedKbIds.value.includes(kb.id)) checkedKbIds.value.push(kb.id)
    await loadDocs()
    ElMessage.success('知识库已创建')
  } catch (e) {
    ElMessage.error(e.message || '创建知识库失败')
  } finally {
    creatingKb.value = false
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

function triggerUpload() {
  if (!selectedKbId.value) {
    ElMessage.warning('请先选择知识库')
    return
  }
  fileInput.value?.click()
}

async function onFileChange(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file) return
  if (!selectedKbId.value) {
    ElMessage.warning('请先选择知识库')
    return
  }
  uploading.value = true
  try {
    const form = new FormData()
    form.append('file', file)
    const result = await apiRequest(`/kbs/${selectedKbId.value}/documents`, { method: 'POST', form })
    if (result.action === 'failed_requires_retry') {
      ElMessage.warning(result.message || '内容已存在但解析失败，请在文档列表中重试')
    } else if (result.action === 'in_progress') {
      ElMessage.info(result.message || '内容已存在，任务正在进行中')
    } else {
      ElMessage.success(result.message || '上传成功')
    }
    await loadDocs()
  } catch (e) {
    ElMessage.error(e.message || '上传失败')
  } finally {
    uploading.value = false
  }
}

async function retryDoc(doc, reparse = false) {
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

function selectCitations(message) {
  if (message.role !== 'assistant') return
  selectedCitationMessageId.value = message.id
  selectedCitations.value = message.citations || []
}

function onKeydown(event) {
  if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
    event.preventDefault()
    if (canSend.value) sendMessage()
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
  activeTempAssistant = assistant
  activeMessageId = null
  streaming.value = true
  abortController = new AbortController()
  selectedCitations.value = []
  selectedCitationMessageId.value = null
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
    activeTempAssistant = null
  }
}

async function stopGeneration() {
  if (!streaming.value) return
  abortController?.abort()
}

function onMountedPoll() {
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
  onMountedPoll()
})

onBeforeUnmount(() => {
  if (pollTimer) window.clearInterval(pollTimer)
  abortController?.abort()
})
</script>

<template>
  <div class="app-shell">
    <!-- Left: knowledge bases, documents, sessions -->
    <aside class="panel sidebar">
      <div class="app-brand">
        <div class="brand-mark">KB</div>
        <div>
          <div class="app-brand-title">个人知识库 RAG</div>
          <div class="app-brand-sub">Spring AI · pgvector · SSE</div>
        </div>
      </div>

      <div class="sidebar-body">
        <div class="side-section">
          <div class="side-section-head">
            <span>知识库</span>
            <button class="mini-btn" @click="kbDialogVisible = true">+ 新建</button>
          </div>
          <div v-if="!kbs.length" class="empty-block">
            还没有知识库<br />创建一个并上传 Markdown / TXT / PDF / DOCX 笔记
          </div>
          <div
            v-for="kb in kbs"
            :key="kb.id"
            class="kb-item"
            :class="{ active: selectedKbId === kb.id }"
          >
            <input
              v-model="checkedKbIds"
              type="checkbox"
              class="kb-check"
              :value="kb.id"
              title="勾选后可加入新会话"
            />
            <div class="kb-main" @click="selectKbForDocs(kb)">
              <div class="kb-name">{{ kb.name }}</div>
              <div class="kb-meta">{{ kb.embeddingModel }} · {{ kb.embeddingDim }}d</div>
            </div>
            <button class="icon-btn" title="删除知识库" @click.stop="deleteKb(kb)">✕</button>
          </div>

          <template v-if="selectedKb">
            <div class="docs-head">
              <span>文档 · {{ selectedKb.name }}</span>
              <button class="mini-btn primary" :disabled="uploading" @click="triggerUpload">
                {{ uploading ? '上传中…' : '+ 上传' }}
              </button>
              <input
                ref="fileInput"
                type="file"
                accept=".md,.markdown,.txt,.pdf,.docx,text/markdown,text/plain,application/pdf,application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                hidden
                @change="onFileChange"
              />
            </div>
            <div v-if="!docs.length" class="hint">支持 Markdown / TXT / PDF / DOCX，最大 10MB；上传后自动异步解析。</div>
            <div v-for="doc in docs" :key="doc.id" class="doc-item">
              <div class="doc-top">
                <span class="doc-name" :title="doc.fileName">{{ doc.fileName }}</span>
                <el-tag :type="docStatus(doc.parseStatus).type" size="small" effect="light">
                  {{ docStatus(doc.parseStatus).text }}
                </el-tag>
              </div>
              <div class="doc-meta">
                {{ (doc.fileSize / 1024).toFixed(1) }} KB · {{ doc.chunkCount }} chunks · 重试 {{ doc.retryCount }} 次
              </div>
              <div v-if="doc.errorMsg" class="doc-error" :title="doc.errorMsg">{{ doc.errorMsg }}</div>
              <div class="doc-actions">
                <button
                  v-if="doc.parseStatus === 3 || doc.parseStatus === 0"
                  class="mini-btn"
                  :disabled="doc.parseStatus === 1"
                  @click="retryDoc(doc, false)"
                >
                  {{ doc.parseStatus === 3 ? '重试' : '入队' }}
                </button>
                <button
                  v-if="doc.parseStatus === 2 || doc.parseStatus === 3"
                  class="mini-btn"
                  @click="retryDoc(doc, true)"
                >
                  重新解析
                </button>
                <button class="mini-btn" @click="deleteDoc(doc)">删除</button>
              </div>
            </div>
          </template>
        </div>

        <div class="side-section">
          <div class="side-section-head">
            <span>对话</span>
            <button class="mini-btn primary" :disabled="streaming" @click="createSession">+ 新对话</button>
          </div>
          <div class="hint" style="padding-top: 2px">勾选上方知识库后新建对话；每次提问都会校验会话归属。</div>
          <div v-if="!sessions.length" class="empty-block">暂无对话</div>
          <div
            v-for="session in sessions"
            :key="session.id"
            class="session-item"
            :class="{ active: activeSessionId === session.id }"
            @click="selectSession(session.id)"
          >
            <div class="session-main">
              <div class="session-title">{{ session.title }}</div>
              <div class="session-meta">{{ fmtDate(session.updatedAt) }} · {{ (session.kbIds || []).length }} 个知识库</div>
            </div>
            <button class="icon-btn" title="删除会话" @click.stop="deleteSession(session)">✕</button>
          </div>
        </div>
      </div>

      <div class="sidebar-footer">
        <div class="user-avatar">{{ (props.user.displayName || props.user.username || 'U').slice(0, 1).toUpperCase() }}</div>
        <div class="user-name">{{ props.user.displayName || props.user.username }}</div>
        <button class="mini-btn" @click="emit('logout')">退出</button>
      </div>
    </aside>

    <!-- Middle: chat -->
    <main class="panel chat-pane">
      <div class="chat-header">
        <div style="min-width: 0">
          <div class="chat-title">{{ activeSession?.title || '未选择会话' }}</div>
          <div class="chat-subtitle">
            <template v-if="sessionKbNames.length">
              <span v-for="name in sessionKbNames" :key="name" class="kb-pill">{{ name }}</span>
            </template>
            <span v-else>未绑定知识库</span>
            <span>· 引用编号对应回答中的 [n]</span>
          </div>
        </div>
        <div class="mode-badge">POST SSE · 引用溯源</div>
      </div>

      <div ref="messagesEl" class="messages">
        <div v-if="!messages.length" class="chat-empty">
          <strong>基于你的笔记回答问题</strong>
          先在左侧创建知识库并上传 Markdown / TXT / PDF / DOCX 文档，勾选知识库后点击「新对话」提问。<br />
          回答会先推送引用卡片，再逐字流式输出；点击引用可查看命中的子切片与父切片定位。
        </div>
        <template v-for="(msg, index) in messages" :key="msg.id || index">
          <div class="msg" :class="msg.role">
            <div class="msg-head">
              <span>{{ msg.role === 'user' ? '你' : '知识库助手' }}</span>
              <el-tag
                v-if="msg.role === 'assistant' && messageStatus(msg.status)"
                size="small"
                :type="msg.status === 'failed' ? 'danger' : msg.status === 'cancelled' ? 'info' : 'warning'"
                effect="plain"
              >
                {{ messageStatus(msg.status) }}
              </el-tag>
              <span v-if="msg.role === 'user'">{{ fmtDate(msg.createdAt) }}</span>
            </div>
            <div class="msg-bubble">
              <span
                class="msg-content"
                :class="{ 'typing-cursor': msg.role === 'assistant' && msg.status === 'generating' }"
              >{{ msg.content || (msg.role === 'assistant' && msg.status === 'generating' ? '正在检索资料…' : '') }}</span>
              <div v-if="msg.errorMsg" class="msg-error">{{ msg.errorMsg }}</div>
            </div>
            <div v-if="msg.role === 'assistant' && (msg.citations || []).length" class="msg-meta">
              <button
                v-for="c in msg.citations"
                :key="c.index"
                class="cite-chip"
                :title="c.docName"
                @click="selectCitations(msg)"
              >
                [{{ c.index }}] {{ c.docName }}
              </button>
              <button v-if="msg.role === 'assistant'" class="cite-chip" @click="selectCitations(msg)">查看引用</button>
            </div>
            <div
              v-if="msg.role === 'assistant' && msg.status === 'success' && msg.totalMs"
              class="msg-meta"
            >
              <span>首包 {{ msg.firstTokenMs ?? '-' }} ms</span>
              <span>总耗时 {{ msg.totalMs }} ms</span>
              <span v-if="msg.totalTokens">tokens {{ msg.totalTokens }}</span>
              <span v-if="msg.effectiveMode">模式 {{ msg.effectiveMode }}</span>
            </div>
          </div>
        </template>
      </div>

      <div class="composer">
        <el-input
          v-model="question"
          type="textarea"
          :rows="3"
          resize="none"
          :disabled="!activeSessionId"
          :placeholder="activeSessionId ? '输入问题，Enter 发送，Shift+Enter 换行' : '请先在左侧勾选知识库并新建对话'"
          @keydown="onKeydown"
        />
        <div class="composer-bar">
          <span class="composer-hint">
            {{ activeSession ? `已绑定 ${sessionKbNames.length} 个知识库` : '还没有活动会话' }}
          </span>
          <div class="composer-actions">
            <el-button v-if="streaming" type="danger" plain @click="stopGeneration">停止生成</el-button>
            <el-button v-else type="primary" :disabled="!canSend" @click="sendMessage">发送</el-button>
          </div>
        </div>
      </div>
    </main>

    <!-- Right: citations -->
    <aside class="panel citations-panel">
      <div class="citations-head">
        <div class="citations-title">引用来源</div>
        <div class="citations-sub">
          命中子切片摘录 + 父切片定位；检索完成后首包推送，可展开核对原文事实。
        </div>
      </div>
      <div class="citations-body">
        <div v-if="!selectedCitations.length" class="empty-block">
          暂无引用<br />提问后会显示命中的知识片段；无关问题将按评测阈值拒答。
        </div>
        <div v-for="c in selectedCitations" :key="c.index" class="citation-card">
          <div class="citation-top">
            <div class="citation-index">{{ c.index }}</div>
            <div class="citation-doc">
              <div class="citation-name">{{ c.docName }}</div>
              <div class="citation-path">
                {{ (c.headingPath || []).join(' / ') || '无标题路径' }}
              </div>
            </div>
          </div>
          <div class="citation-excerpt">{{ c.excerpt }}</div>
          <div class="citation-foot">
            <span v-if="c.sourceDeleted" class="score-tag tag-deleted">原文档已删除</span>
            <span v-if="c.parentTokenCount" class="score-tag">父切片 {{ c.parentTokenCount }} tokens</span>
            <span v-if="c.rerankScore != null" class="score-tag">rerank {{ c.rerankScore.toFixed(3) }}</span>
            <span v-else-if="c.rrfScore != null" class="score-tag">rrf {{ c.rrfScore.toFixed(4) }}</span>
            <span v-if="c.vecScore != null" class="score-tag">vec {{ c.vecScore.toFixed(3) }}</span>
            <span v-if="c.kwScore" class="score-tag">kw {{ c.kwScore.toFixed(3) }}</span>
          </div>
        </div>
      </div>
    </aside>
  </div>

  <el-dialog v-model="kbDialogVisible" title="新建知识库" width="440px" append-to-body>
    <el-form label-position="top">
      <el-form-item label="名称">
        <el-input v-model="newKb.name" maxlength="120" placeholder="例如：Java 笔记" @keyup.enter="createKb" />
      </el-form-item>
      <el-form-item label="描述（可选）">
        <el-input v-model="newKb.description" type="textarea" :rows="3" maxlength="500" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="kbDialogVisible = false">取消</el-button>
      <el-button type="primary" :loading="creatingKb" @click="createKb">创建</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useAuthStore } from '../stores/auth'
import { useChatStore } from '../stores/chat'
import { useKbStore } from '../stores/kb'
import { useThemeStore } from '../stores/theme'
import { buildExportFilename, downloadMarkdown, formatConversationMarkdown } from '../utils/export'
import type { ChatSession, KbDocument, KbSpace } from '../types/api'
import AppSidebar from './AppSidebar.vue'
import ChatWorkspace from './ChatWorkspace.vue'
import KnowledgeWorkspace from './KnowledgeWorkspace.vue'
import CitationsDrawer from './CitationsDrawer.vue'
import CreateKbDialog from './CreateKbDialog.vue'
import SessionKbDialog from './SessionKbDialog.vue'
import DocChunksDialog from './DocChunksDialog.vue'

const emit = defineEmits<{
  (e: 'logout'): void
}>()

const authStore = useAuthStore()
const kbStore = useKbStore()
const chatStore = useChatStore()
const themeStore = useThemeStore()

const kbDialogVisible = ref(false)
const editingKb = ref<KbSpace | null>(null)
const savingKb = ref(false)

const sessionKbDialogVisible = ref(false)
const savingSessionKbs = ref(false)

const chunksDialogVisible = ref(false)
const inspectingDoc = ref<KbDocument | null>(null)

const sessionKbNames = computed(() =>
  (chatStore.activeSession?.kbIds || []).map((id) => kbStore.kbMap[id]?.name || '已删除知识库'),
)

const showCitationsDrawer = computed(
  () => chatStore.activeTab === 'chat' && chatStore.citationsOpen,
)

function openCreateKb() {
  editingKb.value = null
  kbDialogVisible.value = true
}

function openEditKb(kb: KbSpace) {
  editingKb.value = kb
  kbDialogVisible.value = true
}

async function handleSaveKb(payload: { id: string | null; name: string; description?: string }) {
  savingKb.value = true
  try {
    await kbStore.saveKb(payload)
    kbDialogVisible.value = false
    editingKb.value = null
  } catch (e: any) {
    ElMessage.error(e?.message || (payload.id ? '更新知识库失败' : '创建知识库失败'))
  } finally {
    savingKb.value = false
  }
}

async function handleDeleteKb(kb: KbSpace) {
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
    await kbStore.deleteKb(kb.id)
    await chatStore.loadSessions()
  } catch (e: any) {
    ElMessage.error(e?.message || '删除知识库失败')
  }
}

async function handleCreateSession(kbIdsOverride?: string[]) {
  const ids =
    kbIdsOverride && kbIdsOverride.length
      ? kbIdsOverride
      : kbStore.checkedKbIds.length
        ? kbStore.checkedKbIds.slice()
        : kbStore.selectedKbId
          ? [kbStore.selectedKbId]
          : kbStore.kbs[0]
            ? [kbStore.kbs[0].id]
            : []
  if (!ids.length) {
    ElMessage.warning('请先创建一个知识库')
    chatStore.activeTab = 'knowledge'
    return
  }
  try {
    await chatStore.createSession(ids)
  } catch (e: any) {
    ElMessage.error(e?.message || '创建会话失败')
  }
}

async function handleRenameSession(session: ChatSession) {
  let title: string
  try {
    const res = await ElMessageBox.prompt('请输入新的会话标题', '重命名会话', {
      inputValue: session.title || '',
      inputPlaceholder: '不超过 200 个字符',
      confirmButtonText: '保存',
      cancelButtonText: '取消',
      inputValidator: (val: string) => {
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
    await chatStore.renameSession(session.id, title)
  } catch (e: any) {
    ElMessage.error(e?.message || '重命名失败')
  }
}

async function handleDeleteSession(session: ChatSession) {
  if (chatStore.streaming && session.id === chatStore.activeSessionId) {
    ElMessage.info('请先停止当前生成')
    return
  }
  try {
    await ElMessageBox.confirm(`删除会话「${session.title}」？`, '删除会话', { type: 'warning' })
  } catch {
    return
  }
  try {
    await chatStore.deleteSession(session.id)
  } catch (e: any) {
    ElMessage.error(e?.message || '删除会话失败')
  }
}

function openSessionKbDialog() {
  if (!chatStore.activeSession || chatStore.streaming) return
  sessionKbDialogVisible.value = true
}

async function handleSaveSessionKbs(kbIds: string[]) {
  if (!chatStore.activeSession) return
  savingSessionKbs.value = true
  try {
    await chatStore.updateSessionKbs(chatStore.activeSession.id, kbIds)
    sessionKbDialogVisible.value = false
  } catch (e: any) {
    ElMessage.error(e?.message || '更新会话知识库失败')
  } finally {
    savingSessionKbs.value = false
  }
}

async function handleRetryDoc({ doc, reparse }: { doc: KbDocument; reparse: boolean }) {
  try {
    await kbStore.retryDoc(doc, reparse)
  } catch (e: any) {
    ElMessage.error(e?.message || '操作失败')
  }
}

async function handleDeleteDoc(doc: KbDocument) {
  try {
    await ElMessageBox.confirm(`删除文档「${doc.fileName}」及其切片和向量？`, '删除文档', {
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    await kbStore.deleteDoc(doc)
  } catch (e: any) {
    ElMessage.error(e?.message || '删除文档失败')
  }
}

function openDocChunks(doc: KbDocument) {
  inspectingDoc.value = doc
  chunksDialogVisible.value = true
}

function handleExportMarkdown() {
  if (!chatStore.activeSession || !chatStore.messages.length) return
  const markdown = formatConversationMarkdown({
    session: chatStore.activeSession,
    kbNames: sessionKbNames.value,
    messages: chatStore.messages,
    exportedAt: new Date(),
  })
  const filename = buildExportFilename(chatStore.activeSession.title)
  downloadMarkdown(filename, markdown)
  ElMessage.success(`已导出 ${filename}`)
}

onMounted(async () => {
  try {
    await kbStore.loadKbs()
    if (kbStore.selectedKbId) {
      await kbStore.loadDocs()
    }
  } catch (e: any) {
    if (e?.status !== 401) ElMessage.error(e?.message || '加载知识库失败')
  }
  await chatStore.loadSessions()
  if (!chatStore.sessions.length && kbStore.kbs.length === 0) {
    chatStore.activeTab = 'knowledge'
  }
  kbStore.startPolling()
})

onBeforeUnmount(() => {
  kbStore.stopPolling()
})
</script>

<template>
  <div class="workbench" :class="{ 'drawer-collapsed': !showCitationsDrawer }">
    <AppSidebar
      v-if="authStore.user"
      :user="authStore.user"
      v-model:active-tab="chatStore.activeTab"
      :kb-count="kbStore.kbs.length"
      :sessions="chatStore.sessions"
      :active-session-id="chatStore.activeSessionId"
      :streaming="chatStore.streaming"
      :theme-mode="themeStore.mode"
      @create-session="handleCreateSession()"
      @select-session="chatStore.selectSession"
      @rename-session="handleRenameSession"
      @delete-session="handleDeleteSession"
      @toggle-theme="themeStore.toggle"
      @logout="emit('logout')"
    />

    <ChatWorkspace
      v-if="chatStore.activeTab === 'chat'"
      :active-session="chatStore.activeSession"
      :session-kb-names="sessionKbNames"
      :messages="chatStore.messages"
      v-model:question="chatStore.question"
      :streaming="chatStore.streaming"
      :can-send="chatStore.canSend"
      :citations-open="chatStore.citationsOpen"
      :citation-count="chatStore.selectedCitations.length"
      :selected-citation-message-id="chatStore.selectedCitationMessageId"
      :active-citation-index="chatStore.activeCitationIndex"
      @send="chatStore.sendMessage"
      @stop="chatStore.stopGeneration"
      @select-citation="({ message, citationIndex }) => chatStore.selectCitation(message, citationIndex)"
      @edit-session-kbs="openSessionKbDialog"
      @export-markdown="handleExportMarkdown"
      @toggle-citations="chatStore.citationsOpen = !chatStore.citationsOpen"
      @go-knowledge="chatStore.activeTab = 'knowledge'"
    />

    <KnowledgeWorkspace
      v-else
      :kbs="kbStore.kbs"
      :selected-kb-id="kbStore.selectedKbId"
      :docs="kbStore.docs"
      :uploading="kbStore.uploading"
      :upload-progress="kbStore.uploadProgress"
      @create-kb="openCreateKb"
      @edit-kb="openEditKb"
      @delete-kb="handleDeleteKb"
      @select-kb="kbStore.selectKb"
      @start-chat-with-kb="(kbId) => handleCreateSession([kbId])"
      @upload-files="kbStore.uploadFiles"
      @inspect-doc="openDocChunks"
      @retry-doc="handleRetryDoc"
      @delete-doc="handleDeleteDoc"
    />

    <CitationsDrawer
      v-if="showCitationsDrawer"
      :citations="chatStore.selectedCitations"
      :keywords="chatStore.selectedCitationKeywords"
      :active-citation-index="chatStore.activeCitationIndex"
      :highlight-seq="chatStore.citationHighlightSeq"
      @select-index="chatStore.activeCitationIndex = $event"
      @close="chatStore.citationsOpen = false"
    />
  </div>

  <CreateKbDialog
    v-model="kbDialogVisible"
    :loading="savingKb"
    :initial-kb="editingKb"
    @submit="handleSaveKb"
  />

  <SessionKbDialog
    v-model="sessionKbDialogVisible"
    :loading="savingSessionKbs"
    :kbs="kbStore.kbs"
    :selected-ids="chatStore.activeSession?.kbIds || []"
    @submit="handleSaveSessionKbs"
  />

  <DocChunksDialog v-model="chunksDialogVisible" :doc="inspectingDoc" />
</template>

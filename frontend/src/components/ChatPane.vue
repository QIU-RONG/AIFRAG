<script setup>
import { computed, nextTick, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { fmtDate, messageStatus } from '../utils/format'
import { renderMarkdown } from '../utils/markdown'

const props = defineProps({
  activeSession: { type: Object, default: null },
  sessionKbNames: { type: Array, default: () => [] },
  messages: { type: Array, default: () => [] },
  question: { type: String, default: '' },
  streaming: { type: Boolean, default: false },
  canSend: { type: Boolean, default: false },
  selectedCitationMessageId: { type: [String, Number, null], default: null },
  activeCitationIndex: { type: Number, default: null },
})

const emit = defineEmits([
  'update:question',
  'send',
  'stop',
  'select-citation',
  'edit-session-kbs',
  'export-markdown',
])

const messagesEl = ref(null)

const questionModel = computed({
  get: () => props.question,
  set: (value) => emit('update:question', value),
})

async function scrollToBottom() {
  await nextTick()
  const el = messagesEl.value
  if (el) el.scrollTop = el.scrollHeight
}

function onKeydown(event) {
  if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
    event.preventDefault()
    if (props.canSend) emit('send')
  }
}

async function copyCodeBlock(button) {
  const block = button.closest('.code-block')
  const codeText = block?.querySelector('pre code')?.textContent ?? ''
  if (!codeText) return
  try {
    await navigator.clipboard.writeText(codeText)
    const prev = button.textContent
    button.textContent = '已复制'
    button.classList.add('copied')
    window.setTimeout(() => {
      button.textContent = prev || '复制'
      button.classList.remove('copied')
    }, 1500)
  } catch {
    ElMessage.warning('剪贴板复制失败，请手动选中复制')
  }
}

function onBubbleClick(event, msg) {
  const citeBtn = event.target.closest?.('.inline-cite[data-cite-index]')
  if (citeBtn) {
    const index = Number(citeBtn.getAttribute('data-cite-index'))
    if (Number.isInteger(index)) {
      emit('select-citation', { message: msg, citationIndex: index })
    }
    return
  }

  const copyBtn = event.target.closest?.('.code-copy-btn[data-code-copy]')
  if (copyBtn) {
    copyCodeBlock(copyBtn)
  }
}

defineExpose({ scrollToBottom })
</script>

<template>
  <main class="panel chat-pane">
    <div class="chat-header">
      <div style="min-width: 0">
        <div class="chat-title">{{ activeSession?.title || '未选择会话' }}</div>
        <div class="chat-subtitle">
          <template v-if="sessionKbNames.length">
            <span v-for="name in sessionKbNames" :key="name" class="kb-pill">{{ name }}</span>
          </template>
          <span v-else>未绑定知识库</span>
          <button
            v-if="activeSession"
            type="button"
            class="kb-edit-trigger"
            :disabled="streaming"
            @click="emit('edit-session-kbs')"
          >
            调整知识库
          </button>
          <span>· 点击回答中的 [n] 可定位右侧引用</span>
        </div>
      </div>
      <div class="chat-header-actions">
        <button
          v-if="activeSession && messages.length"
          type="button"
          class="mini-btn"
          :disabled="streaming"
          title="将当前对话和引用来源导出为 Markdown 文件"
          @click="emit('export-markdown')"
        >
          导出 MD
        </button>
        <div class="mode-badge">POST SSE · 引用溯源</div>
      </div>
    </div>

    <div ref="messagesEl" class="messages">
      <div v-if="!messages.length" class="chat-empty">
        <strong>基于你的笔记回答问题</strong>
        先在左侧创建知识库并上传 Markdown / TXT / PDF / DOCX 文档，勾选知识库后点击「新对话」提问。<br />
        回答会先推送引用卡片，再逐字流式输出；支持 Markdown 排版与 [n] 引用点击溯源。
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
          <div class="msg-bubble" @click="msg.role === 'assistant' && onBubbleClick($event, msg)">
            <template v-if="msg.role === 'user'">
              <span class="msg-content">{{ msg.content }}</span>
            </template>
            <template v-else>
              <div
                v-if="msg.content"
                class="msg-markdown"
                :class="{ 'is-generating': msg.status === 'generating' }"
                v-html="renderMarkdown(msg.content, msg.citations)"
              />
              <span
                v-else-if="msg.status === 'generating'"
                class="msg-content typing-cursor"
              >正在检索资料…</span>
            </template>
            <div v-if="msg.errorMsg" class="msg-error">{{ msg.errorMsg }}</div>
          </div>
          <div v-if="msg.role === 'assistant' && (msg.citations || []).length" class="msg-meta">
            <button
              v-for="c in msg.citations"
              :key="c.index"
              class="cite-chip"
              :class="{
                active: selectedCitationMessageId === msg.id && activeCitationIndex === c.index,
              }"
              :title="c.docName"
              @click="emit('select-citation', { message: msg, citationIndex: c.index })"
            >
              [{{ c.index }}] {{ c.docName }}
            </button>
            <button
              class="cite-chip"
              @click="emit('select-citation', { message: msg, citationIndex: null })"
            >
              查看引用
            </button>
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
        v-model="questionModel"
        type="textarea"
        :rows="3"
        resize="none"
        :disabled="!activeSession"
        :placeholder="activeSession ? '输入问题，Enter 发送，Shift+Enter 换行' : '请先在左侧勾选知识库并新建对话'"
        @keydown="onKeydown"
      />
      <div class="composer-bar">
        <span class="composer-hint">
          {{ activeSession ? `已绑定 ${sessionKbNames.length} 个知识库` : '还没有活动会话' }}
        </span>
        <div class="composer-actions">
          <el-button v-if="streaming" type="danger" plain @click="emit('stop')">停止生成</el-button>
          <el-button v-else type="primary" :disabled="!canSend" @click="emit('send')">发送</el-button>
        </div>
      </div>
    </div>
  </main>
</template>

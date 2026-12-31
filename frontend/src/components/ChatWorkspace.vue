<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  ArrowRight,
  ArrowUp,
  BookOpen,
  Database,
  Download,
  PanelRight,
  SlidersHorizontal,
  Sparkles,
  Square,
} from 'lucide-vue-next'
import { fmtDate, messageStatus } from '../utils/format'
import { renderMarkdown } from '../utils/markdown'
import BrandLogo from './BrandLogo.vue'
import type { ChatMessage, ChatSession } from '../types/api'

const QUICK_PROMPTS = [
  {
    title: '梳理核心架构与模块',
    desc: '概括知识库中最重要的组件职责与调用关系',
    prompt: '请根据当前知识库资料，概括系统的核心架构、主要模块及其职责。',
  },
  {
    title: '列出关键配置与默认值',
    desc: '汇总文档里的环境变量、阈值参数与注意事项',
    prompt: '请整理当前知识库中提到的关键配置项、默认值及使用注意事项。',
  },
  {
    title: '汇总异常排查方案',
    desc: '检索常见报错码、故障现象与定位处理步骤',
    prompt: '知识库中记录了哪些常见问题或错误码？对应的排查和处理方法是什么？',
  },
  {
    title: '提炼部署与运维流程',
    desc: '按顺序列出启动、备份恢复或发布验证步骤',
    prompt: '请按步骤总结当前知识库中的部署、启动或运维操作流程。',
  },
]

const props = defineProps<{
  activeSession: ChatSession | null
  sessionKbNames: string[]
  messages: ChatMessage[]
  question: string
  streaming: boolean
  canSend: boolean
  citationsOpen: boolean
  citationCount: number
  selectedCitationMessageId: string | null
  activeCitationIndex: number | null
}>()

const emit = defineEmits<{
  (e: 'update:question', value: string): void
  (e: 'send', overrideText?: string): void
  (e: 'stop'): void
  (e: 'select-citation', payload: { message: ChatMessage; citationIndex: number | null }): void
  (e: 'edit-session-kbs'): void
  (e: 'export-markdown'): void
  (e: 'toggle-citations'): void
  (e: 'go-knowledge'): void
}>()

const scrollEl = ref<HTMLElement | null>(null)

const questionModel = computed({
  get: () => props.question,
  set: (value: string) => emit('update:question', value),
})

async function scrollToBottom() {
  await nextTick()
  const el = scrollEl.value
  if (el) el.scrollTop = el.scrollHeight
}

watch(
  () => [props.messages.length, props.messages[props.messages.length - 1]?.content?.length],
  () => {
    scrollToBottom()
  },
)

function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
    event.preventDefault()
    if (props.canSend) emit('send')
  }
}

async function copyCodeBlock(button: HTMLElement) {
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

function onBubbleClick(event: MouseEvent, msg: ChatMessage) {
  const target = event.target as HTMLElement | null
  const citeBtn = target?.closest?.('.inline-cite[data-cite-index]') as HTMLElement | null
  if (citeBtn) {
    const index = Number(citeBtn.getAttribute('data-cite-index'))
    if (Number.isInteger(index)) {
      emit('select-citation', { message: msg, citationIndex: index })
    }
    return
  }

  const copyBtn = target?.closest?.('.code-copy-btn[data-code-copy]') as HTMLElement | null
  if (copyBtn) {
    copyCodeBlock(copyBtn)
  }
}

function useQuickPrompt(prompt: string) {
  if (!props.activeSession || props.streaming) return
  emit('send', prompt)
}

function statusPillClass(status: string): string {
  if (status === 'failed') return 'danger'
  if (status === 'generating') return 'warning'
  return ''
}

defineExpose({ scrollToBottom })
</script>

<template>
  <main class="main-stage">
    <header class="stage-header">
      <div class="stage-title-group">
        <div class="stage-title">{{ activeSession?.title || '未选择会话' }}</div>
        <div v-if="sessionKbNames.length" class="kb-pill-list">
          <span v-for="name in sessionKbNames" :key="name" class="kb-pill" :title="name">
            <Database :size="11" />
            <span>{{ name }}</span>
          </span>
        </div>
        <span v-else-if="activeSession" class="mono-badge">未绑定知识库</span>
      </div>

      <div class="stage-actions">
        <button
          v-if="activeSession"
          type="button"
          class="ui-btn is-sm is-ghost"
          :disabled="streaming"
          @click="emit('edit-session-kbs')"
        >
          <SlidersHorizontal :size="13" />
          <span>调整知识库</span>
        </button>
        <button
          v-if="activeSession && messages.length"
          type="button"
          class="ui-btn is-sm is-ghost"
          :disabled="streaming"
          title="将当前对话和引用来源导出为 Markdown 文件"
          @click="emit('export-markdown')"
        >
          <Download :size="13" />
          <span>导出 MD</span>
        </button>
        <button
          type="button"
          class="ui-btn is-sm"
          :class="{ 'is-active': citationsOpen }"
          @click="emit('toggle-citations')"
        >
          <PanelRight :size="14" />
          <span>引用 ({{ citationCount }})</span>
        </button>
      </div>
    </header>

    <div ref="scrollEl" class="chat-scroll">
      <div class="chat-column">
        <div v-if="!messages.length" class="chat-welcome">
          <div class="welcome-badge">
            <Sparkles :size="13" />
            <span>证据驱动检索</span>
          </div>
          <h2>{{ activeSession ? '向你的知识库提问' : '先上传文档或新建会话' }}</h2>
          <p v-if="activeSession">
            回答严格基于已绑定的知识库资料生成；点击正文中的 <code>[n]</code> 可在右侧抽屉核对命中摘录与完整父切片。
          </p>
          <p v-else>
            先前往「知识库」创建知识库并上传文档，解析完成后即可直接发起问答。
          </p>

          <div v-if="activeSession" class="quick-prompts">
            <button
              v-for="item in QUICK_PROMPTS"
              :key="item.title"
              type="button"
              class="quick-prompt-card"
              :disabled="streaming"
              @click="useQuickPrompt(item.prompt)"
            >
              <div class="quick-prompt-head">
                <span>{{ item.title }}</span>
                <ArrowRight :size="14" class="quick-prompt-arrow" />
              </div>
              <div class="quick-prompt-desc">{{ item.desc }}</div>
            </button>
          </div>
          <div v-else>
            <button type="button" class="ui-btn is-primary" @click="emit('go-knowledge')">
              <Database :size="14" />
              <span>前往知识库管理</span>
            </button>
          </div>
        </div>

        <template v-for="(msg, index) in messages" :key="msg.id || index">
          <div v-if="msg.role === 'user'" class="message-item user">
            <div class="user-bubble">{{ msg.content }}</div>
          </div>

          <div v-else class="message-item assistant">
            <div class="assistant-head">
              <div class="assistant-avatar">
                <BrandLogo :size="18" />
              </div>
              <span class="assistant-name">CiteVault</span>
              <span v-if="messageStatus(msg.status)" class="status-pill" :class="statusPillClass(msg.status)">
                <span class="status-dot" />
                {{ messageStatus(msg.status) }}
              </span>
              <span v-if="msg.createdAt" class="assistant-time">{{ fmtDate(msg.createdAt) }}</span>
            </div>

            <div class="assistant-body" @click="onBubbleClick($event, msg)">
              <div
                v-if="msg.content"
                class="msg-markdown"
                :class="{ 'is-generating': msg.status === 'generating' }"
                v-html="renderMarkdown(msg.content, msg.citations)"
              />
              <span v-else-if="msg.status === 'generating'" class="message-plain typing-cursor">
                正在检索知识库并整理依据…
              </span>
              <div v-if="msg.errorMsg" class="message-error">{{ msg.errorMsg }}</div>

              <div v-if="(msg.citations || []).length" class="message-cite-bar">
                <button
                  v-for="c in msg.citations"
                  :key="c.index"
                  type="button"
                  class="cite-chip"
                  :class="{
                    active: selectedCitationMessageId === msg.id && activeCitationIndex === c.index,
                  }"
                  :title="c.docName"
                  @click="emit('select-citation', { message: msg, citationIndex: c.index })"
                >
                  <span class="cite-chip-num">[{{ c.index }}]</span>
                  <span>{{ c.docName }}</span>
                </button>
                <button
                  type="button"
                  class="cite-chip"
                  @click="emit('select-citation', { message: msg, citationIndex: null })"
                >
                  <BookOpen :size="12" />
                  <span>全部引用</span>
                </button>
              </div>

              <div
                v-if="msg.status === 'success' && msg.totalMs"
                class="message-telemetry"
              >
                <span>TTFT {{ msg.firstTokenMs ?? '-' }} ms</span>
                <span>总耗时 {{ msg.totalMs }} ms</span>
                <span v-if="msg.totalTokens">{{ msg.totalTokens }} tokens</span>
                <span v-if="msg.effectiveMode">{{ msg.effectiveMode }}</span>
              </div>
            </div>
          </div>
        </template>
      </div>
    </div>

    <div class="composer-wrap">
      <div class="composer-box">
        <textarea
          v-model="questionModel"
          class="composer-textarea"
          rows="2"
          :disabled="!activeSession"
          :placeholder="activeSession ? '输入你的问题…（Enter 发送，Shift+Enter 换行）' : '请先在左侧新建或选择一个会话'"
          @keydown="onKeydown"
        />
        <div class="composer-footer">
          <span class="composer-hint">
            {{ activeSession ? `当前范围：${sessionKbNames.length} 个知识库` : '未选择活动会话' }}
          </span>
          <div>
            <button v-if="streaming" type="button" class="composer-stop-btn" @click="emit('stop')">
              <Square :size="12" fill="currentColor" />
              <span>停止生成</span>
            </button>
            <button
              v-else
              type="button"
              class="composer-send-btn"
              title="发送消息"
              :disabled="!canSend"
              @click="emit('send')"
            >
              <ArrowUp :size="17" :stroke-width="2.2" />
            </button>
          </div>
        </div>
      </div>
    </div>
  </main>
</template>

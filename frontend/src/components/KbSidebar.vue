<script setup>
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { docStatus, fmtDate, fmtFileSize } from '../utils/format'

const props = defineProps({
  user: { type: Object, required: true },
  kbs: { type: Array, default: () => [] },
  selectedKbId: { type: [String, Number], default: '' },
  checkedKbIds: { type: Array, default: () => [] },
  docs: { type: Array, default: () => [] },
  uploading: { type: Boolean, default: false },
  uploadProgress: { type: String, default: '' },
  sessions: { type: Array, default: () => [] },
  activeSessionId: { type: [String, Number, null], default: null },
  streaming: { type: Boolean, default: false },
})

const emit = defineEmits([
  'open-create-kb',
  'edit-kb',
  'select-kb',
  'update:checkedKbIds',
  'delete-kb',
  'upload-files',
  'inspect-doc',
  'retry-doc',
  'delete-doc',
  'create-session',
  'select-session',
  'rename-session',
  'delete-session',
  'logout',
])

const fileInput = ref(null)
const dragOver = ref(false)
const docFilter = ref('')
const sessionFilter = ref('')

const selectedKb = computed(() => props.kbs.find((k) => k.id === props.selectedKbId) || null)

const filteredDocs = computed(() => {
  const kw = docFilter.value.trim().toLowerCase()
  if (!kw) return props.docs
  return props.docs.filter((d) => (d.fileName || '').toLowerCase().includes(kw))
})

const filteredSessions = computed(() => {
  const kw = sessionFilter.value.trim().toLowerCase()
  if (!kw) return props.sessions
  return props.sessions.filter((s) => (s.title || '').toLowerCase().includes(kw))
})

const checkedModel = computed({
  get: () => props.checkedKbIds,
  set: (value) => emit('update:checkedKbIds', value),
})

function triggerUpload() {
  if (!props.selectedKbId) {
    ElMessage.warning('请先选择知识库')
    return
  }
  fileInput.value?.click()
}

function onFileChange(event) {
  const files = Array.from(event.target.files || [])
  event.target.value = ''
  if (!files.length) return
  emit('upload-files', files)
}

function onDragOver(event) {
  if (!props.selectedKbId || props.uploading) return
  event.preventDefault()
  dragOver.value = true
}

function onDragLeave(event) {
  if (!event.currentTarget.contains(event.relatedTarget)) {
    dragOver.value = false
  }
}

function onDrop(event) {
  event.preventDefault()
  dragOver.value = false
  if (!props.selectedKbId || props.uploading) return
  const files = Array.from(event.dataTransfer?.files || [])
  if (files.length) {
    emit('upload-files', files)
  }
}
</script>

<template>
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
          <button class="mini-btn" @click="emit('open-create-kb')">+ 新建</button>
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
            v-model="checkedModel"
            type="checkbox"
            class="kb-check"
            :value="kb.id"
            title="勾选后可加入新会话"
          />
          <div class="kb-main" @click="emit('select-kb', kb)">
            <div class="kb-name">{{ kb.name }}</div>
            <div class="kb-meta">{{ kb.embeddingModel }} · {{ kb.embeddingDim }}d</div>
          </div>
          <div class="item-actions">
            <button class="icon-btn edit" title="编辑知识库" @click.stop="emit('edit-kb', kb)">✎</button>
            <button class="icon-btn" title="删除知识库" @click.stop="emit('delete-kb', kb)">✕</button>
          </div>
        </div>

        <div
          v-if="selectedKb"
          class="docs-dropzone"
          :class="{ 'is-dragover': dragOver }"
          @dragover="onDragOver"
          @dragleave="onDragLeave"
          @drop="onDrop"
        >
          <div class="docs-head">
            <span>文档 · {{ selectedKb.name }}</span>
            <button class="mini-btn primary" :disabled="uploading" @click="triggerUpload">
              {{ uploading ? (uploadProgress || '上传中…') : '+ 上传' }}
            </button>
            <input
              ref="fileInput"
              type="file"
              multiple
              accept=".md,.markdown,.txt,.pdf,.docx,text/markdown,text/plain,application/pdf,application/vnd.openxmlformats-officedocument.wordprocessingml.document"
              hidden
              @change="onFileChange"
            />
          </div>
          <div v-if="dragOver" class="drop-banner">松开即可批量上传到「{{ selectedKb.name }}」</div>
          <input
            v-if="docs.length >= 4"
            v-model="docFilter"
            type="search"
            class="side-filter-input"
            placeholder="筛选文档名…"
          />
          <div v-if="!docs.length" class="hint">
            支持多选或拖拽 Markdown / TXT / PDF / DOCX（单文件 ≤ 10MB），上传后自动异步解析。
          </div>
          <div v-else-if="!filteredDocs.length" class="hint">没有匹配的文档</div>
          <div v-for="doc in filteredDocs" :key="doc.id" class="doc-item">
            <div class="doc-top">
              <span class="doc-name" :title="doc.fileName">{{ doc.fileName }}</span>
              <el-tag :type="docStatus(doc.parseStatus).type" size="small" effect="light">
                {{ docStatus(doc.parseStatus).text }}
              </el-tag>
            </div>
            <div class="doc-meta">
              {{ fmtFileSize(doc.fileSize) }} · {{ doc.chunkCount }} chunks · 重试 {{ doc.retryCount }} 次
            </div>
            <div v-if="doc.errorMsg" class="doc-error" :title="doc.errorMsg">{{ doc.errorMsg }}</div>
            <div class="doc-actions">
              <button
                v-if="doc.parseStatus === 2 && doc.chunkCount > 0"
                class="mini-btn"
                @click="emit('inspect-doc', doc)"
              >
                切片
              </button>
              <button
                v-if="doc.parseStatus === 3 || doc.parseStatus === 0"
                class="mini-btn"
                :disabled="doc.parseStatus === 1"
                @click="emit('retry-doc', { doc, reparse: false })"
              >
                {{ doc.parseStatus === 3 ? '重试' : '入队' }}
              </button>
              <button
                v-if="doc.parseStatus === 2 || doc.parseStatus === 3"
                class="mini-btn"
                @click="emit('retry-doc', { doc, reparse: true })"
              >
                重新解析
              </button>
              <button class="mini-btn" @click="emit('delete-doc', doc)">删除</button>
            </div>
          </div>
        </div>
      </div>

      <div class="side-section">
        <div class="side-section-head">
          <span>对话</span>
          <button class="mini-btn primary" :disabled="streaming" @click="emit('create-session')">
            + 新对话
          </button>
        </div>
        <div class="hint" style="padding-top: 2px">
          勾选上方知识库后新建对话；每次提问都会校验会话归属。
        </div>
        <input
          v-if="sessions.length >= 4"
          v-model="sessionFilter"
          type="search"
          class="side-filter-input"
          placeholder="筛选会话标题…"
        />
        <div v-if="!sessions.length" class="empty-block">暂无对话</div>
        <div v-else-if="!filteredSessions.length" class="hint">没有匹配的对话</div>
        <div
          v-for="session in filteredSessions"
          :key="session.id"
          class="session-item"
          :class="{ active: activeSessionId === session.id }"
          @click="emit('select-session', session.id)"
        >
          <div class="session-main">
            <div class="session-title">{{ session.title }}</div>
            <div class="session-meta">
              {{ fmtDate(session.updatedAt) }} · {{ (session.kbIds || []).length }} 个知识库
            </div>
          </div>
          <div class="item-actions">
            <button class="icon-btn edit" title="重命名会话" @click.stop="emit('rename-session', session)">✎</button>
            <button class="icon-btn" title="删除会话" @click.stop="emit('delete-session', session)">✕</button>
          </div>
        </div>
      </div>
    </div>

    <div class="sidebar-footer">
      <div class="user-avatar">
        {{ (user.displayName || user.username || 'U').slice(0, 1).toUpperCase() }}
      </div>
      <div class="user-name">{{ user.displayName || user.username }}</div>
      <button class="mini-btn" @click="emit('logout')">退出</button>
    </div>
  </aside>
</template>

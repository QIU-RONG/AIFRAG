<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  Database,
  FileText,
  Layers,
  MessageSquarePlus,
  Pencil,
  Plus,
  RotateCw,
  Search,
  Trash2,
  UploadCloud,
} from 'lucide-vue-next'
import { docStatus, fmtDate, fmtFileSize } from '../utils/format'
import type { KbDocument, KbSpace } from '../types/api'

const props = defineProps<{
  kbs: KbSpace[]
  selectedKbId: string
  docs: KbDocument[]
  uploading: boolean
  uploadProgress: string
}>()

const emit = defineEmits<{
  (e: 'create-kb'): void
  (e: 'edit-kb', kb: KbSpace): void
  (e: 'delete-kb', kb: KbSpace): void
  (e: 'select-kb', kbId: string): void
  (e: 'start-chat-with-kb', kbId: string): void
  (e: 'upload-files', files: File[]): void
  (e: 'inspect-doc', doc: KbDocument): void
  (e: 'retry-doc', payload: { doc: KbDocument; reparse: boolean }): void
  (e: 'delete-doc', doc: KbDocument): void
}>()

const fileInput = ref<HTMLInputElement | null>(null)
const dragOver = ref(false)
const docFilter = ref('')

const selectedKb = computed(() => props.kbs.find((k) => k.id === props.selectedKbId) || null)

const filteredDocs = computed(() => {
  const kw = docFilter.value.trim().toLowerCase()
  if (!kw) return props.docs
  return props.docs.filter((d) => (d.fileName || '').toLowerCase().includes(kw))
})

const completedDocs = computed(() => props.docs.filter((d) => d.parseStatus === 2).length)
const totalChunks = computed(() => props.docs.reduce((sum, d) => sum + (d.chunkCount || 0), 0))

function triggerUpload() {
  if (!selectedKb.value) return
  fileInput.value?.click()
}

function onFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files || [])
  input.value = ''
  if (files.length) emit('upload-files', files)
}

function onDragOver(event: DragEvent) {
  if (!selectedKb.value || props.uploading) return
  event.preventDefault()
  dragOver.value = true
}

function onDragLeave(event: DragEvent) {
  const current = event.currentTarget as HTMLElement | null
  const related = event.relatedTarget as Node | null
  if (!current || !current.contains(related)) {
    dragOver.value = false
  }
}

function onDrop(event: DragEvent) {
  event.preventDefault()
  dragOver.value = false
  if (!selectedKb.value || props.uploading) return
  const files = Array.from(event.dataTransfer?.files || [])
  if (files.length) emit('upload-files', files)
}
</script>

<template>
  <main class="main-stage">
    <header class="stage-header">
      <div class="stage-title-group">
        <div class="stage-title">知识库管理</div>
        <span class="mono-badge">{{ kbs.length }} 个知识库</span>
      </div>
      <div class="stage-actions">
        <button type="button" class="ui-btn is-primary" @click="emit('create-kb')">
          <Plus :size="15" />
          <span>新建知识库</span>
        </button>
      </div>
    </header>

    <div class="kb-workspace">
      <div class="kb-container">
        <div v-if="!kbs.length" class="kb-detail-panel empty-state">
          还没有任何知识库<br />
          点击右上角「新建知识库」，上传 Markdown、TXT、PDF 或 DOCX 即可自动解析入库。
        </div>

        <template v-else>
          <section class="kb-cards-grid" aria-label="知识库列表">
            <div
              v-for="kb in kbs"
              :key="kb.id"
              class="kb-card"
              :class="{ active: kb.id === selectedKbId }"
              @click="emit('select-kb', kb.id)"
            >
              <div class="kb-card-top">
                <div class="kb-card-title-wrap">
                  <span class="kb-card-icon"><Database :size="15" /></span>
                  <div class="kb-card-title" :title="kb.name">{{ kb.name }}</div>
                </div>
                <div style="display: flex; gap: 2px">
                  <button
                    type="button"
                    class="icon-btn-clean edit"
                    title="编辑知识库"
                    @click.stop="emit('edit-kb', kb)"
                  >
                    <Pencil :size="13" />
                  </button>
                  <button
                    type="button"
                    class="icon-btn-clean danger"
                    title="删除知识库"
                    @click.stop="emit('delete-kb', kb)"
                  >
                    <Trash2 :size="13" />
                  </button>
                </div>
              </div>
              <div class="kb-card-desc">
                {{ kb.description || '暂无简介' }}
              </div>
              <div class="kb-card-foot">
                {{ kb.embeddingModel }} · {{ kb.embeddingDim }}d
              </div>
            </div>
          </section>

          <section v-if="selectedKb" class="kb-detail-panel">
            <div class="kb-detail-head">
              <div>
                <div class="stage-title">{{ selectedKb.name }}</div>
                <div class="kb-stats-row">
                  <span class="mono-badge">文档 {{ docs.length }}</span>
                  <span class="mono-badge">已完成 {{ completedDocs }}</span>
                  <span class="mono-badge">总切片 {{ totalChunks }}</span>
                  <span class="mono-badge">{{ selectedKb.embeddingModel }} ({{ selectedKb.embeddingDim }}d)</span>
                </div>
              </div>
              <div class="stage-actions">
                <button
                  type="button"
                  class="ui-btn is-primary"
                  @click="emit('start-chat-with-kb', selectedKb.id)"
                >
                  <MessageSquarePlus :size="15" />
                  <span>用此知识库发起问答</span>
                </button>
              </div>
            </div>

            <div
              class="upload-dropzone"
              :class="{ 'is-dragover': dragOver }"
              @dragover="onDragOver"
              @dragleave="onDragLeave"
              @drop="onDrop"
            >
              <div class="upload-drop-left">
                <div class="upload-drop-icon">
                  <UploadCloud :size="20" />
                </div>
                <div>
                  <div class="upload-drop-title">
                    {{ dragOver ? `松开即可上传到「${selectedKb.name}」` : '拖拽文件到此处，或批量选择上传' }}
                  </div>
                  <div class="upload-drop-sub">
                    支持 .md / .markdown / .txt / .pdf / .docx（单文件 ≤ 10MB），自动 MD5 去重并异步父子切片
                  </div>
                </div>
              </div>
              <div>
                <button
                  type="button"
                  class="ui-btn"
                  :disabled="uploading"
                  @click="triggerUpload"
                >
                  <Plus :size="14" />
                  <span>{{ uploading ? uploadProgress || '上传中…' : '选择文件' }}</span>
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
            </div>

            <div class="doc-toolbar">
              <span class="sidebar-section-label">文档列表</span>
              <div v-if="docs.length >= 4" class="ui-input-wrap">
                <span class="ui-input-icon"><Search :size="14" /></span>
                <input
                  v-model="docFilter"
                  type="search"
                  class="search-field has-icon"
                  placeholder="搜索文档名称…"
                />
              </div>
            </div>

            <div v-if="!docs.length" class="empty-state">
              当前知识库还没有文档，上传第一份资料开始检索。
            </div>
            <div v-else-if="!filteredDocs.length" class="empty-state">没有匹配的文档</div>
            <div v-else class="doc-table">
              <div class="doc-row doc-row-head">
                <span>文件名</span>
                <span>状态</span>
                <span>体积 / 切片</span>
                <span>上传时间</span>
                <span style="text-align: right">操作</span>
              </div>
              <div v-for="doc in filteredDocs" :key="doc.id" class="doc-row doc-item">
                <div class="doc-file-cell">
                  <span class="doc-file-icon"><FileText :size="15" /></span>
                  <div class="doc-file-meta">
                    <div class="doc-file-name" :title="doc.fileName">{{ doc.fileName }}</div>
                    <div v-if="doc.errorMsg" class="doc-file-err" :title="doc.errorMsg">
                      {{ doc.errorMsg }}
                    </div>
                  </div>
                </div>
                <div>
                  <span class="status-pill" :class="docStatus(doc.parseStatus).type">
                    <span class="status-dot" />
                    {{ docStatus(doc.parseStatus).text }}
                  </span>
                </div>
                <div class="doc-mono">
                  {{ fmtFileSize(doc.fileSize) }} · {{ doc.chunkCount }}c
                </div>
                <div class="doc-mono">{{ fmtDate(doc.createdAt) }}</div>
                <div class="doc-row-actions">
                  <button
                    v-if="doc.parseStatus === 2 && doc.chunkCount > 0"
                    type="button"
                    class="ui-btn is-sm"
                    @click="emit('inspect-doc', doc)"
                  >
                    <Layers :size="12" />
                    <span>切片</span>
                  </button>
                  <button
                    v-if="doc.parseStatus === 3 || doc.parseStatus === 0"
                    type="button"
                    class="ui-btn is-sm"
                    @click="emit('retry-doc', { doc, reparse: false })"
                  >
                    <RotateCw :size="12" />
                    <span>{{ doc.parseStatus === 3 ? '重试' : '入队' }}</span>
                  </button>
                  <button
                    v-if="doc.parseStatus === 2 || doc.parseStatus === 3"
                    type="button"
                    class="ui-btn is-sm is-ghost"
                    @click="emit('retry-doc', { doc, reparse: true })"
                  >
                    重新解析
                  </button>
                  <button
                    type="button"
                    class="ui-btn is-sm is-ghost is-danger"
                    @click="emit('delete-doc', doc)"
                  >
                    删除
                  </button>
                </div>
              </div>
            </div>
          </section>
        </template>
      </div>
    </div>
  </main>
</template>

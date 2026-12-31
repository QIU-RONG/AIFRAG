<script setup>
import { computed, ref, watch } from 'vue'
import { apiGet } from '../api'
import { splitHighlightSegments } from '../utils/highlight'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  doc: { type: Object, default: null },
})

const emit = defineEmits(['update:modelValue'])

const visible = computed({
  get: () => props.modelValue,
  set: (value) => emit('update:modelValue', value),
})

const loading = ref(false)
const error = ref('')
const data = ref(null)
const typeFilter = ref('all') // all | parent | child
const search = ref('')
let reqSeq = 0

async function loadChunks() {
  if (!props.doc?.id) {
    data.value = null
    return
  }
  const seq = ++reqSeq
  loading.value = true
  error.value = ''
  try {
    const res = await apiGet(`/documents/${props.doc.id}/chunks`)
    if (seq === reqSeq) data.value = res
  } catch (e) {
    if (seq === reqSeq) error.value = e.message || '加载切片失败'
  } finally {
    if (seq === reqSeq) loading.value = false
  }
}

watch(
  () => [props.modelValue, props.doc?.id],
  ([open]) => {
    if (open) {
      typeFilter.value = 'all'
      search.value = ''
      data.value = null
      loadChunks()
    }
  },
)

const activeKeywords = computed(() => {
  const kw = search.value.trim()
  return kw ? [kw] : []
})

const filteredChunks = computed(() => {
  const list = data.value?.chunks || []
  const kw = search.value.trim().toLowerCase()
  return list.filter((chunk) => {
    if (typeFilter.value === 'parent' && chunk.chunkType !== 0) return false
    if (typeFilter.value === 'child' && chunk.chunkType !== 1) return false
    if (!kw) return true
    const pathText = (chunk.headingPath || []).join(' ').toLowerCase()
    const contentText = (chunk.content || '').toLowerCase()
    return pathText.includes(kw) || contentText.includes(kw)
  })
})
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="doc ? `文档切片 · ${doc.fileName}` : '文档切片'"
    width="760px"
    top="6vh"
    destroy-on-close
  >
    <div v-if="loading" class="chunks-dialog-state">正在加载文档切片…</div>
    <div v-else-if="error" class="chunks-dialog-error">{{ error }}</div>
    <template v-else-if="data">
      <div class="chunks-summary-bar">
        <div class="chunks-stats">
          <span class="score-tag">父切片 {{ data.parentCount }}</span>
          <span class="score-tag">子切片 {{ data.childCount }}</span>
          <span class="score-tag">估算正文 {{ data.totalTokens }} tokens</span>
        </div>
        <div class="chunks-controls">
          <div class="chunks-tabs">
            <button
              type="button"
              class="mini-btn"
              :class="{ primary: typeFilter === 'all' }"
              @click="typeFilter = 'all'"
            >
              全部 ({{ (data.chunks || []).length }})
            </button>
            <button
              type="button"
              class="mini-btn"
              :class="{ primary: typeFilter === 'parent' }"
              @click="typeFilter = 'parent'"
            >
              父切片 ({{ data.parentCount }})
            </button>
            <button
              type="button"
              class="mini-btn"
              :class="{ primary: typeFilter === 'child' }"
              @click="typeFilter = 'child'"
            >
              子切片 ({{ data.childCount }})
            </button>
          </div>
          <input
            v-model="search"
            type="search"
            class="side-filter-input chunks-search"
            placeholder="搜索切片内容或标题…"
          />
        </div>
      </div>

      <div v-if="!filteredChunks.length" class="chunks-dialog-state">
        {{ (data.chunks || []).length ? '没有匹配的切片' : '该文档暂无切片' }}
      </div>

      <div v-else class="chunks-list">
        <div
          v-for="chunk in filteredChunks"
          :key="chunk.id"
          class="chunk-card"
          :class="{ 'is-parent': chunk.chunkType === 0, 'is-child': chunk.chunkType === 1 }"
        >
          <div class="chunk-card-head">
            <div class="chunk-card-badges">
              <span class="chunk-index-pill">#{{ chunk.chunkIndex }}</span>
              <el-tag
                size="small"
                :type="chunk.chunkType === 0 ? 'primary' : 'info'"
                effect="light"
              >
                {{ chunk.chunkType === 0 ? '父切片' : '子切片' }}
              </el-tag>
              <span class="score-tag">{{ chunk.tokenCount }} tokens</span>
            </div>
            <div v-if="(chunk.headingPath || []).length" class="chunk-card-path">
              {{ chunk.headingPath.join(' / ') }}
            </div>
          </div>
          <div class="chunk-card-content">
            <template
              v-for="(seg, idx) in splitHighlightSegments(chunk.content, activeKeywords)"
              :key="idx"
            >
              <mark v-if="seg.matched" class="cite-mark">{{ seg.text }}</mark>
              <template v-else>{{ seg.text }}</template>
            </template>
          </div>
        </div>
      </div>
    </template>
    <template #footer>
      <el-button @click="visible = false">关闭</el-button>
    </template>
  </el-dialog>
</template>

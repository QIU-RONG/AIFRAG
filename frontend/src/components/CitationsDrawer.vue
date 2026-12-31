<script setup lang="ts">
import { nextTick, reactive, ref, watch } from 'vue'
import { BookOpen, ChevronDown, ChevronUp, X } from 'lucide-vue-next'
import { apiGet } from '../api/client'
import { splitHighlightSegments } from '../utils/highlight'
import type { ChunkDetailView, Citation } from '../types/api'

const props = defineProps<{
  citations: Citation[]
  keywords: string[]
  activeCitationIndex: number | null
  highlightSeq: number
}>()

const emit = defineEmits<{
  (e: 'select-index', index: number): void
  (e: 'close'): void
}>()

const bodyEl = ref<HTMLElement | null>(null)
const pulseIndex = ref<number | null>(null)
const expandedMap = reactive<Record<string, boolean>>({})
const chunkCache = reactive<Record<string, ChunkDetailView>>({})
const loadingMap = reactive<Record<string, boolean>>({})
const errorMap = reactive<Record<string, string>>({})
let pulseTimer: number | null = null

function targetChunkId(citation: Citation): string | null {
  return citation.parentChunkId || citation.chunkId || null
}

async function toggleFullParent(citation: Citation) {
  const chunkId = targetChunkId(citation)
  if (!chunkId) return
  const key = String(chunkId)

  if (expandedMap[key]) {
    expandedMap[key] = false
    return
  }

  expandedMap[key] = true
  if (chunkCache[key] || loadingMap[key]) return

  loadingMap[key] = true
  errorMap[key] = ''
  try {
    chunkCache[key] = await apiGet<ChunkDetailView>(`/documents/chunks/${chunkId}`)
  } catch (e: any) {
    errorMap[key] = e?.message || '加载父切片原文失败'
  } finally {
    loadingMap[key] = false
  }
}

watch(
  () => props.citations,
  () => {
    for (const key of Object.keys(expandedMap)) {
      delete expandedMap[key]
    }
  },
)

watch(
  () => [props.activeCitationIndex, props.highlightSeq] as const,
  async ([index]) => {
    if (index == null) return
    await nextTick()
    const card = bodyEl.value?.querySelector(`[data-citation-index="${index}"]`) as HTMLElement | null
    if (card) {
      card.scrollIntoView?.({ behavior: 'smooth', block: 'nearest' })
      pulseIndex.value = index
      if (pulseTimer !== null) window.clearTimeout(pulseTimer)
      pulseTimer = window.setTimeout(() => {
        pulseIndex.value = null
      }, 1200)
    }
  },
)
</script>

<template>
  <aside class="citations-drawer">
    <div class="drawer-header">
      <div class="drawer-title">
        <BookOpen :size="15" />
        <span>引用溯源</span>
        <span v-if="citations.length" class="nav-count">{{ citations.length }}</span>
      </div>
      <button
        type="button"
        class="icon-btn-clean icon-action"
        title="收起引用抽屉"
        @click="emit('close')"
      >
        <X :size="15" />
      </button>
    </div>

    <div ref="bodyEl" class="drawer-body">
      <div v-if="!citations.length" class="empty-state">
        暂无引用来源<br />
        提问后会展示命中摘录与各阶段得分；无关问题会按证据阈值拒答。
      </div>

      <div
        v-for="c in citations"
        :key="c.index"
        :data-citation-index="c.index"
        class="citation-card"
        :class="{
          active: activeCitationIndex === c.index,
          pulse: pulseIndex === c.index,
        }"
        @click="emit('select-index', c.index)"
      >
        <div class="citation-top">
          <div class="citation-index">{{ c.index }}</div>
          <div class="citation-doc">
            <div class="citation-name">{{ c.docName }}</div>
            <div class="citation-path">
              {{ (c.headingPath || []).join(' / ') || '无标题路径' }}
            </div>
          </div>
        </div>

        <div class="citation-excerpt">
          <template v-for="(seg, idx) in splitHighlightSegments(c.excerpt, keywords)" :key="idx">
            <mark v-if="seg.matched" class="cite-mark">{{ seg.text }}</mark>
            <template v-else>{{ seg.text }}</template>
          </template>
        </div>

        <div v-if="!c.sourceDeleted && targetChunkId(c)" class="citation-expand-row">
          <button
            type="button"
            class="citation-expand-btn"
            @click.stop="toggleFullParent(c)"
          >
            <ChevronUp v-if="expandedMap[String(targetChunkId(c))]" :size="14" />
            <ChevronDown v-else :size="14" />
            <span>{{ expandedMap[String(targetChunkId(c))] ? '收起父切片原文' : '展开父切片原文' }}</span>
          </button>
        </div>

        <div
          v-if="targetChunkId(c) && expandedMap[String(targetChunkId(c))]"
          class="citation-parent-box"
          @click.stop
        >
          <div v-if="loadingMap[String(targetChunkId(c))]" class="empty-state" style="padding: 10px">
            正在加载完整父切片…
          </div>
          <div v-else-if="errorMap[String(targetChunkId(c))]" class="message-error" style="margin: 0">
            {{ errorMap[String(targetChunkId(c))] }}
          </div>
          <div v-else-if="chunkCache[String(targetChunkId(c))]" class="citation-parent-content">
            <template
              v-for="(seg, idx) in splitHighlightSegments(chunkCache[String(targetChunkId(c))].content, keywords)"
              :key="idx"
            >
              <mark v-if="seg.matched" class="cite-mark">{{ seg.text }}</mark>
              <template v-else>{{ seg.text }}</template>
            </template>
          </div>
        </div>

        <div class="citation-foot">
          <span v-if="c.sourceDeleted" class="mono-badge danger">原文档已删除</span>
          <span v-if="c.parentTokenCount" class="mono-badge">parent {{ c.parentTokenCount }}t</span>
          <span v-if="c.rerankScore != null" class="mono-badge">rerank {{ c.rerankScore.toFixed(3) }}</span>
          <span v-else-if="c.rrfScore != null" class="mono-badge">rrf {{ c.rrfScore.toFixed(4) }}</span>
          <span v-if="c.vecScore != null" class="mono-badge">vec {{ c.vecScore.toFixed(3) }}</span>
          <span v-if="c.kwScore" class="mono-badge">kw {{ c.kwScore.toFixed(3) }}</span>
        </div>
      </div>
    </div>
  </aside>
</template>

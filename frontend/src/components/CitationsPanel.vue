<script setup>
import { nextTick, ref, watch } from 'vue'

const props = defineProps({
  citations: { type: Array, default: () => [] },
  activeCitationIndex: { type: Number, default: null },
  highlightSeq: { type: Number, default: 0 },
})

const emit = defineEmits(['select-index'])

const bodyEl = ref(null)
const pulseIndex = ref(null)
let pulseTimer = null

watch(
  () => [props.activeCitationIndex, props.highlightSeq],
  async ([index]) => {
    if (index == null) return
    await nextTick()
    const card = bodyEl.value?.querySelector(`[data-citation-index="${index}"]`)
    if (card) {
      card.scrollIntoView({ behavior: 'smooth', block: 'nearest' })
      pulseIndex.value = index
      if (pulseTimer) window.clearTimeout(pulseTimer)
      pulseTimer = window.setTimeout(() => {
        pulseIndex.value = null
      }, 1200)
    }
  },
)
</script>

<template>
  <aside class="panel citations-panel">
    <div class="citations-head">
      <div class="citations-title">
        引用来源
        <span v-if="citations.length" class="citations-count">{{ citations.length }}</span>
      </div>
      <div class="citations-sub">
        命中子切片摘录 + 父切片定位；点击回答中的 [n] 可快速定位对应卡片。
      </div>
    </div>
    <div ref="bodyEl" class="citations-body">
      <div v-if="!citations.length" class="empty-block">
        暂无引用<br />提问后会显示命中的知识片段；无关问题将按评测阈值拒答。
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
</template>

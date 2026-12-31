<script setup lang="ts">
import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import type { KbSpace } from '../types/api'

const props = defineProps<{
  modelValue: boolean
  loading?: boolean
  kbs: KbSpace[]
  selectedIds: string[]
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
  (e: 'submit', kbIds: string[]): void
}>()

const localIds = ref<string[]>([])

watch(
  () => [props.modelValue, props.selectedIds] as const,
  ([visible, ids]) => {
    if (visible) {
      localIds.value = Array.isArray(ids) ? [...ids] : []
    }
  },
  { immediate: true },
)

function close() {
  emit('update:modelValue', false)
}

function submit() {
  if (!localIds.value.length) {
    ElMessage.warning('请至少保留一个知识库')
    return
  }
  emit('submit', localIds.value.slice())
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    title="调整会话知识库"
    width="430px"
    append-to-body
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div v-if="!kbs.length" class="empty-state">暂无可用知识库</div>
    <div v-else class="session-kb-list">
      <label v-for="kb in kbs" :key="kb.id" class="session-kb-option">
        <input v-model="localIds" type="checkbox" :value="kb.id" />
        <div>
          <div class="session-kb-name">{{ kb.name }}</div>
          <div class="session-kb-meta">{{ kb.embeddingModel }} · {{ kb.embeddingDim }}d</div>
        </div>
      </label>
    </div>
    <template #footer>
      <el-button @click="close">取消</el-button>
      <el-button type="primary" :loading="loading" :disabled="!kbs.length" @click="submit">
        保存绑定
      </el-button>
    </template>
  </el-dialog>
</template>

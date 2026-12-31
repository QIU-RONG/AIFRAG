<script setup>
import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  loading: { type: Boolean, default: false },
  kbs: { type: Array, default: () => [] },
  selectedIds: { type: Array, default: () => [] },
})

const emit = defineEmits(['update:modelValue', 'submit'])

const localIds = ref([])

watch(
  () => [props.modelValue, props.selectedIds],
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
    width="420px"
    append-to-body
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div v-if="!kbs.length" class="empty-block">暂无可用知识库</div>
    <div v-else class="session-kb-list">
      <label v-for="kb in kbs" :key="kb.id" class="session-kb-option">
        <input v-model="localIds" type="checkbox" class="kb-check" :value="kb.id" />
        <div class="kb-main">
          <div class="kb-name">{{ kb.name }}</div>
          <div class="kb-meta">{{ kb.embeddingModel }} · {{ kb.embeddingDim }}d</div>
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

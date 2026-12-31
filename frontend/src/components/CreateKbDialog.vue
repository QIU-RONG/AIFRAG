<script setup lang="ts">
import { computed, reactive, watch } from 'vue'
import { ElMessage } from 'element-plus'
import type { KbSpace } from '../types/api'

const props = defineProps<{
  modelValue: boolean
  loading?: boolean
  initialKb?: KbSpace | null
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
  (e: 'submit', payload: { id: string | null; name: string; description?: string }): void
}>()

const isEdit = computed(() => Boolean(props.initialKb?.id))

const form = reactive({
  name: '',
  description: '',
})

watch(
  () => [props.modelValue, props.initialKb] as const,
  ([visible, kb]) => {
    if (visible) {
      form.name = kb?.name || ''
      form.description = kb?.description || ''
    }
  },
  { immediate: true },
)

function close() {
  emit('update:modelValue', false)
}

function submit() {
  const name = form.name.trim()
  if (!name) {
    ElMessage.warning('请输入知识库名称')
    return
  }
  emit('submit', {
    id: props.initialKb?.id || null,
    name,
    description: form.description.trim() || undefined,
  })
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    :title="isEdit ? '编辑知识库' : '新建知识库'"
    width="440px"
    append-to-body
    @update:model-value="emit('update:modelValue', $event)"
  >
    <el-form label-position="top">
      <el-form-item label="名称">
        <el-input
          v-model="form.name"
          maxlength="120"
          placeholder="例如：架构与排错手册"
          @keyup.enter="submit"
        />
      </el-form-item>
      <el-form-item label="描述（可选）">
        <el-input v-model="form.description" type="textarea" :rows="3" maxlength="500" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="close">取消</el-button>
      <el-button type="primary" :loading="loading" @click="submit">
        {{ isEdit ? '保存更改' : '创建知识库' }}
      </el-button>
    </template>
  </el-dialog>
</template>

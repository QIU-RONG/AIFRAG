<script setup>
import { computed, reactive, watch } from 'vue'
import { ElMessage } from 'element-plus'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  loading: { type: Boolean, default: false },
  initialKb: { type: Object, default: null },
})

const emit = defineEmits(['update:modelValue', 'submit'])

const isEdit = computed(() => Boolean(props.initialKb?.id))

const form = reactive({
  name: '',
  description: '',
})

watch(
  () => [props.modelValue, props.initialKb],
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
          placeholder="例如：Java 笔记"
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
        {{ isEdit ? '保存' : '创建' }}
      </el-button>
    </template>
  </el-dialog>
</template>

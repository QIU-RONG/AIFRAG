<script setup>
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { apiRequest, setToken } from '../api'

const emit = defineEmits(['authenticated'])
const mode = ref('login')
const loading = ref(false)
const form = reactive({ username: '', password: '', displayName: '' })

function switchMode(next) {
  mode.value = next
  form.password = ''
}

async function submit() {
  const username = form.username.trim()
  if (!username || !form.password) {
    ElMessage.warning('请填写用户名和密码')
    return
  }
  if (mode.value === 'register') {
    if (username.length < 3) {
      ElMessage.warning('用户名至少 3 位')
      return
    }
    if (form.password.length < 6) {
      ElMessage.warning('密码至少 6 位')
      return
    }
  }
  loading.value = true
  try {
    const body =
      mode.value === 'login'
        ? { username, password: form.password }
        : { username, password: form.password, displayName: form.displayName.trim() || undefined }
    const data = await apiRequest(`/auth/${mode.value}`, { method: 'POST', body, auth: false })
    setToken(data.token)
    ElMessage.success(mode.value === 'login' ? '登录成功' : '注册成功')
    emit('authenticated', data.user)
  } catch (e) {
    ElMessage.error(e.message || '请求失败')
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="auth-page">
    <div class="auth-card">
      <div class="auth-brand">
        <div class="brand-mark">KB</div>
        <div class="auth-title">个人知识库 RAG</div>
      </div>
      <div class="auth-subtitle">
        结构感知切片 · 混合召回 + RRF · 引用溯源 · SSE 流式回答
      </div>
      <form class="auth-form" @submit.prevent="submit">
        <el-input
          v-model="form.username"
          size="large"
          placeholder="用户名"
          autocomplete="username"
          maxlength="32"
        />
        <el-input
          v-if="mode === 'register'"
          v-model="form.displayName"
          size="large"
          placeholder="显示名称（可选）"
          maxlength="64"
        />
        <el-input
          v-model="form.password"
          size="large"
          type="password"
          show-password
          placeholder="密码（至少 6 位）"
          autocomplete="current-password"
          maxlength="64"
          @keyup.enter="submit"
        />
        <el-button type="primary" size="large" native-type="submit" :loading="loading">
          {{ mode === 'login' ? '登录' : '注册并登录' }}
        </el-button>
      </form>
      <div class="auth-switch">
        {{ mode === 'login' ? '还没有账号？' : '已有账号？' }}
        <button type="button" class="link-btn" @click="switchMode(mode === 'login' ? 'register' : 'login')">
          {{ mode === 'login' ? '注册' : '去登录' }}
        </button>
      </div>
    </div>
  </div>
</template>

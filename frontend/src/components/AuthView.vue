<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Moon, Sun } from 'lucide-vue-next'
import BrandLogo from './BrandLogo.vue'
import { useAuthStore } from '../stores/auth'
import { useThemeStore } from '../stores/theme'

const authStore = useAuthStore()
const themeStore = useThemeStore()

const mode = ref<'login' | 'register'>('login')
const loading = ref(false)
const form = reactive({ username: '', password: '', displayName: '' })

function switchMode(next: 'login' | 'register') {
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
    if (mode.value === 'login') {
      await authStore.login(username, form.password)
      ElMessage.success('登录成功')
    } else {
      await authStore.register(username, form.password, form.displayName.trim() || undefined)
      ElMessage.success('注册成功')
    }
  } catch (e: any) {
    ElMessage.error(e?.message || '请求失败')
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="auth-page">
    <header class="auth-topbar">
      <div class="brand-lockup">
        <BrandLogo :size="32" framed />
        <span class="brand-title">CiteVault</span>
      </div>

      <button
        type="button"
        class="ui-btn is-sm is-ghost"
        @click="themeStore.toggle"
      >
        <Sun v-if="themeStore.mode === 'dark'" :size="15" />
        <Moon v-else :size="15" />
        <span>{{ themeStore.mode === 'dark' ? '浅色' : '深色' }}</span>
      </button>
    </header>

    <main class="auth-center">
      <div class="auth-card">
        <div class="auth-card-head">
          <div style="margin-bottom: 14px">
            <BrandLogo :size="44" framed />
          </div>
          <h1 class="auth-card-title">{{ mode === 'login' ? '登录 CiteVault' : '创建 CiteVault 账号' }}</h1>
          <p class="auth-card-sub">
            {{ mode === 'login' ? '进入你的私有溯源知识库工作台' : '上传文档即可构建可核对的个人知识问答库' }}
          </p>
        </div>

        <form class="auth-form" @submit.prevent="submit">
          <div class="auth-field">
            <label for="auth-username">用户名</label>
            <input
              id="auth-username"
              v-model="form.username"
              class="auth-text-input"
              placeholder="输入用户名"
              autocomplete="username"
              maxlength="32"
            />
          </div>

          <div v-if="mode === 'register'" class="auth-field">
            <label for="auth-display">显示名称（可选）</label>
            <input
              id="auth-display"
              v-model="form.displayName"
              class="auth-text-input"
              placeholder="例如：Alex"
              maxlength="64"
            />
          </div>

          <div class="auth-field">
            <label for="auth-password">密码</label>
            <input
              id="auth-password"
              v-model="form.password"
              class="auth-text-input"
              type="password"
              placeholder="至少 6 位字符"
              autocomplete="current-password"
              maxlength="64"
            />
          </div>

          <button
            type="submit"
            class="ui-btn is-primary is-lg is-block"
            style="margin-top: 6px"
            :disabled="loading"
          >
            {{ loading ? '处理中…' : mode === 'login' ? '登录' : '注册并进入' }}
          </button>
        </form>

        <div class="auth-switch">
          {{ mode === 'login' ? '还没有账号？' : '已有账号？' }}
          <button
            type="button"
            class="auth-link"
            @click="switchMode(mode === 'login' ? 'register' : 'login')"
          >
            {{ mode === 'login' ? '立即注册' : '返回登录' }}
          </button>
        </div>
      </div>
    </main>
  </div>
</template>

<script setup>
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { apiRequest, clearToken, getToken } from './api'
import AuthView from './components/AuthView.vue'
import MainView from './components/MainView.vue'

const user = ref(null)
const booting = ref(true)

function logout() {
  clearToken()
  user.value = null
}

function onUnauthorized() {
  user.value = null
}

onMounted(async () => {
  window.addEventListener('aifrag-unauthorized', onUnauthorized)
  if (getToken()) {
    try {
      user.value = await apiRequest('/auth/me')
    } catch {
      clearToken()
      user.value = null
    }
  }
  booting.value = false
})

onBeforeUnmount(() => {
  window.removeEventListener('aifrag-unauthorized', onUnauthorized)
})
</script>

<template>
  <div v-if="booting" class="auth-page">
    <div class="hint">正在加载…</div>
  </div>
  <AuthView v-else-if="!user" @authenticated="(u) => (user = u)" />
  <MainView v-else :user="user" @logout="logout" />
</template>

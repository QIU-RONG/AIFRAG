<script setup lang="ts">
import { onBeforeUnmount, onMounted } from 'vue'
import { useAuthStore } from './stores/auth'
import { useChatStore } from './stores/chat'
import { useKbStore } from './stores/kb'
import AuthView from './components/AuthView.vue'
import BrandLogo from './components/BrandLogo.vue'
import MainWorkspace from './components/MainWorkspace.vue'

const authStore = useAuthStore()
const kbStore = useKbStore()
const chatStore = useChatStore()

function handleLogout() {
  chatStore.reset()
  kbStore.reset()
  authStore.logout()
}

function onUnauthorized() {
  chatStore.reset()
  kbStore.reset()
  authStore.handleUnauthorized()
}

onMounted(async () => {
  window.addEventListener('aifrag-unauthorized', onUnauthorized)
  await authStore.bootstrap()
})

onBeforeUnmount(() => {
  window.removeEventListener('aifrag-unauthorized', onUnauthorized)
})
</script>

<template>
  <div v-if="authStore.booting" class="boot-screen">
    <BrandLogo :size="44" framed />
    <div class="boot-text">正在初始化 CiteVault…</div>
  </div>
  <AuthView v-else-if="!authStore.user" />
  <MainWorkspace v-else @logout="handleLogout" />
</template>

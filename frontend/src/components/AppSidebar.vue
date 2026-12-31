<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  Database,
  LogOut,
  MessageSquare,
  Moon,
  Pencil,
  Plus,
  Search,
  Sun,
  Trash2,
} from 'lucide-vue-next'
import BrandLogo from './BrandLogo.vue'
import { fmtDate } from '../utils/format'
import type { AuthUser, ChatSession, ThemeMode, WorkspaceTab } from '../types/api'

const props = defineProps<{
  user: AuthUser
  activeTab: WorkspaceTab
  kbCount: number
  sessions: ChatSession[]
  activeSessionId: string | null
  streaming: boolean
  themeMode: ThemeMode
}>()

const emit = defineEmits<{
  (e: 'update:activeTab', tab: WorkspaceTab): void
  (e: 'create-session'): void
  (e: 'select-session', id: string): void
  (e: 'rename-session', session: ChatSession): void
  (e: 'delete-session', session: ChatSession): void
  (e: 'toggle-theme'): void
  (e: 'logout'): void
}>()

const sessionFilter = ref('')

const filteredSessions = computed(() => {
  const kw = sessionFilter.value.trim().toLowerCase()
  if (!kw) return props.sessions
  return props.sessions.filter((s) => (s.title || '').toLowerCase().includes(kw))
})

const avatarChar = computed(() =>
  (props.user.displayName || props.user.username || 'U').slice(0, 1).toUpperCase(),
)
</script>

<template>
  <aside class="sidebar">
    <div class="sidebar-top">
      <div class="sidebar-brand-row">
        <div class="brand-lockup">
          <BrandLogo :size="32" framed />
          <div>
            <div class="brand-title">CiteVault</div>
            <div class="brand-sub">溯源知识库</div>
          </div>
        </div>
      </div>

      <div class="nav-switch" role="tablist" aria-label="工作台视图">
        <button
          type="button"
          role="tab"
          class="nav-tab"
          :class="{ active: activeTab === 'chat' }"
          :aria-selected="activeTab === 'chat'"
          @click="emit('update:activeTab', 'chat')"
        >
          <MessageSquare :size="14" />
          <span>问答</span>
        </button>
        <button
          type="button"
          role="tab"
          class="nav-tab"
          :class="{ active: activeTab === 'knowledge' }"
          :aria-selected="activeTab === 'knowledge'"
          @click="emit('update:activeTab', 'knowledge')"
        >
          <Database :size="14" />
          <span>知识库</span>
          <span class="nav-count">{{ kbCount }}</span>
        </button>
      </div>

      <button
        type="button"
        class="ui-btn is-primary is-block"
        :disabled="streaming"
        @click="emit('create-session')"
      >
        <Plus :size="15" />
        <span>新建对话</span>
      </button>
    </div>

    <div class="sidebar-sessions">
      <div class="sidebar-section-head">
        <span class="sidebar-section-label">最近会话</span>
        <span v-if="sessions.length" class="sidebar-section-label">{{ sessions.length }}</span>
      </div>

      <div v-if="sessions.length >= 4" class="ui-input-wrap">
        <span class="ui-input-icon"><Search :size="14" /></span>
        <input
          v-model="sessionFilter"
          type="search"
          class="search-field has-icon"
          placeholder="搜索会话…"
        />
      </div>

      <div v-if="!sessions.length" class="empty-state">
        暂无会话<br />先在「知识库」上传文档，再点击上方新建对话
      </div>
      <div v-else-if="!filteredSessions.length" class="empty-state">没有匹配的会话</div>
      <div v-else class="session-list">
        <div
          v-for="session in filteredSessions"
          :key="session.id"
          class="session-row"
          :class="{ active: activeTab === 'chat' && activeSessionId === session.id }"
          @click="emit('select-session', session.id)"
        >
          <span class="session-row-icon"><MessageSquare :size="14" /></span>
          <div class="session-row-main">
            <div class="session-row-title" :title="session.title">{{ session.title }}</div>
            <div class="session-row-meta">
              {{ fmtDate(session.updatedAt) }} · {{ (session.kbIds || []).length }} 个知识库
            </div>
          </div>
          <div class="session-row-actions">
            <button
              type="button"
              class="icon-btn-clean icon-action edit"
              title="重命名会话"
              @click.stop="emit('rename-session', session)"
            >
              <Pencil :size="13" />
            </button>
            <button
              type="button"
              class="icon-btn-clean icon-action danger"
              title="删除会话"
              @click.stop="emit('delete-session', session)"
            >
              <Trash2 :size="13" />
            </button>
          </div>
        </div>
      </div>
    </div>

    <div class="sidebar-footer">
      <div class="user-chip">
        <div class="user-avatar">{{ avatarChar }}</div>
        <div class="user-label" :title="user.displayName || user.username">
          {{ user.displayName || user.username }}
        </div>
      </div>
      <button
        type="button"
        class="icon-btn-clean icon-action"
        :title="themeMode === 'dark' ? '切换为浅色模式' : '切换为深色模式'"
        @click="emit('toggle-theme')"
      >
        <Sun v-if="themeMode === 'dark'" :size="15" />
        <Moon v-else :size="15" />
      </button>
      <button
        type="button"
        class="icon-btn-clean"
        title="退出登录"
        @click="emit('logout')"
      >
        <LogOut :size="15" />
      </button>
    </div>
  </aside>
</template>

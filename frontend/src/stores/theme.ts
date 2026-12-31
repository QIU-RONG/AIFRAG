import { defineStore } from 'pinia'
import { ref } from 'vue'
import type { ThemeMode } from '../types/api'

const THEME_KEY = 'aifrag_theme'

export const useThemeStore = defineStore('theme', () => {
  const mode = ref<ThemeMode>('dark')

  function applyTheme(next: ThemeMode): void {
    mode.value = next
    const root = document.documentElement
    root.dataset.theme = next
    if (next === 'dark') {
      root.classList.add('dark')
    } else {
      root.classList.remove('dark')
    }
    try {
      localStorage.setItem(THEME_KEY, next)
    } catch {
      // ignore storage errors
    }
  }

  function init(): void {
    let saved: string | null = null
    try {
      saved = localStorage.getItem(THEME_KEY)
    } catch {
      saved = null
    }
    applyTheme(saved === 'light' ? 'light' : 'dark')
  }

  function toggle(): void {
    applyTheme(mode.value === 'dark' ? 'light' : 'dark')
  }

  return { mode, init, applyTheme, toggle }
})

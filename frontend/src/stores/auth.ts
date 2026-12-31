import { defineStore } from 'pinia'
import { ref } from 'vue'
import { apiRequest, clearToken, getToken, setToken } from '../api/client'
import type { AuthResponse, AuthUser } from '../types/api'

export const useAuthStore = defineStore('auth', () => {
  const user = ref<AuthUser | null>(null)
  const booting = ref(true)

  async function bootstrap(): Promise<void> {
    booting.value = true
    if (getToken()) {
      try {
        user.value = await apiRequest<AuthUser>('/auth/me')
      } catch {
        clearToken()
        user.value = null
      }
    }
    booting.value = false
  }

  async function login(username: string, password: string): Promise<AuthUser> {
    const data = await apiRequest<AuthResponse>('/auth/login', {
      method: 'POST',
      body: { username, password },
      auth: false,
    })
    setToken(data.token)
    user.value = data.user
    return data.user
  }

  async function register(username: string, password: string, displayName?: string): Promise<AuthUser> {
    const data = await apiRequest<AuthResponse>('/auth/register', {
      method: 'POST',
      body: { username, password, displayName: displayName || undefined },
      auth: false,
    })
    setToken(data.token)
    user.value = data.user
    return data.user
  }

  function logout(): void {
    clearToken()
    user.value = null
  }

  function handleUnauthorized(): void {
    user.value = null
  }

  return { user, booting, bootstrap, login, register, logout, handleUnauthorized }
})

import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { apiDelete, apiGet, apiPost, apiPut, apiRequest } from '../api/client'
import type { KbDocument, KbSpace, UploadView } from '../types/api'

export const useKbStore = defineStore('kb', () => {
  const kbs = ref<KbSpace[]>([])
  const selectedKbId = ref<string>('')
  const checkedKbIds = ref<string[]>([])
  const docs = ref<KbDocument[]>([])
  const docsLoading = ref(false)
  const uploading = ref(false)
  const uploadProgress = ref('')

  let kbInitDone = false
  let docsRequestSeq = 0
  let pollTimer: number | null = null

  const kbMap = computed<Record<string, KbSpace>>(() =>
    Object.fromEntries(kbs.value.map((k) => [k.id, k])),
  )

  const selectedKb = computed<KbSpace | null>(
    () => kbs.value.find((k) => k.id === selectedKbId.value) || null,
  )

  async function loadKbs(): Promise<void> {
    const list = await apiGet<KbSpace[]>('/kbs')
    kbs.value = list
    checkedKbIds.value = checkedKbIds.value.filter((id) => list.some((k) => k.id === id))
    if (selectedKbId.value && !list.some((k) => k.id === selectedKbId.value)) {
      selectedKbId.value = ''
    }
    if (!selectedKbId.value && list.length) {
      selectedKbId.value = list[0].id
    }
    if (!kbInitDone) {
      if (!checkedKbIds.value.length && list.length) {
        checkedKbIds.value = [selectedKbId.value || list[0].id]
      }
      kbInitDone = true
    }
  }

  async function loadDocs(kbIdOverride?: string): Promise<void> {
    const kbId = kbIdOverride ?? selectedKbId.value
    if (!kbId) {
      docs.value = []
      return
    }
    const seq = ++docsRequestSeq
    docsLoading.value = true
    try {
      const list = await apiGet<KbDocument[]>(`/kbs/${kbId}/documents`)
      if (seq === docsRequestSeq && kbId === selectedKbId.value) {
        docs.value = list
      }
    } catch (e: any) {
      if (e?.status !== 401) ElMessage.error(e?.message || '加载文档失败')
    } finally {
      if (seq === docsRequestSeq) docsLoading.value = false
    }
  }

  async function selectKb(kbId: string): Promise<void> {
    if (selectedKbId.value === kbId) return
    selectedKbId.value = kbId
    docs.value = []
    await loadDocs(kbId)
  }

  async function saveKb(payload: { id?: string | null; name: string; description?: string }): Promise<KbSpace | null> {
    if (payload.id) {
      const updated = await apiPut<KbSpace>(`/kbs/${payload.id}`, {
        name: payload.name,
        description: payload.description,
      })
      await loadKbs()
      ElMessage.success('知识库已更新')
      return updated
    }
    const created = await apiPost<KbSpace>('/kbs', {
      name: payload.name,
      description: payload.description,
    })
    await loadKbs()
    selectedKbId.value = created.id
    if (!checkedKbIds.value.includes(created.id)) {
      checkedKbIds.value.push(created.id)
    }
    await loadDocs(created.id)
    ElMessage.success('知识库已创建')
    return created
  }

  async function deleteKb(kbId: string): Promise<void> {
    await apiDelete(`/kbs/${kbId}`)
    checkedKbIds.value = checkedKbIds.value.filter((id) => id !== kbId)
    if (selectedKbId.value === kbId) {
      selectedKbId.value = ''
      docs.value = []
    }
    await loadKbs()
    if (selectedKbId.value) {
      await loadDocs(selectedKbId.value)
    }
    ElMessage.success('知识库已删除')
  }

  async function uploadFiles(files: File[]): Promise<void> {
    if (!selectedKbId.value) {
      ElMessage.warning('请先选择知识库')
      return
    }
    const list = Array.from(files || [])
    if (!list.length) return
    uploading.value = true
    let okCount = 0
    let infoCount = 0
    const errors: string[] = []
    try {
      for (let i = 0; i < list.length; i++) {
        const file = list[i]
        uploadProgress.value = list.length > 1 ? `${i + 1}/${list.length}` : '上传中…'
        try {
          const form = new FormData()
          form.append('file', file)
          const result = await apiRequest<UploadView>(`/kbs/${selectedKbId.value}/documents`, {
            method: 'POST',
            form,
          })
          if (list.length === 1) {
            if (result.action === 'failed_requires_retry') {
              ElMessage.warning(result.message || '内容已存在但解析失败，请在文档列表中重试')
            } else if (result.action === 'in_progress') {
              ElMessage.info(result.message || '内容已存在，任务正在进行中')
            } else {
              ElMessage.success(result.message || '上传成功')
            }
          } else if (result.action === 'failed_requires_retry' || result.action === 'in_progress') {
            infoCount++
          } else {
            okCount++
          }
        } catch (e: any) {
          errors.push(`${file.name}: ${e?.message || '上传失败'}`)
        }
      }
      if (list.length > 1) {
        if (errors.length === 0) {
          const extra = infoCount ? `，${infoCount} 个已存在` : ''
          ElMessage.success(`批量上传完成：${okCount} 个已入队${extra}`)
        } else {
          ElMessage.warning(`批量上传完成：${okCount} 成功，${errors.length} 失败（${errors[0]}）`)
        }
      } else if (errors.length) {
        ElMessage.error(errors[0])
      }
      await loadDocs()
    } finally {
      uploading.value = false
      uploadProgress.value = ''
    }
  }

  async function retryDoc(doc: KbDocument, reparse: boolean): Promise<void> {
    const result = await apiPost<UploadView>(`/documents/${doc.id}/${reparse ? 'reparse' : 'retry'}`)
    ElMessage.success(result.message || (reparse ? '已重新加入解析队列' : '已重新入队'))
    await loadDocs()
  }

  async function deleteDoc(doc: KbDocument): Promise<void> {
    await apiDelete(`/documents/${doc.id}`)
    ElMessage.success('文档已删除')
    await loadDocs()
  }

  function startPolling(): void {
    stopPolling()
    pollTimer = window.setInterval(() => {
      if (!selectedKbId.value || docsLoading.value) return
      if (docs.value.some((d) => d.parseStatus === 0 || d.parseStatus === 1)) {
        loadDocs()
      }
    }, 2000)
  }

  function stopPolling(): void {
    if (pollTimer !== null) {
      window.clearInterval(pollTimer)
      pollTimer = null
    }
  }

  function reset(): void {
    stopPolling()
    kbs.value = []
    selectedKbId.value = ''
    checkedKbIds.value = []
    docs.value = []
    kbInitDone = false
  }

  return {
    kbs,
    kbMap,
    selectedKbId,
    selectedKb,
    checkedKbIds,
    docs,
    docsLoading,
    uploading,
    uploadProgress,
    loadKbs,
    loadDocs,
    selectKb,
    saveKb,
    deleteKb,
    uploadFiles,
    retryDoc,
    deleteDoc,
    startPolling,
    stopPolling,
    reset,
  }
})

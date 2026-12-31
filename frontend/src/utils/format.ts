export interface DocStatusMeta {
  text: string
  type: 'info' | 'warning' | 'success' | 'danger'
}

export function fmtDate(value?: string | number | Date | null): string {
  if (!value) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  return date.toLocaleString('zh-CN', {
    hour12: false,
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  })
}

export function fmtFileSize(bytes?: number | string | null): string {
  const num = Number(bytes)
  if (!Number.isFinite(num) || num < 0) return '0 B'
  if (num < 1024) return `${num} B`
  if (num < 1024 * 1024) return `${(num / 1024).toFixed(1)} KB`
  return `${(num / (1024 * 1024)).toFixed(2)} MB`
}

export function docStatus(status: number): DocStatusMeta {
  switch (status) {
    case 0:
      return { text: '待解析', type: 'info' }
    case 1:
      return { text: '解析中', type: 'warning' }
    case 2:
      return { text: '已完成', type: 'success' }
    case 3:
      return { text: '失败', type: 'danger' }
    default:
      return { text: '未知', type: 'info' }
  }
}

export function messageStatus(status?: string | null): string {
  switch (status) {
    case 'generating':
      return '生成中'
    case 'cancelled':
      return '已停止'
    case 'failed':
      return '失败'
    default:
      return ''
  }
}

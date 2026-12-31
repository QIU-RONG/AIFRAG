import type { ChatMessage, ChatSession } from '../types/api'

function formatTimestamp(isoOrDate?: string | Date | null): string {
  if (!isoOrDate) return ''
  const date = isoOrDate instanceof Date ? isoOrDate : new Date(isoOrDate)
  if (Number.isNaN(date.getTime())) return String(isoOrDate)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

export function buildExportFilename(title?: string | null, date: Date = new Date()): string {
  const safeTitle =
    String(title || '对话记录')
      .replace(/[\\/:*?"<>|\r\n]+/g, '_')
      .replace(/\s+/g, ' ')
      .trim()
      .slice(0, 60) || '对话记录'
  const d = date instanceof Date && !Number.isNaN(date.getTime()) ? date : new Date()
  const pad = (n: number) => String(n).padStart(2, '0')
  const stamp = `${d.getFullYear()}${pad(d.getMonth() + 1)}${pad(d.getDate())}`
  return `${safeTitle}-${stamp}.md`
}

export interface ExportConversationOptions {
  session?: Pick<ChatSession, 'title'> | null
  kbNames?: string[]
  messages?: ChatMessage[]
  exportedAt?: Date | string
}

export function formatConversationMarkdown({
  session = null,
  kbNames = [],
  messages = [],
  exportedAt = new Date(),
}: ExportConversationOptions = {}): string {
  const title = (session?.title || '未命名会话').trim()
  const lines: string[] = [`# ${title}`, '']
  lines.push(`- **导出时间**：${formatTimestamp(exportedAt)}`)
  if (kbNames && kbNames.length) {
    lines.push(`- **绑定知识库**：${kbNames.join('、')}`)
  }
  lines.push(`- **消息数**：${messages.length}`)
  lines.push('', '---', '')

  if (!messages.length) {
    lines.push('_该会话暂无消息。_')
    return `${lines.join('\n')}\n`
  }

  messages.forEach((msg, idx) => {
    const roleLabel = msg.role === 'user' ? '用户' : '知识库助手'
    const timeStr = msg.createdAt ? ` · ${formatTimestamp(msg.createdAt)}` : ''
    const statusMap: Record<string, string> = {
      cancelled: '（已停止）',
      failed: '（失败）',
      generating: '（生成中）',
    }
    const statusTag = msg.role === 'assistant' && statusMap[msg.status] ? ` ${statusMap[msg.status]}` : ''

    lines.push(`## ${roleLabel}${statusTag}${timeStr}`, '')
    if (msg.content && msg.content.trim()) {
      lines.push(msg.content.trim(), '')
    } else if (msg.errorMsg) {
      lines.push(`> 错误：${msg.errorMsg}`, '')
    }

    if (msg.role === 'assistant' && Array.isArray(msg.citations) && msg.citations.length) {
      lines.push('### 参考来源', '')
      for (const c of msg.citations) {
        const path =
          Array.isArray(c.headingPath) && c.headingPath.length
            ? `（${c.headingPath.join(' / ')}）`
            : ''
        const docName = c.docName || '未知文档'
        lines.push(`- **[${c.index}] ${docName}**${path}`)
        if (c.excerpt) {
          const singleLineExcerpt = String(c.excerpt).replace(/\r?\n+/g, ' ').trim()
          if (singleLineExcerpt) {
            lines.push(`  > ${singleLineExcerpt}`)
          }
        }
      }
      lines.push('')
    }

    if (idx < messages.length - 1) {
      lines.push('---', '')
    }
  })

  return `${lines.join('\n').trimEnd()}\n`
}

export function downloadMarkdown(filename: string, content: string): void {
  const blob = new Blob([content], { type: 'text/markdown;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  window.setTimeout(() => URL.revokeObjectURL(url), 1000)
}

import { describe, expect, it } from 'vitest'
import { docStatus, fmtDate, fmtFileSize, messageStatus } from '../format'

describe('format utils', () => {
  it('formats file sizes across B, KB, and MB', () => {
    expect(fmtFileSize(0)).toBe('0 B')
    expect(fmtFileSize(512)).toBe('512 B')
    expect(fmtFileSize(2048)).toBe('2.0 KB')
    expect(fmtFileSize(1.5 * 1024 * 1024)).toBe('1.50 MB')
    expect(fmtFileSize(-1)).toBe('0 B')
  })

  it('maps document and message statuses safely', () => {
    expect(docStatus(2)).toEqual({ text: '已完成', type: 'success' })
    expect(docStatus(3)).toEqual({ text: '失败', type: 'danger' })
    expect(docStatus(99)).toEqual({ text: '未知', type: 'info' })

    expect(messageStatus('generating')).toBe('生成中')
    expect(messageStatus('cancelled')).toBe('已停止')
    expect(messageStatus('failed')).toBe('失败')
    expect(messageStatus('success')).toBe('')
  })

  it('handles empty and invalid dates cleanly', () => {
    expect(fmtDate(null)).toBe('')
    expect(fmtDate('not-a-date')).toBe('')
    expect(fmtDate('2026-12-30T10:15:00Z')).not.toBe('')
  })
})

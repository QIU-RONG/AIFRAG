import { describe, expect, it } from 'vitest'
import { buildExportFilename, formatConversationMarkdown } from '../export'

describe('export utilities', () => {
  it('sanitizes invalid filename characters and appends date stamp', () => {
    const name = buildExportFilename('部署/排错:A?B*C', new Date('2026-12-31T10:00:00'))
    expect(name).toBe('部署_排错_A_B_C-20261231.md')
  })

  it('formats conversation with citations and heading paths into Markdown', () => {
    const md = formatConversationMarkdown({
      session: { title: '配置排查' },
      kbNames: ['工程手册'],
      exportedAt: new Date('2026-12-31T13:30:00'),
      messages: [
        {
          role: 'user',
          content: 'KB_TOMCAT_BASEDIR 默认值是什么？',
          createdAt: '2026-12-31T13:20:00',
        },
        {
          role: 'assistant',
          status: 'success',
          content: '默认值为 `./data/tomcat` [1]。',
          createdAt: '2026-12-31T13:20:05',
          citations: [
            {
              index: 1,
              docName: 'config.md',
              headingPath: ['运行配置', 'Tomcat'],
              excerpt: 'KB_TOMCAT_BASEDIR 默认 ./data/tomcat\n防止系统清理临时目录',
            },
          ],
        },
      ],
    })

    expect(md).toContain('# 配置排查')
    expect(md).toContain('- **绑定知识库**：工程手册')
    expect(md).toContain('## 用户')
    expect(md).toContain('## 知识库助手')
    expect(md).toContain('### 参考来源')
    expect(md).toContain('- **[1] config.md**（运行配置 / Tomcat）')
    expect(md).toContain('> KB_TOMCAT_BASEDIR 默认 ./data/tomcat 防止系统清理临时目录')
  })

  it('handles empty messages gracefully', () => {
    const md = formatConversationMarkdown({
      session: { title: '空白会话' },
      messages: [],
      exportedAt: new Date('2026-12-31T13:30:00'),
    })
    expect(md).toContain('# 空白会话')
    expect(md).toContain('_该会话暂无消息。_')
  })
})

import { describe, expect, it } from 'vitest'
import { renderMarkdown } from '../markdown'

describe('renderMarkdown', () => {
  it('renders headings, lists, tables, and safe external links', () => {
    const html = renderMarkdown(
      [
        '## 架构概览',
        '',
        '- 第一项 **加粗**',
        '- 链接：[文档](https://example.com/doc)',
        '',
        '| 列1 | 列2 |',
        '| --- | --- |',
        '| A | B |',
      ].join('\n'),
    )

    expect(html).toContain('<h2>架构概览</h2>')
    expect(html).toContain('<strong>加粗</strong>')
    expect(html).toContain('href="https://example.com/doc"')
    expect(html).toContain('target="_blank"')
    expect(html).toContain('rel="noopener noreferrer"')
    expect(html).toContain('<table>')
  })

  it('highlights fenced code blocks and adds copy trigger', () => {
    const html = renderMarkdown('```java\npublic class Demo {}\n```')

    expect(html).toContain('class="code-block"')
    expect(html).toContain('class="code-lang">java</span>')
    expect(html).toContain('data-code-copy="true"')
    expect(html).toContain('hljs-keyword')
  })

  it('converts valid [n] references into clickable buttons without touching code or invalid indices', () => {
    const source = [
      '根据资料 [1] 和 [2]，不支持 [9] 或数组 `arr[1]`。',
      '',
      '```js',
      'const x = arr[1];',
      '```',
    ].join('\n')

    const html = renderMarkdown(source, [{ index: 1 }, { index: 2 }])
    const container = document.createElement('div')
    container.innerHTML = html

    const citeButtons = [...container.querySelectorAll('.inline-cite')]
    expect(citeButtons.map((btn) => btn.getAttribute('data-cite-index'))).toEqual(['1', '2'])
    expect(container.querySelector('p > code')?.textContent).toBe('arr[1]')
    expect(container.querySelector('pre code')?.textContent).toContain('arr[1]')
    expect(container.querySelector('pre .inline-cite')).toBeNull()
  })

  it('sanitizes XSS payloads including raw html and javascript urls', () => {
    const html = renderMarkdown(
      '<script>alert(1)</script><img src=x onerror=alert(2)> [点我](javascript:alert(3))',
    )
    const container = document.createElement('div')
    container.innerHTML = html

    expect(container.querySelector('script')).toBeNull()
    expect(container.querySelector('img')).toBeNull()
    expect(container.querySelector('a')).toBeNull()
  })
})

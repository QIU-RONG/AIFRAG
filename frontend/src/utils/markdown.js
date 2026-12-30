import MarkdownIt from 'markdown-it'
import DOMPurify from 'dompurify'
import hljs from 'highlight.js/lib/core'
import bash from 'highlight.js/lib/languages/bash'
import c from 'highlight.js/lib/languages/c'
import cpp from 'highlight.js/lib/languages/cpp'
import css from 'highlight.js/lib/languages/css'
import dockerfile from 'highlight.js/lib/languages/dockerfile'
import go from 'highlight.js/lib/languages/go'
import java from 'highlight.js/lib/languages/java'
import javascript from 'highlight.js/lib/languages/javascript'
import json from 'highlight.js/lib/languages/json'
import markdown from 'highlight.js/lib/languages/markdown'
import python from 'highlight.js/lib/languages/python'
import rust from 'highlight.js/lib/languages/rust'
import sql from 'highlight.js/lib/languages/sql'
import typescript from 'highlight.js/lib/languages/typescript'
import xml from 'highlight.js/lib/languages/xml'
import yaml from 'highlight.js/lib/languages/yaml'

hljs.registerLanguage('bash', bash)
hljs.registerLanguage('c', c)
hljs.registerLanguage('cpp', cpp)
hljs.registerLanguage('css', css)
hljs.registerLanguage('dockerfile', dockerfile)
hljs.registerLanguage('go', go)
hljs.registerLanguage('java', java)
hljs.registerLanguage('javascript', javascript)
hljs.registerLanguage('json', json)
hljs.registerLanguage('markdown', markdown)
hljs.registerLanguage('python', python)
hljs.registerLanguage('rust', rust)
hljs.registerLanguage('sql', sql)
hljs.registerLanguage('typescript', typescript)
hljs.registerLanguage('xml', xml)
hljs.registerLanguage('yaml', yaml)

const CITE_PATTERN = /\[(\d+)\]/g

function escapeHtml(str) {
  return String(str)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

const md = new MarkdownIt({
  html: false,
  linkify: true,
  breaks: true,
  typographer: false,
})

// Add target="_blank" and rel="noopener noreferrer" to all links.
const defaultLinkOpen =
  md.renderer.rules.link_open ||
  ((tokens, idx, options, env, self) => self.renderToken(tokens, idx, options))

md.renderer.rules.link_open = (tokens, idx, options, env, self) => {
  tokens[idx].attrSet('target', '_blank')
  tokens[idx].attrSet('rel', 'noopener noreferrer')
  return defaultLinkOpen(tokens, idx, options, env, self)
}

// Render fenced code blocks with language badge, highlight.js output, and a copy trigger.
md.renderer.rules.fence = (tokens, idx) => {
  const token = tokens[idx]
  const rawInfo = (token.info || '').trim()
  const langToken = rawInfo ? rawInfo.split(/\s+/)[0].toLowerCase() : ''
  const code = token.content || ''

  let highlighted
  let displayLang = langToken
  if (langToken && hljs.getLanguage(langToken)) {
    try {
      highlighted = hljs.highlight(code, { language: langToken, ignoreIllegals: true }).value
    } catch {
      highlighted = escapeHtml(code)
    }
  } else {
    highlighted = escapeHtml(code)
  }

  const label = displayLang ? escapeHtml(displayLang) : 'text'
  return (
    `<div class="code-block">` +
    `<div class="code-block-head">` +
    `<span class="code-lang">${label}</span>` +
    `<button type="button" class="code-copy-btn" data-code-copy="true">复制</button>` +
    `</div>` +
    `<pre class="hljs"><code>${highlighted}</code></pre>` +
    `</div>`
  )
}

// Convert [n] in plain inline text tokens (skipping links and code tokens) into clickable citation buttons
// when n exists in env.citationIndexSet.
md.core.ruler.after('inline', 'inline_citations', (state) => {
  const validIndices = state.env?.citationIndexSet
  if (!validIndices || validIndices.size === 0) return

  for (const blockToken of state.tokens) {
    if (blockToken.type !== 'inline' || !Array.isArray(blockToken.children)) continue

    const nextChildren = []
    let linkDepth = 0

    for (const child of blockToken.children) {
      if (child.type === 'link_open') {
        linkDepth++
        nextChildren.push(child)
        continue
      }
      if (child.type === 'link_close') {
        linkDepth = Math.max(0, linkDepth - 1)
        nextChildren.push(child)
        continue
      }
      if (child.type !== 'text' || linkDepth > 0 || !child.content.includes('[')) {
        nextChildren.push(child)
        continue
      }

      const text = child.content
      CITE_PATTERN.lastIndex = 0
      let lastIndex = 0
      let match
      let matchedAny = false

      while ((match = CITE_PATTERN.exec(text)) !== null) {
        const num = Number(match[1])
        if (!validIndices.has(num)) continue

        matchedAny = true
        if (match.index > lastIndex) {
          const textToken = new state.Token('text', '', 0)
          textToken.content = text.slice(lastIndex, match.index)
          nextChildren.push(textToken)
        }
        const citeToken = new state.Token('citation_ref', '', 0)
        citeToken.meta = { index: num }
        nextChildren.push(citeToken)
        lastIndex = match.index + match[0].length
      }

      if (!matchedAny) {
        nextChildren.push(child)
      } else if (lastIndex < text.length) {
        const tailToken = new state.Token('text', '', 0)
        tailToken.content = text.slice(lastIndex)
        nextChildren.push(tailToken)
      }
    }

    blockToken.children = nextChildren
  }
})

md.renderer.rules.citation_ref = (tokens, idx) => {
  const num = tokens[idx].meta?.index
  if (!Number.isInteger(num)) return ''
  return `<button type="button" class="inline-cite" data-cite-index="${num}" title="查看引用 [${num}]">[${num}]</button>`
}

const PURIFY_CONFIG = {
  ALLOWED_TAGS: [
    'a',
    'blockquote',
    'br',
    'button',
    'code',
    'del',
    'div',
    'em',
    'h1',
    'h2',
    'h3',
    'h4',
    'h5',
    'h6',
    'hr',
    'li',
    'ol',
    'p',
    'pre',
    'span',
    'strong',
    'table',
    'tbody',
    'td',
    'th',
    'thead',
    'tr',
    'ul',
  ],
  ALLOWED_ATTR: ['class', 'href', 'rel', 'target', 'title', 'type', 'data-cite-index', 'data-code-copy'],
  ALLOW_DATA_ATTR: false,
  ALLOWED_URI_REGEXP: /^(?:(?:https?|mailto):|[^a-z]|[a-z+.-]+(?:[^a-z+.-:]|$))/i,
}

/**
 * Render assistant Markdown safely with syntax highlighting and clickable [n] citation links.
 * @param {string} source Raw markdown text.
 * @param {Array<{index: number}>} [citations] Message citations used to validate [n] links.
 * @returns {string} Sanitized HTML.
 */
export function renderMarkdown(source, citations = []) {
  if (!source) return ''
  const citationIndexSet = new Set(
    (citations || [])
      .map((c) => Number(c?.index))
      .filter((n) => Number.isInteger(n) && n > 0),
  )
  const rawHtml = md.render(String(source), { citationIndexSet })
  return DOMPurify.sanitize(rawHtml, PURIFY_CONFIG)
}

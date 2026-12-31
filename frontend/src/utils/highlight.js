function escapeRegExp(str) {
  return String(str).replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}

/**
 * Split plain text into safe render segments for Vue template highlighting (no v-html).
 * @param {string} text
 * @param {string[]} [keywords]
 * @returns {Array<{ text: string, matched: boolean }>}
 */
export function splitHighlightSegments(text, keywords = []) {
  const source = text == null ? '' : String(text)
  if (!source) return []

  const cleaned = [...new Set(
    (keywords || [])
      .map((kw) => String(kw || '').trim())
      .filter((kw) => kw.length >= 2),
  )].sort((a, b) => b.length - a.length)

  if (!cleaned.length) {
    return [{ text: source, matched: false }]
  }

  const regex = new RegExp(`(${cleaned.map(escapeRegExp).join('|')})`, 'gi')
  const segments = []
  let lastIndex = 0
  let match

  while ((match = regex.exec(source)) !== null) {
    if (match.index > lastIndex) {
      segments.push({ text: source.slice(lastIndex, match.index), matched: false })
    }
    segments.push({ text: match[0], matched: true })
    lastIndex = match.index + match[0].length
  }

  if (lastIndex < source.length) {
    segments.push({ text: source.slice(lastIndex), matched: false })
  }

  return segments.length ? segments : [{ text: source, matched: false }]
}

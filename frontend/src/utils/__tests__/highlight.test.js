import { describe, expect, it } from 'vitest'
import { splitHighlightSegments } from '../highlight'

describe('splitHighlightSegments', () => {
  it('returns plain segment when keywords are empty or too short', () => {
    expect(splitHighlightSegments('hello world', [])).toEqual([
      { text: 'hello world', matched: false },
    ])
    expect(splitHighlightSegments('hello world', ['a', ' '])).toEqual([
      { text: 'hello world', matched: false },
    ])
    expect(splitHighlightSegments('', ['hello'])).toEqual([])
  })

  it('matches case-insensitively and prefers longer overlapping keywords', () => {
    const segments = splitHighlightSegments(
      '配置 KB_TOMCAT_BASEDIR 和 kb_tomcat 参数',
      ['kb_tomcat', 'KB_TOMCAT_BASEDIR'],
    )

    expect(segments).toEqual([
      { text: '配置 ', matched: false },
      { text: 'KB_TOMCAT_BASEDIR', matched: true },
      { text: ' 和 ', matched: false },
      { text: 'kb_tomcat', matched: true },
      { text: ' 参数', matched: false },
    ])
  })

  it('escapes regex metacharacters safely', () => {
    const segments = splitHighlightSegments(
      '使用 C++ 访问 /api/eval/retrieve?a=1',
      ['C++', '/api/eval/retrieve'],
    )

    expect(segments.filter((s) => s.matched).map((s) => s.text)).toEqual([
      'C++',
      '/api/eval/retrieve',
    ])
  })
})

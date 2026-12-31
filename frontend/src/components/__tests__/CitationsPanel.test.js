import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import CitationsPanel from '../CitationsPanel.vue'

const apiGetMock = vi.fn()

vi.mock('../../api', () => ({
  apiGet: (...args) => apiGetMock(...args),
}))

describe('CitationsPanel component', () => {
  beforeEach(() => {
    apiGetMock.mockReset()
  })

  it('highlights keywords, loads full parent chunk on demand, and caches repeated expands', async () => {
    apiGetMock.mockResolvedValue({
      id: '900',
      content: '完整父切片内容：配置 KB_TOMCAT_BASEDIR 可避免临时目录被系统清理。',
    })

    const wrapper = mount(CitationsPanel, {
      props: {
        keywords: ['KB_TOMCAT_BASEDIR'],
        citations: [
          {
            index: 1,
            docName: 'config.md',
            chunkId: '901',
            parentChunkId: '900',
            headingPath: ['运行配置', 'Tomcat'],
            excerpt: '推荐设置 KB_TOMCAT_BASEDIR 环境变量。',
            parentTokenCount: 280,
            vecScore: 0.812,
            kwScore: 1.0,
          },
          {
            index: 2,
            docName: 'old.md',
            chunkId: '902',
            parentChunkId: '903',
            sourceDeleted: true,
            excerpt: '已删除文档的历史快照。',
          },
        ],
      },
    })

    const excerptMarks = wrapper.findAll('.citation-excerpt mark.cite-mark')
    expect(excerptMarks).toHaveLength(1)
    expect(excerptMarks[0].text()).toBe('KB_TOMCAT_BASEDIR')

    // Deleted source should show deleted badge and no expand button
    expect(wrapper.text()).toContain('原文档已删除')
    const expandButtons = wrapper.findAll('.citation-expand-btn')
    expect(expandButtons).toHaveLength(1)

    await expandButtons[0].trigger('click')
    await flushPromises()
    expect(apiGetMock).toHaveBeenCalledTimes(1)
    expect(apiGetMock).toHaveBeenCalledWith('/documents/chunks/900')
    expect(wrapper.find('.citation-parent-content').text()).toContain('可避免临时目录被系统清理')
    expect(wrapper.find('.citation-parent-content mark.cite-mark').text()).toBe('KB_TOMCAT_BASEDIR')

    // Collapse then expand again -> should reuse client cache without extra API call
    await expandButtons[0].trigger('click')
    expect(wrapper.find('.citation-parent-box').exists()).toBe(false)
    await expandButtons[0].trigger('click')
    await flushPromises()
    expect(apiGetMock).toHaveBeenCalledTimes(1)
    expect(wrapper.find('.citation-parent-box').exists()).toBe(true)
  })
})

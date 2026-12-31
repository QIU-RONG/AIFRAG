import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import CitationsDrawer from '../CitationsDrawer.vue'

const apiGetMock = vi.fn()

vi.mock('../../api/client', () => ({
  apiGet: (...args: unknown[]) => apiGetMock(...args),
}))

describe('CitationsDrawer component', () => {
  beforeEach(() => {
    apiGetMock.mockReset()
  })

  it('highlights keywords, loads parent chunk with caching, and emits close', async () => {
    apiGetMock.mockResolvedValue({
      id: '900',
      docId: '20',
      kbId: '10',
      docName: 'config.md',
      chunkType: 0,
      headingPath: ['运行配置'],
      tokenCount: 280,
      content: '完整父切片内容：配置 KB_TOMCAT_BASEDIR 可避免临时目录被系统清理。',
    })

    const wrapper = mount(CitationsDrawer, {
      props: {
        keywords: ['KB_TOMCAT_BASEDIR'],
        activeCitationIndex: null,
        highlightSeq: 0,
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

    expect(wrapper.text()).toContain('原文档已删除')
    const expandButtons = wrapper.findAll('.citation-expand-btn')
    expect(expandButtons).toHaveLength(1)

    await expandButtons[0].trigger('click')
    await flushPromises()
    expect(apiGetMock).toHaveBeenCalledTimes(1)
    expect(apiGetMock).toHaveBeenCalledWith('/documents/chunks/900')
    expect(wrapper.find('.citation-parent-content mark.cite-mark').text()).toBe('KB_TOMCAT_BASEDIR')

    await expandButtons[0].trigger('click')
    expect(wrapper.find('.citation-parent-box').exists()).toBe(false)
    await expandButtons[0].trigger('click')
    await flushPromises()
    expect(apiGetMock).toHaveBeenCalledTimes(1)

    await wrapper.find('.drawer-header .icon-action').trigger('click')
    expect(wrapper.emitted('close')).toHaveLength(1)
  })
})

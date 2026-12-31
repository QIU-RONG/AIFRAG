import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import KnowledgeWorkspace from '../KnowledgeWorkspace.vue'

const globalStubs = {
  'el-tag': { template: '<span class="el-tag-stub"><slot /></span>' },
}

describe('KnowledgeWorkspace component', () => {
  it('filters documents at >= 4 items, emits inspect-doc for completed docs, and starts chat with KB', async () => {
    const docs = [
      { id: 'd1', kbId: 'k1', fileName: 'alpha.md', fileExt: 'md', fileSize: 1024, chunkCount: 6, parseStatus: 2, retryCount: 0 },
      { id: 'd2', kbId: 'k1', fileName: 'beta.pdf', fileExt: 'pdf', fileSize: 2048, chunkCount: 0, parseStatus: 1, retryCount: 0 },
      { id: 'd3', kbId: 'k1', fileName: 'gamma.docx', fileExt: 'docx', fileSize: 4096, chunkCount: 4, parseStatus: 2, retryCount: 0 },
      { id: 'd4', kbId: 'k1', fileName: 'delta.txt', fileExt: 'txt', fileSize: 512, chunkCount: 2, parseStatus: 2, retryCount: 0 },
    ]
    const wrapper = mount(KnowledgeWorkspace, {
      props: {
        kbs: [{ id: 'k1', name: '工程库', description: '架构文档', embeddingModel: 'bge-m3', embeddingDim: 1024 }],
        selectedKbId: 'k1',
        docs,
        uploading: false,
        uploadProgress: '',
      },
      global: { stubs: globalStubs },
    })

    expect(wrapper.text()).toContain('文档 4')
    expect(wrapper.text()).toContain('已完成 3')
    expect(wrapper.text()).toContain('总切片 12')

    const searchInput = wrapper.find('.doc-toolbar .search-field')
    expect(searchInput.exists()).toBe(true)

    await searchInput.setValue('alpha')
    expect(wrapper.findAll('.doc-item')).toHaveLength(1)
    const inspectBtn = wrapper.findAll('.doc-item .doc-row-actions button').find((b) => b.text() === '切片')
    expect(inspectBtn?.exists()).toBe(true)
    await inspectBtn!.trigger('click')
    expect(wrapper.emitted('inspect-doc')?.[0]?.[0]?.id).toBe('d1')

    await searchInput.setValue('beta')
    const betaInspect = wrapper.findAll('.doc-item .doc-row-actions button').find((b) => b.text() === '切片')
    expect(betaInspect).toBeUndefined()

    const chatBtn = wrapper.findAll('button').find((b) => b.text().includes('用此知识库发起问答'))
    await chatBtn!.trigger('click')
    expect(wrapper.emitted('start-chat-with-kb')?.[0]).toEqual(['k1'])
  })
})

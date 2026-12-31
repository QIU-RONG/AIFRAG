import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import KbSidebar from '../KbSidebar.vue'

const globalStubs = {
  'el-tag': { template: '<span class="el-tag-stub"><slot /></span>' },
}

describe('KbSidebar component', () => {
  it('shows search filter at >= 4 docs/sessions and emits inspect-doc only for completed docs', async () => {
    const docs = [
      { id: 'd1', fileName: 'alpha.md', fileSize: 1024, chunkCount: 6, parseStatus: 2, retryCount: 0 },
      { id: 'd2', fileName: 'beta.pdf', fileSize: 2048, chunkCount: 0, parseStatus: 1, retryCount: 0 },
      { id: 'd3', fileName: 'gamma.docx', fileSize: 4096, chunkCount: 4, parseStatus: 2, retryCount: 0 },
      { id: 'd4', fileName: 'delta.txt', fileSize: 512, chunkCount: 2, parseStatus: 2, retryCount: 0 },
    ]
    const sessions = [
      { id: 's1', title: '架构讨论', kbIds: ['k1'], updatedAt: '2026-12-31T10:00:00Z' },
      { id: 's2', title: '部署排查', kbIds: ['k1'], updatedAt: '2026-12-31T11:00:00Z' },
      { id: 's3', title: '性能调优', kbIds: ['k1'], updatedAt: '2026-12-31T12:00:00Z' },
      { id: 's4', title: '备份恢复', kbIds: ['k1'], updatedAt: '2026-12-31T13:00:00Z' },
    ]

    const wrapper = mount(KbSidebar, {
      props: {
        user: { username: 'alice', displayName: 'Alice' },
        kbs: [{ id: 'k1', name: '工程库', embeddingModel: 'bge-m3', embeddingDim: 1024 }],
        selectedKbId: 'k1',
        checkedKbIds: ['k1'],
        docs,
        sessions,
        activeSessionId: 's1',
      },
      global: { stubs: globalStubs },
    })

    // Both filter inputs appear when items >= 4
    const filters = wrapper.findAll('.side-filter-input')
    expect(filters).toHaveLength(2)

    // Filter documents to "alpha"
    await filters[0].setValue('alpha')
    expect(wrapper.findAll('.doc-item')).toHaveLength(1)
    const inspectBtn = wrapper.findAll('.doc-item .doc-actions button').find((b) => b.text() === '切片')
    expect(inspectBtn?.exists()).toBe(true)
    await inspectBtn.trigger('click')
    expect(wrapper.emitted('inspect-doc')?.[0]?.[0]?.id).toBe('d1')

    // Parsing doc should not show inspect button
    await filters[0].setValue('beta')
    expect(wrapper.findAll('.doc-item')).toHaveLength(1)
    const betaInspectBtn = wrapper.findAll('.doc-item .doc-actions button').find((b) => b.text() === '切片')
    expect(betaInspectBtn).toBeUndefined()

    // Filter sessions to "排查"
    await filters[1].setValue('排查')
    expect(wrapper.findAll('.session-item')).toHaveLength(1)
    await wrapper.find('.session-item .icon-btn.edit').trigger('click')
    expect(wrapper.emitted('rename-session')?.[0]?.[0]?.id).toBe('s2')
  })
})

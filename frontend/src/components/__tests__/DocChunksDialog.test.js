import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import DocChunksDialog from '../DocChunksDialog.vue'

const apiGetMock = vi.fn()

vi.mock('../../api', () => ({
  apiGet: (...args) => apiGetMock(...args),
}))

const globalStubs = {
  'el-dialog': {
    props: ['modelValue', 'title'],
    template: '<div v-if="modelValue" class="el-dialog-stub"><div class="dialog-title">{{ title }}</div><slot /><slot name="footer" /></div>',
  },
  'el-tag': { template: '<span class="el-tag-stub"><slot /></span>' },
  'el-button': {
    emits: ['click'],
    template: '<button @click="$emit(\'click\', $event)"><slot /></button>',
  },
}

describe('DocChunksDialog component', () => {
  beforeEach(() => {
    apiGetMock.mockReset()
  })

  it('loads document chunks, filters by parent/child type, and highlights search keyword', async () => {
    apiGetMock.mockResolvedValue({
      docId: '42',
      kbId: '10',
      fileName: 'architecture.md',
      parseStatus: 2,
      parentCount: 1,
      childCount: 2,
      totalTokens: 480,
      chunks: [
        {
          id: '100',
          parentChunkId: null,
          chunkType: 0,
          chunkIndex: 0,
          headingPath: ['存储设计'],
          content: '父切片总览：使用 PostgreSQL 与 pgvector 扩展保存向量。',
          tokenCount: 480,
        },
        {
          id: '101',
          parentChunkId: '100',
          chunkType: 1,
          chunkIndex: 1,
          headingPath: ['存储设计', '索引'],
          content: '子切片 1：pgvector HNSW 索引与 iterative_scan 配置。',
          tokenCount: 240,
        },
        {
          id: '102',
          parentChunkId: '100',
          chunkType: 1,
          chunkIndex: 2,
          headingPath: ['存储设计', '缓存'],
          content: '子切片 2：Redis 滑动窗口与限流脚本。',
          tokenCount: 240,
        },
      ],
    })

    const wrapper = mount(DocChunksDialog, {
      props: {
        modelValue: false,
        doc: { id: '42', fileName: 'architecture.md' },
      },
      global: { stubs: globalStubs },
    })

    await wrapper.setProps({ modelValue: true })
    await flushPromises()

    expect(apiGetMock).toHaveBeenCalledWith('/documents/42/chunks')
    expect(wrapper.findAll('.chunk-card')).toHaveLength(3)
    expect(wrapper.text()).toContain('父切片 1')
    expect(wrapper.text()).toContain('子切片 2')
    expect(wrapper.text()).toContain('估算正文 480 tokens')

    // Filter to parent chunks only
    const parentTab = wrapper.findAll('.chunks-tabs button').find((b) => b.text().includes('父切片'))
    await parentTab.trigger('click')
    expect(wrapper.findAll('.chunk-card')).toHaveLength(1)

    // Back to all and search for "pgvector"
    const allTab = wrapper.findAll('.chunks-tabs button').find((b) => b.text().includes('全部'))
    await allTab.trigger('click')
    await wrapper.find('.chunks-search').setValue('pgvector')

    expect(wrapper.findAll('.chunk-card')).toHaveLength(2)
    const marks = wrapper.findAll('.chunk-card-content mark.cite-mark')
    expect(marks.length).toBeGreaterThanOrEqual(2)
    expect(marks[0].text().toLowerCase()).toBe('pgvector')
  })
})

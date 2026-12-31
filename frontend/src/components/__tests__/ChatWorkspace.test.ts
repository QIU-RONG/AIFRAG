import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ChatWorkspace from '../ChatWorkspace.vue'
import type { ChatMessage } from '../../types/api'

const globalStubs = {
  'el-tag': { template: '<span class="el-tag-stub"><slot /></span>' },
  'el-button': {
    props: ['disabled', 'type'],
    emits: ['click'],
    template:
      '<button class="el-button-stub" :disabled="disabled" @click="$emit(\'click\', $event)"><slot /></button>',
  },
}

describe('ChatWorkspace component', () => {
  it('renders markdown citations and emits select-citation, export-markdown, toggle-citations, and edit-session-kbs', async () => {
    const assistantMsg: ChatMessage = {
      id: 'm2',
      role: 'assistant',
      status: 'success',
      content: '默认值是 `./data/tomcat` [1]。',
      citations: [{ index: 1, docName: 'config.md', excerpt: 'KB_TOMCAT_BASEDIR' }],
      totalMs: 420,
      firstTokenMs: 120,
    }
    const wrapper = mount(ChatWorkspace, {
      props: {
        activeSession: { id: 's1', title: '部署排查', kbIds: ['k1'] },
        sessionKbNames: ['运维手册'],
        messages: [
          { id: 'm1', role: 'user', status: 'success', content: '默认值是什么？', createdAt: '2026-12-31T10:00:00Z' },
          assistantMsg,
        ],
        question: '继续追问',
        canSend: true,
        streaming: false,
        citationsOpen: true,
        citationCount: 1,
        selectedCitationMessageId: 'm2',
        activeCitationIndex: null,
      },
      global: { stubs: globalStubs },
    })

    const inlineCite = wrapper.find('.inline-cite[data-cite-index="1"]')
    expect(inlineCite.exists()).toBe(true)
    await inlineCite.trigger('click')
    expect(wrapper.emitted('select-citation')?.[0]?.[0]).toEqual({
      message: assistantMsg,
      citationIndex: 1,
    })

    const editBtn = wrapper.findAll('button').find((b) => b.text().includes('调整知识库'))
    await editBtn!.trigger('click')
    expect(wrapper.emitted('edit-session-kbs')).toHaveLength(1)

    const exportBtn = wrapper.findAll('button').find((b) => b.text().includes('导出 MD'))
    await exportBtn!.trigger('click')
    expect(wrapper.emitted('export-markdown')).toHaveLength(1)

    const toggleBtn = wrapper.findAll('button').find((b) => b.text().includes('引用 (1)'))
    await toggleBtn!.trigger('click')
    expect(wrapper.emitted('toggle-citations')).toHaveLength(1)
  })

  it('triggers quick prompt on empty session, sends on Enter, and shows stop button while streaming', async () => {
    const wrapper = mount(ChatWorkspace, {
      props: {
        activeSession: { id: 's1', title: '新对话', kbIds: ['k1'] },
        sessionKbNames: ['知识库A'],
        messages: [],
        question: '你好',
        canSend: true,
        streaming: false,
        citationsOpen: false,
        citationCount: 0,
        selectedCitationMessageId: null,
        activeCitationIndex: null,
      },
      global: { stubs: globalStubs },
    })

    const quickCard = wrapper.find('.quick-prompt-card')
    expect(quickCard.exists()).toBe(true)
    await quickCard.trigger('click')
    expect(wrapper.emitted('send')?.[0]?.[0]).toContain('核心架构')

    const textarea = wrapper.find('.composer-textarea')
    await textarea.trigger('keydown', { key: 'Enter', shiftKey: true })
    expect(wrapper.emitted('send')).toHaveLength(1)

    await textarea.trigger('keydown', { key: 'Enter', shiftKey: false })
    expect(wrapper.emitted('send')).toHaveLength(2)

    await wrapper.setProps({ streaming: true, canSend: false })
    const stopBtn = wrapper.findAll('button').find((b) => b.text().includes('停止生成'))
    expect(stopBtn?.exists()).toBe(true)
    await stopBtn!.trigger('click')
    expect(wrapper.emitted('stop')).toHaveLength(1)
  })
})

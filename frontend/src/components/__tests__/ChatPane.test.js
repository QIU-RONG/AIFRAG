import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ChatPane from '../ChatPane.vue'

const globalStubs = {
  'el-tag': { template: '<span class="el-tag-stub"><slot /></span>' },
  'el-button': {
    props: ['disabled', 'type'],
    emits: ['click'],
    template: '<button class="el-button-stub" :disabled="disabled" @click="$emit(\'click\', $event)"><slot /></button>',
  },
  'el-input': {
    props: ['modelValue', 'disabled'],
    emits: ['update:modelValue', 'keydown'],
    template:
      '<textarea class="el-input-stub" :value="modelValue" :disabled="disabled" @input="$emit(\'update:modelValue\', $event.target.value)" @keydown="$emit(\'keydown\', $event)" />',
  },
}

describe('ChatPane component', () => {
  it('renders markdown citations and emits select-citation, export-markdown, and edit-session-kbs', async () => {
    const assistantMsg = {
      id: 'm2',
      role: 'assistant',
      status: 'success',
      content: '默认值是 `./data/tomcat` [1]。',
      citations: [{ index: 1, docName: 'config.md', excerpt: 'KB_TOMCAT_BASEDIR' }],
      totalMs: 420,
      firstTokenMs: 120,
    }
    const wrapper = mount(ChatPane, {
      props: {
        activeSession: { id: 's1', title: '部署排查' },
        sessionKbNames: ['运维手册'],
        messages: [
          { id: 'm1', role: 'user', content: '默认值是什么？', createdAt: '2026-12-31T10:00:00Z' },
          assistantMsg,
        ],
        question: '继续追问',
        canSend: true,
        streaming: false,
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

    await wrapper.find('.kb-edit-trigger').trigger('click')
    expect(wrapper.emitted('edit-session-kbs')).toHaveLength(1)

    const exportBtn = wrapper.findAll('button').find((b) => b.text().includes('导出 MD'))
    expect(exportBtn?.exists()).toBe(true)
    await exportBtn.trigger('click')
    expect(wrapper.emitted('export-markdown')).toHaveLength(1)
  })

  it('sends on Enter, keeps newline on Shift+Enter, and switches to stop button while streaming', async () => {
    const wrapper = mount(ChatPane, {
      props: {
        activeSession: { id: 's1', title: '测试会话' },
        sessionKbNames: ['知识库A'],
        messages: [],
        question: '你好',
        canSend: true,
        streaming: false,
      },
      global: { stubs: globalStubs },
    })

    const textarea = wrapper.find('.el-input-stub')
    await textarea.trigger('keydown', { key: 'Enter', shiftKey: true })
    expect(wrapper.emitted('send')).toBeFalsy()

    await textarea.trigger('keydown', { key: 'Enter', shiftKey: false })
    expect(wrapper.emitted('send')).toHaveLength(1)

    await wrapper.setProps({ streaming: true, canSend: false })
    const stopBtn = wrapper.findAll('button').find((b) => b.text().includes('停止生成'))
    expect(stopBtn?.exists()).toBe(true)
    await stopBtn.trigger('click')
    expect(wrapper.emitted('stop')).toHaveLength(1)
  })
})

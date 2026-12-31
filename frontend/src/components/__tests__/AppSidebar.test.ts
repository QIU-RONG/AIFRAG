import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import AppSidebar from '../AppSidebar.vue'

describe('AppSidebar component', () => {
  it('switches workspace tabs, filters sessions at >= 4 items, and toggles theme', async () => {
    const sessions = [
      { id: 's1', title: '架构讨论', kbIds: ['k1'], updatedAt: '2026-12-31T10:00:00Z' },
      { id: 's2', title: '部署排查', kbIds: ['k1'], updatedAt: '2026-12-31T11:00:00Z' },
      { id: 's3', title: '性能调优', kbIds: ['k1'], updatedAt: '2026-12-31T12:00:00Z' },
      { id: 's4', title: '备份恢复', kbIds: ['k1'], updatedAt: '2026-12-31T13:00:00Z' },
    ]
    const wrapper = mount(AppSidebar, {
      props: {
        user: { id: 'u1', username: 'alice', displayName: 'Alice' },
        activeTab: 'chat',
        kbCount: 2,
        sessions,
        activeSessionId: 's1',
        streaming: false,
        themeMode: 'dark',
      },
    })

    const kbTab = wrapper.findAll('.nav-tab').find((b) => b.text().includes('知识库'))
    await kbTab!.trigger('click')
    expect(wrapper.emitted('update:activeTab')?.[0]).toEqual(['knowledge'])

    const filter = wrapper.find('.search-field')
    expect(filter.exists()).toBe(true)
    await filter.setValue('排查')
    expect(wrapper.findAll('.session-row')).toHaveLength(1)

    await wrapper.find('.session-row .icon-action.edit').trigger('click')
    expect(wrapper.emitted('rename-session')?.[0]?.[0]?.id).toBe('s2')

    const themeBtn = wrapper.find('.sidebar-footer .icon-action')
    await themeBtn.trigger('click')
    expect(wrapper.emitted('toggle-theme')).toHaveLength(1)
  })
})

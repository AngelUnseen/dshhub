/** @vitest-environment jsdom */
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createInstance } from 'i18next'
import { I18nextProvider } from 'react-i18next'
import zh from '@/i18n/locales/zh.json'
import { PluginIndexConfigDialog } from './plugin-index-config-dialog'

const indexUrl = 'https://hub.example.com/dsh/index.json'

const indexSource = vi.hoisted(() => ({
  current: {} as { data?: string; isPending?: boolean; isError?: boolean; refetch?: () => void },
}))
const hookArgs = vi.hoisted(() => ({ current: [] as unknown[] }))
vi.mock('./plugin-index-queries', () => ({
  usePluginIndexUrl: (args?: unknown) => {
    hookArgs.current.push(args)
    return indexSource.current
  },
}))
// jsdom 没有 Clipboard API，`execCommand` 也未实现；这里只关心复制到的内容。
const clipboard = vi.hoisted(() => ({ copy: vi.fn() }))
vi.mock('@/shared/lib/clipboard', () => ({
  useCopyToClipboard: () => [false, async (text: string) => { clipboard.copy(text) }],
}))

const prompt = zh.plugin.pages.indexAgentPrompt.replace('{{url}}', indexUrl)
/** 多段提示词在 DOM 里按空白归一化后再比对，换行不参与文本匹配。 */
const promptText = prompt.replace(/\s+/g, ' ').trim()

async function mount(language = 'zh') {
  const i18n = createInstance()
  await i18n.init({
    lng: language,
    resources: { zh: { translation: zh } },
    interpolation: { escapeValue: false },
  })
  render(<I18nextProvider i18n={i18n}><PluginIndexConfigDialog /></I18nextProvider>)
  fireEvent.click(screen.getByRole('button', { name: zh.plugin.pages.indexConfig }))
}

describe('PluginIndexConfigDialog', () => {
  afterEach(() => {
    cleanup()
    clipboard.copy.mockReset()
    hookArgs.current = []
    indexSource.current = { data: indexUrl, isPending: false, isError: false }
  })

  it('弹窗关闭时不探测索引地址，打开后才发起探测', async () => {
    const i18n = createInstance()
    await i18n.init({ lng: 'zh', resources: { zh: { translation: zh } }, interpolation: { escapeValue: false } })
    render(<I18nextProvider i18n={i18n}><PluginIndexConfigDialog /></I18nextProvider>)

    expect(hookArgs.current.at(-1)).toEqual({ enabled: false })
    expect(screen.queryByRole('dialog')).toBeNull()

    fireEvent.click(screen.getByRole('button', { name: zh.plugin.pages.indexConfig }))
    expect(hookArgs.current.at(-1)).toEqual({ enabled: true })
    expect(screen.getByRole('dialog')).toBeTruthy()
  })

  it('手动配置展示索引地址、可复制，并把三步说明竖排', async () => {
    await mount()

    expect(screen.getByText(zh.plugin.pages.indexManualLead)).toBeTruthy()
    expect(screen.getByText(indexUrl)).toBeTruthy()
    for (const step of [1, 2, 3]) expect(screen.getByText(zh.plugin.pages[`indexStep${step}` as 'indexStep1'])).toBeTruthy()

    fireEvent.click(screen.getByRole('button', { name: zh.plugin.pages.copy }))
    expect(clipboard.copy).toHaveBeenCalledWith(indexUrl)
  })

  it('Agent 配置展示带索引地址的提示词，复制的是提示词而不是地址', async () => {
    await mount()

    fireEvent.click(screen.getByRole('tab', { name: zh.plugin.pages.indexTabAgent }))
    expect(screen.getByText(promptText)).toBeTruthy()
    // 提示词里必须带真实地址：Agent 拿不到地址就无从配置。
    expect(prompt).toContain(indexUrl)

    fireEvent.click(screen.getByRole('button', { name: zh.plugin.pages.indexAgentCopy }))
    expect(clipboard.copy).toHaveBeenCalledWith(prompt)
  })

  it('地址探测失败时不给可复制的链接与提示词，只给错误与重试', async () => {
    const refetch = vi.fn()
    indexSource.current = { data: undefined, isPending: false, isError: true, refetch }
    await mount()

    expect(screen.getByText(zh.plugin.pages.indexUnavailable)).toBeTruthy()
    expect(screen.queryByText(zh.plugin.pages.indexTabManual)).toBeNull()
    expect(screen.queryByRole('button', { name: zh.plugin.pages.copy })).toBeNull()

    fireEvent.click(screen.getByRole('button', { name: zh.plugin.labels.retry }))
    expect(refetch).toHaveBeenCalledTimes(1)
  })

  it('探测未返回时只显示加载态，不提前给地址', async () => {
    indexSource.current = { data: undefined, isPending: true, isError: false }
    await mount()

    expect(screen.getByText(zh.common.loading)).toBeTruthy()
    expect(screen.queryByText(indexUrl)).toBeNull()
    expect(screen.queryByText(zh.plugin.pages.indexStep1)).toBeNull()
  })
})

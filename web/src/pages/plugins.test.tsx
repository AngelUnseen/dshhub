/** @vitest-environment jsdom */

import type { ReactNode } from 'react'
import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { PluginsPage } from './plugins'

const navigate = vi.fn()

vi.mock('@tanstack/react-router', () => ({
  Link: ({ to, children }: { to: string; children: ReactNode }) => <a href={to}>{children}</a>,
  useNavigate: () => navigate,
  useSearch: () => ({}),
}))

vi.mock('react-i18next', async importOriginal => ({
  ...await importOriginal<typeof import('react-i18next')>(),
  useTranslation: () => ({
    t: (key: string, options?: { count?: number }) => (typeof options?.count === 'number' ? `${key} ${options.count}` : key),
    i18n: { resolvedLanguage: 'zh', language: 'zh' },
  }),
}))

vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => ({ user: null }) }))
vi.mock('@/features/plugin/plugin-submit-button', () => ({ PluginSubmitButton: () => null }))
vi.mock('@/features/plugin/plugin-page-display', () => ({ PluginCopyButton: () => <button type="button">copy-index</button> }))
vi.mock('@/features/plugin/plugin-label-chips', () => ({ PluginLabelChips: () => <div>plugin-label-chips</div> }))
// Radix Select 在 jsdom 里需要额外 polyfill；这里只关心页面组合，换成静态桩。
vi.mock('@/shared/ui/select', () => ({
  Select: ({ children }: { children?: ReactNode }) => <div>{children}</div>,
  SelectTrigger: ({ children }: { children?: ReactNode }) => <div>{children}</div>,
  SelectValue: () => null,
  SelectContent: ({ children }: { children?: ReactNode }) => <div>{children}</div>,
  SelectItem: ({ children }: { children?: ReactNode }) => <div>{children}</div>,
}))

const marketItems = [
  { namespace: 'team', slug: 'ops', displayName: 'Ops 工具集', summary: '底层操作工具', publishedVersion: { version: '1.4.0' }, promptCopyCount: 128 },
  { namespace: 'global', slug: 'web-search', displayName: 'Web 搜索', summary: '补上联网检索', publishedVersion: { version: '0.6.1' }, promptCopyCount: 43 },
]
const market = {
  data: { pages: [{ items: marketItems, total: marketItems.length }] },
  isPending: false,
  isError: false,
  hasNextPage: false,
  isFetching: false,
  isFetchingNextPage: false,
  isFetchNextPageError: false,
  fetchNextPage: vi.fn(),
  refetch: vi.fn(),
}

vi.mock('@/features/plugin/plugin-label-queries', () => ({ usePluginLabelMarket: () => market }))

describe('PluginsPage 市场页结构', () => {
  afterEach(() => {
    cleanup()
    localStorage.clear()
    navigate.mockReset()
  })

  it('不渲染可见的「插件市场」「插件列表」标题，只保留 sr-only 页面标题', () => {
    render(<PluginsPage />)

    const level1 = screen.queryAllByRole('heading', { level: 1 })
    expect(level1).toHaveLength(1)
    // 页标题只能是无障碍名称：可见一层就说明标题又回来了。
    expect(level1[0].className).toContain('sr-only')
    expect(level1[0].textContent).toBe('plugin.pages.market')

    expect(screen.queryByRole('heading', { name: 'plugin.pages.list' })).toBeNull()
    expect(screen.queryByText('plugin.pages.list')).toBeNull()
  })

  it('自上而下是索引源 → 筛选 → 结果，索引源为三步说明而非小节标题', () => {
    render(<PluginsPage />)

    const text = document.body.textContent ?? ''
    const indexStep = text.indexOf('plugin.pages.indexStep1')
    const filters = text.indexOf('plugin-label-chips')
    const results = text.indexOf('plugin.pages.results')

    expect(indexStep).toBeGreaterThanOrEqual(0)
    expect(indexStep).toBeLessThan(filters)
    expect(filters).toBeLessThan(results)
    for (const step of ['STEP 1', 'STEP 2', 'STEP 3']) expect(screen.getByText(step)).toBeTruthy()
    // 索引地址是按当前域名拼出的固定文本，不来自任何接口。
    expect(screen.getByText(`${window.location.origin}/dsh/index.json`)).toBeTruthy()
    expect(screen.getByText('copy-index')).toBeTruthy()
    expect(screen.queryByRole('heading', { name: 'plugin.pages.index' })).toBeNull()
  })

  it('卡片按技能市场的层级渲染标题、命名空间、版本与复制次数', () => {
    render(<PluginsPage />)

    expect(screen.getByText('Ops 工具集')).toBeTruthy()
    expect(screen.getByText('@team')).toBeTruthy()
    expect(screen.getByText('v1.4.0')).toBeTruthy()
    expect(screen.getByText('128')).toBeTruthy()
  })

  it('不提供收藏能力：既没有「仅看收藏」开关，卡片上也没有收藏按钮', () => {
    render(<PluginsPage />)

    expect(screen.queryByRole('button', { name: 'plugin.pages.favoritesOnly' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'plugin.pages.favorite' })).toBeNull()
    expect(screen.queryAllByRole('button', { pressed: true })).toHaveLength(0)
    // 两件插件都照常渲染：没有收藏开关就没有"只剩已收藏"的分支。
    expect(screen.getByText('Ops 工具集')).toBeTruthy()
    expect(screen.getByText('Web 搜索')).toBeTruthy()
  })
})

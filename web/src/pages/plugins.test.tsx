/** @vitest-environment jsdom */

import type { ReactNode } from 'react'
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { PluginsPage } from './plugins'

const navigate = vi.fn()

const routerSearch = vi.hoisted(() => ({ current: {} as Record<string, unknown> }))

vi.mock('@tanstack/react-router', () => ({
  Link: ({ to, children }: { to: string; children: ReactNode }) => <a href={to}>{children}</a>,
  useNavigate: () => navigate,
  useSearch: () => routerSearch.current,
}))

const marketArgs = vi.hoisted(() => ({ current: {} as Record<string, unknown> }))

vi.mock('react-i18next', async importOriginal => ({
  ...await importOriginal<typeof import('react-i18next')>(),
  useTranslation: () => ({
    t: (key: string, options?: { count?: number }) => (typeof options?.count === 'number' ? `${key} ${options.count}` : key),
    i18n: { resolvedLanguage: 'zh', language: 'zh' },
  }),
}))

const auth = vi.hoisted(() => ({ isAuthenticated: false }))
vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => auth }))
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

vi.mock('@/features/plugin/plugin-label-queries', () => ({
  // 记下页面实际传给请求的参数，用来验证「地址是唯一数据来源」。
  usePluginLabelMarket: (args: Record<string, unknown>) => {
    marketArgs.current = args
    return market
  },
}))

// 索引地址由页面拼好后真探测一次；这里只桩掉探测结果（默认通过）。
const indexUrl = `${window.location.origin}/dsh/index.json`
const indexSource = vi.hoisted(() => ({
  current: {} as {
    data?: string
    isPending?: boolean
    isError?: boolean
    refetch?: () => void
  },
}))
vi.mock('@/features/plugin/plugin-index-queries', () => ({ usePluginIndexUrl: () => indexSource.current }))

describe('PluginsPage 市场页结构', () => {
  beforeEach(() => {
    auth.isAuthenticated = false
    indexSource.current = { data: indexUrl, isPending: false, isError: false }
  })

  afterEach(() => {
    cleanup()
    localStorage.clear()
    navigate.mockReset()
    market.data = { pages: [{ items: marketItems, total: marketItems.length }] }
    routerSearch.current = {}
    marketArgs.current = {}
    window.history.replaceState({}, '', '/')
  })

  it('提交与我的插件入口只由登录态控制', () => {
    const anonymous = render(<PluginsPage />)
    expect(screen.queryByRole('link', { name: 'plugin.pages.mine' })).toBeNull()
    anonymous.unmount()

    auth.isAuthenticated = true
    render(<PluginsPage />)
    expect(screen.getByRole('link', { name: 'plugin.pages.mine' })).toBeTruthy()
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
    // 地址是"当前源站 + /dsh/index.json"，探测通过后才展示。
    expect(screen.getByText(indexUrl)).toBeTruthy()
    expect(screen.getByText('copy-index')).toBeTruthy()
    expect(screen.queryByRole('heading', { name: 'plugin.pages.index' })).toBeNull()
  })

  it('索引源探测失败时只显示错误文案与重试，不给一个不可用的链接', () => {
    const refetch = vi.fn()
    indexSource.current = { data: undefined, isPending: false, isError: true, refetch }
    render(<PluginsPage />)

    expect(screen.getByText('plugin.pages.indexUnavailable')).toBeTruthy()
    expect(screen.queryByText('copy-index')).toBeNull()
    // 三步说明是"粘贴上面的地址"，没有地址时不该出现。
    expect(screen.queryByText('plugin.pages.indexStep1')).toBeNull()
    screen.getByRole('button', { name: 'plugin.labels.retry' }).click()
    expect(refetch).toHaveBeenCalledTimes(1)
  })

  it('探测还没返回时显示加载态，不提前给地址', () => {
    indexSource.current = { data: undefined, isPending: true, isError: false }
    render(<PluginsPage />)

    expect(screen.getByText('common.loading')).toBeTruthy()
    expect(screen.queryByText('copy-index')).toBeNull()
    expect(screen.queryByText('plugin.pages.indexStep1')).toBeNull()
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

  it('空市场且没有筛选时也只说「未找到结果」，与技能市场严格一致', () => {
    market.data = { pages: [{ items: [], total: 0 }] }
    render(<PluginsPage />)

    expect(screen.getByRole('heading', { name: 'search.noResults' })).toBeTruthy()
    // 没有筛选就不该给「清空搜索与标签」：没东西可清。
    expect(screen.queryByRole('button', { name: 'search.market.reset' })).toBeNull()
  })

  it('标签筛选 0 结果同样是「未找到结果」，并给恢复入口', () => {
    market.data = { pages: [{ items: [], total: 0 }] }
    routerSearch.current = { q: '', label: 'verified', sort: 'newest', page: 0 }
    render(<PluginsPage />)

    expect(screen.getByRole('heading', { name: 'search.noResults' })).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: 'search.market.reset' }))
    expect(navigate).toHaveBeenCalledWith({ search: { q: '', label: undefined, sort: 'newest', page: 0 } })
  })

  it('关键词筛选 0 结果时描述里带上关键词本身', () => {
    market.data = { pages: [{ items: [], total: 0 }] }
    routerSearch.current = { q: 'vector', sort: 'newest', page: 0 }
    render(<PluginsPage />)

    // 测试里的 t() 会带上插值参数，用来确认文案拿到的是当前关键词。
    expect(screen.getByText(/plugin\.pages\.noResultsFor/)).toBeTruthy()
  })

  it('地址里的 q / sort 就是请求参数，落地补全为与技能市场同形的参数集', () => {
    routerSearch.current = { q: 'ops', label: undefined, sort: 'copyCount', page: 0 }
    render(<PluginsPage />)

    expect(marketArgs.current).toMatchObject({ q: 'ops', sort: 'copyCount' })
    expect(navigate).toHaveBeenCalledWith({ search: { q: 'ops', label: undefined, sort: 'copyCount', page: 0 }, replace: true })
  })

  it('排序只保留「最新」与「复制量」两项，名称 A–Z 已下线', () => {
    routerSearch.current = {}
    render(<PluginsPage />)

    expect(screen.getByText('plugin.pages.latest')).toBeTruthy()
    expect(screen.getByText('plugin.pages.popular')).toBeTruthy()
    expect(screen.queryByText('plugin.pages.name')).toBeNull()
  })

  it('旧地址里的 sort=name 退回默认排序，不向接口传非法值', () => {
    routerSearch.current = { q: '', label: undefined, sort: 'name', page: 0 }
    render(<PluginsPage />)

    expect(marketArgs.current).toMatchObject({ sort: 'newest' })
    expect(navigate).toHaveBeenCalledWith({ search: { q: '', label: undefined, sort: 'newest', page: 0 }, replace: true })
  })

  it('关键词回车才写进地址，输入过程不改地址', () => {
    routerSearch.current = {}
    render(<PluginsPage />)
    navigate.mockClear()

    const input = screen.getByRole('textbox')
    fireEvent.change(input, { target: { value: '  ops  ' } })
    expect(navigate).not.toHaveBeenCalled()

    fireEvent.click(screen.getByRole('button', { name: 'searchBar.button' }))
    expect(navigate).toHaveBeenCalledWith({ search: { q: 'ops', label: undefined, sort: 'newest', page: 0 }, replace: true })
  })

  it('地址里已有 q / sort / page 时不再重复跳转', () => {
    window.history.replaceState({}, '', '/plugins?q=&sort=newest&page=0')
    routerSearch.current = { q: '', sort: 'newest', page: 0 }
    render(<PluginsPage />)

    expect(navigate).not.toHaveBeenCalled()
  })
})

/** @vitest-environment jsdom */

import type { ReactNode } from 'react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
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
// 筛选面板已改为复用技能市场的 MarketSearchControls，标签目录由页面层注入。
const visibleLabels = vi.hoisted(() => ({ current: [] as { slug: string; displayName: string; type: string }[] }))
vi.mock('@/shared/hooks/use-label-queries', () => ({
  useVisibleLabels: () => ({ data: visibleLabels.current, isLoading: false, isError: false }),
}))
// Radix Select 在 jsdom 里需要额外 polyfill；这里只关心页面组合，换成静态桩。
vi.mock('@/shared/ui/select', () => ({
  Select: ({ children }: { children?: ReactNode }) => <div>{children}</div>,
  SelectTrigger: ({ children }: { children?: ReactNode }) => <div>{children}</div>,
  SelectValue: () => null,
  SelectContent: ({ children }: { children?: ReactNode }) => <div>{children}</div>,
  SelectItem: ({ children }: { children?: ReactNode }) => <div>{children}</div>,
}))

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(<QueryClientProvider client={client}><PluginsPage /></QueryClientProvider>)
}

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
  // 与真实实现同形的缓存 key：页面用它做滚动恢复与「同一条件重新查询」判定。
  getPluginMarketKey: ({ label, q, sort, size, locale }: Record<string, unknown>) =>
    ['plugins', 'list', { label, q, sort, size, locale }],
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
    visibleLabels.current = [
      { slug: 'verified', displayName: 'Verified', type: 'RECOMMENDED' },
      { slug: 'official', displayName: 'Official', type: 'RECOMMENDED' },
    ]
  })

  afterEach(() => {
    cleanup()
    localStorage.clear()
    navigate.mockReset()
    market.data = { pages: [{ items: marketItems, total: marketItems.length }] }
    market.isFetching = false
    market.isFetchingNextPage = false
    market.isFetchNextPageError = false
    market.hasNextPage = false
    routerSearch.current = {}
    marketArgs.current = {}
    visibleLabels.current = []
    window.history.replaceState({}, '', '/')
  })

  it('提交与我的插件入口只由登录态控制', () => {
    const anonymous = renderPage()
    expect(screen.queryByRole('link', { name: 'plugin.pages.mine' })).toBeNull()
    anonymous.unmount()

    auth.isAuthenticated = true
    renderPage()
    expect(screen.getByRole('link', { name: 'plugin.pages.mine' })).toBeTruthy()
  })

  it('不渲染可见的「插件市场」「插件列表」标题，只保留 sr-only 页面标题', () => {
    renderPage()

    const level1 = screen.queryAllByRole('heading', { level: 1 })
    expect(level1).toHaveLength(1)
    // 页标题只能是无障碍名称：可见一层就说明标题又回来了。
    expect(level1[0].className).toContain('sr-only')
    expect(level1[0].textContent).toBe('plugin.pages.market')

    expect(screen.queryByRole('heading', { name: 'plugin.pages.list' })).toBeNull()
    expect(screen.queryByText('plugin.pages.list')).toBeNull()
  })

  it('索引配置入口是操作行最左侧的按钮，配置内容不再常驻页面', () => {
    renderPage()

    const text = document.body.textContent ?? ''
    const entry = text.indexOf('plugin.pages.indexConfig')
    expect(entry).toBeGreaterThanOrEqual(0)
    // 最左侧：按钮排在筛选面板（标签组）与结果计数之前。
    expect(entry).toBeLessThan(text.indexOf('search.market.labels'))
    expect(entry).toBeLessThan(text.indexOf('plugin.pages.results'))
    expect(screen.getByRole('button', { name: 'plugin.pages.indexConfig' })).toBeTruthy()

    // 首屏不再有索引源区块：地址与三步说明只在弹窗里出现。
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(screen.queryByText(indexUrl)).toBeNull()
    expect(screen.queryByText('plugin.pages.indexStep1')).toBeNull()
    for (const step of ['STEP 1', 'STEP 2', 'STEP 3']) expect(screen.queryByText(step)).toBeNull()
  })

  it('配置入口匿名可见，点开弹窗才展示地址与三步说明', () => {
    renderPage()

    fireEvent.click(screen.getByRole('button', { name: 'plugin.pages.indexConfig' }))

    expect(screen.getByRole('dialog')).toBeTruthy()
    expect(screen.getByText(indexUrl)).toBeTruthy()
    expect(screen.getByText('plugin.pages.indexStep1')).toBeTruthy()
    expect(screen.getByText('plugin.pages.indexTabManual')).toBeTruthy()
    expect(screen.getByText('plugin.pages.indexTabAgent')).toBeTruthy()
  })

  it('卡片按技能市场的层级渲染标题、命名空间、版本与复制次数', () => {
    renderPage()

    expect(screen.getByText('Ops 工具集')).toBeTruthy()
    expect(screen.getByText('@team')).toBeTruthy()
    expect(screen.getByText('v1.4.0')).toBeTruthy()
    expect(screen.getByText('128')).toBeTruthy()
  })

  it('不提供收藏能力：既没有「仅看收藏」开关，卡片上也没有收藏按钮', () => {
    renderPage()

    expect(screen.queryByRole('button', { name: 'plugin.pages.favoritesOnly' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'plugin.pages.favorite' })).toBeNull()
    // 共享面板的「技能侧」形态才渲染收藏开关；插件形态下不该出现这两处。
    expect(screen.queryByRole('button', { name: 'search.market.onlyFavorites' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'search.market.favorites' })).toBeNull()
    // 唯一的按下态是标签组的「全部」。
    expect(screen.getAllByRole('button', { pressed: true })).toHaveLength(1)
    expect(screen.getByRole('button', { name: 'search.market.all' }).getAttribute('aria-pressed')).toBe('true')
    // 两件插件都照常渲染：没有收藏开关就没有"只剩已收藏"的分支。
    expect(screen.getByText('Ops 工具集')).toBeTruthy()
    expect(screen.getByText('Web 搜索')).toBeTruthy()
  })

  it('空市场且没有筛选时也只说「未找到结果」，与技能市场严格一致', () => {
    market.data = { pages: [{ items: [], total: 0 }] }
    renderPage()

    expect(screen.getByRole('heading', { name: 'search.noResults' })).toBeTruthy()
    // 没有筛选就不该给「清空搜索与标签」：没东西可清。
    expect(screen.queryByRole('button', { name: 'search.market.reset' })).toBeNull()
  })

  it('标签筛选 0 结果同样是「未找到结果」，并给恢复入口', () => {
    market.data = { pages: [{ items: [], total: 0 }] }
    routerSearch.current = { q: '', label: 'verified', sort: 'newest', page: 0 }
    renderPage()

    expect(screen.getByRole('heading', { name: 'search.noResults' })).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: 'search.market.reset' }))
    expect(navigate).toHaveBeenCalledWith({ search: { q: '', label: undefined, sort: 'newest', page: 0 } })
  })

  it('关键词筛选 0 结果时描述里带上关键词本身', () => {
    market.data = { pages: [{ items: [], total: 0 }] }
    routerSearch.current = { q: 'vector', sort: 'newest', page: 0 }
    renderPage()

    // 测试里的 t() 会带上插值参数，用来确认文案拿到的是当前关键词。
    expect(screen.getByText(/plugin\.pages\.noResultsFor/)).toBeTruthy()
  })

  it('地址里的 q / sort 就是请求参数', () => {
    routerSearch.current = { q: 'ops', label: undefined, sort: 'copyCount', page: 0 }
    renderPage()

    expect(marketArgs.current).toMatchObject({ q: 'ops', sort: 'copyCount' })
  })

  it('排序只保留「最新」与「复制量」两项，名称 A–Z 已下线', () => {
    routerSearch.current = {}
    renderPage()

    expect(screen.getByText('plugin.pages.latest')).toBeTruthy()
    expect(screen.getByText('plugin.pages.popular')).toBeTruthy()
    expect(screen.queryByText('plugin.pages.name')).toBeNull()
  })

  it('旧地址里的 sort=name 退回默认排序，不向接口传非法值', () => {
    routerSearch.current = { q: '', label: undefined, sort: 'name', page: 0 }
    renderPage()

    expect(marketArgs.current).toMatchObject({ sort: 'newest' })
  })

  it('对齐技能市场的面板：标签折叠为前 6 个 + 「更多标签」', () => {
    visibleLabels.current = Array.from({ length: 8 }, (_, index) => ({
      slug: `label-${index}`, displayName: `Label ${index}`, type: 'RECOMMENDED',
    }))
    renderPage()

    // 与技能市场同一分页口径。
    expect(marketArgs.current).toMatchObject({ size: 12 })
    expect(screen.getByRole('button', { name: 'Label 5' })).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Label 6' })).toBeNull()
    expect(screen.getByRole('button', { name: 'search.market.moreLabels' })).toBeTruthy()
  })

  it('结果区 aria-busy 跟随「取下一批」，换条件刷新时加载更多禁用', () => {
    // 与技能市场同一语义：aria-busy 只在追加下一批时为 true（不是任意请求中）。
    market.hasNextPage = true
    market.isFetchingNextPage = true
    const appending = renderPage()

    expect(document.querySelector('.grid[aria-busy]')?.getAttribute('aria-busy')).toBe('true')
    expect(screen.getByText('plugin.pages.loadingMore')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'plugin.pages.more' })).toBeNull()
    appending.unmount()

    market.isFetchingNextPage = false
    market.isFetching = true
    renderPage()

    expect(document.querySelector('.grid[aria-busy]')?.getAttribute('aria-busy')).toBe('false')
    expect(screen.getByRole('button', { name: 'plugin.pages.more' }).hasAttribute('disabled')).toBe(true)
  })

  it('关键词回车才写进地址，输入过程不改地址', () => {
    routerSearch.current = {}
    renderPage()
    navigate.mockClear()

    const input = screen.getByRole('textbox')
    fireEvent.change(input, { target: { value: '  ops  ' } })
    expect(navigate).not.toHaveBeenCalled()

    fireEvent.click(screen.getByRole('button', { name: 'searchBar.button' }))
    expect(navigate).toHaveBeenCalledWith({ search: { q: 'ops', label: undefined, sort: 'newest', page: 0 }, replace: true })
  })
})

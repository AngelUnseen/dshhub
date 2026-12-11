/** @vitest-environment jsdom */
import { useState } from 'react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const retryPublishMock = vi.fn()
const fetchJsonMock = vi.fn()

type Search = { page?: number; q?: string; filter?: string; namespace?: string }
let initialSearch: Search
let search: Search
let setSearch: (update: (prev: Search) => Search) => void
let currentUser: Record<string, unknown> = { userId: 'author-1' }

vi.mock('@tanstack/react-router', () => ({
  useSearch: () => search,
  useNavigate: () => ({ search: update }: { search: (prev: Search) => Search }) => setSearch(update),
  Link: ({ children }: { children?: string | number }) => <a href="#">{children}</a>,
}))
vi.mock('react-i18next', async (importOriginal) => ({
  ...await importOriginal<typeof import('react-i18next')>(),
  useTranslation: () => ({
    t: (key: string, opts?: Record<string, unknown>) =>
      opts && Object.keys(opts).length ? `${key}(${Object.values(opts).join('|')})` : key,
  }),
}))
vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => ({ user: currentUser }) }))
vi.mock('@/features/plugin/plugin-submit-button', () => ({ PluginSubmitButton: () => null }))
vi.mock('@/api/client', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/client')>()
  return {
    ...actual,
    fetchJson: (...args: unknown[]) => fetchJsonMock(...(args as [])),
    // 「我的插件」现在走 useMyPlugins → meApi.getPlugins；URL 仍由同一个构造函数产出，
    // 断言继续按完整地址核对参数顺序。
    meApi: {
      ...actual.meApi,
      getPlugins: (params: unknown, signal?: AbortSignal) =>
        fetchJsonMock(`/api/web/me/plugins?${actual.buildMyPluginsQuery(params as never)}`, { signal }),
    },
  }
})
vi.mock('@/features/plugin/plugin-publish', () => ({
  retryPluginPublish: (...args: unknown[]) => retryPublishMock(...(args as [])),
  describePublishRetryError: (error: unknown) => {
    const errorCode = (error as { errorCode?: string } | null)?.errorCode ?? null
    return {
      errorCode,
      i18nKey: errorCode ? 'plugin.error.npmUnauthorized' : 'plugin.error.unknown',
      guidance: 'NONE',
      known: Boolean(errorCode),
      details: {},
    }
  },
}))

import { MyPluginsPage } from './my-plugins'

type Item = Record<string, unknown>

function makeItem(overrides: Item = {}): Item {
  return {
    namespace: 'team',
    slug: 'demo',
    packageName: 'demo',
    status: 'ACTIVE',
    publishedVersion: null,
    visibility: 'PUBLIC',
    namespaceIsPublic: true,
    statusKey: 'plugin.visibility.status.namespaceOnly',
    noticeKey: null,
    promptCopyCount: 0,
    ...overrides,
  }
}

function PageWithSearch() {
  const [current, update] = useState(initialSearch)
  search = current
  setSearch = update
  return <MyPluginsPage />
}

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <QueryClientProvider client={client}>
      <PageWithSearch />
    </QueryClientProvider>,
  )
}

function pageOf(items: Item[]) {
  return { items, total: items.length }
}

beforeEach(() => {
  initialSearch = {}
  currentUser = { userId: 'author-1' }
  retryPublishMock.mockReset()
  fetchJsonMock.mockReset()
  fetchJsonMock.mockResolvedValue(pageOf([]))
})
afterEach(() => { cleanup(); vi.restoreAllMocks() })

it('combines URL filters and returns to the first page when the status changes', async () => {
  initialSearch = { q: 'dev tool', namespace: 'team', filter: 'PUBLISHED', page: 1 }
  fetchJsonMock.mockResolvedValue({ items: [], total: 15, size: 10 })
  renderPage()
  await waitFor(() => expect(fetchJsonMock).toHaveBeenCalledWith(
    '/api/web/me/plugins?page=1&size=10&filter=PUBLISHED&q=dev+tool&namespace=team', expect.anything(),
  ))
  fireEvent.click(await screen.findByRole('button', { name: 'plugin.owned.filters.PENDING_REVIEW' }))
  await waitFor(() => expect(fetchJsonMock).toHaveBeenCalledWith(
    '/api/web/me/plugins?page=0&size=10&filter=PENDING_REVIEW&q=dev+tool&namespace=team', expect.anything(),
  ))
  fireEvent.click(screen.getAllByRole('button', { name: 'plugin.visibility.namespaceList.clearFilters' })[0])
  await waitFor(() => expect(fetchJsonMock).toHaveBeenCalledWith(
    '/api/web/me/plugins?page=0&size=10', expect.anything(),
  ))
})

it('falls back to the last existing page when the URL page disappeared', async () => {
  // 21 条 = 3 页；URL 停在 page=9，应被 replace 到第 3 页（page=2）。
  initialSearch = { page: 9 }
  fetchJsonMock.mockResolvedValue({ items: [makeItem()], total: 21, size: 10 })
  renderPage()
  await waitFor(() => expect(search.page).toBe(2))
  await waitFor(() => expect(fetchJsonMock).toHaveBeenCalledWith(
    '/api/web/me/plugins?page=2&size=10', expect.anything(),
  ))
})

it('空列表且没有任何筛选时说「还没有插件」，并给出发布引导语', async () => {
  initialSearch = {}
  renderPage()
  await screen.findByText('myPlugins.emptyTitle')
  expect(screen.getByText('myPlugins.emptyDescription')).toBeTruthy()
  // 没有筛选就没有可清的东西：空态不给「清除筛选」。
  expect(screen.queryByRole('button', { name: 'plugin.visibility.namespaceList.clearFilters' })).toBeNull()
})

it('有关键词时给「未找到匹配的插件」与清除入口', async () => {
  initialSearch = { q: 'zzz-no-such-plugin' }
  renderPage()
  await screen.findByText('myPlugins.emptySearchTitle')
  expect(screen.getByText('myPlugins.emptySearchDescription')).toBeTruthy()
  expect(screen.getAllByRole('button', { name: 'plugin.visibility.namespaceList.clearFilters' }).length).toBeGreaterThan(0)
})

it('只有状态筛选时按筛选说明空列表', async () => {
  initialSearch = { filter: 'PUBLISHED' }
  renderPage()
  await screen.findByText('myPlugins.emptyFilteredTitle')
  expect(screen.getByText('myPlugins.emptyFilteredDescription.PUBLISHED')).toBeTruthy()
  expect(screen.queryByText('myPlugins.emptyTitle')).toBeNull()
})

it('只有状态筛选时空态不再重复给「清除筛选」，入口只留在筛选面板', async () => {
  initialSearch = { filter: 'PUBLISHED' }
  renderPage()
  await screen.findByText('myPlugins.emptyFilteredTitle')
  // 「我的技能」同形：空态只在有关键词/命名空间时给清除入口。
  expect(screen.getAllByRole('button', { name: 'plugin.visibility.namespaceList.clearFilters' })).toHaveLength(1)
})

it('加载态用与「我的技能」相同的骨架屏占位', () => {
  fetchJsonMock.mockReturnValue(new Promise(() => {}))
  const { container } = renderPage()
  // 与技能侧同一段 JSX：三行 h-24 的 shimmer 占位，不带额外的 role/aria 包装。
  expect(container.querySelectorAll('.animate-shimmer')).toHaveLength(3)
  expect(screen.queryByRole('status')).toBeNull()
})

it('状态筛选与「我的技能」共用同一份口径：超管不再多出待审核/已拒绝', async () => {
  currentUser = { userId: 'admin-1', platformRoles: ['SUPER_ADMIN'] }
  initialSearch = { filter: 'PENDING_REVIEW' }
  renderPage()
  // 当前角色不可用的筛选退化为「全部」，因此回到 owner 快查询地址。
  await waitFor(() => expect(fetchJsonMock).toHaveBeenCalledWith(
    '/api/web/me/plugins?page=0&size=10', expect.anything(),
  ))
  // 与「我的技能」同形：首屏加载整页骨架，等筛选面板出来再做判断。
  await screen.findByRole('button', { name: 'plugin.owned.filters.HIDDEN' })
  expect(screen.queryByRole('button', { name: 'plugin.owned.filters.PENDING_REVIEW' })).toBeNull()
  expect(screen.queryByRole('button', { name: 'plugin.owned.filters.REJECTED' })).toBeNull()
})

describe('My Plugins 与 My Skills 同形的卡片信息（P2 展示统一）', () => {
  it('没有已上架版本时显示「未上架」而不是一律「待审核」', async () => {
    fetchJsonMock.mockResolvedValue(pageOf([makeItem({ publishedVersion: null })]))
    renderPage()
    await screen.findByText('plugin.pages.draftStatus')
    //「待审核」是错的：摘要响应拿不到版本审核状态，不能把草稿 / 在审 / 在发混成一句。
    expect(screen.queryByText('plugin.visibility.namespaceList.status.PENDING')).toBeNull()
  })

  it('待审可见范围申请与技能侧同形：挂在信息按钮的管理说明上', async () => {
    fetchJsonMock.mockResolvedValue(pageOf([makeItem({
      managementState: { ownerReadOnly: false, requestedVisibility: 'PUBLIC' },
      publishedVersion: { id: 1, version: '1.0.0', status: 'PUBLISHED' },
      ownerPreviewVersion: { id: 2, version: '1.1.0', status: 'PENDING_REVIEW' },
    })]))
    renderPage()
    // 技能侧同一句话：skillVisibility.pendingList（申请公开 · 审核中，批准前保持当前范围）。
    await screen.findByText('skillVisibility.pendingList(skillVisibility.PUBLIC)')
  })

  it('卡片不再渲染市场可见性/索引状态字段：技能侧没有这一项，插件侧同样不显示', async () => {
    fetchJsonMock.mockResolvedValue(pageOf([
      makeItem({ status: 'ACTIVE', visibility: 'PUBLIC', namespaceIsPublic: true,
        publishedVersion: { id: 1, version: '2.0.0', status: 'PUBLISHED' },
        statusKey: 'plugin.visibility.status.published' }),
      makeItem({ slug: 'ns-only', visibility: 'NAMESPACE_ONLY',
        publishedVersion: { id: 2, version: '1.0.0', status: 'PUBLISHED' } }),
      makeItem({ slug: 'private-space', namespaceIsPublic: false,
        publishedVersion: { id: 3, version: '1.0.0', status: 'PUBLISHED' } }),
    ]))
    renderPage()
    await screen.findByText('plugin.visibility.status.published')
    expect(screen.queryByText(/plugin\.visibility\.marketStatus\./)).toBeNull()
    expect(screen.queryByText(/plugin\.visibility\.indexStatus\./)).toBeNull()
  })

  it('等待发布的插件按发布阶段显示「发布中」/「发布失败」', async () => {
    fetchJsonMock.mockResolvedValue(pageOf([
      makeItem({ awaitingPublishVersion: '1.0.0' }),
      makeItem({ slug: 'broken', awaitingPublishVersion: '1.1.0', publishError: 'PLUGIN_NPM_UNAUTHORIZED' }),
    ]))
    renderPage()
    await screen.findByText('plugin.review.publishState.PUBLISHING')
    expect(screen.getByText('plugin.review.publishState.FAILED')).toBeTruthy()
  })

  it('已隐藏的插件仍按「已隐藏」徽标展示，不额外给可见性字段', async () => {
    // 「已隐藏」是超管的治理视图：与技能侧一样由当前筛推导，行上的 hidden 字段不再单独驱动展示。
    initialSearch = { filter: 'HIDDEN' }
    currentUser = { userId: 'admin-1', platformRoles: ['SUPER_ADMIN'] }
    fetchJsonMock.mockResolvedValue(pageOf([makeItem({
      hidden: true,
      publishedVersion: { id: 1, version: '2.0.0', status: 'PUBLISHED' },
    })]))
    renderPage()
    await screen.findByText('plugin.visibility.namespaceList.status.HIDDEN')
    expect(screen.queryByText(/plugin\.visibility\.marketStatus\./)).toBeNull()
  })
})

describe('My Plugins publish-chain visibility (tasks.md T13)', () => {
  it('does not offer the platform HIDDEN filter to non-superadmins', async () => {
    renderPage()
    await screen.findByRole('button', { name: 'plugin.owned.filters.ALL' })
    expect(screen.queryByRole('button', { name: 'plugin.owned.filters.HIDDEN' })).toBeNull()
  })

  it('shows the awaiting-publish block with the queued version for upload-sourced plugins', async () => {
    fetchJsonMock.mockResolvedValue(pageOf([makeItem({ awaitingPublishVersion: '1.0.0' })]))
    renderPage()
    await screen.findByText(/plugin\.review\.awaitingPublish · 1\.0\.0/, { selector: 'span' })
    expect(screen.getByRole('button', { name: 'plugin.review.publishRetry' })).toBeTruthy()
    expect(fetchJsonMock).toHaveBeenCalledWith(
      '/api/web/me/plugins?page=0&size=10', expect.objectContaining({ signal: expect.any(AbortSignal) }),
    )
    // 排队中（无失败原因）不渲染原因行。
    expect(screen.queryByText('plugin.review.awaitingPublishReason')).toBeNull()
  })

  it('renders the sanitized failure reason through the frozen error-code mapping, never the raw registry text', async () => {
    fetchJsonMock.mockResolvedValue(pageOf([
      makeItem({ awaitingPublishVersion: '1.0.0', publishError: 'PLUGIN_NPM_UNAUTHORIZED' }),
    ]))
    renderPage()
    const reason = await screen.findByText(/plugin\.review\.awaitingPublishReason/, { selector: 'p' })
    // 文案里的 reason 来自冻结错误码映射表的 i18n 键，而不是服务端报文。
    expect(reason.textContent).toContain('plugin.error.npmUnauthorized')
  })

  it('adds the executable next step for a version conflict, and nothing for a retryable failure', async () => {
    fetchJsonMock.mockResolvedValue(pageOf([
      makeItem({ awaitingPublishVersion: '1.0.0', publishError: 'PLUGIN_CONFLICT_VERSION_EXISTS' }),
      makeItem({ namespace: 'team', slug: 'other', awaitingPublishVersion: '2.0.0', publishError: 'PLUGIN_NPM_UNAUTHORIZED' }),
    ]))
    renderPage()
    // 两条失败各有原因行；只有版本冲突那条多一行可执行指引（与技能侧发布页结构一致）。
    const reasons = await screen.findAllByText(/plugin\.review\.awaitingPublishReason/, { selector: 'p' })
    expect(reasons).toHaveLength(2)
    expect(screen.getByText('plugin.error.versionExists.publishHint')).toBeTruthy()
    // 401 那条不该被塞进"改 version"的建议。
    expect(screen.getAllByText('plugin.error.versionExists.publishHint')).toHaveLength(1)
  })

  it('keeps listed plugins free of any publish-state block', async () => {
    fetchJsonMock.mockResolvedValue(pageOf([makeItem({
      status: 'ACTIVE',
      publishedVersion: { id: 1, version: '2.0.0', status: 'PUBLISHED' },
      visibility: 'NAMESPACE_ONLY',
      noticeKey: 'plugin.visibility.notice.namespaceOnly',
    })]))
    renderPage()
    await screen.findByText('demo')
    expect(screen.getByText('plugin.visibility.notice.namespaceOnly')).toBeTruthy()
    expect(screen.queryByRole('combobox', { name: 'plugin.visibility.change.title · demo' })).toBeNull()
    expect(screen.queryByText('plugin.review.awaitingPublish')).toBeNull()
    expect(screen.queryByRole('button', { name: 'plugin.review.publishRetry' })).toBeNull()
  })

  it('shows the hidden badge with priority even when the plugin is still published', async () => {
    initialSearch = { filter: 'HIDDEN' }
    currentUser = { userId: 'admin-1', platformRoles: ['SUPER_ADMIN'] }
    fetchJsonMock.mockResolvedValue(pageOf([makeItem({
      status: 'ACTIVE',
      hidden: true,
      publishedVersion: { id: 1, version: '2.0.0', status: 'PUBLISHED' },
      statusKey: 'plugin.visibility.status.published',
      awaitingPublishVersion: '1.0.0',
    })]))
    renderPage()
    await screen.findByText('plugin.visibility.namespaceList.status.HIDDEN')
    // 隐藏标志优先：PUBLISHED 的状态文案、等待发布块都不再出现。
    expect(screen.queryByText('plugin.visibility.status.published')).toBeNull()
    expect(screen.queryByText(/plugin\.review\.awaitingPublish/)).toBeNull()
  })

  it('retries with the exact coordinates and refreshes the owned list on success', async () => {
    fetchJsonMock.mockResolvedValue(pageOf([
      makeItem({ awaitingPublishVersion: '1.0.0', publishError: 'PLUGIN_NPM_UNAUTHORIZED' }),
    ]))
    retryPublishMock.mockResolvedValue(undefined)
    renderPage()
    fireEvent.click(await screen.findByRole('button', { name: 'plugin.review.publishRetry' }))
    await waitFor(() => expect(retryPublishMock).toHaveBeenCalledWith('team', 'demo', '1.0.0'))
    // 成功后重拉列表（fetchJson 会被再次调用）。
    await waitFor(() => expect(fetchJsonMock.mock.calls.length).toBeGreaterThan(1))
  })

  it('surfaces a retry failure as a role=alert with the mapped message instead of crashing', async () => {
    fetchJsonMock.mockResolvedValue(pageOf([makeItem({ awaitingPublishVersion: '1.0.0' })]))
    retryPublishMock.mockRejectedValue({ errorCode: 'PLUGIN_AUTH_NO_PERMISSION' })
    renderPage()
    fireEvent.click(await screen.findByRole('button', { name: 'plugin.review.publishRetry' }))
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toBe('plugin.error.npmUnauthorized')
    // 失败不清空等待面：作者仍然看得见卡在哪一步。
    expect(screen.getByText(/plugin\.review\.awaitingPublish · 1\.0\.0/, { selector: 'span' })).toBeTruthy()
  })
})

describe('与「我的技能」同形的行内结构', () => {
  it('待审更新显示「更新待审核」与版本差异，并给出更新按钮与更多菜单', async () => {
    fetchJsonMock.mockResolvedValue(pageOf([makeItem({
      headlineVersion: { id: 2, version: '2.0.0', status: 'PENDING_REVIEW' },
      publishedVersion: { id: 1, version: '1.0.0', status: 'PUBLISHED' },
      ownerPreviewVersion: { id: 2, version: '2.0.0', status: 'PENDING_REVIEW' },
      resolutionMode: 'PUBLISHED',
      statusKey: 'plugin.visibility.status.published',
    })]))
    renderPage()
    // 待审更新与技能侧同一句话，不再退化成「未上架」。
    await screen.findByText('mySkills.statusUpdatePendingReview')
    expect(screen.getByText('mySkills.versionDifference(2.0.0|1.0.0)')).toBeTruthy()
    expect(document.querySelector('[data-analytics-id="plugin.owned.update.open"]')).not.toBeNull()
    expect(screen.getByRole('button', { name: 'mySkills.moreActionsFor(demo)' })).toBeTruthy()
  })

  it('整卡可点进详情，已隐藏的卡片不提供点击与埋点', async () => {
    fetchJsonMock.mockResolvedValue(pageOf([makeItem({
      publishedVersion: { id: 1, version: '1.0.0', status: 'PUBLISHED' },
    })]))
    renderPage()
    await waitFor(() => expect(document.querySelector('[data-analytics-id="plugin.owned.open"]')).not.toBeNull())
    expect(screen.getByText('@team/demo')).toBeTruthy()

    cleanup()
    initialSearch = { filter: 'HIDDEN' }
    currentUser = { userId: 'admin-1', platformRoles: ['SUPER_ADMIN'] }
    fetchJsonMock.mockResolvedValue(pageOf([makeItem({
      publishedVersion: { id: 1, version: '1.0.0', status: 'PUBLISHED' },
      hidden: true,
    })]))
    renderPage()
    await screen.findByText('plugin.visibility.namespaceList.status.HIDDEN')
    expect(document.querySelector('[data-analytics-id="plugin.owned.open"]')).toBeNull()
  })
})

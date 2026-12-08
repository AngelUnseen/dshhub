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
vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => ({ user: { userId: 'author-1' } }) }))
vi.mock('@/features/plugin/plugin-submit-button', () => ({ PluginSubmitButton: () => null }))
vi.mock('@/api/client', async (importOriginal) => ({
  ...await importOriginal<typeof import('@/api/client')>(),
  fetchJson: (...args: unknown[]) => fetchJsonMock(...(args as [])),
}))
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
  fireEvent.click(screen.getByRole('button', { name: 'mySkills.filters.PENDING_REVIEW' }))
  await waitFor(() => expect(fetchJsonMock).toHaveBeenCalledWith(
    '/api/web/me/plugins?page=0&size=10&filter=PENDING_REVIEW&q=dev+tool&namespace=team', expect.anything(),
  ))
  fireEvent.click(screen.getByRole('button', { name: 'plugin.visibility.namespaceList.clearFilters' }))
  await waitFor(() => expect(fetchJsonMock).toHaveBeenCalledWith(
    '/api/web/me/plugins?page=0&size=10', expect.anything(),
  ))
})

describe('My Plugins publish-chain visibility (tasks.md T13)', () => {
  it('does not offer the platform HIDDEN filter to non-superadmins', async () => {
    renderPage()
    expect(screen.queryByRole('button', { name: 'mySkills.filters.HIDDEN' })).toBeNull()
    expect(screen.getByRole('button', { name: 'mySkills.filters.ALL' })).toBeTruthy()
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

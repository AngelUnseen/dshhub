/** @vitest-environment jsdom */

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { PluginDetailPage } from './plugin-detail'

const prompt = 'Install demo@2.0.0 using the document for 2.0.0'
const copy = vi.fn().mockResolvedValue(undefined)
const refetch = vi.fn()
const versionsRefetch = vi.fn()
const toastError = vi.hoisted(() => vi.fn())
const retryPublish = vi.hoisted(() => vi.fn().mockResolvedValue(undefined))
let dataUpdatedAt: number
let manager = false
let hidden = false
let active = true
let draft = false
// 已上架插件仍带一个更新的在途版本（后端只对管理者下发）。
let pending = false

vi.mock('@tanstack/react-router', () => ({
  useParams: () => ({ namespace: 'team', slug: 'demo' }),
}))
vi.mock('@tanstack/react-query', async () => ({
  // 只用到重试发布这一处 mutation：直接执行 mutationFn，成功/失败的回调交给调用方断言。
  useMutation: (options: { mutationFn: (version: string) => Promise<unknown> }) => ({
    isPending: false,
    mutate: (version: string) => void options.mutationFn(version).catch(() => undefined),
  }),
}))
vi.mock('@/features/plugin/plugin-publish', () => ({
  retryPluginPublish: retryPublish,
  describePublishRetryError: () => ({ i18nKey: 'plugin.error.unknown' }),
}))
vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, options?: { count?: number; version?: string; name?: string }) =>
      [key, options?.count ?? options?.version ?? options?.name].filter(value => value !== undefined).join(' '),
    i18n: { resolvedLanguage: 'en' },
  }),
}))
vi.mock('@/shared/lib/toast', () => ({ toast: { error: toastError } }))
vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => ({ user: manager ? { userId: 'owner' } : null, hasRole: () => false }) }))
vi.mock('@/features/plugin/plugin-label-chips', () => ({ PluginHeaderLabels: () => null }))
vi.mock('@/features/plugin/plugin-label-panel', () => ({ PluginLabelPanel: () => null }))
vi.mock('@/features/plugin/plugin-visibility-dialog', () => ({ PluginVisibilityDialog: () => <button>Change visibility</button> }))
vi.mock('@/features/plugin/plugin-scan-report', () => ({ PluginScanReport: () => <p>Managed scan evidence</p> }))
vi.mock('@/features/plugin/plugin-governance-control', () => ({
  PluginGovernanceControl: () => null,
  PluginVersionYankButton: ({ version }: { version: string }) => <button>Yank {version}</button>,
}))
vi.mock('@/features/plugin/plugin-label-queries', () => ({
  toPluginLabels: () => [],
  usePluginLabelDetail: () => ({
    dataUpdatedAt,
    refetch,
    data: {
      packageName: 'demo',
      ownerId: 'author-1',
      ownerDisplayName: 'Alice',
      latestVersion: draft ? null : '2.0.0',
      installPrompt: draft ? null : prompt,
      promptCopyCount: 4,
      canManageLifecycle: manager,
      status: active ? 'ACTIVE' : 'ARCHIVED',
      hidden,
      // 版本三件套与后端投影同形：草稿口径下 headline 就是 ownerPreviewVersion。
      headlineVersion: draft
        ? { id: 2, version: '0.1.0', status: 'APPROVED' }
        : { id: 1, version: '2.0.0', status: 'PUBLISHED' },
      publishedVersion: draft ? null : { id: 1, version: '2.0.0', status: 'PUBLISHED' },
      ownerPreviewVersion: draft
        ? { id: 2, version: '0.1.0', status: 'APPROVED' }
        : pending ? { id: 3, version: '2.1.0', status: 'PENDING_REVIEW' } : null,
      ownerPreviewSourceType: draft ? 'npm' : pending ? 'git' : null,
      ownerPreviewPublishAttempt: draft ? 1 : pending ? 0 : null,
      ownerPreviewPublishError: null,
      resolutionMode: draft ? 'OWNER_PREVIEW' : 'PUBLISHED',
    },
  }),
}))
// 版本历史与技能侧同形：详情不再内联 versions，历史区块单独取 GET /versions。
vi.mock('@/features/plugin/plugin-version-queries', () => ({
  usePluginVersions: () => ({
    data: draft ? [] : [
      { id: 1, version: '2.0.0', status: 'PUBLISHED', publishedAt: '2026-01-02T08:00:00Z', totalSize: 2048 },
      { id: 2, version: '1.0.0', status: 'YANKED', publishedAt: '2026-01-01T08:00:00Z', totalSize: 1024 },
    ],
    refetch: versionsRefetch,
  }),
}))

afterEach(() => {
  manager = false
  hidden = false
  active = true
  draft = false
  pending = false
  refetch.mockReset()
  versionsRefetch.mockReset()
  cleanup()
  vi.unstubAllGlobals()
  vi.clearAllMocks()
})

it('renders the owner preview for an unpublished plugin without any install information', () => {
  manager = true
  draft = true
  render(<PluginDetailPage />)

  const banner = screen.getByTestId('plugin-draft-banner')
  expect(banner.textContent).toContain('plugin.draft.title')
  // 固定上架口径文案与审核页同一句（PRD §6.5）。
  expect(banner.textContent).toContain('plugin.review.notListed')
  expect(banner.textContent).toContain('0.1.0')
  expect(banner.textContent).toContain('plugin.draft.stage.APPROVED')
  expect(banner.textContent).toContain('plugin.draft.visibilityLocked')
  // 未上架没有可安装制品：不渲染安装块，也不给可见性编辑入口。
  expect(screen.queryByText('plugin.pages.currentVersion 2.0.0')).toBeNull()
  expect(screen.queryByRole('button', { name: 'Change visibility' })).toBeNull()
  expect(screen.getByText('Managed scan evidence')).toBeTruthy()

  fireEvent.click(screen.getByRole('button', { name: 'plugin.review.publishRetry' }))
  expect(retryPublish).toHaveBeenCalledWith('team', 'demo', '0.1.0')
})

it('shows the in-flight version beside a published plugin without replacing the published one', () => {
  manager = true
  pending = true
  render(<PluginDetailPage />)

  const block = screen.getByTestId('plugin-pending-version')
  expect(block.textContent).toContain('plugin.draft.pendingTitle')
  expect(block.textContent).toContain('2.1.0')
  expect(block.textContent).toContain('plugin.draft.stage.PENDING_REVIEW')
  expect(block.textContent).toContain('plugin.draft.pendingHint')
  // 已上架口径不变：草稿横幅不出现，安装块与版本历史仍指向已上架版本。
  expect(screen.queryByTestId('plugin-draft-banner')).toBeNull()
  expect(screen.getByText('plugin.pages.currentVersion 2.0.0')).toBeTruthy()
  expect(screen.getByText('plugin.pages.history')).toBeTruthy()
})

it('shows visibility editing only for eligible managed details', () => {
  manager = true
  const view = render(<PluginDetailPage />)
  expect(screen.getByRole('button', { name: 'Change visibility' })).toBeTruthy()
  expect(screen.getByText('Managed scan evidence')).toBeTruthy()
  hidden = true
  view.rerender(<PluginDetailPage />)
  expect(screen.queryByRole('button', { name: 'Change visibility' })).toBeNull()
  hidden = false
  active = false
  view.rerender(<PluginDetailPage />)
  expect(screen.queryByRole('button', { name: 'Change visibility' })).toBeNull()
})

it('offers withdrawal beside the published version, never beside a yanked version', () => {
  manager = true
  render(<PluginDetailPage />)
  expect(screen.getByRole('button', { name: 'Yank 2.0.0' })).toBeTruthy()
  expect(screen.queryByRole('button', { name: 'Yank 1.0.0' })).toBeNull()
})

it('S19 renders one copy action for the latest version and read-only history', async () => {
  dataUpdatedAt = Date.now()
  vi.stubGlobal('navigator', { clipboard: { writeText: copy } })
  const { container } = render(<PluginDetailPage />)
  expect(container.querySelector('select,[role=listbox],input[type=radio],input[name=version]')).toBeNull()
  expect(screen.getAllByRole('button')).toHaveLength(1)
  expect(screen.queryByText('Managed scan evidence')).toBeNull()
  // 作者身份与技能侧同口径：页面用 ownerDisplayName 渲染，不再读预先拼好的 author 串。
  expect(screen.getByText('plugin.detail.authorLabel Alice')).toBeTruthy()
  expect(screen.getByText('plugin.pages.currentVersion 2.0.0')).toBeTruthy()
  // 版本行按契约渲染：版本号前缀、状态徽标、当前版本徽标（由详情 headline 比对得出）。
  expect(screen.getByText('v1.0.0')).toBeTruthy()
  expect(screen.getByText('plugin.versionState.YANKED')).toBeTruthy()
  expect(screen.getByText('plugin.pages.currentVersionBadge')).toBeTruthy()
  fireEvent.click(screen.getByRole('button', { name: 'plugin.pages.copyPrompt' }))
  expect(copy).toHaveBeenCalledExactlyOnceWith(prompt)
  expect(await screen.findByText(/plugin\.pages\.copies 5/)).toBeTruthy()
  expect(screen.getByText(/plugin\.pages\.reference/)).toBeTruthy()
})

it('S17 refreshes stale details and copies the replacement prompt verbatim', async () => {
  dataUpdatedAt = Date.now() - 61_000
  const replacement = 'Install demo@1.0.0 using the document for 1.0.0'
  refetch.mockResolvedValue({ data: {
    latestVersion: '1.0.0',
    installPrompt: replacement,
    publishedVersion: { id: 3, version: '1.0.0', status: 'PUBLISHED' },
  } })
  vi.stubGlobal('navigator', { clipboard: { writeText: copy } })

  render(<PluginDetailPage />)
  fireEvent.click(screen.getByRole('button', { name: 'plugin.pages.copyPrompt' }))

  expect(refetch).toHaveBeenCalledExactlyOnceWith({ throwOnError: true, cancelRefetch: false })
  await waitFor(() => expect(copy).toHaveBeenCalledExactlyOnceWith(replacement))
})

it('S17 does not copy the stale prompt when the refresh fails', async () => {
  dataUpdatedAt = Date.now() - 61_000
  refetch.mockRejectedValue(new Error('offline'))
  vi.stubGlobal('navigator', { clipboard: { writeText: copy } })

  render(<PluginDetailPage />)
  fireEvent.click(screen.getByRole('button', { name: 'plugin.pages.copyPrompt' }))

  await waitFor(() => expect(toastError).toHaveBeenCalledWith('plugin.pages.copyFailed'))
  expect(copy).not.toHaveBeenCalled()
})

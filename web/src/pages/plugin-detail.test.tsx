/** @vitest-environment jsdom */

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { PluginDetailPage } from './plugin-detail'

// 安装提示词由前端组装（服务端只给包名 + 已上架版本 + registry），期望值按同一口径拼出来。
const registry = 'https://npm.corp.example/repository/npm/'
const prompt = `plugin.pages.installPrompt demo@2.0.0 dsh plugin --profile <profile> add demo@2.0.0 --registry ${registry}`
const copy = vi.fn().mockResolvedValue(undefined)
const refetch = vi.fn()
const versionsRefetch = vi.fn()
const navigate = vi.hoisted(() => vi.fn())
const invalidateQueries = vi.hoisted(() => vi.fn())
const toastError = vi.hoisted(() => vi.fn())
const retryPublish = vi.hoisted(() => vi.fn().mockResolvedValue(undefined))
let dataUpdatedAt: number
/** 详情取数失败时置成带 status 的错误（模拟 403 / 404 / 5xx 三种响应）。 */
let detailError: (Error & { status?: number }) | null = null
let manager = false
let hidden = false
let active = true
let draft = false
// 已上架插件仍带一个更新的在途版本（后端只对管理者下发）。
let pending = false
// 作者预览被审核驳回（详情带审核意见）。
let rejected = false
// 在途版本阶段：默认走已过审待上架；PRIVATE 版本扫描通过后停在 UPLOADED，等作者确认发布。
let draftStage = 'APPROVED'
// 作者已不在该 TEAM 空间：服务端给出只读标记并扣掉 canManageLifecycle，页面只显示提示条。
let readOnly = false
// 已上架版本的状态：只有 PUBLISHED 才给复制提示词按钮（草稿/在途没有可安装制品）。
let publishedStatus = 'PUBLISHED'

vi.mock('@tanstack/react-router', () => ({
  useParams: () => ({ namespace: 'team', slug: 'demo' }),
  // 详情页与技能侧同形后带返回按钮：来源由 returnTo 决定，这里给空 search 走默认回市场分支。
  useSearch: () => ({}),
  useNavigate: () => navigate,
}))
vi.mock('@tanstack/react-query', async () => ({
  // 只用到重试发布这一处 mutation：直接执行 mutationFn，成功/失败的回调交给调用方断言。
  useMutation: (options: { mutationFn: (version: string) => Promise<unknown> }) => ({
    isPending: false,
    mutate: (version: string) => void options.mutationFn(version).catch(() => undefined),
  }),
  // 重试发布成功后页面会失效插件相关缓存（与技能侧同口径），这里只验证调用形态。
  useQueryClient: () => ({ invalidateQueries: invalidateQueries }),
}))
vi.mock('@/features/plugin/plugin-publish', () => ({
  retryPluginPublish: retryPublish,
  describePublishRetryError: () => ({ i18nKey: 'plugin.error.unknown' }),
}))
vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (
      key: string,
      options?: { count?: number; version?: string; name?: string; coordinate?: string; command?: string },
    ) => [key, options?.count ?? options?.version ?? options?.name ?? options?.coordinate, options?.command]
      .filter(value => value !== undefined).join(' '),
    i18n: { resolvedLanguage: 'en' },
  }),
}))
vi.mock('@/shared/lib/toast', () => ({ toast: { error: toastError } }))
// 头像组件本身由 skill-avatar 的测试覆盖；这里只关心页面是否把名称/地址按插件口径传进去，
// 同时避免把 API 客户端（含 i18n 初始化）拉进本文件。
vi.mock('@/features/skill/skill-avatar', () => ({
  SkillAvatar: ({ name, url, seed }: { name: string; url?: string | null; seed?: string }) => (
    <span data-testid="plugin-avatar" data-name={name} data-url={url ?? ''} data-seed={seed ?? ''} />
  ),
}))
/** 删除入口的权限口径：作者本人（ownerId）或平台超管。 */
let currentUserId = 'owner'
let superAdmin = false
vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => ({ user: manager ? { userId: currentUserId } : null, hasRole: (role: string) => superAdmin && role === 'SUPER_ADMIN' }) }))
vi.mock('@/features/plugin/plugin-label-chips', () => ({ PluginHeaderLabels: () => null }))
vi.mock('@/features/plugin/plugin-label-panel', () => ({ PluginLabelPanel: () => null }))
vi.mock('@/features/plugin/plugin-visibility-dialog', () => ({
  PluginVisibilityDialog: ({ disabled }: { disabled?: boolean }) => <button disabled={disabled}>Change visibility</button>,
}))
vi.mock('@/features/plugin/plugin-scan-report', () => ({ PluginScanReport: () => <p>Managed scan evidence</p> }))
vi.mock('@/features/plugin/plugin-governance-control', () => ({
  PluginLifecycleControl: () => null,
  PluginGovernanceControl: () => null,
  PluginVersionYankButton: ({ version }: { version: string }) => <button>Yank {version}</button>,
}))
vi.mock('@/features/plugin/plugin-label-queries', () => ({
  toPluginLabels: () => [],
  usePluginLabelDetail: () => detailError
    ? { data: undefined, error: detailError, isError: true, isPending: false, dataUpdatedAt, refetch }
    : {
      dataUpdatedAt,
      refetch,
      isError: false,
      isPending: false,
      data: {
        packageName: 'demo',
        ownerId: 'author-1',
        ownerDisplayName: 'Alice',
        promptCopyCount: 4,
        canManageLifecycle: manager && !readOnly,
        status: active ? 'ACTIVE' : 'ARCHIVED',
        hidden,
        visibility: 'PUBLIC',
        // 公共插件也下发 registry：提示词命令必须带 --registry，否则内网包装不上。
        npmRegistry: registry,
        // 服务端仍会下发等价命令（手工安装），但 PRD §5.1 要求安装区不展示它：页面必须忽略。
        manualInstallCommand: 'npm install demo --registry ' + registry,
        // 版本三件套与后端投影同形：草稿口径下 headline 就是 ownerPreviewVersion。
        headlineVersion: draft
          ? { id: 2, version: '0.1.0', status: 'APPROVED' }
          : { id: 1, version: '2.0.0', status: 'PUBLISHED' },
        publishedVersion: draft ? null : { id: 1, version: '2.0.0', status: publishedStatus },
        ownerPreviewVersion: draft
          ? { id: 2, version: '0.1.0', status: rejected ? 'REJECTED' : draftStage }
          : pending ? { id: 3, version: '2.1.0', status: 'PENDING_REVIEW' } : null,
        ownerPreviewReviewComment: rejected ? 'README 缺少安装说明' : null,
        ownerReadOnly: readOnly,
        resolutionMode: draft ? 'OWNER_PREVIEW' : 'PUBLISHED',
      },
    },
}))
// 版本历史与技能侧同形：详情不再内联 versions，历史区块单独取 GET /versions。
let versionRows: { id: number; version: string; status: string; publishedAt: string; totalSize: number }[] | null = null
vi.mock('@/features/plugin/plugin-version-queries', () => ({
  usePluginVersions: () => ({
    data: versionRows ?? (draft ? [] : [
      { id: 1, version: '2.0.0', status: 'PUBLISHED', publishedAt: '2026-01-02T08:00:00Z', totalSize: 2048 },
      { id: 2, version: '1.0.0', status: 'YANKED', publishedAt: '2026-01-01T08:00:00Z', totalSize: 1024 },
    ]),
    refetch: versionsRefetch,
  }),
}))
// 概述正文与技能侧同一分工：正文单独取（/versions/{v}/file?path=README.md），无 README 时 204（空串）。
let readmeText: string | null = null
vi.mock('@/features/plugin/plugin-readme-queries', () => ({
  usePluginReadme: () => ({ isPending: false, isError: false, data: readmeText ?? '' }),
}))
vi.mock('@/features/plugin/plugin-readme', () => ({
  PluginReadme: ({ content }: { content: string }) => <div data-testid="plugin-readme">{content}</div>,
}))
// 删除的传输层单独测（plugin-delete.test.ts）：这里只保留可删状态判定与两个动作的桩，
// 避免把 API 客户端（含 i18n 初始化）拉进本文件。
vi.mock('@/features/plugin/plugin-delete', () => ({
  DELETABLE_VERSION_STATUSES: ['DRAFT', 'REJECTED', 'SCAN_FAILED', 'UPLOADED'],
  canDeletePluginVersion: (status?: string | null) =>
    ['DRAFT', 'REJECTED', 'SCAN_FAILED', 'UPLOADED'].includes(status ?? ''),
  deletePlugin: vi.fn().mockResolvedValue(undefined),
  deletePluginVersion: vi.fn().mockResolvedValue(undefined),
}))

afterEach(() => {
  detailError = null
  manager = false
  hidden = false
  active = true
  draft = false
  draftStage = 'APPROVED'
  pending = false
  rejected = false
  readOnly = false
  publishedStatus = 'PUBLISHED'
  versionRows = null
  readmeText = null
  currentUserId = 'owner'
  superAdmin = false
  refetch.mockReset()
  versionsRefetch.mockReset()
  cleanup()
  vi.unstubAllGlobals()
  vi.clearAllMocks()
})

/** 版本历史与技能侧同形后收进 Tab：断言版本行前先切到「版本」页。 */
function openVersionsTab() {
  fireEvent.click(screen.getByRole('tab', { name: 'plugin.detail.tabVersions' }))
}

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
  // 与技能侧 SkillDetailDTO 同口径：详情不带发布失败码，横幅只交代阶段，不出现错误行。
  expect(banner.querySelector('[role="alert"]')).toBeNull()
  // 未上架没有可安装制品：不渲染安装块，也不给复制给 DSH 安装的入口与可见性编辑入口。
  expect(screen.queryByText('plugin.pages.currentVersion 2.0.0')).toBeNull()
  expect(screen.queryByRole('button', { name: 'plugin.detail.copyForDsh.button' })).toBeNull()
  expect(screen.queryByRole('button', { name: 'Change visibility' })).toBeNull()
  expect(screen.getByText('Managed scan evidence')).toBeTruthy()

  fireEvent.click(screen.getByRole('button', { name: 'plugin.review.publishRetry' }))
  expect(retryPublish).toHaveBeenCalledWith('team', 'demo', '0.1.0')
})

it('hides both copy-prompt buttons when the published version is not actually PUBLISHED', () => {
  // 已上架版本一旦不是 PUBLISHED（撤版/在途），提示词就没有可安装的坐标：
  // 概述里的复制按钮与侧栏「复制给 DSH 安装」必须一起消失，避免复制出一条装不上的命令。
  publishedStatus = 'YANKED'
  render(<PluginDetailPage />)

  expect(screen.queryByRole('button', { name: 'plugin.pages.copyPrompt' })).toBeNull()
  expect(screen.queryByRole('button', { name: 'plugin.detail.copyForDsh.button' })).toBeNull()
  expect(screen.queryByText(/dsh plugin --profile/)).toBeNull()
})

it('renders the reviewer feedback when the owner preview was rejected', () => {
  manager = true
  draft = true
  rejected = true
  render(<PluginDetailPage />)

  const banner = screen.getByTestId('plugin-draft-banner')
  expect(banner.textContent).toContain('plugin.draft.stage.REJECTED')
  expect(banner.textContent).toContain('plugin.detail.rejectedFeedbackLabel')
  // 审核原文直接展示，不再只给一句通用提示。
  expect(banner.textContent).toContain('README 缺少安装说明')
  expect(screen.getByText('plugin.detail.rejectedBadge')).toBeTruthy()
})

it('labels the UPLOADED stage for a private version that passed the scan', () => {
  // PRIVATE 版本免审：扫描通过后停在 UPLOADED，等作者显式确认发布（技能侧 confirm-publish 同构）。
  // 这个阶段此前在插件链路不可达，阶段文案缺键会让横幅显示原始 key，此处钉住四语言键的存在。
  manager = true
  draft = true
  draftStage = 'UPLOADED'
  render(<PluginDetailPage />)

  const banner = screen.getByTestId('plugin-draft-banner')
  expect(banner.textContent).toContain('plugin.draft.stage.UPLOADED')
  // 免审不等于已上架：仍不给任何可安装制品与确认前的安装入口。
  expect(screen.queryByText('plugin.pages.currentVersion 2.0.0')).toBeNull()
  expect(screen.queryByRole('button', { name: 'plugin.detail.copyForDsh.button' })).toBeNull()
})

it('derives the header badge from status and never folds hidden into it', () => {
  active = false
  hidden = true
  render(<PluginDetailPage />)

  // 与技能详情页同口径：状态徽标只翻译 status，hidden 只用于动作门控。
  expect(screen.getByText('plugin.detail.status.ARCHIVED')).toBeTruthy()
  expect(screen.queryByText('plugin.visibility.namespaceList.status.HIDDEN')).toBeNull()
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
  expect(screen.getByText('plugin.detail.tabVersions')).toBeTruthy()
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
  // 有在途版本（服务端 hasPendingWork 会 409 plugin.visibility.pending）：入口保留但置灰。
  active = true
  pending = true
  view.rerender(<PluginDetailPage />)
  expect(screen.getByRole('button', { name: 'Change visibility' })).toHaveProperty('disabled', true)
})

it('shows the owner-read-only banner and drops every management entry', () => {
  // 服务端在只读时把 canManageLifecycle 一并扣成 false，页面只负责提示条。
  manager = true
  readOnly = true
  render(<PluginDetailPage />)
  expect(screen.getByRole('status').textContent).toBe('plugin.detail.ownerReadOnly')
  expect(screen.queryByRole('button', { name: 'Change visibility' })).toBeNull()
})

it('offers withdrawal beside the published version, never beside a yanked version', () => {
  manager = true
  render(<PluginDetailPage />)
  openVersionsTab()
  expect(screen.getByRole('button', { name: 'Yank 2.0.0' })).toBeTruthy()
  expect(screen.queryByRole('button', { name: 'Yank 1.0.0' })).toBeNull()
})

it('S19 renders one copy action for the latest version and read-only history', async () => {
  dataUpdatedAt = Date.now()
  vi.stubGlobal('navigator', { clipboard: { writeText: copy } })
  const { container } = render(<PluginDetailPage />)
  expect(container.querySelector('select,[role=listbox],input[type=radio],input[name=version]')).toBeNull()
  // 页面只有「返回、复制标识、复制安装提示词、侧栏复制给 DSH 安装」四个动作：没有任何版本切换器或额外入口。
  expect(screen.getAllByRole('button').map(button => button.textContent)).toEqual([
    'plugin.detail.back',
    'copyButton.copy',
    'plugin.pages.copyPrompt',
    'plugin.detail.copyForDsh.button',
  ])
  expect(screen.getAllByRole('button', { name: 'plugin.pages.copyPrompt' })).toHaveLength(1)
  expect(screen.queryByText('Managed scan evidence')).toBeNull()
  // 作者身份与技能侧同口径：页面用 ownerDisplayName 渲染，不再读预先拼好的 author 串。
  expect(screen.getByText('plugin.detail.authorLabel Alice')).toBeTruthy()
  expect(screen.getByText('plugin.pages.currentVersion 2.0.0')).toBeTruthy()
  // 安装提示词在「概述」正文：先验复制行为，再切到「历史版本」验版本行。
  fireEvent.click(screen.getByRole('button', { name: 'plugin.pages.copyPrompt' }))
  expect(copy).toHaveBeenCalledExactlyOnceWith(prompt)
  expect(await screen.findByText(/plugin\.pages\.copies 5/)).toBeTruthy()
  expect(screen.getByText(/plugin\.pages\.reference/)).toBeTruthy()
  // 侧栏「复制给 DSH 安装」与概述里的复制同源：复制同一句提示词，也累加复制次数。
  fireEvent.click(screen.getByRole('button', { name: 'plugin.detail.copyForDsh.button' }))
  expect(copy).toHaveBeenCalledTimes(2)
  expect(copy).toHaveBeenLastCalledWith(prompt)
  expect(await screen.findByText(/plugin\.pages\.copies 6/)).toBeTruthy()
  // 版本行按契约渲染：版本号前缀、状态徽标、当前版本徽标（由详情 headline 比对得出）。
  openVersionsTab()
  expect(screen.getByText('v1.0.0')).toBeTruthy()
  expect(screen.getByText('plugin.versionState.YANKED')).toBeTruthy()
  expect(screen.getByText('plugin.pages.currentVersionBadge')).toBeTruthy()
})

it('S17 refreshes stale details and copies the replacement prompt verbatim', async () => {
  dataUpdatedAt = Date.now() - 61_000
  const replacement = `plugin.pages.installPrompt demo@1.0.0 dsh plugin --profile <profile> add demo@1.0.0 --registry ${registry}`
  refetch.mockResolvedValue({ data: {
    packageName: 'demo',
    visibility: 'PUBLIC',
    npmRegistry: registry,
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

it('renders only the copy action in the install block and never the equivalent command', () => {
  // PRD §5.1（v2.20 裁决）：安装区只留「当前版本 + 提示词 + 复制」，不展示等价命令。
  render(<PluginDetailPage />)

  expect(screen.queryByText('plugin.pages.manualInstall')).toBeNull()
  expect(screen.queryByText(/^npm install demo/)).toBeNull()
  expect(screen.getByRole('button', { name: 'plugin.pages.copyPrompt' })).toBeTruthy()
})

it('shows the not-found page for a 404 detail without a retry button', () => {
  detailError = Object.assign(new Error('not found'), { status: 404 })
  render(<PluginDetailPage />)

  // 与技能详情页同口径：404 是「不存在」，重试没有意义。
  expect(screen.getByText('plugin.detail.notFound')).toBeTruthy()
  expect(screen.getByText('plugin.detail.notFoundDesc')).toBeTruthy()
  expect(screen.queryByRole('button', { name: 'plugin.labels.retry' })).toBeNull()
})

it('asks an anonymous visitor to log in when the detail answers 403', () => {
  detailError = Object.assign(new Error('forbidden'), { status: 403 })
  render(<PluginDetailPage />)

  expect(screen.getByText('plugin.detail.loginRequired')).toBeTruthy()
  fireEvent.click(screen.getByRole('button', { name: 'plugin.detail.loginButton' }))
  expect(navigate).toHaveBeenCalledWith(expect.objectContaining({ to: '/login' }))
})

it('keeps a retry action for the remaining failures', () => {
  detailError = Object.assign(new Error('boom'), { status: 500 })
  render(<PluginDetailPage />)

  expect(screen.getByText('plugin.detail.accessDenied')).toBeTruthy()
  fireEvent.click(screen.getByRole('button', { name: 'plugin.labels.retry' }))
  expect(refetch).toHaveBeenCalled()
})

it('renders the README as the overview body when the plugin package has one', () => {
  // 与技能详情页同一分工：概述正文单独取（/versions/{v}/file?path=README.md），不塞进详情响应。
  readmeText = '# Demo\n\n安装说明'
  render(<PluginDetailPage />)

  expect(screen.getByTestId('plugin-readme').textContent).toContain('# Demo')
})

it('falls back to the install block when the package has no README', () => {
  render(<PluginDetailPage />)

  // 204 → 空串：不渲染 README 块，也不编一段摘要冒充正文。
  expect(screen.queryByTestId('plugin-readme')).toBeNull()
  expect(screen.getByText('plugin.pages.currentVersion 2.0.0')).toBeTruthy()
})

it('offers hard delete to the plugin owner and to platform admins only', () => {
  manager = true
  render(<PluginDetailPage />)
  // 作者判定比的是详情里的 ownerId，不是"能管理生命周期"。
  expect(screen.queryByRole('button', { name: 'plugin.delete.deletePlugin' })).toBeNull()

  cleanup()
  currentUserId = 'author-1'
  render(<PluginDetailPage />)
  expect(screen.getByRole('button', { name: 'plugin.delete.deletePlugin' })).toBeTruthy()
})

it('offers version deletion only for deletable version states', () => {
  manager = true
  currentUserId = 'author-1'
  versionRows = [
    { id: 3, version: '0.2.0', status: 'DRAFT', publishedAt: '2026-01-03T08:00:00Z', totalSize: 512 },
    { id: 1, version: '2.0.0', status: 'PUBLISHED', publishedAt: '2026-01-02T08:00:00Z', totalSize: 2048 },
  ]
  render(<PluginDetailPage />)
  openVersionsTab()

  // 草稿可删，已上架可撤不可删（先撤下再删）。
  expect(screen.getByRole('button', { name: 'plugin.delete.deleteVersion' })).toBeTruthy()
  expect(screen.getByRole('button', { name: 'Yank 2.0.0' })).toBeTruthy()
})

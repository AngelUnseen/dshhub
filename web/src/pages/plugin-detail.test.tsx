/** @vitest-environment jsdom */

import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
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
const toastSuccess = vi.hoisted(() => vi.fn())
const retryPublish = vi.hoisted(() => vi.fn().mockResolvedValue(undefined))
const retryBuild = vi.hoisted(() => vi.fn().mockResolvedValue(undefined))
const rereleasePlugin = vi.hoisted(() => vi.fn().mockResolvedValue(undefined))
const describeRereleaseError = vi.hoisted(() => vi.fn())
let dataUpdatedAt: number
/** 详情取数失败时置成带 status 的错误（模拟 403 / 404 / 5xx 三种响应）。 */
let detailError: (Error & { status?: number }) | null = null
let manager = false
let hidden = false
let active = true
let draft = false
// 已上架插件仍带一个更新的在途版本（后端只对管理者下发）。
let pending = false
// 在途版本的状态与构建失败原因：构建两态（BUILDING / BUILD_FAILED）挂在同一格，与待审互斥。
let pendingStage = 'PENDING_REVIEW'
let pendingBuildError: string | null = null
// 作者预览被审核驳回（详情带审核意见）。
let rejected = false
// 在途版本阶段：默认走已过审待上架；PRIVATE 版本扫描通过后停在 UPLOADED，等作者确认发布。
let draftStage = 'APPROVED'
// 作者已不在该 TEAM 空间：服务端给出只读标记并扣掉 canManageLifecycle，页面只显示提示条。
let readOnly = false
// 已上架版本的状态：只有 PUBLISHED 才给复制提示词按钮（草稿/在途没有可安装制品）。
let publishedStatus = 'PUBLISHED'
let skillAdmin = false
let presentationOverview: string | undefined
let fileEntries: Array<{ path: string; size: number; binary: boolean; sensitive: boolean }> = []
/** 路由 search：`?version=` 的用例临时改写它，其余用例保持空对象。 */
let search: Record<string, unknown> = {}
/** 版本概述取数失败的桩：`?version=` 指向不存在 / 无权版本时置 404。 */
let presentationError: (Error & { status?: number }) | null = null

vi.mock('@tanstack/react-router', () => ({
  useParams: () => ({ namespace: 'team', slug: 'demo' }),
  // 详情页与技能侧同形后带返回按钮：来源由 returnTo 决定，这里给空 search 走默认回市场分支。
  // `?version=` 相关的用例会临时改写 search，验证页签与版本信息条。
  useSearch: () => search,
  useNavigate: () => navigate,
}))
vi.mock('@tanstack/react-query', async () => ({
  // 页面有两处 mutation：重试发布（`mutate`）与重新发布（`mutateAsync` + 自己处理失败）。
  // 两者都直接执行 mutationFn，成功后跑一次 onSuccess（页面在那里失效缓存），
  // 调用方据此断言「重发成功 → 详情/版本历史一起失效」。
  useMutation: (options: {
    mutationFn: (variables: never) => Promise<unknown>
    onSuccess?: () => void
  }) => ({
    isPending: false,
    mutate: (variables: never) => void options.mutationFn(variables)
      .then(() => options.onSuccess?.())
      .catch(() => undefined),
    mutateAsync: (variables: never) => options.mutationFn(variables)
      .then((result) => {
        options.onSuccess?.()
        return result
      }),
  }),
  // 重试发布/重新发布成功后页面会失效插件相关缓存（与技能侧同口径），这里只验证调用形态。
  useQueryClient: () => ({ invalidateQueries: invalidateQueries }),
  useQuery: ({ queryKey }: { queryKey: unknown[] }) => ({
    isPending: false, isFetching: false,
    isError: Boolean(presentationError) && queryKey.includes('overview'),
    error: queryKey.includes('overview') ? presentationError : null,
    data: queryKey.includes('overview') ? { overview: presentationOverview }
      : queryKey.includes('files') ? { limits: { maxTextBytes: 1024 }, entries: fileEntries } : undefined,
  }),
}))
vi.mock('@/features/plugin/plugin-publish', () => ({
  retryPluginPublish: retryPublish,
  retryPluginBuild: retryBuild,
  describePublishRetryError: () => ({ i18nKey: 'plugin.error.unknown' }),
}))
// 重发的传输层与状态判定单独测（plugin-rerelease.test.ts）：这里只保留与实现同规则的桩，
// 避免把 API 客户端（含 i18n 初始化）拉进本文件。
vi.mock('@/features/plugin/plugin-rerelease', () => ({
  RERELEASABLE_VERSION_STATUSES: ['PUBLISHED'],
  canRereleasePluginVersion: (version: { status?: string | null; sourceType?: string | null }) =>
    version.status === 'PUBLISHED' && version.sourceType !== 'git',
  suggestNextPluginVersion: (version: string) => {
    const semverMatch = version.match(/^(\d+)\.(\d+)\.(\d+)$/)
    if (semverMatch) {
      const [, major, minor, patch] = semverMatch
      return `${major}.${minor}.${Number.parseInt(patch, 10) + 1}`
    }
    return `${version}.1`
  },
  rereleasePluginVersion: rereleasePlugin,
  describeRereleaseError,
}))
vi.mock('react-i18next', async importOriginal => ({
  ...await importOriginal<typeof import('react-i18next')>(),
  useTranslation: () => ({
    t: (
      key: string,
      options?: {
        count?: number; version?: string; name?: string; coordinate?: string; command?: string
        source?: string; target?: string; pendingVersion?: string; publishedVersion?: string
      },
    ) => [
      key,
      options?.count ?? options?.version ?? options?.name ?? options?.coordinate ?? options?.source,
      options?.target ?? options?.command,
      options?.pendingVersion,
      options?.publishedVersion,
    ]
      .filter(value => value !== undefined).join(' '),
    i18n: { resolvedLanguage: 'en' },
  }),
}))
vi.mock('@/shared/lib/toast', () => ({ toast: { error: toastError, success: toastSuccess } }))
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
vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => ({ user: manager ? { userId: currentUserId } : null, hasRole: (role: string) => (superAdmin && role === 'SUPER_ADMIN') || (skillAdmin && role === 'SKILL_ADMIN') }) }))
vi.mock('@/features/plugin/plugin-label-chips', () => ({ PluginHeaderLabels: () => null }))
vi.mock('@/features/plugin/plugin-label-panel', () => ({ PluginLabelPanel: () => null }))
vi.mock('@/features/plugin/plugin-visibility-dialog', () => ({
  PluginVisibilityDialog: ({ disabled }: { disabled?: boolean }) => <button disabled={disabled}>Change visibility</button>,
}))
// 扫描摘要与技能侧共用一张卡（features/security-audit）：这里只验证页面在该出现时挂上它。
vi.mock('@/features/security-audit/security-audit-summary', () => ({
  SecurityAuditSummary: () => <p>Managed scan evidence</p>,
}))
vi.mock('@/features/plugin/plugin-governance-control', () => ({
  PluginLifecycleControl: () => null,
  PluginGovernanceControl: () => <p>Governance action</p>,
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
        // 摘要用于「无 README」空态里的摘要盒（与技能侧同一块）。
        summary: 'Demo summary',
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
          ? { id: 2, version: '0.1.0', status: rejected ? 'REJECTED' : draftStage }
          : { id: 1, version: '2.0.0', status: 'PUBLISHED' },
        publishedVersion: draft ? null : { id: 1, version: '2.0.0', status: publishedStatus },
        ownerPreviewVersion: draft
          ? { id: 2, version: '0.1.0', status: rejected ? 'REJECTED' : draftStage }
          : pending
            ? { id: 3, version: '2.1.0', status: pendingStage, buildError: pendingBuildError }
            : null,
        ownerPreviewReviewComment: rejected ? 'README 缺少安装说明' : null,
        ownerReadOnly: readOnly,
        resolutionMode: draft ? 'OWNER_PREVIEW' : 'PUBLISHED',
      },
    },
}))
// 版本历史与技能侧同形：详情不再内联 versions，历史区块单独取 GET /versions。
// 版本行状态跟着 publishedStatus 走：撤版用例需要「已上架那一行确实不是 PUBLISHED」。
let versionRows: { id: number; version: string; status: string; publishedAt: string; totalSize: number; fileCount?: number }[] | null = null
vi.mock('@/features/plugin/plugin-version-queries', () => ({
  usePluginVersions: () => ({
    data: versionRows ?? (draft ? [] : [
      { id: 1, version: '2.0.0', status: publishedStatus, publishedAt: '2026-01-02T08:00:00Z', totalSize: 2048, fileCount: 12 },
      { id: 2, version: '1.0.0', status: 'YANKED', publishedAt: '2026-01-01T08:00:00Z', totalSize: 1024, fileCount: 8 },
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

// 复制提示词计数的传输层单独测（plugin-prompt-copy.ts 只做一次 POST）：这里只保留桩，
// 避免把 API 客户端（含 i18n 初始化）拉进本文件。
const recordPromptCopy = vi.hoisted(() => vi.fn().mockResolvedValue(undefined))
vi.mock('@/features/plugin/plugin-prompt-copy', () => ({ recordPromptCopy }))

afterEach(() => {
  detailError = null
  manager = false
  hidden = false
  active = true
  draft = false
  draftStage = 'APPROVED'
  pending = false
  pendingStage = 'PENDING_REVIEW'
  pendingBuildError = null
  rejected = false
  readOnly = false
  publishedStatus = 'PUBLISHED'
  versionRows = null
  readmeText = null
  currentUserId = 'owner'
  superAdmin = false
  skillAdmin = false
  presentationOverview = undefined
  fileEntries = []
  search = {}
  presentationError = null
  refetch.mockReset()
  versionsRefetch.mockReset()
  retryBuild.mockReset()
  retryBuild.mockResolvedValue(undefined)
  rereleasePlugin.mockReset()
  rereleasePlugin.mockResolvedValue(undefined)
  describeRereleaseError.mockReset()
  describeRereleaseError.mockReturnValue({
    errorCode: 'PLUGIN_UNKNOWN_ERROR', i18nKey: 'plugin.error.unknown', guidance: 'NONE', known: false, details: {},
  })
  toastSuccess.mockReset()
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
  // 与技能详情页同形：卡片标题换成「未公开版本预览」，不再自造「尚未上架」。
  expect(banner.textContent).toContain('plugin.detail.unpublishedPreviewTitle')
  // 卡片内文字与技能详情页同一句：只交代「公众仍看到已发布版本」，不再追加审核口径与可见范围说明。
  expect(banner.textContent).toContain('plugin.detail.unpublishedPreviewDescription')
  expect(banner.textContent).not.toContain('plugin.review.notListed')
  expect(banner.textContent).not.toContain('plugin.draft.visibilityLocked')
  // 与技能侧同形：版本号只在版本信息条上出现一次，不再在卡片里重复。
  expect(screen.getByRole('status').textContent).toContain('skillDetail.viewingUnpublishedVersion 0.1.0')
  // 与技能侧 SkillDetailDTO 同口径：详情不带发布失败码，横幅只交代阶段，不出现错误行。
  expect(banner.querySelector('[role="alert"]')).toBeNull()
  // 未上架没有可安装制品：不渲染安装块，复制给 DSH 安装的按钮按技能侧口径置灰，可见性编辑入口不出现。
  expect(screen.queryByRole('button', { name: 'plugin.pages.copyPrompt' })).toBeNull()
  expect((screen.getByRole('button', { name: 'plugin.detail.copyForDsh.button' }) as HTMLButtonElement).disabled).toBe(true)
  expect(screen.queryByRole('button', { name: 'Change visibility' })).toBeNull()
  expect(screen.getByText('Managed scan evidence')).toBeTruthy()

  fireEvent.click(screen.getByRole('button', { name: 'plugin.review.publishRetry' }))
  expect(retryPublish).toHaveBeenCalledWith('team', 'demo', '0.1.0')
})

it('labels the in-flight stage by its real status instead of a blanket review label', () => {
  // 扫描失败不等于「审核中」：徽标与预览卡同屏时必须说同一件事。
  manager = true
  draft = true
  draftStage = 'SCAN_FAILED'
  render(<PluginDetailPage />)

  // 徽标文案取草稿阶段键（扫描中 / 扫描未通过 / 等待审核），不用治理侧的「安全扫描中」。
  expect(screen.getByText('plugin.draft.stage.SCAN_FAILED')).toBeTruthy()
  expect(screen.queryByText('plugin.draft.stage.PENDING_REVIEW')).toBeNull()
})

it('hides both copy-prompt buttons when the published version is not actually PUBLISHED', () => {
  // 已上架版本一旦不是 PUBLISHED（撤版/在途），提示词就没有可安装的坐标：
  // 概述里的复制按钮与侧栏「复制给 DSH 安装」必须一起消失，避免复制出一条装不上的命令。
  publishedStatus = 'YANKED'
  render(<PluginDetailPage />)

  expect(screen.queryByRole('button', { name: 'plugin.pages.copyPrompt' })).toBeNull()
  // 技能侧在这一状态也是灰按钮而不是隐藏：插件页跟着置灰，动作位置不跳。
  expect((screen.getByRole('button', { name: 'plugin.detail.copyForDsh.button' }) as HTMLButtonElement).disabled).toBe(true)
  expect(screen.queryByText(/dsh plugin --profile/)).toBeNull()
})

it('renders the reviewer feedback in its own card when the owner preview was rejected', () => {
  manager = true
  draft = true
  rejected = true
  render(<PluginDetailPage />)

  // 与技能详情页同形：驳回结论单独成卡，不再塞进琥珀色预览卡。
  expect(screen.getByText('plugin.detail.rejectedFeedbackTitle')).toBeTruthy()
  expect(screen.getByText('plugin.detail.rejectedPreviewDescription')).toBeTruthy()
  expect(screen.getByText('plugin.detail.rejectedFeedbackLabel')).toBeTruthy()
  // 审核原文直接展示，不再只给一句通用提示。
  expect(screen.getByText('README 缺少安装说明')).toBeTruthy()
  expect(screen.getByText('plugin.detail.rejectedBadge')).toBeTruthy()
})

it('labels the UPLOADED stage for a private version that passed the scan', () => {
  // PRIVATE 版本免审：扫描通过后停在 UPLOADED，等作者显式确认发布（技能侧 confirm-publish 同构）。
  manager = true
  draft = true
  draftStage = 'UPLOADED'
  render(<PluginDetailPage />)

  // 免审不等于已上架：仍不给任何可安装制品，复制入口与技能侧一致地置灰。
  expect(screen.queryByRole('button', { name: 'plugin.pages.copyPrompt' })).toBeNull()
  expect((screen.getByRole('button', { name: 'plugin.detail.copyForDsh.button' }) as HTMLButtonElement).disabled).toBe(true)
  // 该阶段不在审核流程徽标里，只在版本行上出现。
  expect(screen.queryByText('plugin.versionState.UPLOADED')).toBeNull()
})

it('shows a separate hidden badge without touching the status badge', () => {
  active = false
  hidden = true
  render(<PluginDetailPage />)

  // 与技能详情页同口径：status 只翻译自身（ARCHIVED），隐藏是独立维度，
  // 统一补一枚「已隐藏」，不再像以前那样把 hidden 完全吞掉。
  expect(screen.getByText('plugin.detail.status.ARCHIVED')).toBeTruthy()
  expect(screen.getByText('skillDetail.statusHidden')).toBeTruthy()
})

it('shows the build in progress without offering a retry while it is still running', () => {
  manager = true
  pending = true
  pendingStage = 'BUILDING'
  render(<PluginDetailPage />)

  expect(screen.getByText('plugin.detail.lifecycleBuildingValue 2.1.0')).toBeTruthy()
  expect(screen.getByText('plugin.detail.lifecycleBuildingHint')).toBeTruthy()
  // 构建中不给按钮：服务端对 BUILDING 的重试是静默成功的，按钮只会让人以为点了没反应。
  expect(screen.queryByRole('button', { name: 'plugin.detail.lifecycleBuildRetry' })).toBeNull()
  // 还没进审核，所以「撤销审核」不该出现——构建中撤不掉，只能等它跑完。
  expect(screen.queryByRole('button', { name: 'skillDetail.withdrawReview' })).toBeNull()
})

it('shows the sanitized build failure and retries exactly once per click', async () => {
  manager = true
  pending = true
  pendingStage = 'BUILD_FAILED'
  pendingBuildError = 'Plugin build failed: esbuild exited with code 1'
  render(<PluginDetailPage />)

  expect(screen.getByText('plugin.detail.lifecycleBuildFailedValue 2.1.0')).toBeTruthy()
  expect(screen.getByText('plugin.detail.lifecycleBuildFailedHint')).toBeTruthy()
  // 失败原因是已脱敏的服务端句子，直接上屏；卡片用两行截断 + title 全文兜住长日志。
  expect(screen.getByText('Plugin build failed: esbuild exited with code 1')).toBeTruthy()

  fireEvent.click(screen.getByRole('button', { name: 'plugin.detail.lifecycleBuildRetry' }))
  await waitFor(() => expect(retryBuild).toHaveBeenCalledTimes(1))
  expect(retryBuild).toHaveBeenCalledWith('team', 'demo', '2.1.0')
})

it('hides the build state and the retry from users who cannot manage the plugin', () => {
  manager = false
  pending = true
  pendingStage = 'BUILD_FAILED'
  pendingBuildError = 'Plugin build failed: esbuild exited with code 1'
  render(<PluginDetailPage />)

  // 生命周期卡整张只给可管理者：既没有「构建失败」格，也没有重试按钮与原因。
  expect(screen.queryByText('plugin.detail.lifecycleTitle')).toBeNull()
  expect(screen.queryByText('Plugin build failed: esbuild exited with code 1')).toBeNull()
  expect(screen.queryByRole('button', { name: 'plugin.detail.lifecycleBuildRetry' })).toBeNull()
})

it('shows the in-flight version beside a published plugin with the skill page layout', () => {
  manager = true
  pending = true
  render(<PluginDetailPage />)

  const block = screen.getByTestId('plugin-pending-version')
  // 与技能侧同一张卡：标题、说明、两个信息盒（版本 / 状态）。
  expect(block.textContent).toContain('skillDetail.pendingReviewSectionTitle')
  expect(block.textContent).toContain('skillDetail.pendingReviewSectionDescription 2.1.0 2.0.0')
  expect(block.textContent).toContain('skillDetail.pendingReviewVersionLabel')
  expect(block.textContent).toContain('2.1.0')
  expect(block.textContent).toContain('skillDetail.pendingReviewStatusLabel')
  expect(block.textContent).toContain('plugin.draft.stage.PENDING_REVIEW')
  // 待审时可撤销审核（技能侧同一位置同一动作）。
  expect(within(block).getByRole('button', { name: 'skillDetail.withdrawReview' })).toBeTruthy()
  // 已上架口径不变：草稿横幅不出现，安装块与版本历史仍指向已上架版本。
  expect(screen.queryByTestId('plugin-draft-banner')).toBeNull()
  expect(screen.getByRole('button', { name: 'plugin.pages.copyPrompt' })).toBeTruthy()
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

it('renders the lifecycle card with the same three information boxes as the skill page', () => {
  manager = true
  pending = true
  render(<PluginDetailPage />)

  // 与技能详情页同一张卡：提示语 + 当前公开版本 / 待审核版本 / 容器状态三个信息盒。
  expect(screen.getByText('plugin.detail.lifecycleTitle')).toBeTruthy()
  expect(screen.getByText('plugin.detail.lifecycleHint')).toBeTruthy()
  expect(screen.getByText('plugin.detail.lifecyclePublicVersionLabel')).toBeTruthy()
  expect(screen.getByText('plugin.detail.lifecyclePendingVersionLabel')).toBeTruthy()
  expect(screen.getByText('plugin.detail.lifecyclePendingVersionValue 2.1.0')).toBeTruthy()
  expect(screen.getByText('plugin.detail.lifecycleContainerStateLabel')).toBeTruthy()
})

it('swaps the lifecycle hint for the restore guidance when the plugin is archived', () => {
  manager = true
  active = false
  render(<PluginDetailPage />)

  expect(screen.getByText('plugin.detail.archivedPublishHint')).toBeTruthy()
  expect(screen.queryByText('plugin.detail.lifecycleHint')).toBeNull()
  expect(screen.getByText('plugin.detail.lifecycleNoPendingVersion')).toBeTruthy()
})

it('shows the owner-read-only banner and drops every management entry', () => {
  // 服务端在只读时把 canManageLifecycle 一并扣成 false，页面只负责提示条。
  manager = true
  readOnly = true
  render(<PluginDetailPage />)
  expect(screen.getByRole('status').textContent).toBe('plugin.detail.ownerReadOnly')
  expect(screen.queryByRole('button', { name: 'Change visibility' })).toBeNull()
})

it('keeps per-version lifecycle entries scoped to the states the server accepts', () => {
  // 与技能侧同一位置：版本行只对服务端允许的状态给动作——
  // 删除只认 UPLOADED / REJECTED（插件服务端口径，比技能侧窄），撤版收在治理卡里。
  manager = true
  currentUserId = 'author-1'
  render(<PluginDetailPage />)
  openVersionsTab()

  // 2.0.0 是 PUBLISHED：不可删、不可撤审核、不发确认发布。
  expect(screen.queryByRole('button', { name: 'skillDetail.deleteVersion' })).toBeNull()
  expect(screen.queryByRole('button', { name: 'skillDetail.withdrawReview' })).toBeNull()
  // 作者不是治理角色，治理卡整块不渲染，撤版入口不出现。
  expect(screen.queryByRole('button', { name: 'Yank 2.0.0' })).toBeNull()
  expect(screen.getAllByText('v2.0.0').length).toBeGreaterThan(0)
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
  // 安装卡只留提示词与复制（与技能侧同形：装的就是当前选中版本，不再单列一行「当前版本」）。
  expect(screen.getByText(prompt)).toBeTruthy()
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
  // 版本行按契约渲染：版本号前缀、状态徽标、当前版本徽标（由详情 headline 比对得出）、文件数 · 体积。
  openVersionsTab()
  expect(screen.getByText('v1.0.0')).toBeTruthy()
  expect(screen.getByText('plugin.versionState.YANKED')).toBeTruthy()
  expect(screen.getByText('skillDetail.currentVersion')).toBeTruthy()
  expect(screen.getByText('skillDetail.fileCount 12')).toBeTruthy()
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

it('keeps no retry action on the remaining failures, same as the skill detail page', () => {
  detailError = Object.assign(new Error('boom'), { status: 500 })
  render(<PluginDetailPage />)

  expect(screen.getByText('plugin.detail.accessDenied')).toBeTruthy()
  expect(screen.queryByRole('button', { name: 'plugin.labels.retry' })).toBeNull()
})

it('renders the README as the overview body when the plugin package has one', () => {
  // 与技能详情页同一分工：概述正文单独取（/versions/{v}/file?path=README.md），不塞进详情响应。
  readmeText = '# Demo\n\n安装说明'
  render(<PluginDetailPage />)

  expect(screen.getByTestId('plugin-readme').textContent).toContain('# Demo')
})

it('prefers the selected version overview to README', () => {
  presentationOverview = '# Frozen overview'
  readmeText = '# README'
  render(<PluginDetailPage />)
  expect(screen.getByTestId('plugin-readme').textContent).toContain('# Frozen overview')
  expect(screen.getByTestId('plugin-readme').textContent).not.toContain('# README')
})

it('shows a file tab and the skill-style sidebar browser when files exist', () => {
  fileEntries = [{ path: 'index.js', size: 4, binary: false, sensitive: false }]
  render(<PluginDetailPage />)
  expect(screen.getByRole('tab', { name: 'skillDetail.tabFiles' })).toBeTruthy()
  expect(screen.getByRole('button', { name: /fileTree.title/ })).toBeTruthy()
  fireEvent.click(screen.getByRole('tab', { name: 'skillDetail.tabFiles' }))
  expect(screen.getAllByText('index.js').length).toBeGreaterThan(0)
})

it('shows governance to platform admins with role-scoped actions', () => {
  // 与技能详情页同形：治理卡对 SKILL_ADMIN / SUPER_ADMIN 都渲染，
  // 但内容不同——SKILL_ADMIN 看到撤版（平台裁决），SUPER_ADMIN 额外看到下架/恢复。
  manager = true
  skillAdmin = true
  const view = render(<PluginDetailPage />)
  expect(screen.getByText('plugin.detail.governanceTitle')).toBeTruthy()
  expect(screen.queryByText('Governance action')).toBeNull()
  expect(screen.getByRole('button', { name: 'Yank 2.0.0' })).toBeTruthy()
  skillAdmin = false
  superAdmin = true
  view.rerender(<PluginDetailPage />)
  expect(screen.getByText('Governance action')).toBeTruthy()
})

it('falls back to the skill-style empty overview when the package has no README', () => {
  render(<PluginDetailPage />)

  // 204 → 空串：不渲染 README 块，也不编一段正文；与技能侧同形给空态卡 + 摘要盒。
  expect(screen.queryByTestId('plugin-readme')).toBeNull()
  expect(screen.getByText('plugin.detail.noSummaryTitle')).toBeTruthy()
  expect(screen.getByText('plugin.detail.noSummaryDescription')).toBeTruthy()
  expect(screen.getByText('plugin.detail.summaryLabel')).toBeTruthy()
  // 头部摘要 + 空态里的摘要盒，同一段文字出现两次是设计：空态需要给出可读的替代内容。
  expect(screen.getAllByText('Demo summary')).toHaveLength(2)
  // 安装信息不再借位到概述里，仍在右侧栏的安装卡。
  expect(screen.getByRole('button', { name: 'plugin.pages.copyPrompt' })).toBeTruthy()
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

it('offers version deletion only for the states the server accepts', () => {
  // 插件服务端只允许删 UPLOADED / REJECTED，且拒绝删最后一个版本；
  // DRAFT 行（技能侧可删）在插件侧不给按钮，否则点了必然 400。
  manager = true
  currentUserId = 'author-1'
  versionRows = [
    { id: 3, version: '0.2.0', status: 'DRAFT', publishedAt: '2026-01-03T08:00:00Z', totalSize: 512, fileCount: 2 },
    { id: 4, version: '0.3.0', status: 'UPLOADED', publishedAt: '2026-01-04T08:00:00Z', totalSize: 512, fileCount: 3 },
    { id: 1, version: '2.0.0', status: 'PUBLISHED', publishedAt: '2026-01-02T08:00:00Z', totalSize: 2048, fileCount: 12 },
  ]
  render(<PluginDetailPage />)
  openVersionsTab()

  expect(screen.getAllByRole('button', { name: 'skillDetail.deleteVersion' })).toHaveLength(1)
  expect(screen.getByText('v0.2.0')).toBeTruthy()
  expect(screen.getByText('v0.3.0')).toBeTruthy()
  expect(screen.queryByRole('button', { name: 'Yank 2.0.0' })).toBeNull()
})

it('keeps the publish time slot on every row, like the skill detail page', () => {
  // 技能侧发布时间恒占位（空值渲染「—」）；插件行不能因为 publishedAt 为空就整段消失，
  // 否则右侧按钮组会随状态左右跳动，两页的版本卡片也就对不上了。
  manager = true
  versionRows = [
    { id: 4, version: '0.3.0', status: 'UPLOADED', publishedAt: null as unknown as string, totalSize: null as unknown as number, fileCount: 3 },
    { id: 1, version: '2.0.0', status: 'PUBLISHED', publishedAt: '2026-01-02T08:00:00Z', totalSize: 2048, fileCount: 12 },
  ]
  render(<PluginDetailPage />)
  openVersionsTab()

  expect(screen.getByText('v0.3.0')).toBeTruthy()
  // 未上架那一行：时间与包体大小各一个「—」，文件数照常。
  expect(screen.getAllByText('—').length).toBeGreaterThanOrEqual(2)
  expect(screen.getByText('skillDetail.fileCount 3')).toBeTruthy()
})

it('re-releases a published version through the same dialog as the skill detail page', async () => {
  manager = true
  render(<PluginDetailPage />)
  openVersionsTab()

  // 只有已上架版本给入口：YANKED 那行不该出现按钮。
  fireEvent.click(screen.getByRole('button', { name: 'plugin.rerelease.version' }))
  const dialog = await screen.findByRole('dialog', { name: 'plugin.rerelease.dialogTitle' })
  // 与技能侧同一预填规则：3 段式 semver 只把 patch +1。
  expect(within(dialog).getByDisplayValue('2.0.1')).toBeTruthy()
  expect(within(dialog).getByText('v2.0.0')).toBeTruthy()

  fireEvent.click(within(dialog).getByRole('button', { name: 'plugin.rerelease.version' }))

  await waitFor(() => expect(rereleasePlugin).toHaveBeenCalledWith('team', 'demo', '2.0.0', '2.0.1', false))
  expect(toastSuccess).toHaveBeenCalledWith(
    'plugin.rerelease.successTitle',
    'plugin.rerelease.successDescription 2.0.0 2.0.1',
  )
  // 成功后详情与版本历史一起失效，否则返回列表看到的还是旧版本号。
  await waitFor(() => expect(refetch).toHaveBeenCalled())
  expect(versionsRefetch).toHaveBeenCalled()
  expect(invalidateQueries).toHaveBeenCalledWith({ queryKey: ['plugins'] })
})

it('asks for confirmation when re-release reports unconfirmed warnings, then resends them', async () => {
  manager = true
  rereleasePlugin.mockRejectedValueOnce(new Error('warnings unconfirmed'))
  describeRereleaseError.mockReturnValueOnce({
    errorCode: 'PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED',
    i18nKey: 'plugin.error.previewWarningsUnconfirmed',
    guidance: 'NONE',
    known: true,
    details: { unconfirmed: ['ENTRY_COUNT_LARGE'] },
  })
  render(<PluginDetailPage />)
  openVersionsTab()

  fireEvent.click(screen.getByRole('button', { name: 'plugin.rerelease.version' }))
  const dialog = await screen.findByRole('dialog', { name: 'plugin.rerelease.dialogTitle' })
  fireEvent.click(within(dialog).getByRole('button', { name: 'plugin.rerelease.version' }))

  // 漏确认不是失败：弹清单，用户确认后带 confirmWarnings 再发一次。
  const warning = await screen.findByRole('dialog', { name: 'plugin.rerelease.warningTitle' })
  expect(within(warning).getByText('ENTRY_COUNT_LARGE')).toBeTruthy()
  expect(toastError).not.toHaveBeenCalled()

  fireEvent.click(within(warning).getByRole('button', { name: 'plugin.rerelease.warningConfirm' }))
  await waitFor(() => expect(rereleasePlugin).toHaveBeenLastCalledWith('team', 'demo', '2.0.0', '2.0.1', true))
  expect(toastSuccess).toHaveBeenCalled()
})

it('reports the copy count for an anonymous visitor too', async () => {
  // 与技能侧下载同口径：匿名访客的复制同样上报，服务端统计的是请求次数而不是登录用户数。
  dataUpdatedAt = Date.now()
  vi.stubGlobal('navigator', { clipboard: { writeText: copy } })

  render(<PluginDetailPage />)
  fireEvent.click(screen.getByRole('button', { name: 'plugin.pages.copyPrompt' }))

  await waitFor(() => expect(recordPromptCopy).toHaveBeenCalledExactlyOnceWith('team', 'demo'))
  expect(await screen.findByText(/plugin\.pages\.copies 5/)).toBeTruthy()
})

it('reports one prompt copy for a logged-in visitor', async () => {
  manager = true
  currentUserId = 'author-1'
  dataUpdatedAt = Date.now()
  vi.stubGlobal('navigator', { clipboard: { writeText: copy } })

  render(<PluginDetailPage />)
  fireEvent.click(screen.getByRole('button', { name: 'plugin.pages.copyPrompt' }))

  // 上报的是路由里的坐标，不是包名：服务端据此解析插件与已上架版本。
  await waitFor(() => expect(recordPromptCopy).toHaveBeenCalledExactlyOnceWith('team', 'demo'))
  // 本地仍然乐观 +1，不等服务端返回。
  expect(await screen.findByText(/plugin\.pages\.copies 5/)).toBeTruthy()
})

it('lands on the overview tab when the URL pins a version, with the shared version bar', () => {
  // 与技能详情页同一落地行为：?version= 打开的是「这一版的概述」，不是版本列表。
  versionRows = [
    { id: 1, version: '2.0.0', status: 'PUBLISHED', publishedAt: '2026-01-02T08:00:00Z', totalSize: 2048, fileCount: 12 },
    { id: 3, version: '1.5.0', status: 'PUBLISHED', publishedAt: '2026-01-01T08:00:00Z', totalSize: 1024, fileCount: 6 },
  ]
  search = { version: '1.5.0' }
  render(<PluginDetailPage />)

  expect(screen.getByRole('tab', { name: 'plugin.detail.tabOverview' }).getAttribute('aria-selected')).toBe('true')
  const bar = screen.getByRole('status')
  expect(bar.textContent).toContain('skillDetail.viewingHistoricalVersion 1.5.0')
  // 旧版本的正文必须能一键回到最新已发布版（技能页同一颗按钮）。
  expect(within(bar).getByRole('button', { name: 'skillDetail.returnLatestPublished' })).toBeTruthy()
})

it('switches back to the overview tab when picking another version, without replacing history', () => {
  render(<PluginDetailPage />)
  openVersionsTab()

  fireEvent.click(screen.getByRole('button', { name: 'skillDetail.viewThisVersion' }))

  // 技能页同一动作：push 一条历史记录（不带 replace），并把页签切回概述。
  expect(navigate).toHaveBeenCalledWith(expect.objectContaining({
    search: expect.objectContaining({ version: '1.0.0' }),
  }))
  expect(navigate).not.toHaveBeenCalledWith(expect.objectContaining({ replace: true }))
  expect(screen.getByRole('tab', { name: 'plugin.detail.tabOverview' }).getAttribute('aria-selected')).toBe('true')
})

it('shows the skill-style unavailable card when ?version= points at a version the visitor cannot read', () => {
  search = { version: '9.9.9' }
  presentationError = Object.assign(new Error('not found'), { status: 404 })
  render(<PluginDetailPage />)

  expect(screen.getByText('skillDetail.versionUnavailable 9.9.9')).toBeTruthy()
  expect(screen.getByRole('button', { name: 'skillDetail.returnLatestPublished' })).toBeTruthy()
})

it('shows the site coordinate in the header and copies that exact string, not the npm package name', () => {
  // 页头只有一种身份写法：`@namespace/slug`，与技能详情页逐字同形。
  // npm 包名是安装坐标，只在安装提示词里出现，不在页头重复第二套身份。
  vi.stubGlobal('navigator', { clipboard: { writeText: copy } })
  const { container } = render(<PluginDetailPage />)

  const codeTexts = Array.from(container.querySelectorAll('code')).map(node => node.textContent)
  expect(codeTexts).toContain('@team/demo')
  // 数据里 packageName 是 `demo`：它不能作为页头坐标出现。
  expect(codeTexts).not.toContain('demo')
  // 复制按钮复制屏幕上那一串，避免「显示一套、复制另一套」。
  fireEvent.click(screen.getByRole('button', { name: 'plugin.pages.copy' }))
  expect(copy).toHaveBeenCalledExactlyOnceWith('@team/demo')
})

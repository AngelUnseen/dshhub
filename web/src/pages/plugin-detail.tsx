import { useEffect, useRef, useState, type MouseEvent } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useNavigate, useParams, useSearch } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { ArrowLeft, ChevronDown, Clock, Folder, Globe, Lock, RefreshCw, ShieldCheck, Terminal, User, Users } from 'lucide-react'
import { useAuth } from '@/features/auth/use-auth'
import { SkillAvatar } from '@/features/skill/skill-avatar'
import { PluginVisibilityDialog } from '@/features/plugin/plugin-visibility-dialog'
import { PluginGovernanceControl, PluginLifecycleControl, PluginVersionYankButton } from '@/features/plugin/plugin-governance-control'
import { SecurityAuditSummary } from '@/features/security-audit/security-audit-summary'
import { PluginHeaderLabels } from '@/features/plugin/plugin-label-chips'
import { InstallForDshButton } from '@/features/plugin/install-for-dsh-button'
import {
  INSTALL_PROMPT_MAX_AGE_MS,
  pluginInstallCommand,
  pluginInstallCoordinate,
} from '@/features/plugin/plugin-install-prompt'
import { PluginLabelPanel } from '@/features/plugin/plugin-label-panel'
import { toPluginLabels, usePluginLabelDetail } from '@/features/plugin/plugin-label-queries'
import { usePluginVersions } from '@/features/plugin/plugin-version-queries'
import {
  getPluginHeadlineVersion,
  getPluginOwnerPreviewVersion,
  getPluginPublishedVersion,
  isPluginOwnerPreview,
  pluginAvatarInitial,
  pluginAvatarPath,
  PluginCopyButton,
} from '@/features/plugin/plugin-page-display'
import { describePublishRetryError, retryPluginBuild, retryPluginPublish } from '@/features/plugin/plugin-publish'
import { recordPromptCopy } from '@/features/plugin/plugin-prompt-copy'
import {
  canRereleasePluginVersion,
  describeRereleaseError,
  rereleasePluginVersion,
  suggestNextPluginVersion,
} from '@/features/plugin/plugin-rerelease'
import { warningCodesOf } from '@/features/plugin/plugin-submission-service'
import { PluginDeleteButton } from '@/features/plugin/plugin-delete-controls'
import { PluginReadme } from '@/features/plugin/plugin-readme'
import { FileTree } from '@/features/skill/file-tree'
import { FilePreviewDialog } from '@/features/skill/file-preview-dialog'
import type { FileTreeNode } from '@/features/skill/file-tree-builder'
import { resolvePackageRelativeLink } from '@/features/skill/package-relative-link'
import { buildApiUrl } from '@/api/client'
import { usePluginReadme } from '@/features/plugin/plugin-readme-queries'
import { fetchJson, getCsrfHeaders, WEB_API_PREFIX } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { formatCompactCount } from '@/shared/lib/number-format'
import { cn } from '@/shared/lib/utils'
import { toast } from '@/shared/lib/toast'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { CopyButton } from '@/shared/components/copy-button'
import { NamespaceBadge, namespaceBadgeType } from '@/shared/components/namespace-badge'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui/tabs'

/** 停在「待上架」的两种版本状态才有重试入口（服务端只接受这两个，其余恒 409）。 */
const RETRYABLE_VERSION_STATUSES = ['APPROVED', 'SCAN_PASSED']

/** 未发布预览的阶段徽标：只有这三种在途阶段需要提示，其余状态不占位。 */
const REVIEW_FLOW_STATUSES = ['PENDING_REVIEW', 'SCANNING', 'SCAN_FAILED']

/**
 * 从查询错误里取 HTTP 状态，只用于分错误页。
 *
 * <p>按结构读 `status` 而不 `instanceof ApiError`：这里的错误只可能来自 `fetchJson`，
 * 状态码本身就是唯一判据，页面也不必为分支出引入 API 客户端。
 */
function errorStatus(error: unknown): number | undefined {
  return (error as { status?: number } | null | undefined)?.status
}

/**
 * Detail page for one plugin.
 *
 * 版式与技能详情页（pages/skill-detail.tsx）同形：主栏承载「概述 / 文件 / 版本」，
 * 右侧栏承载文件树、统计、安装、在途版本、扫描报告、标签、生命周期与治理。
 * 概述优先显示选中版本的冻结 overview，未设置时读取 README 快照；安装区按 PRD §5.1 只保留
 * 「当前版本 + 安装提示词 + 复制」，不展示等价命令（避免两种装法并存）。
 */
export function PluginDetailPage() {
  const { namespace, slug } = useParams({ from: '/plugins/$namespace/$slug' })
  // 来源页随 returnTo 进来（市场卡 / 我的插件卡），与技能详情页同一约定。
  const search = useSearch({ from: '/plugins/$namespace/$slug' })
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const { t, i18n } = useTranslation()
  const { user, hasRole } = useAuth()
  const detail = usePluginLabelDetail(namespace, slug, i18n.resolvedLanguage ?? i18n.language, user?.userId)
  const locale = i18n.resolvedLanguage ?? i18n.language
  const [copies, setCopies] = useState<Record<string, number>>({})
  const [retryErrorKey, setRetryErrorKey] = useState<string | null>(null)
  // 构建重试的失败与重试发布分开存：两者按钮同列，混用一个 key 会让错误提示串到另一个按钮上。
  const [buildRetryErrorKey, setBuildRetryErrorKey] = useState<string | null>(null)
  const [fileBrowserOpen, setFileBrowserOpen] = useState(true)
  const [previewNode, setPreviewNode] = useState<FileTreeNode | null>(null)
  // 重发对话框的三件状态与技能详情页同名同义：来源版本 / 新版本号 / 待确认的提示码。
  const [rereleaseTarget, setRereleaseTarget] = useState<string | null>(null)
  const [rereleaseTargetVersion, setRereleaseTargetVersion] = useState('')
  const [rereleaseWarnings, setRereleaseWarnings] = useState<string[]>([])
  const [rereleaseWarningOpen, setRereleaseWarningOpen] = useState(false)
  // 版本级生命周期动作与技能详情页同名同义：各自一个目标版本 + 确认弹窗。
  const [deleteVersionTarget, setDeleteVersionTarget] = useState<string | null>(null)
  const [withdrawVersionTarget, setWithdrawVersionTarget] = useState<string | null>(null)
  const [confirmPublishTarget, setConfirmPublishTarget] = useState<string | null>(null)
  const [submitReviewTarget, setSubmitReviewTarget] = useState<string | null>(null)
  const coordinate = `${namespace}/${slug}`
  const labels = toPluginLabels(detail.data?.labels)
  // 与技能详情页（skill-detail.tsx）同口径：详情不再下发 canManageLabels，
  // 标签面板的编辑权限由 canManageLifecycle 或超管身份决定（面板本身对所有人渲染）。
  const canManageLabels = Boolean(user && (detail.data?.canManageLifecycle || hasRole('SUPER_ADMIN')))
  // 与技能详情页同一门槛：治理卡对平台治理角色渲染，动作再按角色细分。
  const governanceVisible = hasRole('SKILL_ADMIN') || hasRole('SUPER_ADMIN')
  // 版本三件套与技能详情页（skill-detail.tsx）同一读法：page 只读投影，不自己按口径拼版本。
  const headlineVersion = detail.data ? getPluginHeadlineVersion(detail.data) : null
  const publishedVersion = detail.data ? getPluginPublishedVersion(detail.data) : null
  const ownerPreviewVersion = detail.data ? getPluginOwnerPreviewVersion(detail.data) : null
  // 未上架插件的作者预览：与已上架分支共用同一套版式，只是没有安装信息、改由未发布预览卡交代状态。
  const isDraft = detail.data ? isPluginOwnerPreview(detail.data) : false
  // 草稿口径下 headline 就是这份草稿（后端 projection 保证），预览卡与重试都读它。
  const draftVersion = isDraft ? ownerPreviewVersion?.version ?? headlineVersion?.version ?? null : null
  const draftStatus = isDraft ? ownerPreviewVersion?.status ?? headlineVersion?.status : undefined
  // 与技能侧同口径：版本历史由 GET /{namespace}/{slug}/versions 单独提供，不内联在详情响应里。
  // 可见范围交给服务端：作者在草稿态也要看到自己的版本历史，只有真正无权的人才会拿到 404。
  const versions = usePluginVersions(namespace, slug, Boolean(detail.data))
  const versionRows = versions.data ?? []
  // 与技能详情页同一套回退：显式请求 → headline → 版本历史第一条（后端按上架时间倒序）。
  // 少了最后一段时，headline 为空（例如只有 npm/git 来源、没有已上架版本）的插件会连
  // 「版本历史里点进来的那一版」都选不中，文件与概述都会空着。
  const selectedVersion = search.version ?? headlineVersion?.version ?? versionRows[0]?.version ?? null
  const selectedVersionRow = versionRows.find(version => version.version === selectedVersion)
  // 选中版本的元数据与技能侧同一取法：owner 预览 → 已发布 → headline，都没有才回落到详情本身。
  // 这样切到历史版本时，标题与摘要跟着那一版走，而不是永远显示最新一次的名字。
  const selectedMetadata = selectedVersion && selectedVersion === ownerPreviewVersion?.version ? ownerPreviewVersion
    : selectedVersion && selectedVersion === publishedVersion?.version ? publishedVersion
      : selectedVersion && selectedVersion === headlineVersion?.version ? headlineVersion : null
  const showingUnpublishedPreview = selectedVersionRow != null && selectedVersionRow.status !== 'PUBLISHED'
  const fileBase = selectedVersion
    ? buildApiUrl(`${WEB_API_PREFIX}/plugins/${encodeURIComponent(namespace)}/${encodeURIComponent(slug)}/versions/${encodeURIComponent(selectedVersion)}/files`)
    : null
  const fileListing = useQuery({
    queryKey: ['plugins', namespace, slug, 'versions', selectedVersion, 'files'],
    queryFn: async ({ signal }) => {
      if (!fileBase) throw new Error('Plugin version is unavailable')
      const response = await fetch(fileBase, { signal, cache: 'no-store' })
      if (!response.ok) throw new Error(`Plugin files: ${response.status}`)
      const listing = await response.json() as components['schemas']['PluginStagedFileListingResponse']
      return {
        limits: { maxTextBytes: listing.limits?.maxTextBytes ?? 0 },
        entries: (listing.entries ?? []).filter(entry => Boolean(entry.path)).map(entry => ({
          path: entry.path ?? '', size: entry.size ?? 0,
          binary: entry.binary === true, sensitive: entry.sensitive === true,
        })),
      }
    },
    enabled: Boolean(detail.data && selectedVersion),
    retry: false,
    meta: { skipGlobalErrorHandler: true },
  })
  const files = fileListing.data?.entries.map((entry, id) => ({
    id, filePath: entry.path, fileSize: entry.size, contentType: '', sha256: '',
  })) ?? []
  const selectedEntry = fileListing.data?.entries.find(entry => entry.path === previewNode?.path)
  const previewAllowed = Boolean(selectedEntry && !selectedEntry.binary && !selectedEntry.sensitive
    && selectedEntry.size <= (fileListing.data?.limits.maxTextBytes ?? 0))
  const preview = useQuery({
    queryKey: ['plugins', namespace, slug, selectedVersion, 'file', previewNode?.path],
    queryFn: async ({ signal }) => {
      const response = await fetch(`${fileBase}/content?${new URLSearchParams({ path: previewNode?.path ?? '' })}`, { signal, cache: 'no-store' })
      if (!response.ok) throw new Error(t('plugin.review.files.error'))
      if (!response.headers.get('content-type')?.startsWith('text/plain')) return null
      return response.text()
    },
    enabled: Boolean(fileBase && previewNode && previewAllowed),
    retry: false,
    meta: { skipGlobalErrorHandler: true },
  })
  const presentation = useQuery({
    queryKey: ['plugins', namespace, slug, 'versions', selectedVersion, 'overview'],
    queryFn: ({ signal }) => fetchJson<components['schemas']['PluginPresentationResponse']>(
      `${WEB_API_PREFIX}/plugins/${encodeURIComponent(namespace)}/${encodeURIComponent(slug)}/versions/${encodeURIComponent(selectedVersion ?? '')}/overview`,
      { signal },
    ),
    enabled: Boolean(detail.data && selectedVersion),
    retry: false,
    meta: { skipGlobalErrorHandler: true },
  })
  useEffect(() => {
    // 插件页独有的深链滚动：?version= 进来时把目标版本行滚到可视区。
    // 只做滚动、不做高亮——技能页两样都没有，行容器必须保持同一套 class，否则两页卡片对不上。
    if (search.version) document.getElementById('plugin-version-' + search.version)?.scrollIntoView?.({ block: 'center' })
  }, [search.version, versions.data])
  // 版本可用性与技能详情页同一套分支：?version= 指向的版本可能不存在、可能无权看。
  // 404 / 403 收敛成「版本不可用」，其余取数失败给一次重试，不用空正文顶替。
  const requestedVersion = search.version
  const unavailableVersion = Boolean(requestedVersion && [403, 404].includes(errorStatus(presentation.error) ?? 0))
  // 页签与技能详情页同为受控组件：切版本时回到概述，而不是停在版本列表上。
  const [tabState, setTabState] = useState({ version: selectedVersion, value: 'overview' })
  const activeTab = tabState.version === selectedVersion ? tabState.value : 'overview'
  const overviewTabRef = useRef<HTMLButtonElement>(null)
  const focusOverviewAfterSwitch = useRef(false)
  useEffect(() => {
    if (focusOverviewAfterSwitch.current && overviewTabRef.current && !presentation.isFetching) {
      overviewTabRef.current.focus()
      focusOverviewAfterSwitch.current = false
    }
  }, [selectedVersion, presentation.isFetching])
  // 与技能侧一致：扫描失败优先指向 owner 预览，否则指向当前选中版本。
  const scanVersion = ownerPreviewVersion?.status === 'SCAN_FAILED'
    ? ownerPreviewVersion.version : selectedVersionRow?.version ?? selectedVersion
  // 与技能详情页同口径：状态徽标只认 status 一个字段，hidden 不参与展示、只用于动作门控。
  const resolvePluginStatusLabel = (status?: string) => {
    if (status === 'ARCHIVED') return t('plugin.detail.status.ARCHIVED')
    if (status === 'ACTIVE') return t('plugin.detail.status.ACTIVE')
    return status ?? ''
  }
  // 审核流程徽标与技能侧同一判定，但按实际阶段出文案：扫描中 / 扫描失败 / 审核中。
  // 一律写「审核中」会和同页的预览卡（0.6.4 · 扫描失败）互相矛盾。
  const reviewFlowStatus = isDraft && REVIEW_FLOW_STATUSES.includes(headlineVersion?.status ?? '')
    ? headlineVersion?.status ?? null
    : null
  // 按技能详情页口径，待审核的 owner 预览会将可见性入口置灰。
  const hasPendingOwnerPreview = ownerPreviewVersion?.status === 'PENDING_REVIEW'
  // 服务端构建：在途与失败两种形态都挂在「待审核版本」格里，与待审核互斥（构建成功后才进审核）。
  const isBuildInFlight = ownerPreviewVersion?.status === 'BUILDING'
  const hasBuildFailed = ownerPreviewVersion?.status === 'BUILD_FAILED'
  const hasRejectedOwnerPreview = ownerPreviewVersion?.status === 'REJECTED'
  // 与技能侧同一张「待审核新版本」卡的条件：已上架 + 有一个待审的 owner 预览。
  const hasPublishedPendingReview = Boolean(publishedVersion && hasPendingOwnerPreview)
  const reviewComment = detail.data?.ownerPreviewReviewComment
  const ownerReadOnly = detail.data?.ownerReadOnly === true
  const isRejectedPreview = isDraft && headlineVersion?.status === 'REJECTED'
  // 技能页的「审核未通过」只在待审时不显示；扫描中 / 扫描失败仍照旧显示（那是上一轮的结论）。
  const isPendingPreview = isDraft && headlineVersion?.status === 'PENDING_REVIEW'
  // 优先使用选中版本冻结的 overview；未设置时读取该版本的 README 快照。
  const readmeQuery = usePluginReadme(namespace, slug, selectedVersion,
    Boolean(detail.data && !presentation.isPending && !presentation.data?.overview))
  const readme = presentation.data?.overview?.trim() || (readmeQuery.data?.trim() ? readmeQuery.data : null)
  // 与技能侧同口径：作者本人（非只读）或平台超管才能彻底删插件；服务端同样只放这两种人。
  const canHardDeletePlugin = Boolean(
    detail.data && user && ((!ownerReadOnly && detail.data.ownerId === user.userId) || hasRole('SUPER_ADMIN')),
  )
  const promptCopyCount = (detail.data?.promptCopyCount ?? 0) + (copies[coordinate] ?? 0)
  // 计数上报：口径与技能侧下载一致（发生即 +1、不去重），接口要求登录。
  // 匿名访客照样能复制（详情页匿名可读），那一份只在本地 +1、不进服务端计数。
  // 上报失败不回滚本地 +1、也不弹错：复制本身已经成功，计数是旁路副作用。
  const recordCopy = useMutation({
    mutationFn: () => recordPromptCopy(namespace, slug),
    onError: error => console.error('plugin prompt copy count failed', error),
  })
  const handlePromptCopied = () => {
    setCopies(prev => ({ ...prev, [coordinate]: (prev[coordinate] ?? 0) + 1 }))
    // 与技能侧下载同口径：匿名访客的复制同样上报，服务端统计的是"请求次数"，
    // 不是"登录用户数"。防刷在服务端按 IP + 签名 Cookie 限流，前端不做登录判断。
    recordCopy.mutate()
  }
  // 站内坐标与技能详情页同形：`@namespace/slug`。npm 包名（含 scope）只在安装区出现——
  // 安装提示词本身就是 `packageName@version`，页头再摆一套 npm 身份只会让同一个插件出现两种写法。
  const siteCoordinate = detail.data ? `@${namespace}/${slug}` : null
  // 与技能侧同一口径：标题与摘要跟着选中版本走（历史版本显示当时的名字/摘要）。
  // 缺展示名时回落到 slug（技能侧同形），不再回落到 npm 包名。
  const displayName = selectedMetadata?.displayName ?? detail.data?.displayName ?? slug
  const selectedSummary = selectedMetadata?.summary ?? detail.data?.summary
  // 与技能详情页同口径：命名空间徽标按实际空间着色，global 空间与技能侧同为绿色。
  const namespaceType = namespaceBadgeType(namespace)
  // 安装区与技能侧同一语义：安装的就是「当前选中的版本」，不再是恒定最新已上架版。
  // 公开索引以外（受限范围）的插件照旧不给提示词；非 PUBLISHED 的版本没有可安装制品。
  const installVersion = detail.data && selectedVersionRow?.status === 'PUBLISHED' ? selectedVersionRow.version : null
  const installCoordinate = detail.data && installVersion
    ? pluginInstallCoordinate(
        detail.data.packageName,
        detail.data.visibility === 'PUBLIC' ? installVersion : null,
      )
    : null
  const buildInstallPrompt = (coordinate: string, registry?: string | null) =>
    t('plugin.pages.installPrompt', {
      coordinate,
      command: pluginInstallCommand(coordinate, registry),
    })
  const installPrompt = installCoordinate ? buildInstallPrompt(installCoordinate, detail.data?.npmRegistry) : null

  const retry = useMutation({
    mutationFn: (version: string) => retryPluginPublish(namespace, slug, version),
    onSuccess: () => {
      // 与技能侧同口径：重试发布改变了版本状态，详情、版本历史与「我的插件」列表一起失效，
      // 否则用户从详情返回列表时看到的还是旧的待审状态。
      void detail.refetch()
      void queryClient.invalidateQueries({ queryKey: ['plugins'] })
    },
  })

  // 重试构建：与上面重试发布同形，但改的是「版本还没产物」那种失败。
  // 成功后版本回到 BUILDING，轮询（PLUGIN_IN_FLIGHT_STATUSES 含 BUILDING）会接手后续刷新。
  const buildRetry = useMutation({
    mutationFn: (version: string) => retryPluginBuild(namespace, slug, version),
    onSuccess: () => {
      void detail.refetch()
      void versions.refetch()
      void queryClient.invalidateQueries({ queryKey: ['plugins'] })
    },
  })

  // 重发：与技能详情页 `useRereleaseSkillVersion` 同一形状——成功后详情、版本历史与
  // 「我的插件」一起失效（否则返回列表看到的还是旧的已上架版本号）；
  // 失败按错误码分派，`PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED` 是「需要用户点一次确认」的协议分支。
  const rerelease = useMutation({
    mutationFn: (input: { version: string; targetVersion: string; confirmWarnings: boolean }) =>
      rereleasePluginVersion(namespace, slug, input.version, input.targetVersion, input.confirmWarnings),
    meta: { skipGlobalErrorHandler: true },
    onSuccess: () => {
      void detail.refetch()
      void versions.refetch()
      void queryClient.invalidateQueries({ queryKey: ['plugins'] })
    },
  })

  const openRerelease = (version: string) => {
    setRereleaseTarget(version)
    setRereleaseTargetVersion(suggestNextPluginVersion(version))
  }

  const submitRerelease = async (confirmWarnings = false) => {
    if (!rereleaseTarget || !rereleaseTargetVersion.trim()) {
      return
    }
    try {
      await rerelease.mutateAsync({
        version: rereleaseTarget,
        targetVersion: rereleaseTargetVersion.trim(),
        confirmWarnings,
      })
      toast.success(
        t('plugin.rerelease.successTitle'),
        t('plugin.rerelease.successDescription', {
          source: rereleaseTarget,
          target: rereleaseTargetVersion.trim(),
        }),
      )
      setRereleaseTarget(null)
      setRereleaseTargetVersion('')
      setRereleaseWarnings([])
      setRereleaseWarningOpen(false)
    } catch (error) {
      const descriptor = describeRereleaseError(error)
      const unconfirmed = descriptor.errorCode === 'PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED'
        ? warningCodesOf(descriptor.details)
        : []
      if (unconfirmed.length > 0) {
        setRereleaseWarnings(unconfirmed)
        setRereleaseWarningOpen(true)
        return
      }
      // 技能详情页把这条 throw 交给全局 MutationCache；插件页的 mutation 显式跳过全局处理，
      // 且不渲染错误态，所以在这里就地收口（与插件发布页同一条纪律）。
      // 无稳定码时用服务端原文当描述，重发失败的原因（包元数据、冲突等）才看得见。
      toast.error(t('plugin.rerelease.errorTitle'), descriptor.upstreamMessage || t(descriptor.i18nKey))
      console.error('Plugin re-release failed', { errorCode: descriptor.errorCode })
    }
  }

  // 版本级生命周期动作与技能详情页同一套：删除版本 / 撤销审核 / 确认发布 / 提交审核。
  // 端点都在插件自己的生命周期控制器上（不是技能接口的转发），成功后就地刷新详情、版本历史与列表。
  const pluginPath = [namespace, slug].map(encodeURIComponent).join('/')
  const refreshAfterVersionMutation = () => {
    void detail.refetch()
    void versions.refetch()
    void queryClient.invalidateQueries({ queryKey: ['plugins'] })
  }
  const deleteVersion = useMutation({
    mutationFn: (version: string) => fetchJson(
      `${WEB_API_PREFIX}/plugins/${pluginPath}/versions/${encodeURIComponent(version)}`,
      { method: 'DELETE', headers: getCsrfHeaders() },
    ),
    meta: { skipGlobalErrorHandler: true },
    onSuccess: refreshAfterVersionMutation,
  })
  const withdrawReview = useMutation({
    mutationFn: (version: string) => fetchJson(
      `${WEB_API_PREFIX}/plugins/${pluginPath}/versions/${encodeURIComponent(version)}/withdraw-review`,
      { method: 'POST', headers: getCsrfHeaders() },
    ),
    meta: { skipGlobalErrorHandler: true },
    onSuccess: refreshAfterVersionMutation,
  })
  const confirmPublish = useMutation({
    mutationFn: (version: string) => fetchJson(
      `${WEB_API_PREFIX}/plugins/${pluginPath}/confirm-publish`,
      { method: 'POST', headers: getCsrfHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify({ version }) },
    ),
    meta: { skipGlobalErrorHandler: true },
    onSuccess: refreshAfterVersionMutation,
  })
  const submitReview = useMutation({
    mutationFn: (version: string) => fetchJson(
      `${WEB_API_PREFIX}/plugins/${pluginPath}/submit-review`,
      {
        method: 'POST',
        headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ version, targetVisibility: 'PUBLIC' }),
      },
    ),
    meta: { skipGlobalErrorHandler: true },
    onSuccess: refreshAfterVersionMutation,
  })

  const handleDeleteVersion = async () => {
    if (!deleteVersionTarget) return
    try {
      await deleteVersion.mutateAsync(deleteVersionTarget)
      toast.success(
        t('skillDetail.deleteVersionSuccessTitle'),
        t('skillDetail.deleteVersionSuccessDescription', { version: deleteVersionTarget }),
      )
      setDeleteVersionTarget(null)
    } catch (error) {
      toast.error(t('skillDetail.deleteVersionErrorTitle'), error instanceof Error ? error.message : '')
      throw error
    }
  }

  const handleWithdrawVersion = async () => {
    if (!withdrawVersionTarget) return
    try {
      await withdrawReview.mutateAsync(withdrawVersionTarget)
      toast.success(
        t('skillDetail.withdrawReviewSuccessTitle'),
        t('skillDetail.withdrawReviewSuccessDescription', { version: withdrawVersionTarget }),
      )
      setWithdrawVersionTarget(null)
    } catch (error) {
      toast.error(t('skillDetail.withdrawReviewErrorTitle'), error instanceof Error ? error.message : '')
      throw error
    }
  }

  const handleConfirmPublish = async () => {
    if (!confirmPublishTarget) return
    try {
      await confirmPublish.mutateAsync(confirmPublishTarget)
      // 发布 ≠ 代发完成：上传 / 仓库来源的版本进 PUBLISHING（版本行显示「发布中」），
      // 只有状态真正变成「已发布」才可安装，所以这里只说「已提交发布」，不提前宣称已发布。
      toast.success(
        t('plugin.detail.confirmPublishSubmittedTitle'),
        t('plugin.detail.confirmPublishSuccessDescription', { version: confirmPublishTarget }),
      )
      setConfirmPublishTarget(null)
    } catch (error) {
      toast.error(t('skillDetail.confirmPublishErrorTitle'), error instanceof Error ? error.message : '')
      throw error
    }
  }

  const handleSubmitForReview = async () => {
    if (!submitReviewTarget) return
    try {
      await submitReview.mutateAsync(submitReviewTarget)
      toast.success(
        t('skillDetail.submitReviewSuccessTitle'),
        t('skillDetail.submitReviewSuccessDescription', { version: submitReviewTarget }),
      )
      setSubmitReviewTarget(null)
    } catch (error) {
      toast.error(t('skillDetail.submitReviewErrorTitle'), error instanceof Error ? error.message : '')
      throw error
    }
  }

  // 与技能侧同一门槛（不含对比版本）：技能侧允许删除的四态里，插件服务端只接受 UPLOADED / REJECTED，
  // 且拒绝删掉最后一个版本——这里按服务端口径出按钮，免得点到必失败的动作。
  const canDeleteVersion = (status?: string) => status === 'UPLOADED' || status === 'REJECTED'
  const isLastVersion = versionRows.length === 1
  const canWithdrawVersion = (status?: string) => status === 'PENDING_REVIEW'
  // 确认发布 / 提交审核都要求版本已扫描通过，且只对私有插件出现（与技能页同一处判断）。
  const canPublishVersion = (status?: string) => status === 'UPLOADED' && detail.data?.visibility === 'PRIVATE'

  function resolveInstallPrompt(currentPrompt: string): string | Promise<string> {
    if (Date.now() - detail.dataUpdatedAt <= INSTALL_PROMPT_MAX_AGE_MS) return currentPrompt

    // 陈旧详情重取：提示词装的是「当前正在看的那一版」，所以先按最新详情确定这一版，
    // 再确认它仍可安装——不能让 60s 前的提示词装到一个刚被撤下的版本。
    return detail.refetch({ throwOnError: true, cancelRefetch: false }).then(async result => {
      const freshDetail = result.data
      if (!freshDetail) throw new Error('Install prompt is unavailable')
      const freshPublished = getPluginPublishedVersion(freshDetail)
      const freshVersion = search.version
        ?? getPluginHeadlineVersion(freshDetail)?.version
        ?? getPluginPublishedVersion(freshDetail)?.version
        ?? null
      if (!freshVersion) throw new Error('Install prompt is unavailable')
      // 显式指定版本时以版本历史最新状态为准（详情只带 headline / published 两个投影）；
      // 未指定时这一版就是详情里的已上架版本，直接用它自己的状态判断。
      const installable = search.version
        ? (await versions.refetch()).data?.find(row => row.version === freshVersion)?.status === 'PUBLISHED'
        : freshPublished?.version === freshVersion && freshPublished?.status === 'PUBLISHED'
      const fresh = installable
        ? pluginInstallCoordinate(
            freshDetail.packageName,
            freshDetail.visibility === 'PUBLIC' ? freshVersion : null,
          )
        : null
      if (!fresh) throw new Error('Install prompt is unavailable')
      return buildInstallPrompt(fresh, freshDetail.npmRegistry)
    })
  }

  // 与技能侧同形：返回按钮优先回到来源页（插件市场 / 我的插件 / 空间管理），没有来源才回插件市场，
  // 不依赖浏览器历史，避免从外链深链返回时离开站内。
  const handleBack = () => {
    if (search.returnTo?.startsWith('/')) {
      navigate({ to: search.returnTo })
      return
    }
    navigate({ to: '/plugins', search: { q: '', label: undefined, sort: 'newest', page: 0 } })
  }
  // 与技能详情页同一动作：切到某一版并回到「概述」，焦点落在概述页签上；
  // 用 push 而不是 replace，浏览器后退能回到上一版（技能页同样如此）。
  const showVersion = (version?: string) => {
    focusOverviewAfterSwitch.current = true
    // 与技能详情页逐步一致：先把焦点交给「概述」页签，再改 URL；
    // 取数完成后的第二次聚焦由上面的 effect 补，避免焦点停在已失活的版本行按钮上。
    overviewTabRef.current?.focus()
    setTabState({ version: selectedVersion, value: 'overview' })
    setPreviewNode(null)
    navigate({ to: '/plugins/$namespace/$slug', params: { namespace, slug },
      search: { ...search, version } })
  }
  const downloadPreviewFile = () => {
    if (!fileBase || !previewNode) return
    const link = document.createElement('a')
    link.href = `${fileBase}/download?${new URLSearchParams({ path: previewNode.path })}`
    link.download = previewNode.name
    link.click()
  }
  const openPackageLink = (href: string, event: MouseEvent<HTMLAnchorElement>, currentPath?: string) => {
    const resolution = resolvePackageRelativeLink(href, currentPath, files)
    if (resolution.status === 'ignored') return
    event.preventDefault()
    if (resolution.status === 'matched') {
      const file = resolution.file
      setPreviewNode({ id: file.filePath, name: file.filePath.split('/').at(-1) ?? file.filePath,
        path: file.filePath, type: 'file', file, depth: 0 })
      return
    }
    toast.error(t('skillDetail.packageLinkMissingTitle'), t('skillDetail.packageLinkMissingDescription'))
  }

  // 删除成功后插件已不存在：按来源回列表（与返回按钮同一落点），不做「留在原地看 404」。
  const handlePluginDeleted = () => {
    if (search.returnTo?.startsWith('/')) {
      navigate({ to: search.returnTo })
      return
    }
    navigate({ to: '/plugins', search: { q: '', label: undefined, sort: 'newest', page: 0 } })
  }

  const requireLogin = () => {    navigate({
      to: '/login',
      search: { returnTo: `${window.location.pathname}${window.location.search}${window.location.hash}` },
    })
  }

  if (detail.isPending) {
    return (
      <div role="status" className="space-y-6 animate-fade-up">
        <div className="h-10 w-64 animate-shimmer rounded-lg" />
        <div className="h-5 w-96 animate-shimmer rounded-md" />
        <div className="h-64 animate-shimmer rounded-xl" />
      </div>
    )
  }

  if (detail.isError && !detail.data) {
    const status = errorStatus(detail.error)

    // 与技能详情页同口径分三支：未登录撞到 403 先引导登录（带 returnTo 回本页），
    // 400 / 404 是「不存在」，其余（含已登录的 403）是「无权访问」。
    // 技能页在这三种分支都不给重试入口，插件页跟着收敛，避免同一状态两个页面两种动作。
    if (status === 403 && !user) {
      return (
        <div className="text-center py-20 animate-fade-up">
          <h2 className="text-2xl font-bold font-heading mb-2">{t('plugin.detail.loginRequired')}</h2>
          <p className="text-muted-foreground mb-6">{t('plugin.detail.loginRequiredDesc')}</p>
          <Button data-analytics-id="auth.login.open" onClick={requireLogin}>{t('plugin.detail.loginButton')}</Button>
        </div>
      )
    }

    if (status === 400 || status === 404) {
      return (
        <div className="text-center py-20 animate-fade-up">
          <h2 className="text-2xl font-bold font-heading mb-2">{t('plugin.detail.notFound')}</h2>
          <p className="text-muted-foreground">{t('plugin.detail.notFoundDesc')}</p>
        </div>
      )
    }

    return (
      <div className="text-center py-20 animate-fade-up">
        <h2 className="text-2xl font-bold font-heading mb-2">{t('plugin.detail.accessDenied')}</h2>
        <p className="text-muted-foreground">{t('plugin.detail.accessDeniedDesc')}</p>
      </div>
    )
  }

  if (!detail.data) {
    return (
      <div className="text-center py-20 animate-fade-up">
        <h2 className="text-2xl font-bold font-heading mb-2">{t('plugin.detail.notFound')}</h2>
        <p className="text-muted-foreground">{t('plugin.detail.notFoundDesc')}</p>
      </div>
    )
  }

  // 与技能详情页同序的三支版本态：取数失败可重试 → 加载中 → 版本不存在/无权。
  if (requestedVersion && presentation.isError && !unavailableVersion) {
    return (
      <Card className="p-6 space-y-4" role="alert">
        <p>{t('skillDetail.versionLoadError')}</p>
        <Button variant="outline" data-analytics-id="plugin.version.retry" onClick={() => void presentation.refetch()}>
          {t('skillDetail.instructionsRetry')}
        </Button>
      </Card>
    )
  }
  if (requestedVersion && presentation.isPending && presentation.isFetching) {
    return <Card className="p-6" role="status">{t('skillDetail.versionLoading')}</Card>
  }
  if (unavailableVersion) {
    return (
      <Card className="p-6 space-y-4" role="alert">
        <p>{t('skillDetail.versionUnavailable', { version: requestedVersion })}</p>
        {publishedVersion && (
          <Button variant="outline" data-analytics-id="plugin.version.latest"
            onClick={() => showVersion(publishedVersion.version === headlineVersion?.version ? undefined : publishedVersion.version)}>
            {t('skillDetail.returnLatestPublished')}
          </Button>
        )}
      </Card>
    )
  }

  return (
    <div data-analytics-id="plugin.detail.render" className="flex min-w-0 flex-col lg:flex-row gap-8 animate-fade-up">
      {/* Main Content */}
      <div className="flex-1 min-w-0 space-y-8">
        {ownerReadOnly && (
          <p role="status" className="rounded-lg border bg-muted/20 p-3 text-sm text-muted-foreground">
            {t('plugin.detail.ownerReadOnly')}
          </p>
        )}
        <div className="space-y-3">
          <Button data-analytics-id="plugin.detail.back"
            variant="ghost"
            size="sm"
            className="gap-2 px-0 text-muted-foreground hover:text-foreground"
            onClick={handleBack}
          >
            <ArrowLeft className="h-4 w-4" />
            {t('plugin.detail.back')}
          </Button>
          <div className="flex items-center gap-3 mb-1">
            <NamespaceBadge type={namespaceType} name={namespace} />
            {/* 与技能详情页同口径：status 直接翻译成一个徽标；隐藏是独立维度，单独补一枚「已隐藏」，
                与技能侧 HIDDEN 状态同一位置、同一配色。 */}
            {detail.data.status && (
              <span className={cn(
                'badge-soft',
                detail.data.status === 'ACTIVE' && !detail.data.hidden && 'badge-soft-green',
                (detail.data.status === 'ARCHIVED' || detail.data.hidden) && 'bg-secondary text-muted-foreground',
                !['ACTIVE', 'ARCHIVED'].includes(detail.data.status) && 'badge-soft-blue',
              )}>
                {resolvePluginStatusLabel(detail.data.status)}
              </span>
            )}
            {detail.data.hidden && (
              <span className="badge-soft bg-amber-100 text-amber-800 dark:bg-amber-900/30 dark:text-amber-400">
                {t('skillDetail.statusHidden')}
              </span>
            )}
            {/* 可见范围与技能详情页同口径：只读 visibility 一个字段翻译，服务端不再下发状态文案。 */}
            {detail.data.visibility && (
              <span className={cn(
                'badge-soft inline-flex items-center gap-1',
                detail.data.visibility === 'PUBLIC' && 'badge-soft-green',
                detail.data.visibility === 'PRIVATE' && 'bg-slate-100 text-slate-700 dark:bg-slate-800 dark:text-slate-300',
                detail.data.visibility === 'NAMESPACE_ONLY' && 'badge-soft-blue',
              )}>
                {detail.data.visibility === 'PUBLIC' && <Globe className="h-3 w-3" />}
                {detail.data.visibility === 'PRIVATE' && <Lock className="h-3 w-3" />}
                {detail.data.visibility === 'NAMESPACE_ONLY' && <Users className="h-3 w-3" />}
                {detail.data.visibility === 'PUBLIC' && t('publish.visibilityOptions.public')}
                {detail.data.visibility === 'PRIVATE' && t('publish.visibilityOptions.private')}
                {detail.data.visibility === 'NAMESPACE_ONLY' && t('publish.visibilityOptions.namespaceOnly')}
              </span>
            )}
            {reviewFlowStatus && (
              <span className="badge-soft bg-amber-100 text-amber-900 dark:bg-amber-950/60 dark:text-amber-300">
                {t(`plugin.draft.stage.${reviewFlowStatus}`)}
              </span>
            )}
            {!isPendingPreview && (isRejectedPreview || hasRejectedOwnerPreview) && detail.data.canManageLifecycle && (
              <span className="badge-soft bg-red-100 text-red-900 dark:bg-red-950/60 dark:text-red-300">
                {t('plugin.detail.rejectedBadge')}
              </span>
            )}
          </div>
          <div className="flex items-center gap-4">
            {/* 与技能详情页同一个头像组件：内置破图回退与调色板；插件地址是绝对 URL，
                交给 pluginAvatarPath 收敛成同源路径，前缀由组件按部署 base path 补。 */}
            <SkillAvatar name={pluginAvatarInitial(displayName)}
              url={pluginAvatarPath(detail.data.avatarUrl)} size="h-16 w-16 text-2xl" />
            <h1 className="text-balance break-words text-4xl font-bold font-heading text-foreground [overflow-wrap:anywhere]">{displayName}</h1>
          </div>
          {/* 坐标行与技能详情页逐字同形：`@namespace/slug`（等宽 + 复制同一串）。
              npm 包名不在这里出现，它是安装坐标，跟着安装区一起给出（提示词 + 复制）。 */}
          {siteCoordinate && (
            <div className="flex min-w-0 items-center gap-2">
              <code className="min-w-0 break-all text-sm text-muted-foreground">{siteCoordinate}</code>
              <CopyButton analyticsId="plugin.coordinate.copy" text={siteCoordinate}
                ariaLabel={t('plugin.pages.copy')} className="shrink-0" />
            </div>
          )}
          {detail.data.ownerDisplayName && (
            <div className="flex min-w-0">
              <div className="inline-flex max-w-full items-center gap-2 rounded-full border border-border/60 bg-background/85 px-3 py-1.5 text-sm text-muted-foreground shadow-sm backdrop-blur-sm">
                <span className="inline-flex h-6 w-6 shrink-0 items-center justify-center rounded-full bg-primary/10 text-[11px] font-semibold uppercase tracking-[0.08em] text-primary">
                  <User className="h-3.5 w-3.5" aria-hidden="true" />
                </span>
                <span className="min-w-0 truncate">{t('plugin.detail.authorLabel', { name: detail.data.ownerDisplayName })}</span>
              </div>
            </div>
          )}
          {selectedSummary && (
            <p className="text-lg text-muted-foreground leading-relaxed">{selectedSummary}</p>
          )}
          <PluginHeaderLabels labels={labels}
            labelSearch={slug => ({ q: '', label: slug, sort: 'newest', page: 0 })} />
          {/* 未发布预览：与技能详情页同一张卡（标题 + 说明），说明句就是技能侧那句
              「仅现有预览权限范围内可见，公众仍看到已发布版本」；重试发布仍留在卡内，
              这是插件链路独有的动作（技能侧的重试在版本 Tab）。 */}
          {isDraft && (
            <Card data-testid="plugin-draft-banner" className="border-amber-500/30 bg-amber-500/5 p-4 space-y-2 text-sm text-muted-foreground">
              <div className="font-medium text-foreground">{t('plugin.detail.unpublishedPreviewTitle')}</div>
              <p>{t('plugin.detail.unpublishedPreviewDescription')}</p>
              {draftVersion && RETRYABLE_VERSION_STATUSES.includes(draftStatus ?? '') && (
                <div className="flex flex-wrap items-center gap-2">
                  <Button
                    size="sm"
                    variant="outline"
                    data-analytics-id="plugin.publish.retry"
                    disabled={retry.isPending}
                    onClick={() => {
                      setRetryErrorKey(null)
                      retry.mutate(draftVersion, {
                        onError: error => setRetryErrorKey(describePublishRetryError(error).i18nKey),
                      })
                    }}
                  >
                    {retry.isPending ? t('plugin.draft.retrying') : t('plugin.review.publishRetry')}
                  </Button>
                  {retryErrorKey && <span role="alert" className="text-sm text-destructive">{t(retryErrorKey)}</span>}
                </div>
              )}
            </Card>
          )}
          {/* 驳回是审核结论，与技能侧同形单独成卡：红边框比塞进琥珀色预览卡更能说明严重性。 */}
          {isDraft && hasRejectedOwnerPreview && (
            <Card className="border-red-500/30 bg-red-500/5 p-4 text-sm text-muted-foreground">
              <div className="font-medium text-foreground">{t('plugin.detail.rejectedFeedbackTitle')}</div>
              <p className="mt-1">{t('plugin.detail.rejectedPreviewDescription')}</p>
              <div className="mt-3 rounded-xl border border-red-500/20 bg-background/80 p-3">
                <div className="text-xs uppercase tracking-[0.18em] text-muted-foreground">
                  {t('plugin.detail.rejectedFeedbackLabel')}
                </div>
                <p className="mt-2 whitespace-pre-wrap text-sm leading-6 text-foreground">
                  {reviewComment || t('plugin.detail.rejectedFeedbackFallback')}
                </p>
              </div>
            </Card>
          )}
        </div>

        {/* 与技能详情页同一条版本信息条：四种文案（当前 / 历史 / 未发布预览 / 版本不可用）+
            「返回最新已发布版」，只要 URL 指定了版本或当前看的是未上架版本就出现。 */}
        {(requestedVersion || showingUnpublishedPreview || (isDraft && draftVersion)) && (
          <div role="status" className="mb-4 flex flex-wrap items-center justify-between gap-3 rounded-xl border border-border bg-secondary/30 px-4 py-3 text-sm">
            <span>
              {t(
                unavailableVersion ? 'skillDetail.versionUnavailable'
                  : showingUnpublishedPreview || (isDraft && draftVersion) ? 'skillDetail.viewingUnpublishedVersion'
                    : selectedVersion !== publishedVersion?.version ? 'skillDetail.viewingHistoricalVersion'
                      : 'skillDetail.viewingVersion',
                { version: selectedVersion },
              )}
            </span>
            {publishedVersion && selectedVersion !== publishedVersion.version && (
              <Button variant="outline" size="sm" data-analytics-id="plugin.version.latest"
                onClick={() => showVersion(publishedVersion.version === headlineVersion?.version ? undefined : publishedVersion.version)}>
                {t('skillDetail.returnLatestPublished')}
              </Button>
            )}
          </div>
        )}

        <Tabs value={activeTab} onValueChange={(value) => setTabState({ version: selectedVersion, value })}>
          <TabsList className="max-w-full flex-wrap h-auto">
            <TabsTrigger ref={overviewTabRef} data-analytics-id="plugin.overview.tab" value="overview">{t('plugin.detail.tabOverview')}</TabsTrigger>
            <TabsTrigger data-analytics-id="plugin.files.tab" value="files">{t('skillDetail.tabFiles')}</TabsTrigger>
            <TabsTrigger data-analytics-id="plugin.versions.tab" value="versions">{t('plugin.detail.tabVersions')}</TabsTrigger>
          </TabsList>

          <TabsContent value="overview" className="mt-6 space-y-6">
            {/* 概述与技能详情页同名同职责：先用冻结 overview，再回退 README（Markdown），
                来源标签、无正文时的空态（含摘要）与「展开全文」折叠都按同一形态呈现。
                安装区不在这里：PRD §5.1 只要一条提示词，位置与技能侧一样落在右侧栏。 */}
            {readme ? (
              <Card className="p-8 space-y-4">
                {!presentation.data?.overview && <div className="text-xs uppercase tracking-[0.2em] text-muted-foreground">
                  {t('plugin.detail.documentationSource', { path: 'README.md' })}
                </div>}
                <PluginReadme key={`plugin-readme/${selectedVersion ?? ''}`} content={readme} onLinkClick={(href, event) =>
                  openPackageLink(href, event, presentation.data?.overview ? undefined : 'README.md')} />
              </Card>
            ) : (presentation.isPending && presentation.isFetching) || (readmeQuery.isPending && readmeQuery.isFetching) ? (
              // 骨架只在真正取数时出现：没有可读版本时 query 是 disabled，isPending 恒 true，
              // 不能把它当成「加载中」（否则一版都没有的插件会永远转圈）。
              <Card className="p-8 space-y-3" role="status" aria-label={t('plugin.detail.readmeTitle')}>
                <div className="h-4 w-24 animate-shimmer rounded" />
                <div className="h-4 w-full animate-shimmer rounded" />
                <div className="h-4 w-5/6 animate-shimmer rounded" />
              </Card>
            ) : presentation.isError || readmeQuery.isError ? (
              // 与技能侧「文档不可用」同一块：正文取不到时如实说明，不拿摘要顶替正文。
              <Card className="p-8 text-center">
                <div className="text-base font-semibold text-foreground">{t('plugin.detail.readmeUnavailableTitle')}</div>
                <p className="mt-2 text-sm text-muted-foreground">{t('plugin.detail.readmeUnavailable')}</p>
              </Card>
            ) : (
              <Card className="p-8 space-y-4">
                <div>
                  <div className="text-base font-semibold text-foreground">{t('plugin.detail.noSummaryTitle')}</div>
                  <p className="mt-2 text-sm text-muted-foreground">{t('plugin.detail.noSummaryDescription')}</p>
                </div>
                {selectedSummary ? (
                  <div className="rounded-xl border border-border/60 bg-secondary/20 p-4">
                    <div className="text-xs uppercase tracking-[0.2em] text-muted-foreground">
                      {t('plugin.detail.summaryLabel')}
                    </div>
                    <p className="mt-2 text-sm leading-6 text-foreground">{selectedSummary}</p>
                  </div>
                ) : null}
              </Card>
            )}
            {detail.data.gitCommit && (
              <Card data-testid="plugin-git-source" className="p-8 space-y-2">
                <h2 className="text-sm font-semibold font-heading text-foreground">{t('plugin.detail.source.git')}</h2>
                {detail.data.gitUrl && (
                  <p className="break-all font-mono text-sm text-foreground">
                    {t('plugin.detail.source.repo')}: {detail.data.gitUrl}
                  </p>
                )}
                <p className="break-all font-mono text-sm text-foreground">
                  {t('plugin.detail.source.commit')}: {detail.data.gitCommit}
                </p>
                <p className="text-sm text-muted-foreground">{t('plugin.detail.source.resolvedHint')}</p>
              </Card>
            )}
          </TabsContent>

          <TabsContent value="files" className="mt-6">
            {fileListing.isPending && fileListing.isFetching ? (
              <Card role="status" className="p-8 text-muted-foreground">{t('common.loading')}</Card>
            ) : fileListing.isError ? (
              <Card role="alert" className="p-8 text-destructive">{t('plugin.review.files.error')}</Card>
            ) : files.length > 0 ? (
              <FileTree files={files} onFileClick={setPreviewNode} analyticsId="plugin.file.open" />
            ) : (
              <Card className="p-8 text-center text-muted-foreground">{t('plugin.review.files.empty')}</Card>
            )}
          </TabsContent>

          <TabsContent value="versions" className="mt-6">
            <Card className="p-6">
              {versionRows.length > 0 ? (
                <div className="space-y-0 divide-y divide-border/40">
                  {versionRows.map(version => {
                    // 「当前版本」与技能侧同一判定：拿 headlineVersion 比对；已上架版本同时有待审预览时，
                    // 它对外仍是「当前公开版本」，两者不能混成一句话。
                    const isCurrentVersion = headlineVersion?.version === version.version
                    return (
                      <div id={'plugin-version-' + version.version} key={version.id ?? version.version} className="py-5 first:pt-0 last:pb-0">
                        <div className="flex flex-col sm:flex-row sm:items-start sm:justify-between gap-4 mb-2">
                          <span className="font-semibold font-heading text-foreground flex items-center gap-2 flex-wrap min-w-0">
                            <span className="px-2.5 py-0.5 rounded-full bg-primary/10 text-primary text-sm font-mono">
                              {`v${version.version}`}
                            </span>
                            {version.status && (
                              <span className="rounded-full border border-border/60 bg-secondary/40 px-2.5 py-0.5 text-xs text-muted-foreground">
                                {t(`plugin.versionState.${version.status}`, { defaultValue: version.status })}
                              </span>
                            )}
                            {isCurrentVersion && (
                              <span className="rounded-full bg-primary px-2.5 py-0.5 text-xs text-primary-foreground">
                                {t(hasPublishedPendingReview && publishedVersion?.version === version.version
                                  ? 'skillDetail.currentPublicVersion'
                                  : 'skillDetail.currentVersion')}
                              </span>
                            )}
                            {version.sourceType && (
                              <span className="rounded-full border border-border/60 px-2.5 py-0.5 text-xs text-muted-foreground">
                                {version.sourceType}
                              </span>
                            )}
                            {version.enginesDsh && (
                              <span className="text-xs text-muted-foreground">DSH {version.enginesDsh}</span>
                            )}
                          </span>
                          <div className="flex flex-wrap items-center gap-3">
                            <Button size="sm" variant="outline" disabled={version.version === selectedVersion}
                              data-analytics-id="plugin.version.view" onClick={() => showVersion(version.version)}>
                              {t(version.version === selectedVersion ? 'skillDetail.viewingThisVersion' : 'skillDetail.viewThisVersion')}
                            </Button>
                            {/* 与技能侧同一形态：发布时间恒占位，未上架的版本由 formatLocalDateTime 渲染成「—」，
                                不能整段隐藏——否则右侧按钮组会随状态左右跳动。 */}
                            <span className="text-sm text-muted-foreground">
                              {formatLocalDateTime(version.publishedAt, locale)}
                            </span>
                            {/* 与技能详情页同一个门：可管理生命周期 + 版本可重发（已上架、非 git 来源）。 */}
                            {detail.data?.canManageLifecycle && canRereleasePluginVersion(version) && (
                              <Button data-analytics-id="plugin.rerelease.open"
                                size="sm"
                                variant="outline"
                                onClick={() => openRerelease(version.version ?? '')}
                              >
                                {t('plugin.rerelease.version')}
                              </Button>
                            )}
                            {detail.data?.canManageLifecycle && canDeleteVersion(version.status) && !isLastVersion && (
                              <Button data-analytics-id="plugin.version.delete"
                                size="sm"
                                variant="outline"
                                onClick={() => setDeleteVersionTarget(version.version ?? '')}
                              >
                                {t('skillDetail.deleteVersion')}
                              </Button>
                            )}
                            {detail.data?.canManageLifecycle && canWithdrawVersion(version.status) && (
                              <Button data-analytics-id="plugin.review.withdraw"
                                size="sm"
                                variant="outline"
                                onClick={() => setWithdrawVersionTarget(version.version ?? '')}
                              >
                                {t('skillDetail.withdrawReview')}
                              </Button>
                            )}
                            {detail.data?.canManageLifecycle && canPublishVersion(version.status) && (
                              <Button data-analytics-id="plugin.version.publish"
                                size="sm"
                                variant="outline"
                                onClick={() => setConfirmPublishTarget(version.version ?? '')}
                              >
                                {t('skillDetail.confirmPublish')}
                              </Button>
                            )}
                            {detail.data?.canManageLifecycle && canPublishVersion(version.status) && (
                              <Button data-analytics-id="plugin.review.submit"
                                size="sm"
                                variant="outline"
                                onClick={() => setSubmitReviewTarget(version.version ?? '')}
                              >
                                {t('skillDetail.submitReview')}
                              </Button>
                            )}
                          </div>
                        </div>
                        {version.changelog && (
                          <p className="text-sm text-muted-foreground leading-relaxed">{version.changelog}</p>
                        )}
                        {/* 与技能侧同一行元信息、同一套写法：文件数 · 包体大小。
                            两项恒占位（插件没有合规快照，这一段只到这两项）：包体大小在 npm / git
                            来源下没有暂存 tarball，用「—」占位，不能把整行藏起来。 */}
                        <div className="text-xs text-muted-foreground mt-2 flex items-center gap-3">
                          <span>{t('skillDetail.fileCount', { count: version.fileCount ?? 0 })}</span>
                          <span className="w-1 h-1 rounded-full bg-muted-foreground/40" />
                          <span>{version.totalSize != null ? `${(version.totalSize / 1024).toFixed(1)} KB` : '—'}</span>
                        </div>
                      </div>
                    )
                  })}
                </div>
              ) : (
                <Card className="p-8 text-muted-foreground text-center">{t('skillDetail.noVersions')}</Card>
              )}
            </Card>
          </TabsContent>
        </Tabs>
      </div>

      {/* Sidebar —— 卡片与顺序对齐技能详情页：统计 → 安装 → 在途 → 扫描报告 → 标签 → 生命周期 → 治理 */}
      <aside className="w-full lg:w-80 flex-shrink-0 space-y-5">
        {files.length > 0 && <Card className="p-5 space-y-3">
          <button type="button" data-analytics-id="plugin.browser.toggle"
            className="flex w-full items-center gap-2 text-left" aria-expanded={fileBrowserOpen}
            onClick={() => setFileBrowserOpen(open => !open)}>
            <Folder className="h-4 w-4 text-muted-foreground" />
            <span className="text-sm font-semibold font-heading">{t('fileTree.title')}</span>
            <span className="ml-auto mr-2 text-xs text-muted-foreground">{files.length}</span>
            <ChevronDown className={cn('h-4 w-4 transition-transform', fileBrowserOpen && 'rotate-180')} />
          </button>
          {fileBrowserOpen && <div className="max-h-[400px] overflow-y-auto -mx-5 px-5">
            <FileTree files={files} onFileClick={setPreviewNode} analyticsId="plugin.file.open" bare />
          </div>}
        </Card>}
        <Card className="p-5 space-y-5">
          <div className="flex items-center justify-between">
            <div className="text-sm text-muted-foreground">{t('plugin.detail.version')}</div>
            <div className="max-w-[11rem] break-all text-right font-mono font-semibold leading-snug text-foreground">
              {selectedVersion ? `v${selectedVersion}` : '—'}
            </div>
          </div>

          <div className="h-px bg-border/40" />

          <div className="flex items-center justify-between">
            <div className="text-sm text-muted-foreground">{t('plugin.detail.copies')}</div>
            <div className="font-semibold text-foreground">{formatCompactCount(promptCopyCount)}</div>
          </div>

          <div className="h-px bg-border/40" />

          <div className="flex items-center justify-between">
            <div className="text-sm text-muted-foreground">{t('plugin.detail.namespaceLabel')}</div>
            <NamespaceBadge type={namespaceType} name={namespace} />
          </div>
        </Card>

        {/* 安装区：与技能侧「安装」卡同一位置（统计卡之后、动作按钮之前），也同一语义——
            装的就是当前选中的版本（技能页 InstallCommand 同样跟随 selectedVersion）。
            下面只保留「提示词 + 复制」这一条，不展示额外的等价命令块。 */}
        {installVersion && installPrompt && (
          <Card className="p-5 space-y-4">
            <div className="flex items-center gap-2">
              <Terminal className="w-4 h-4 text-muted-foreground" />
              <span className="text-sm font-semibold font-heading text-foreground">{t('plugin.pages.install')}</span>
            </div>
            <div className="space-y-2">
              <p className="whitespace-pre-wrap break-words rounded-md bg-muted p-3 font-mono text-sm">{installPrompt}</p>
              <PluginCopyButton value={resolveInstallPrompt.bind(null, installPrompt)} prompt
                onCopied={handlePromptCopied} />
              <p className="text-sm text-muted-foreground">{t('plugin.pages.copies', { count: promptCopyCount })} · {t('plugin.pages.reference')}</p>
            </div>
          </Card>
        )}

        {/* 与技能侧「安装 Agent」同形：按钮始终渲染，没有可安装制品（草稿 / 在途 / 已撤版）
            或插件已归档时置灰，而不是整块消失——技能页同一状态也是灰按钮，两页动作位置一致。
            与上面的安装卡同源、同一条提示词。 */}
        <InstallForDshButton analyticsId="plugin.install.copy"
          value={installPrompt ? resolveInstallPrompt.bind(null, installPrompt) : ''}
          disabled={!installPrompt || detail.data.status === 'ARCHIVED'}
          onCopied={handlePromptCopied} />

        {/* 在途版本卡与技能详情页逐块同形：标题 + 说明 + 两个信息盒（版本 / 状态）+ 撤销审核。
            状态文案取插件自己的阶段词（技能侧固定「审核中」，插件还有发布中 / 发布失败），
            但结构与动作位置一致；没有已上架版本时退回插件原有的在途说明句。 */}
        {!isDraft && ownerPreviewVersion?.version && (
          <Card data-testid="plugin-pending-version" className="border-amber-500/30 bg-amber-500/5 p-5 space-y-4">
            <div className="space-y-1">
              <div className="flex items-center gap-2">
                <Clock className="w-4 h-4 text-amber-600" />
                <span className="text-sm font-semibold font-heading text-foreground">{t('skillDetail.pendingReviewSectionTitle')}</span>
              </div>
              <p className="text-sm text-muted-foreground">
                {publishedVersion
                  ? t('skillDetail.pendingReviewSectionDescription', {
                    pendingVersion: ownerPreviewVersion.version,
                    publishedVersion: publishedVersion.version,
                  })
                  : t('plugin.draft.pendingHint')}
              </p>
            </div>
            <div className="grid gap-3 sm:grid-cols-2">
              <div className="rounded-xl border border-amber-500/20 bg-background/70 p-3">
                <div className="text-xs uppercase tracking-[0.18em] text-muted-foreground">
                  {t('skillDetail.pendingReviewVersionLabel')}
                </div>
                <div className="mt-2 break-all font-mono text-sm font-semibold leading-snug text-foreground">
                  v{ownerPreviewVersion.version}
                </div>
              </div>
              <div className="rounded-xl border border-amber-500/20 bg-background/70 p-3">
                <div className="text-xs uppercase tracking-[0.18em] text-muted-foreground">
                  {t('skillDetail.pendingReviewStatusLabel')}
                </div>
                <div className="mt-2 text-sm font-semibold text-amber-700">
                  {ownerPreviewVersion.status
                    ? t(`plugin.draft.stage.${ownerPreviewVersion.status}`, { defaultValue: t('skillDetail.pendingReviewStatusValue') })
                    : t('skillDetail.pendingReviewStatusValue')}
                </div>
              </div>
            </div>
            {hasPendingOwnerPreview && (
              <Button data-analytics-id="plugin.review.withdraw"
                variant="outline"
                onClick={() => setWithdrawVersionTarget(ownerPreviewVersion.version ?? '')}
                disabled={!detail.data.canManageLifecycle || withdrawReview.isPending}
              >
                {withdrawReview.isPending ? t('skillDetail.processing') : t('skillDetail.withdrawReview')}
              </Button>
            )}
          </Card>
        )}

        {/* 扫描摘要与技能详情页同一张卡（标题 / 扫描器 / 裁决 / 问题总数 / 重试 / 详情弹窗），
            只是寻址换成插件版本坐标。 */}
        {user && (detail.data.canManageLifecycle || hasRole('SKILL_ADMIN') || hasRole('SUPER_ADMIN')) && scanVersion && (
          <SecurityAuditSummary
            plugin={{ namespace, slug, version: scanVersion }}
            versionStatus={ownerPreviewVersion?.status === 'SCAN_FAILED' ? 'SCAN_FAILED' : selectedVersionRow?.status}
            canRetry
          />
        )}

        {/* 与技能侧同形：标签面板对所有人渲染，非管理者看到的是只读现状。 */}
        <PluginLabelPanel key={`label-panel/${user?.userId ?? 'anonymous'}/${namespace}/${slug}`} namespace={namespace} slug={slug}
          labels={labels} canManage={canManageLabels} isSuperAdmin={hasRole('SUPER_ADMIN')} />

        {/* 生命周期：与技能详情页同一张卡、同一信息顺序——提示语 → 三个信息盒
            （当前公开版本 / 待审核版本 / 容器状态）→ 分隔线后的动作区。
            删除权限比生命周期更窄（作者本人或超管），服务端同样只放这两种人。 */}
        {detail.data.canManageLifecycle && (
          <Card className="p-5 space-y-3">
            <div className="flex items-center gap-2">
              <RefreshCw className="w-4 h-4 text-muted-foreground" />
              <span className="text-sm font-semibold font-heading text-foreground">{t('plugin.detail.lifecycleTitle')}</span>
            </div>
            <p className="text-sm text-muted-foreground">
              {detail.data.status === 'ARCHIVED'
                ? t('plugin.detail.archivedPublishHint')
                : t('plugin.detail.lifecycleHint')}
            </p>
            <div className="space-y-3">
              <div className="rounded-xl border border-border/60 bg-secondary/20 p-3">
                <div className="text-xs uppercase tracking-[0.18em] text-muted-foreground">
                  {t('plugin.detail.lifecyclePublicVersionLabel')}
                </div>
                <div className="mt-2 text-sm font-semibold text-foreground">
                  {publishedVersion ? `v${publishedVersion.version}` : t('plugin.detail.lifecycleNoPublishedVersion')}
                </div>
              </div>
              <div className="rounded-xl border border-border/60 bg-secondary/20 p-3">
                <div className="text-xs uppercase tracking-[0.18em] text-muted-foreground">
                  {t('plugin.detail.lifecyclePendingVersionLabel')}
                </div>
                <div className="mt-2 text-sm font-semibold text-foreground">
                  {isBuildInFlight && ownerPreviewVersion
                    ? t('plugin.detail.lifecycleBuildingValue', { version: ownerPreviewVersion.version })
                    : hasBuildFailed && ownerPreviewVersion
                      ? t('plugin.detail.lifecycleBuildFailedValue', { version: ownerPreviewVersion.version })
                      : hasPendingOwnerPreview && ownerPreviewVersion
                        ? t('plugin.detail.lifecyclePendingVersionValue', { version: ownerPreviewVersion.version })
                        : t('plugin.detail.lifecycleNoPendingVersion')}
                </div>
                {isBuildInFlight && (
                  <p className="mt-1 text-xs text-muted-foreground">{t('plugin.detail.lifecycleBuildingHint')}</p>
                )}
                {hasBuildFailed && (
                  <>
                    <p className="mt-1 text-xs text-muted-foreground">{t('plugin.detail.lifecycleBuildFailedHint')}</p>
                    {ownerPreviewVersion?.buildError && (
                      // 两行截断 + title 全文：失败原因来自容器输出，可能很长，卡片不能被它撑开。
                      <p className="mt-1 line-clamp-2 text-xs text-destructive" title={ownerPreviewVersion.buildError}>
                        {ownerPreviewVersion.buildError}
                      </p>
                    )}
                  </>
                )}
              </div>
              <div className="rounded-xl border border-border/60 bg-secondary/20 p-3">
                <div className="text-xs uppercase tracking-[0.18em] text-muted-foreground">
                  {t('plugin.detail.lifecycleContainerStateLabel')}
                </div>
                <div className="mt-2 text-sm font-semibold text-foreground">
                  {resolvePluginStatusLabel(detail.data.status)}
                </div>
              </div>
            </div>
            <div className="flex flex-col gap-3 border-t border-border/40 pt-3">
              {detail.data.status === 'ACTIVE' && !detail.data.hidden && publishedVersion && (
               <PluginVisibilityDialog key={(user?.userId ?? 'anonymous') + '/' + coordinate} namespace={namespace} slug={slug}
                  visibility={detail.data.visibility ?? 'PRIVATE'} disabled={hasPendingOwnerPreview} />
              )}
              {hasBuildFailed && ownerPreviewVersion?.version && (
                // 与同列的生命周期按钮同形：flex-col 直接子项会撑满整列宽度，
                // 不再套行内容器——那会让它退化成左侧一个小按钮，和上下的归档/删除不对齐。
                <div className="flex flex-col gap-1">
                  <Button variant="outline" size="sm" data-analytics-id="plugin.build.retry"
                    disabled={buildRetry.isPending}
                    onClick={() => {
                      setBuildRetryErrorKey(null)
                      buildRetry.mutate(ownerPreviewVersion.version as string, {
                        onError: error => setBuildRetryErrorKey(describePublishRetryError(error).i18nKey),
                      })
                    }}>
                    {buildRetry.isPending
                      ? t('plugin.detail.lifecycleBuildRetrying')
                      : t('plugin.detail.lifecycleBuildRetry')}
                  </Button>
                  {buildRetryErrorKey && (
                    <span role="alert" className="text-sm text-destructive">{t(buildRetryErrorKey)}</span>
                  )}
                </div>
              )}
              <PluginLifecycleControl namespace={namespace} slug={slug} name={displayName}
                status={detail.data.status} canManage hasPublishedVersion={Boolean(publishedVersion)} />
              {canHardDeletePlugin && (
                <PluginDeleteButton namespace={namespace} slug={slug} name={displayName} onDeleted={handlePluginDeleted} />
              )}
            </div>
          </Card>
        )}

        {/* 治理卡与技能详情页同形：ShieldCheck + 「治理操作」标题，卡内动作按角色分档——
            超管看到下架 / 恢复上架，治理角色（含 SKILL_ADMIN）看到撤版。
            不再出现「SKILL_ADMIN 只看到一张空卡」的形态。 */}
        {governanceVisible && (
          <Card className="p-5 space-y-3">
            <div className="flex items-center gap-2">
              <ShieldCheck className="w-4 h-4 text-muted-foreground" />
              <span className="text-sm font-semibold font-heading text-foreground">{t('plugin.detail.governanceTitle')}</span>
            </div>
            <div className="flex flex-col gap-3">
              {hasRole('SUPER_ADMIN') && (
                <PluginGovernanceControl pluginId={detail.data.id} namespace={namespace} slug={slug} name={displayName}
                  status={detail.data.status} hidden={detail.data.hidden} canGovern />
              )}
              {selectedVersionRow?.version && (
                <PluginVersionYankButton namespace={namespace} slug={slug} version={selectedVersionRow.version}
                  versionId={selectedVersionRow.id}
                  asAdmin={!detail.data.canManageLifecycle}
                  onSuccess={refreshAfterVersionMutation} />
              )}
            </div>
          </Card>
        )}
      </aside>
      {/* 重发：与技能详情页逐块同形——来源版本（只读）+ 新版本号（预填 patch +1）+ 取消/提交。 */}
      <Dialog
        open={!!rereleaseTarget}
        onOpenChange={(open) => {
          if (!open) {
            setRereleaseTarget(null)
            setRereleaseTargetVersion('')
            setRereleaseWarnings([])
            setRereleaseWarningOpen(false)
          }
        }}
      >
        <DialogContent closeAnalyticsId="plugin.rerelease.cancel">
          <DialogHeader>
            <DialogTitle>{t('plugin.rerelease.dialogTitle')}</DialogTitle>
            <DialogDescription>
              {rereleaseTarget ? t('plugin.rerelease.dialogDescription', { version: rereleaseTarget }) : ''}
            </DialogDescription>
          </DialogHeader>
          <div className="space-y-4">
            <div className="space-y-2">
              <div className="text-sm text-muted-foreground">{t('plugin.rerelease.sourceVersion')}</div>
              <div className="rounded-lg border border-border/60 bg-secondary/30 px-3 py-2 font-mono text-sm text-foreground">
                {rereleaseTarget ? `v${rereleaseTarget}` : '—'}
              </div>
            </div>
            <div className="space-y-2">
              <div className="text-sm text-muted-foreground">{t('plugin.rerelease.targetVersion')}</div>
              <Input value={rereleaseTargetVersion} onChange={(event) => setRereleaseTargetVersion(event.target.value)} />
            </div>
          </div>
          <DialogFooter>
            <Button data-analytics-id="plugin.rerelease.cancel" variant="outline" onClick={() => setRereleaseTarget(null)}>
              {t('dialog.cancel')}
            </Button>
            <Button data-analytics-id="plugin.rerelease.request" onClick={() => void submitRerelease()}
              disabled={rerelease.isPending || !rereleaseTargetVersion.trim()}>
              {rerelease.isPending ? t('dialog.processing') : t('plugin.rerelease.version')}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      {/* 提示码漏确认不是失败：弹清单，确认后带 `confirmWarnings` 再发一次（与发布页同一份清单渲染）。 */}
      <ConfirmDialog confirmAnalyticsId="plugin.rerelease.confirm" cancelAnalyticsId="plugin.rerelease.cancel"
        open={rereleaseWarningOpen}
        onOpenChange={setRereleaseWarningOpen}
        title={t('plugin.rerelease.warningTitle')}
        description={
          <div className="space-y-2">
            <p>{t('plugin.rerelease.warningDescription')}</p>
            <ul className="list-disc space-y-1 pl-5 text-sm">
              {rereleaseWarnings.map((warning, index) => (
                <li key={index}>{warning}</li>
              ))}
            </ul>
          </div>
        }
        confirmText={t('plugin.rerelease.warningConfirm')}
        onConfirm={() => {
          setRereleaseWarningOpen(false)
          void submitRerelease(true)
        }}
      />

      {/* 版本级动作的四个确认弹窗与技能详情页同名同序：删版本 / 撤审核 / 确认发布 / 提交审核。 */}
      <ConfirmDialog confirmAnalyticsId="plugin.version.delete.confirm" cancelAnalyticsId="plugin.version.delete.cancel"
        open={!!deleteVersionTarget}
        onOpenChange={(open) => {
          if (!open) setDeleteVersionTarget(null)
        }}
        title={t('skillDetail.deleteVersionConfirmTitle')}
        description={deleteVersionTarget ? t('skillDetail.deleteVersionConfirmDescription', { version: deleteVersionTarget }) : ''}
        confirmText={t('skillDetail.deleteVersion')}
        variant="destructive"
        onConfirm={handleDeleteVersion}
      />

      <ConfirmDialog confirmAnalyticsId="plugin.review.withdraw.confirm" cancelAnalyticsId="plugin.review.withdraw.cancel"
        open={!!withdrawVersionTarget}
        onOpenChange={(open) => {
          if (!open) setWithdrawVersionTarget(null)
        }}
        title={t('skillDetail.withdrawReviewConfirmTitle')}
        description={withdrawVersionTarget ? t('skillDetail.withdrawReviewConfirmDescription', { version: withdrawVersionTarget }) : ''}
        confirmText={t('skillDetail.withdrawReview')}
        onConfirm={handleWithdrawVersion}
      />

      <ConfirmDialog confirmAnalyticsId="plugin.version.publish.confirm" cancelAnalyticsId="plugin.version.publish.cancel"
        open={!!confirmPublishTarget}
        onOpenChange={(open) => {
          if (!open) setConfirmPublishTarget(null)
        }}
        title={t('skillDetail.confirmPublishDialogTitle')}
        description={confirmPublishTarget ? t('plugin.detail.confirmPublishDialogDescription', { version: confirmPublishTarget }) : ''}
        confirmText={t('skillDetail.confirmPublish')}
        onConfirm={handleConfirmPublish}
      />

      <ConfirmDialog confirmAnalyticsId="plugin.review.submit.confirm" cancelAnalyticsId="plugin.review.submit.cancel"
        open={!!submitReviewTarget}
        onOpenChange={(open) => {
          if (!open) setSubmitReviewTarget(null)
        }}
        title={t('skillDetail.submitReviewDialogTitle')}
        description={submitReviewTarget ? t('skillDetail.submitReviewDialogDescription', { version: submitReviewTarget }) : ''}
        confirmText={t('skillDetail.submitReview')}
        onConfirm={handleSubmitForReview}
      />

      <FilePreviewDialog open={previewNode != null} onOpenChange={open => { if (!open) setPreviewNode(null) }}
        node={previewNode} content={preview.data ?? null} isLoading={preview.isFetching}
        error={preview.error} onDownload={downloadPreviewFile}
        maxPreviewBytes={fileListing.data?.limits.maxTextBytes}
        onLinkClick={(href, event) => openPackageLink(href, event, previewNode?.path)}
        closeAnalyticsId="plugin.file.close" downloadAnalyticsId="plugin.file.download" copyAnalyticsId="plugin.file.copy" />
    </div>
  )
}

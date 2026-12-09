import { useState } from 'react'
import { useMutation } from '@tanstack/react-query'
import { useNavigate, useParams } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { Archive, ArrowLeft, Clock, Globe, Lock, ShieldAlert, Terminal, User, Users } from 'lucide-react'
import { APP_SHELL_PAGE_CLASS_NAME } from '@/app/page-shell-style'
import { useAuth } from '@/features/auth/use-auth'
import { PluginVisibilityDialog } from '@/features/plugin/plugin-visibility-dialog'
import { PluginGovernanceControl, PluginLifecycleControl, PluginVersionYankButton } from '@/features/plugin/plugin-governance-control'
import { PluginScanReport } from '@/features/plugin/plugin-scan-report'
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
  PluginCopyButton,
} from '@/features/plugin/plugin-page-display'
import { describePublishRetryError, retryPluginPublish } from '@/features/plugin/plugin-publish'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { formatCompactCount } from '@/shared/lib/number-format'
import { cn } from '@/shared/lib/utils'
import { CopyButton } from '@/shared/components/copy-button'
import { NamespaceBadge } from '@/shared/components/namespace-badge'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui/tabs'

/** 停在「待上架」的两种版本状态才有重试入口（服务端只接受这两个，其余恒 409）。 */
const RETRYABLE_VERSION_STATUSES = ['APPROVED', 'SCAN_PASSED']

/**
 * Detail page for one plugin.
 *
 * 版式与技能详情页（pages/skill-detail.tsx）同形：主栏承载「概述 / 版本」两个 Tab，
 * 右侧栏承载版本摘要、复制安装入口、在途版本、治理与标签。插件没有 README 与文件树，
 * 所以技能侧的「技能指令 / 文件」两个 Tab 在这里没有对应物；安装提示词与手工命令
 * 收进主栏的安装卡，侧栏只保留一条「复制给 DSH 安装」的快捷入口。
 */
export function PluginDetailPage() {
  const { namespace, slug } = useParams({ from: '/plugins/$namespace/$slug' })
  const navigate = useNavigate()
  const { t, i18n } = useTranslation()
  const { user, hasRole } = useAuth()
  const detail = usePluginLabelDetail(namespace, slug, i18n.resolvedLanguage ?? i18n.language, user?.userId)
  const locale = i18n.resolvedLanguage ?? i18n.language
  const [copies, setCopies] = useState<Record<string, number>>({})
  const [retryErrorKey, setRetryErrorKey] = useState<string | null>(null)
  const coordinate = `${namespace}/${slug}`
  const labels = toPluginLabels(detail.data?.labels)
  // 与技能详情页（skill-detail.tsx）同口径：详情不再下发 canManageLabels，
  // 标签面板的可见性由 canManageLifecycle 或超管身份决定。
  const canManageLabels = Boolean(user && (detail.data?.canManageLifecycle || hasRole('SUPER_ADMIN')))
  // 版本三件套与技能详情页（skill-detail.tsx）同一读法：page 只读投影，不自己按口径拼版本。
  const headlineVersion = detail.data ? getPluginHeadlineVersion(detail.data) : null
  const publishedVersion = detail.data ? getPluginPublishedVersion(detail.data) : null
  // 复制提示词的按钮只对「已上架」版本开放：草稿、在途（待审 / 扫描中）都没有可安装制品，
  // 出现按钮只会让 agent 去装一个还没发布的坐标。
  const copyableVersion = publishedVersion?.status === 'PUBLISHED' ? publishedVersion.version : null
  const ownerPreviewVersion = detail.data ? getPluginOwnerPreviewVersion(detail.data) : null
  // 未上架插件的作者预览：与已上架分支共用同一套版式，只是没有安装信息、改由草稿横幅交代状态。
  const isDraft = detail.data ? isPluginOwnerPreview(detail.data) : false
  // 草稿口径下 headline 就是这份草稿（后端 projection 保证），横幅与重试都读它。
  const draftVersion = isDraft ? ownerPreviewVersion?.version ?? headlineVersion?.version ?? null : null
  const draftStatus = isDraft ? ownerPreviewVersion?.status ?? headlineVersion?.status : undefined
  // 与技能侧同口径：版本历史由 GET /{namespace}/{slug}/versions 单独提供，不内联在详情响应里。
  // 可见范围交给服务端：作者在草稿态也要看到自己的版本历史，只有真正无权的人才会拿到 404。
  const versions = usePluginVersions(namespace, slug, Boolean(detail.data))
  const versionRows = versions.data ?? []
  // 扫描报告在草稿态指向待上架的那一份，上架后才是最新已上架版本（headline 在两种口径下都等于它）。
  const scanVersion = isDraft ? ownerPreviewVersion?.version : publishedVersion?.version
  // 与技能详情页同口径：状态徽标只认 status 一个字段，hidden 不参与展示、只用于动作门控。
  const resolvePluginStatusLabel = (status?: string) => {
    if (status === 'ARCHIVED') return t('plugin.detail.status.ARCHIVED')
    if (status === 'ACTIVE') return t('plugin.detail.status.ACTIVE')
    return status ?? ''
  }
  // 审核流程徽标与技能侧同一判定：只有作者预览口径、且版本在审核 / 扫描中才提示。
  const isReviewFlowPending = isDraft
    && ['PENDING_REVIEW', 'SCANNING', 'SCAN_FAILED'].includes(headlineVersion?.status ?? '')
  // 可见性弹窗的置灰口径与服务端 PluginVisibilityQueryRepository.hasPendingWork() 对齐：
  // 只要有在途版本（草稿 / 扫描 / 待审核 / 发布中 / 发布失败）服务端就 409 plugin.visibility.pending，
  // 所以这里就按「有没有在途版本」判，不再只盯 PENDING_REVIEW 一档。
  const hasInFlightVersion = ownerPreviewVersion != null
  const hasRejectedOwnerPreview = ownerPreviewVersion?.status === 'REJECTED'
  // 审核意见：generated OpenAPI 快照尚未重新生成（make generate-api），此处先做局部窄化。
  const reviewComment = (detail.data as { ownerPreviewReviewComment?: string } | undefined)
    ?.ownerPreviewReviewComment
  // 只读标记同上：服务端已据此扣掉 canManageLifecycle，这里只负责提示条。
  const ownerReadOnly = (detail.data as { ownerReadOnly?: boolean } | undefined)?.ownerReadOnly === true
  const isRejectedPreview = isDraft && headlineVersion?.status === 'REJECTED'
  const promptCopyCount = (detail.data?.promptCopyCount ?? 0) + (copies[coordinate] ?? 0)
  const displayName = detail.data?.displayName ?? detail.data?.packageName ?? slug
  // 安装提示词由前端组装（服务端只给 packageName、已上架版本与 registry）：两处版本取同一个 coordinate，
  // 逐字符一致由单变量保证。公开索引以外（受限范围）的插件照旧不给提示词，改由手工命令 + registry。
  const installCoordinate = detail.data && copyableVersion
    ? pluginInstallCoordinate(
        detail.data.packageName,
        detail.data.visibility === 'PUBLIC' ? copyableVersion : null,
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
    onSuccess: () => void detail.refetch(),
  })

  function resolveInstallPrompt(currentPrompt: string): string | Promise<string> {
    if (Date.now() - detail.dataUpdatedAt <= INSTALL_PROMPT_MAX_AGE_MS) return currentPrompt

    return detail.refetch({ throwOnError: true, cancelRefetch: false }).then(result => {
      // 陈旧详情重取后按最新版本重新组装：提示词内容全部来自响应，页面不缓存旧句子。
      const freshDetail = result.data
      if (!freshDetail) throw new Error('Install prompt is unavailable')
      const freshPublished = getPluginPublishedVersion(freshDetail)
      const fresh = freshPublished?.status === 'PUBLISHED'
        ? pluginInstallCoordinate(
            freshDetail.packageName,
            freshDetail.visibility === 'PUBLIC' ? freshPublished.version : null,
          )
        : null
      if (!fresh) throw new Error('Install prompt is unavailable')
      return buildInstallPrompt(fresh, freshDetail.npmRegistry)
    })
  }

  // 与技能侧同形：返回按钮回到插件市场，不依赖浏览器历史，避免从外链深链返回时离开站内。
  // 路由参数与市场页同形（`?q=&sort=newest&page=0`），回去即是未被筛掉的全量列表。
  const handleBack = () => {
    navigate({ to: '/plugins', search: { q: '', sort: 'newest', page: 0 } })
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

  if (detail.isError || !detail.data) {
    return (
      <Card className="p-8 text-center" role="alert">
        <div className="text-base font-semibold text-foreground">{t('plugin.labels.detailFailed')}</div>
        <Button className="mt-4" variant="outline" size="sm" data-analytics-id="plugin.detail.retry" onClick={() => void detail.refetch()}>
          {t('plugin.labels.retry')}
        </Button>
      </Card>
    )
  }

  return (
    <div className={APP_SHELL_PAGE_CLASS_NAME}>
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
              <NamespaceBadge type="TEAM" name={namespace} />
              {/* 与技能详情页同口径：status 直接翻译成一个徽标，不再另外合出「待上架 / 已隐藏」。 */}
              {detail.data.status && (
                <span className={cn(
                  'badge-soft',
                  detail.data.status === 'ACTIVE' && 'badge-soft-green',
                  detail.data.status === 'ARCHIVED' && 'bg-secondary text-muted-foreground',
                  !['ACTIVE', 'ARCHIVED'].includes(detail.data.status) && 'badge-soft-blue',
                )}>
                  {resolvePluginStatusLabel(detail.data.status)}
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
              {isReviewFlowPending && (
                <span className="badge-soft bg-amber-100 text-amber-900 dark:bg-amber-950/60 dark:text-amber-300">
                  {t('plugin.versionState.PENDING_REVIEW')}
                </span>
              )}
              {!isReviewFlowPending && (isRejectedPreview || hasRejectedOwnerPreview) && detail.data.canManageLifecycle && (
                <span className="badge-soft bg-red-100 text-red-900 dark:bg-red-950/60 dark:text-red-300">
                  {t('plugin.detail.rejectedBadge')}
                </span>
              )}
            </div>
            <div className="flex items-center gap-4">
              {detail.data.avatarUrl ? (
                <img className="size-16 shrink-0 rounded-xl object-contain" src={detail.data.avatarUrl} alt="" />
              ) : (
                <span aria-hidden="true" className="flex size-16 shrink-0 items-center justify-center rounded-xl bg-primary/10 text-2xl font-semibold uppercase text-primary">
                  {displayName.slice(0, 1)}
                </span>
              )}
              <h1 className="text-balance break-words text-4xl font-bold font-heading text-foreground [overflow-wrap:anywhere]">{displayName}</h1>
            </div>
            {detail.data.packageName && (
              <div className="flex min-w-0 items-center gap-2">
                <code className="min-w-0 break-all text-sm text-muted-foreground">{detail.data.packageName}</code>
                <CopyButton analyticsId="plugin.coordinate.copy" text={detail.data.packageName}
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
            {detail.data.summary && (
              <p className="text-lg text-muted-foreground leading-relaxed">{detail.data.summary}</p>
            )}
            <PluginHeaderLabels labels={labels}
              labelSearch={slug => ({ q: '', label: slug, sort: 'newest', page: 0 })} />
            {isDraft && (
              <Card data-testid="plugin-draft-banner" className="border-amber-500/30 bg-amber-500/5 p-4 space-y-2 text-sm text-muted-foreground">
                <div className="font-medium text-foreground">{t('plugin.draft.title')}</div>
                {/* 固定口径文案：与审核页同一句，四语言齐平（PRD §6.5）。 */}
                <p>{t('plugin.review.notListed')}</p>
                {draftVersion && (
                  <p className="break-all font-mono text-foreground">
                    {draftVersion}
                    {' · '}
                    {t(`plugin.draft.stage.${draftStatus}`)}
                  </p>
                )}
                {/* 审核驳回原因是审核任务上的原文，与技能详情页同源同展示方式。 */}
                {hasRejectedOwnerPreview && (
                  <div className="rounded-xl border border-red-500/20 bg-background/80 p-3">
                    <div className="text-xs uppercase tracking-[0.18em] text-muted-foreground">
                      {t('plugin.detail.rejectedFeedbackLabel')}
                    </div>
                    <p className="mt-2 whitespace-pre-wrap text-sm leading-6 text-foreground">
                      {reviewComment || t('plugin.detail.rejectedFeedbackFallback')}
                    </p>
                  </div>
                )}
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
                {/* 可见范围在未上架时不可改（服务端 assertActive 要求已上架），这里只交代一句口径。 */}
                <p>{t('plugin.draft.visibilityLocked')}</p>
              </Card>
            )}
          </div>

          <Tabs defaultValue="overview">
            <TabsList className="max-w-full flex-wrap h-auto">
              <TabsTrigger data-analytics-id="plugin.overview.tab" value="overview">{t('plugin.detail.tabOverview')}</TabsTrigger>
              <TabsTrigger data-analytics-id="plugin.versions.tab" value="versions">{t('plugin.detail.tabVersions')}</TabsTrigger>
            </TabsList>

            <TabsContent value="overview" className="mt-6">
              <Card className="p-8 space-y-6">
                {/* 插件没有 README：概述承载「怎么装」与「从哪来」两块正文，摘要留在页头做一句话说明。 */}
                {((copyableVersion && installPrompt) || detail.data.manualInstallCommand) ? (
                  <section className="space-y-4">
                    <div className="flex items-center gap-2">
                      <Terminal className="w-4 h-4 text-muted-foreground" />
                      <h2 className="text-sm font-semibold font-heading text-foreground">{t('plugin.pages.install')}</h2>
                    </div>
                    {/* 安装块只认已上架版本：草稿没有可安装制品，提示词在草稿口径下也为空。 */}
                    {copyableVersion && installPrompt && (
                      <div className="space-y-2">
                        <p className="text-sm text-foreground">{t('plugin.pages.currentVersion', { version: copyableVersion })}</p>
                        <p className="whitespace-pre-wrap break-words rounded-md bg-muted p-3 font-mono text-sm">{installPrompt}</p>
                        <PluginCopyButton value={resolveInstallPrompt.bind(null, installPrompt)} prompt
                          onCopied={() => setCopies(prev => ({ ...prev, [coordinate]: (prev[coordinate] ?? 0) + 1 }))} />
                        <p className="text-sm text-muted-foreground">{t('plugin.pages.copies', { count: promptCopyCount })} · {t('plugin.pages.reference')}</p>
                      </div>
                    )}
                    {detail.data.manualInstallCommand && (
                      <div className="space-y-2 border-t border-border/40 pt-4">
                        <p className="text-sm font-medium text-foreground">{t('plugin.pages.manualInstall')}</p>
                        <code className="block break-words rounded-md bg-muted p-3 text-sm">{detail.data.manualInstallCommand}</code>
                        <PluginCopyButton value={detail.data.manualInstallCommand} />
                        {detail.data.npmRegistry && (
                          <p className="break-all text-sm text-muted-foreground">
                            {t('plugin.visibility.registry', { registry: detail.data.npmRegistry })}
                          </p>
                        )}
                      </div>
                    )}
                  </section>
                ) : null}
                {detail.data.gitCommit && (
                  <section data-testid="plugin-git-source" className="space-y-2 border-t border-border/60 pt-6">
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
                  </section>
                )}
                {!(copyableVersion && installPrompt) && !detail.data.manualInstallCommand && !detail.data.gitCommit && (
                  <div>
                    <div className="text-base font-semibold text-foreground">{t('plugin.detail.noSummaryTitle')}</div>
                    <p className="mt-2 text-sm text-muted-foreground">{t('plugin.detail.noSummaryDescription')}</p>
                  </div>
                )}
              </Card>
            </TabsContent>

            <TabsContent value="versions" className="mt-6">
              <Card className="p-6">
                {versionRows.length > 0 ? (
                  <div className="space-y-0 divide-y divide-border/40">
                    {versionRows.map(version => {
                      // 「当前版本」由详情认定的版本比对得出（技能侧同做法），不再由接口下发 latest 标志。
                      const isCurrentVersion = (publishedVersion?.version ?? headlineVersion?.version) === version.version
                      return (
                        <div key={version.id ?? version.version} className="py-5 first:pt-0 last:pb-0">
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
                                  {t('plugin.pages.currentVersionBadge')}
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
                              {version.publishedAt && (
                                <span className="text-sm text-muted-foreground">
                                  {formatLocalDateTime(version.publishedAt, locale, { dateStyle: 'medium' })}
                                </span>
                              )}
                              {user && detail.data.canManageLifecycle && detail.data.status === 'ACTIVE'
                                && version.version && version.status === 'PUBLISHED' && (
                                <PluginVersionYankButton namespace={namespace} slug={slug} version={version.version}
                                  onSuccess={() => void detail.refetch()} />
                              )}
                            </div>
                          </div>
                          {version.changelog && (
                            <p className="text-sm text-muted-foreground leading-relaxed">{version.changelog}</p>
                          )}
                          {version.totalSize != null && (
                            <div className="text-xs text-muted-foreground mt-2 flex items-center gap-3">
                              <span>{(version.totalSize / 1024).toFixed(1)} KB</span>
                            </div>
                          )}
                        </div>
                      )
                    })}
                  </div>
                ) : (
                  <p className="py-4 text-center text-muted-foreground">{t('plugin.pages.noVersions')}</p>
                )}
              </Card>
            </TabsContent>
          </Tabs>
        </div>

        {/* Sidebar */}
        <aside className="w-full lg:w-80 flex-shrink-0 space-y-5">
          <Card className="p-5 space-y-5">
            <div className="flex items-center justify-between">
              <div className="text-sm text-muted-foreground">{t('plugin.detail.version')}</div>
              <div className="max-w-[11rem] break-all text-right font-mono font-semibold leading-snug text-foreground">
                {headlineVersion?.version ? `v${headlineVersion.version}` : '—'}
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
              <NamespaceBadge type="TEAM" name={namespace} />
            </div>
          </Card>

          {/* 与技能侧同形：分发入口是侧栏里的独立整宽按钮，不塞进状态卡。
              与「概述」里的安装块同源、同一条提示词；草稿态没有可安装制品，故不渲染。 */}
          {copyableVersion && installPrompt && (
            <InstallForDshButton analyticsId="plugin.install.copy"
              value={resolveInstallPrompt.bind(null, installPrompt)}
              onCopied={() => setCopies(prev => ({ ...prev, [coordinate]: (prev[coordinate] ?? 0) + 1 }))} />
          )}

          {/* 安装与来源留在「概述」正文：提示词与命令需要横向空间，侧栏只放可扫读的状态与复制入口。 */}

          {/* 已上架插件仍可能带一个更新的在途版本：后端只对管理者（作者 + 空间管理员）下发它，
              与技能侧的「有版本待审核」同一情形——headline 不变，只多一张在途卡。 */}
          {!isDraft && ownerPreviewVersion?.version && (
            <Card data-testid="plugin-pending-version" className="border-amber-500/30 bg-amber-500/5 p-5 space-y-4">
              <div className="flex items-center gap-2">
                <Clock className="w-4 h-4 text-amber-600" />
                <span className="text-sm font-semibold font-heading text-foreground">{t('plugin.draft.pendingTitle')}</span>
              </div>
              <p className="text-sm text-muted-foreground">{t('plugin.draft.pendingHint')}</p>
              <div className="rounded-xl border border-amber-500/20 bg-background/70 p-3">
                <div className="text-xs uppercase tracking-[0.18em] text-muted-foreground">{t('plugin.detail.version')}</div>
                <div className="mt-2 break-all font-mono text-sm font-semibold leading-snug text-foreground">
                  v{ownerPreviewVersion.version}
                  {ownerPreviewVersion.status && ` · ${t(`plugin.draft.stage.${ownerPreviewVersion.status}`)}`}
                </div>
              </div>
            </Card>
          )}

          {/* 两张卡：归档归作者/空间管理员（生命周期），下架/恢复只归超管（平台治理）。
              两件事权限与语义都不同，合在一张「治理操作」卡里会让作者看见自己点不动的按钮。 */}
          {user && detail.data.canManageLifecycle && (
            <Card className="p-5 space-y-3">
              <div className="flex items-center gap-2">
                <Archive className="w-4 h-4 text-muted-foreground" />
                <span className="text-sm font-semibold font-heading text-foreground">{t('plugin.detail.lifecycleTitle')}</span>
              </div>
              <PluginLifecycleControl namespace={namespace} slug={slug} name={displayName}
                status={detail.data.status} canManage />
            </Card>
          )}

          {user && hasRole('SUPER_ADMIN') && detail.data.status !== 'ARCHIVED' && (
            <Card className="p-5 space-y-3">
              <div className="flex items-center gap-2">
                <ShieldAlert className="w-4 h-4 text-muted-foreground" />
                <span className="text-sm font-semibold font-heading text-foreground">{t('plugin.detail.governanceTitle')}</span>
              </div>
              <PluginGovernanceControl pluginId={detail.data.id} namespace={namespace} slug={slug} name={displayName}
                status={detail.data.status} hidden={detail.data.hidden} canGovern />
            </Card>
          )}

          {user && detail.data.canManageLifecycle && detail.data.status === 'ACTIVE' && !detail.data.hidden && publishedVersion && (
            <PluginVisibilityDialog key={user.userId + '/' + coordinate} namespace={namespace} slug={slug}
              visibility={detail.data.visibility ?? 'PRIVATE'} disabled={hasInFlightVersion} />
          )}

          {user && detail.data.canManageLifecycle && scanVersion && (
            <PluginScanReport namespace={namespace} slug={slug} version={scanVersion} />
          )}

          {user && canManageLabels && (
            // key 必须与上面可见性弹窗区分：两者都是 "userId/ns/slug"，同 key 的兄弟节点会让
            // React 复用 fiber，弹窗该卸载时反而被留下（详情页 hidden 切换时可见）。
            <PluginLabelPanel key={`label-panel/${user.userId}/${namespace}/${slug}`} namespace={namespace} slug={slug}
              labels={labels} canManage isSuperAdmin={hasRole('SUPER_ADMIN')} />
          )}
        </aside>
      </div>
    </div>
  )
}

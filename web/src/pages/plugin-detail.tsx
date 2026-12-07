import { useState } from 'react'
import { useMutation } from '@tanstack/react-query'
import { useParams } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { APP_SHELL_PAGE_CLASS_NAME } from '@/app/page-shell-style'
import { useAuth } from '@/features/auth/use-auth'
import { PluginVisibilityDialog } from '@/features/plugin/plugin-visibility-dialog'
import { PluginGovernanceControl, PluginVersionYankButton } from '@/features/plugin/plugin-governance-control'
import { PluginScanReport } from '@/features/plugin/plugin-scan-report'
import { PluginHeaderLabels } from '@/features/plugin/plugin-label-chips'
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
import { resolvePluginError } from '@/features/plugin/plugin-error-codes'
import { describePublishRetryError, retryPluginPublish } from '@/features/plugin/plugin-publish'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { Button } from '@/shared/ui/button'

/** 停在「待上架」的两种版本状态才有重试入口（服务端只接受这两个，其余恒 409）。 */
const RETRYABLE_VERSION_STATUSES = ['APPROVED', 'SCAN_PASSED']

export function PluginDetailPage() {
  const { namespace, slug } = useParams({ from: '/plugins/$namespace/$slug' })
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
  const ownerPreviewVersion = detail.data ? getPluginOwnerPreviewVersion(detail.data) : null
  // 未上架插件的作者预览：与已上架分支共用同一套版式，只是没有安装信息、改由草稿横幅交代状态。
  const isDraft = detail.data ? isPluginOwnerPreview(detail.data) : false
  // 草稿口径下 headline 就是这份草稿（后端 projection 保证），横幅与重试都读它。
  const draftVersion = isDraft ? ownerPreviewVersion?.version ?? headlineVersion?.version ?? null : null
  const draftStatus = isDraft ? ownerPreviewVersion?.status ?? headlineVersion?.status : undefined
  const draftError = detail.data?.ownerPreviewPublishError ?? null
  // 与技能侧同口径：版本历史由 GET /{namespace}/{slug}/versions 单独提供，不内联在详情响应里。
  // 可见范围交给服务端：作者在草稿态也要看到自己的版本历史，只有真正无权的人才会拿到 404。
  const versions = usePluginVersions(namespace, slug, Boolean(detail.data))
  const versionRows = versions.data ?? []
  // 扫描报告在草稿态指向待上架的那一份，上架后才是最新已上架版本（headline 在两种口径下都等于它）。
  const scanVersion = isDraft ? ownerPreviewVersion?.version : publishedVersion?.version

  const retry = useMutation({
    mutationFn: (version: string) => retryPluginPublish(namespace, slug, version),
    onSuccess: () => void detail.refetch(),
  })

  function resolveInstallPrompt(currentPrompt: string): string | Promise<string> {
    if (Date.now() - detail.dataUpdatedAt <= 60_000) return currentPrompt

    return detail.refetch({ throwOnError: true, cancelRefetch: false }).then(result => {
      const latestPrompt = result.data?.installPrompt
      if (!getPluginPublishedVersion(result.data ?? {}) || !latestPrompt) throw new Error('Install prompt is unavailable')
      return latestPrompt
    })
  }

  return (
    <div className={APP_SHELL_PAGE_CLASS_NAME}>
      {detail.isPending ? (
        <p role="status">{t('common.loading')}</p>
      ) : detail.isError ? (
        <div role="alert" className="flex flex-wrap items-center gap-2">
          {t('plugin.labels.detailFailed')}
          <Button size="sm" variant="outline" onClick={() => void detail.refetch()}>{t('plugin.labels.retry')}</Button>
        </div>
      ) : (
        <>
          <header className="space-y-3">
            {detail.data.iconUrl && <img className="size-12 rounded object-contain" src={detail.data.iconUrl} alt="" />}
            <h1 className="break-words font-heading text-3xl font-semibold">{detail.data.displayName ?? detail.data.packageName ?? slug}</h1>
            <p className="break-all font-mono text-sm">
              {detail.data.packageName}
              {headlineVersion?.version && (
                <span className="ml-2 rounded-full bg-secondary/60 px-2.5 py-0.5 text-[11px] font-semibold text-secondary-foreground"
                  title={`v${headlineVersion.version}`}>v{headlineVersion.version}</span>
              )}
            </p>
            {detail.data.ownerDisplayName && (
              <p className="text-sm text-muted-foreground">{t('plugin.detail.authorLabel', { name: detail.data.ownerDisplayName })}</p>
            )}
            {detail.data.statusKey && <p className="text-sm">{t(detail.data.statusKey)}</p>}
            {detail.data.noticeKey && <p className="text-sm text-muted-foreground">{t(detail.data.noticeKey)}</p>}
            <p className="whitespace-pre-wrap break-words">{detail.data.summary}</p>
            <PluginHeaderLabels labels={labels} />
          </header>
          {isDraft && (
            <section className="space-y-2 border-y border-border py-4" data-testid="plugin-draft-banner">
              <h2 className="font-heading text-lg font-semibold">{t('plugin.draft.title')}</h2>
              {/* 固定口径文案：与审核页同一句，四语言齐平（PRD §6.5）。 */}
              <p className="text-sm text-muted-foreground">{t('plugin.review.notListed')}</p>
              {draftVersion && (
                <p className="text-sm">
                  <span className="font-mono">{draftVersion}</span>
                  {' · '}
                  {t(`plugin.draft.stage.${draftStatus}`)}
                </p>
              )}
              {draftError && (
                <p role="alert" className="text-sm text-destructive">
                  {t('plugin.draft.publishFailed')} · {t(resolvePluginError(draftError).i18nKey)}
                </p>
              )}
              {draftVersion && RETRYABLE_VERSION_STATUSES.includes(draftStatus ?? '') && (
                <div className="flex flex-wrap items-center gap-2">
                  <Button
                    size="sm"
                    variant="outline"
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
              <p className="text-sm text-muted-foreground">{t('plugin.draft.visibilityLocked')}</p>
            </section>
          )}
          {/* 已上架插件仍可能带一个更新的在途版本：后端只对管理者（作者 + 空间管理员）下发它，
              与技能侧的「有版本待审核」同一情形——headline 不变，只多一行上下文。 */}
          {!isDraft && ownerPreviewVersion?.version && (
            <section className="space-y-1 border-y border-border py-3 text-sm" data-testid="plugin-pending-version">
              <p>
                {t('plugin.draft.pendingTitle')}
                {' · '}
                <span className="font-mono">v{ownerPreviewVersion.version}</span>
                {ownerPreviewVersion.status && ` · ${t(`plugin.draft.stage.${ownerPreviewVersion.status}`)}`}
              </p>
              <p className="text-muted-foreground">{t('plugin.draft.pendingHint')}</p>
            </section>
          )}
          {detail.data.gitCommit && (
            <section className="space-y-1 border-b border-border pb-4 text-sm" data-testid="plugin-git-source">
              <h2 className="font-heading text-lg font-semibold">{t('plugin.detail.source.git')}</h2>
              {detail.data.gitUrl && (
                <p className="break-all font-mono">{t('plugin.detail.source.git.repo')}: {detail.data.gitUrl}</p>
              )}
              <p className="break-all font-mono">{t('plugin.detail.source.git.commit')}: {detail.data.gitCommit}</p>
              <p className="text-muted-foreground">{t('plugin.detail.source.resolvedHint')}</p>
            </section>
          )}
          {publishedVersion?.version && detail.data.installPrompt && (
            <section className="space-y-3 border-y border-border py-5">
              <h2 className="font-heading text-xl font-semibold">{t('plugin.pages.install')}</h2>
              {/* 安装块只认已上架版本：草稿没有可安装制品，安装句在草稿口径下也是 null。 */}
              <p>{t('plugin.pages.currentVersion', { version: publishedVersion.version })}</p>
              <p className="whitespace-pre-wrap break-words rounded-md bg-muted p-3 font-mono text-sm">{detail.data.installPrompt}</p>
              <PluginCopyButton value={resolveInstallPrompt.bind(null, detail.data.installPrompt)} prompt
                onCopied={() => setCopies(prev => ({ ...prev, [coordinate]: (prev[coordinate] ?? 0) + 1 }))} />
              <p className="text-sm text-muted-foreground">{t('plugin.pages.copies', { count: (detail.data.promptCopyCount ?? 0) + (copies[coordinate] ?? 0) })} · {t('plugin.pages.reference')}</p>
            </section>
          )}
          {detail.data.manualInstallCommand && (
            <section className="space-y-3 border-y border-border py-5">
              <h2 className="font-heading text-xl font-semibold">{t('plugin.pages.install')}</h2>
              <code className="block break-words rounded-md bg-muted p-3 text-sm">{detail.data.manualInstallCommand}</code>
              <PluginCopyButton value={detail.data.manualInstallCommand} />
              {detail.data.npmRegistry && <p className="break-all text-sm text-muted-foreground">
                {t('plugin.visibility.registry', { registry: detail.data.npmRegistry })}
              </p>}
            </section>
          )}
          {!!versionRows.length && (
            <section className="space-y-3">
              <h2 className="font-heading text-xl font-semibold">{t('plugin.pages.history')}</h2>
              <ul className="divide-y divide-border">
                {versionRows.map(version => {
                  // 「当前版本」由详情认定的版本比对得出（技能侧同做法），不再由接口下发 latest 标志。
                  const isCurrentVersion = (publishedVersion?.version ?? headlineVersion?.version) === version.version
                  return (
                    <li key={version.id ?? version.version} className="space-y-2 py-3 text-sm">
                      <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
                        <span className="rounded-full bg-primary/10 px-2.5 py-0.5 font-mono text-primary">{`v${version.version}`}</span>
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
                        {(version.sourceType === 'npm' || version.sourceType === 'git') && <span>{version.sourceType}</span>}
                        {version.enginesDsh && <span>DSH {version.enginesDsh}</span>}
                        {version.publishedAt && (
                          <span className="text-muted-foreground">
                            {formatLocalDateTime(version.publishedAt, locale, { dateStyle: 'medium' })}
                          </span>
                        )}
                        {version.totalSize != null && (
                          <span className="text-muted-foreground">{(version.totalSize / 1024).toFixed(1)} KB</span>
                        )}
                        {user && detail.data.canManageLifecycle && detail.data.status === 'ACTIVE'
                          && version.version && version.status === 'PUBLISHED' && (
                          <PluginVersionYankButton namespace={namespace} slug={slug} version={version.version}
                            onSuccess={() => void detail.refetch()} />
                        )}
                      </div>
                      {version.changelog && <p className="text-muted-foreground leading-relaxed">{version.changelog}</p>}
                    </li>
                  )
                })}
              </ul>
            </section>
          )}
          {user && (detail.data.canManageLifecycle || hasRole('SUPER_ADMIN')) && (
            <section className="space-y-3">
              <h2 className="font-heading text-xl font-semibold">{t('plugin.governance.manage')}</h2>
              <PluginGovernanceControl namespace={namespace} slug={slug}
                name={detail.data.displayName ?? detail.data.packageName ?? slug}
                status={detail.data.status} hidden={detail.data.hidden}
                canManage={detail.data.canManageLifecycle ?? false} canGovern={hasRole('SUPER_ADMIN')} />
            </section>
          )}
          {user && detail.data.canManageLifecycle && detail.data.status === 'ACTIVE' && !detail.data.hidden && publishedVersion && (
            <PluginVisibilityDialog key={user.userId + '/' + coordinate} namespace={namespace} slug={slug}
              visibility={detail.data.visibility ?? 'PRIVATE'} disabled={detail.data.hasPendingWork} />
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
        </>
      )}
    </div>
  )
}

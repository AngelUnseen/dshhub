import { useState } from 'react'
import { useParams } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { APP_SHELL_PAGE_CLASS_NAME } from '@/app/page-shell-style'
import { useAuth } from '@/features/auth/use-auth'
import { PluginVisibilityDialog } from '@/features/plugin/plugin-visibility-dialog'
import { PluginScanReport } from '@/features/plugin/plugin-scan-report'
import { PluginHeaderLabels } from '@/features/plugin/plugin-label-chips'
import { PluginLabelPanel } from '@/features/plugin/plugin-label-panel'
import { toPluginLabels, usePluginLabelDetail } from '@/features/plugin/plugin-label-queries'
import { PluginCopyButton } from '@/features/plugin/plugin-page-display'
import { Button } from '@/shared/ui/button'

export function PluginDetailPage() {
  const { namespace, slug } = useParams({ from: '/plugins/$namespace/$slug' })
  const { t, i18n } = useTranslation()
  const { user, hasRole } = useAuth()
  const detail = usePluginLabelDetail(namespace, slug, i18n.resolvedLanguage ?? i18n.language, user?.userId)
  const locale = i18n.resolvedLanguage ?? i18n.language
  const [copies, setCopies] = useState<Record<string, number>>({})
  const coordinate = `${namespace}/${slug}`
  const labels = toPluginLabels(detail.data?.labels)

  function resolveInstallPrompt(currentPrompt: string): string | Promise<string> {
    if (Date.now() - detail.dataUpdatedAt <= 60_000) return currentPrompt

    return detail.refetch({ throwOnError: true, cancelRefetch: false }).then(result => {
      const latestPrompt = result.data?.installPrompt
      if (!result.data?.latestVersion || !latestPrompt) throw new Error('Install prompt is unavailable')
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
            <p className="break-all font-mono text-sm">{detail.data.packageName}</p>
            <p className="text-sm text-muted-foreground">{detail.data.author}</p>
            {detail.data.statusKey && <p className="text-sm">{t(detail.data.statusKey)}</p>}
            {detail.data.noticeKey && <p className="text-sm text-muted-foreground">{t(detail.data.noticeKey)}</p>}
            <p className="whitespace-pre-wrap break-words">{detail.data.summary}</p>
            <PluginHeaderLabels labels={labels} />
          </header>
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
          {detail.data.latestVersion && detail.data.installPrompt && (
            <section className="space-y-3 border-y border-border py-5">
              <h2 className="font-heading text-xl font-semibold">{t('plugin.pages.install')}</h2>
              <p>{t('plugin.pages.currentVersion', { version: detail.data.latestVersion })}</p>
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
          {!!detail.data.versions?.length && (
            <section className="space-y-3">
              <h2 className="font-heading text-xl font-semibold">{t('plugin.pages.history')}</h2>
              <ul className="divide-y divide-border">
                {detail.data.versions.map(version => (
                  <li key={version.version} className="flex flex-wrap gap-x-4 gap-y-1 py-2 text-sm">
                    <span className="font-mono">{version.version}</span>
                    {(version.sourceType === 'npm' || version.sourceType === 'git') && <span>{version.sourceType}</span>}
                    {version.enginesDsh && <span>DSH {version.enginesDsh}</span>}
                    {version.publishTimestamp != null && <span>{new Date(version.publishTimestamp).toLocaleDateString(locale)}</span>}
                    {version.latest && <span>{t('plugin.pages.latest')}</span>}
                    {version.yanked && <span>{t('plugin.pages.yanked')}</span>}
                  </li>
                ))}
              </ul>
            </section>
          )}
          {user && detail.data.canManageLifecycle && detail.data.status === 'ACTIVE' && !detail.data.hidden && detail.data.publishedVersion && (
            <PluginVisibilityDialog key={user.userId + '/' + coordinate} namespace={namespace} slug={slug}
              visibility={detail.data.visibility ?? 'PRIVATE'} disabled={detail.data.hasPendingWork} />
          )}
          {user && detail.data.canManageLifecycle && detail.data.latestVersion && (
            <PluginScanReport namespace={namespace} slug={slug} version={detail.data.latestVersion} />
          )}
          {user && detail.data.canManageLabels && (
            <PluginLabelPanel key={`${user.userId}/${namespace}/${slug}`} namespace={namespace} slug={slug}
              labels={labels} canManage isSuperAdmin={hasRole('SUPER_ADMIN')} />
          )}
        </>
      )}
    </div>
  )
}

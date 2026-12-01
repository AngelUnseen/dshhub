import { useParams } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { APP_SHELL_PAGE_CLASS_NAME } from '@/app/page-shell-style'
import { useAuth } from '@/features/auth/use-auth'
import { PluginHeaderLabels } from '@/features/plugin/plugin-label-chips'
import { PluginLabelPanel } from '@/features/plugin/plugin-label-panel'
import { toPluginLabels, usePluginLabelDetail } from '@/features/plugin/plugin-label-queries'
import { Button } from '@/shared/ui/button'

export function PluginDetailPage() {
  const { namespace, slug } = useParams({ from: '/plugins/$namespace/$slug' })
  const { t, i18n } = useTranslation()
  const { user, hasRole } = useAuth()
  const detail = usePluginLabelDetail(namespace, slug, i18n.resolvedLanguage ?? i18n.language, user?.userId)
  const labels = toPluginLabels(detail.data?.labels)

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
            <h1 className="break-words font-heading text-3xl font-semibold">{detail.data.packageName ?? slug}</h1>
            <PluginHeaderLabels labels={labels} />
          </header>
          {user && detail.data.canManageLabels && (
            <PluginLabelPanel key={`${user.userId}/${namespace}/${slug}`} namespace={namespace} slug={slug}
              labels={labels} canManage isSuperAdmin={hasRole('SUPER_ADMIN')} />
          )}
        </>
      )}
    </div>
  )
}

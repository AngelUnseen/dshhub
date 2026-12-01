import { Link, useParams } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { NamespaceManagementBack, NamespaceManagementNav } from '@/features/namespace/namespace-management-nav'
import { PluginSubmitButton } from '@/features/plugin/plugin-submit-button'
import { useMyNamespaces } from '@/shared/hooks/use-namespace-queries'

export function NamespacePluginsPage() {
  const { slug } = useParams({ from: '/dashboard/namespaces/$slug/plugins' })
  const { t } = useTranslation()
  const namespaces = useMyNamespaces()
  const namespace = namespaces.data?.find(item => item.slug === slug)

  return (
    <div className="space-y-5">
      <NamespaceManagementBack />
      {namespaces.isPending ? <p role="status">{t('common.loading')}</p> : namespaces.isError ? (
        <p role="alert">{t('plugin.labels.marketFailed')}</p>
      ) : namespace ? (
        <>
          <h1 className="font-heading text-3xl font-semibold">{namespace.displayName ?? slug}</h1>
          <NamespaceManagementNav slug={slug} active="plugins" />
          <PluginSubmitButton namespace={slug} />
          <Link className="text-primary underline" to="/dashboard/plugins">{t('plugin.pages.mine')}</Link>
        </>
      ) : <p role="alert">{t('plugin.pages.spaceUnavailable')}</p>}
    </div>
  )
}

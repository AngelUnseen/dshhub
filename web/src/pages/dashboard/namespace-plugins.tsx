import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link, useParams } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { ApiError, fetchJson, WEB_API_PREFIX } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { useAuth } from '@/features/auth/use-auth'
import { NamespaceManagementBack, NamespaceManagementNav } from '@/features/namespace/namespace-management-nav'
import { pluginLabelQueryKeys } from '@/features/plugin/plugin-label-queries'
import { PluginGovernanceControl } from '@/features/plugin/plugin-governance-control'
import { PluginVisibilityControl } from '@/features/plugin/plugin-visibility-control'
import { PluginSubmitButton } from '@/features/plugin/plugin-submit-button'
import { useVisibleLabels } from '@/shared/hooks/use-label-queries'
import { useMyNamespaces } from '@/shared/hooks/use-namespace-queries'
import { Button } from '@/shared/ui/button'
import { Input } from '@/shared/ui/input'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'

type Plugin = components['schemas']['NamespacePluginRow']
const statuses = ['DRAFT', 'PENDING', 'LISTED', 'HIDDEN', 'BLOCKED', 'REMOVED']
const listPrefix = 'plugin.visibility.namespaceList'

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
          <PluginList key={slug} namespace={slug} namespaceAdmin={
            namespace.currentUserRole === 'OWNER' || namespace.currentUserRole === 'ADMIN'
          } />
        </>
      ) : <p role="alert">{t('plugin.pages.spaceUnavailable')}</p>}
    </div>
  )
}

function PluginList({ namespace, namespaceAdmin }: { namespace: string; namespaceAdmin: boolean }) {
  const { t } = useTranslation()
  const { user } = useAuth()
  const superAdmin = user?.platformRoles?.includes('SUPER_ADMIN') ?? false
  const canManage = namespaceAdmin || superAdmin || (user?.platformRoles?.includes('SKILL_ADMIN') ?? false)
  const [keyword, setKeyword] = useState('')
  const [status, setStatus] = useState('')
  const [label, setLabel] = useState('')
  const [driftOnly, setDriftOnly] = useState(false)
  const labels = useVisibleLabels()
  const plugins = useQuery({
    queryKey: [...pluginLabelQueryKeys.namespace(namespace), user?.userId, label],
    queryFn: ({ signal }) => {
      const query = label ? '?' + new URLSearchParams({ label }) : ''
      return fetchJson<Plugin[]>(`${WEB_API_PREFIX}/me/namespaces/${encodeURIComponent(namespace)}/plugins${query}`, { signal })
    },
  })
  const q = keyword.trim().toLocaleLowerCase()
  const filtered = !!(q || status || label || driftOnly)
  const rows = plugins.data?.filter(row => (!status || row.status === status) && (!driftOnly || row.driftHit)
    && (!q || [row.title, row.packageName, row.slug].some(value => value?.toLocaleLowerCase().includes(q))))
  const indexLabel = t('plugin.visibility.indexStatus.label')

  function clearFilters() {
    setKeyword('')
    setStatus('')
    setLabel('')
    setDriftOnly(false)
  }

  return (
    <section className="space-y-4">
      <div className="flex flex-wrap items-center gap-2">
        <Input className="w-full sm:w-64" value={keyword} onChange={event => setKeyword(event.target.value)}
          placeholder={t(listPrefix + '.keyword')} aria-label={t(listPrefix + '.keyword')} />
        <Select value={status || 'all'} onValueChange={value => setStatus(value === 'all' ? '' : value)}>
          <SelectTrigger className="w-auto min-w-32" aria-label={t(listPrefix + '.allStatuses')}><SelectValue /></SelectTrigger>
          <SelectContent>
            <SelectItem value="all">{t(listPrefix + '.allStatuses')}</SelectItem>
            {statuses.map(value => <SelectItem key={value} value={value}>{t(listPrefix + '.status.' + value)}</SelectItem>)}
          </SelectContent>
        </Select>
        <Select value={label || '__all__'} onValueChange={value => setLabel(value === '__all__' ? '' : value)}>
          <SelectTrigger className="w-auto min-w-32" aria-label={t(listPrefix + '.allLabels')}><SelectValue /></SelectTrigger>
          <SelectContent>
            <SelectItem value="__all__">{t(listPrefix + '.allLabels')}</SelectItem>
            {labels.data?.map(item => <SelectItem key={item.slug} value={item.slug}>{item.displayName}</SelectItem>)}
          </SelectContent>
        </Select>
        <label className="flex items-center gap-2 text-sm">
          <input type="checkbox" checked={driftOnly} onChange={event => setDriftOnly(event.target.checked)} />
          {t(listPrefix + '.driftOnly')}
        </label>
        {filtered && <Button variant="outline" onClick={clearFilters}>{t(listPrefix + '.clearFilters')}</Button>}
      </div>
      {plugins.isPending ? <p role="status">{t('common.loading')}</p> : plugins.isError ? (
        <p role="alert">{t(plugins.error instanceof ApiError && plugins.error.status === 403
          ? 'plugin.pages.spaceUnavailable' : 'plugin.labels.marketFailed')}</p>
      ) : !rows?.length ? <p role="status">{t(listPrefix + (filtered ? '.noMatches' : '.empty'))}</p> : (
        <div className="overflow-x-auto">
          <table className="w-full text-left text-sm">
            <thead className="border-b text-muted-foreground">
              <tr>
                <th scope="col" className="p-2">{t('plugin.pages.list')}</th>
                <th scope="col" className="p-2">{t('plugin.submit.confirm.visibility')}</th>
                <th scope="col" className="p-2">{indexLabel}</th>
                <th scope="col" className="p-2">{t('plugin.governance.manage')}</th>
              </tr>
            </thead>
            <tbody>
              {rows.map(row => row.slug && <tr key={row.slug} className="border-b">
                <th scope="row" className="p-2 font-medium">
                  {row.status === 'LISTED' ? (
                    <Link className="text-primary underline" to="/plugins/$namespace/$slug" params={{ namespace, slug: row.slug }}>
                      {row.title || row.packageName || row.slug}
                    </Link>
                  ) : row.title || row.packageName || row.slug}
                </th>
                <td className="p-2">
                  {row.status === 'LISTED' && row.statusKey ? t(row.statusKey) : t(listPrefix + '.status.' + row.status)}
                  {row.status === 'LISTED' && row.noticeKey && <p className="text-muted-foreground">{t(row.noticeKey)}</p>}
                </td>
                <td className="p-2">{t('plugin.visibility.indexStatus.' + row.indexStatus)}</td>
                <td className="p-2">
                  {row.canManageVisibility && row.visibility && <PluginVisibilityControl
                    namespace={namespace} slug={row.slug} visibility={row.visibility} name={row.title || row.slug} />}
                  <PluginGovernanceControl namespace={namespace} slug={row.slug} name={row.title || row.slug}
                    status={row.status} canManage={canManage} canManageVersions={canManage} superAdmin={superAdmin} />
                </td>
              </tr>)}
            </tbody>
          </table>
        </div>
      )}
    </section>
  )
}

import { useInfiniteQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { fetchJson } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { useAuth } from '@/features/auth/use-auth'
import { PluginSubmitButton } from '@/features/plugin/plugin-submit-button'
import { Button } from '@/shared/ui/button'

export function MyPluginsPage() {
  const { t } = useTranslation()
  const { user } = useAuth()
  const plugins = useInfiniteQuery({
    queryKey: ['plugins', 'owned', user?.userId],
    initialPageParam: 0,
    queryFn: ({ pageParam, signal }) => fetchJson<components['schemas']['PluginDashboardPage']>(
      `/api/v1/dashboard/plugins?page=${pageParam}&size=24`, { signal },
    ),
    getNextPageParam: (last, pages) => pages.length * 24 < (last.total ?? 0) ? pages.length : undefined,
  })
  const items = plugins.data?.pages.flatMap(page => page.items ?? []) ?? []

  return (
    <section className="space-y-5">
      <header className="flex flex-wrap items-start justify-between gap-3">
        <h1 className="font-heading text-3xl font-semibold">{t('plugin.pages.mine')}</h1>
        <PluginSubmitButton />
      </header>
      {plugins.isPending && <p role="status">{t('common.loading')}</p>}
      {plugins.isError && <div role="alert">
        {t('plugin.labels.marketFailed')}{' '}
        <Button size="sm" variant="outline" onClick={() => void (plugins.isFetchNextPageError ? plugins.fetchNextPage() : plugins.refetch())}>{t('plugin.labels.retry')}</Button>
      </div>}
      {plugins.isSuccess && !items.length && <p>{t('plugin.pages.empty')}</p>}
      <ul className="divide-y divide-border">
        {items.map(item => item.namespace && item.slug && (
          <li key={`${item.namespace}/${item.slug}`} className="flex flex-wrap items-center justify-between gap-2 py-3">
            <Link className="break-all font-medium hover:underline" to="/plugins/$namespace/$slug" params={{ namespace: item.namespace, slug: item.slug }}>
              {item.packageName ?? item.slug}
            </Link>
            <span className="text-sm text-muted-foreground">{item.namespace} · {item.latestVersion ?? '—'} · {t('plugin.pages.copies', { count: item.promptCopyCount ?? 0 })}</span>
          </li>
        ))}
      </ul>
      {plugins.hasNextPage && !plugins.isFetchNextPageError && (
        <Button variant="outline" disabled={plugins.isFetchingNextPage} onClick={() => void plugins.fetchNextPage()}>{t('plugin.pages.more')}</Button>
      )}
    </section>
  )
}

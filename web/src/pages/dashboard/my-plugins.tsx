import { useInfiniteQuery, useMutation } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { fetchJson } from '@/api/client'
import { useAuth } from '@/features/auth/use-auth'
import { resolvePluginError } from '@/features/plugin/plugin-error-codes'
import { PluginScanGovernanceList } from '@/features/plugin/plugin-scan-governance'
import { PluginGovernanceControl } from '@/features/plugin/plugin-governance-control'
import { isPluginVisibility, PluginVisibilityControl } from '@/features/plugin/plugin-visibility-control'
import { PluginSubmitButton } from '@/features/plugin/plugin-submit-button'
import {
  describePublishRetryError,
  retryPluginPublish,
  type PluginDashboardItemWithPublish,
} from '@/features/plugin/plugin-publish'
import { Button } from '@/shared/ui/button'
import { useMyNamespaces } from '@/shared/hooks/use-namespace-queries'
import { useState } from 'react'

export function MyPluginsPage() {
  const { t } = useTranslation()
  const { user } = useAuth()
  const namespaces = useMyNamespaces()
  const superAdmin = user?.platformRoles?.includes('SUPER_ADMIN') ?? false
  const platformAdmin = superAdmin || (user?.platformRoles?.includes('SKILL_ADMIN') ?? false)
  const adminSpaces = new Set(namespaces.data?.filter(space =>
    space.currentUserRole === 'OWNER' || space.currentUserRole === 'ADMIN').map(space => space.slug))
  const plugins = useInfiniteQuery({
    queryKey: ['plugins', 'owned', user?.userId],
    initialPageParam: 0,
    queryFn: ({ pageParam, signal }) => fetchJson<{ items?: PluginDashboardItemWithPublish[]; total?: number }>(
      `/api/v1/dashboard/plugins?page=${pageParam}&size=24`, { signal },
    ),
    getNextPageParam: (last, pages) => pages.length * 24 < (last.total ?? 0) ? pages.length : undefined,
  })
  const items = plugins.data?.pages.flatMap(page => page.items ?? []) ?? []

  // 手动重试发布（design §5.2）：成功后重拉「我的插件」；失败按错误码取文案，不解析 message。
  const retryPublish = useMutation({
    mutationFn: (item: PluginDashboardItemWithPublish) =>
      retryPluginPublish(item.namespace ?? '', item.slug ?? '', item.awaitingPublishVersion ?? ''),
    onSuccess: () => { void plugins.refetch() },
  })
  // 每行独立的失败文案：mutation 只有一个，但失败原因因插件而异。
  const [retryError, setRetryError] = useState<{ key: string; message: string } | null>(null)

  const startRetry = (item: PluginDashboardItemWithPublish) => {
    setRetryError(null)
    retryPublish.mutate(item, {
      onError: (error) => {
        const descriptor = describePublishRetryError(error)
        setRetryError({ key: `${item.namespace}/${item.slug}`, message: t(descriptor.i18nKey) })
      },
    })
  }

  return (
    <section className="space-y-5">
      <header className="flex flex-wrap items-start justify-between gap-3">
        <h1 className="font-heading text-3xl font-semibold">{t('plugin.pages.mine')}</h1>
        <PluginSubmitButton />
      </header>
      <PluginScanGovernanceList platformAdmin={platformAdmin} />
      {plugins.isPending && <p role="status">{t('common.loading')}</p>}
      {plugins.isError && <div role="alert">
        {t('plugin.labels.marketFailed')}{' '}
        <Button size="sm" variant="outline" onClick={() => void (plugins.isFetchNextPageError ? plugins.fetchNextPage() : plugins.refetch())}>{t('plugin.labels.retry')}</Button>
      </div>}
      {plugins.isSuccess && !items.length && <p>{t('plugin.pages.empty')}</p>}
      <ul className="divide-y divide-border">
        {items.map(item => item.namespace && item.slug && (
          <li key={`${item.namespace}/${item.slug}`} className="flex flex-wrap items-center justify-between gap-2 py-3">
            {item.status === 'LISTED' ? (
              <Link className="break-all font-medium hover:underline" to="/plugins/$namespace/$slug" params={{ namespace: item.namespace, slug: item.slug }}>
                {item.packageName ?? item.slug}
              </Link>
            ) : <span className="break-all font-medium">{item.packageName ?? item.slug}</span>}
            <span className="text-sm text-muted-foreground">{item.namespace} · {item.latestVersion ?? '—'} · {t('plugin.pages.copies', { count: item.promptCopyCount ?? 0 })}</span>
            {item.status === 'LISTED' && item.statusKey && <span className="text-sm">{t(item.statusKey)}</span>}
            {item.status === 'LISTED' && item.noticeKey && <p className="w-full text-sm text-muted-foreground">{t(item.noticeKey)}</p>}
            {item.status === 'LISTED' && isPluginVisibility(item.visibility) && <PluginVisibilityControl
              namespace={item.namespace} slug={item.slug} visibility={item.visibility} name={item.packageName ?? item.slug} />}
            {item.status && <PluginGovernanceControl namespace={item.namespace} slug={item.slug}
              name={item.packageName ?? item.slug} status={item.status} canManage={platformAdmin || adminSpaces.has(item.namespace)}
              canManageVersions superAdmin={superAdmin} />}
            {item.awaitingPublishVersion && (
              <div className="w-full rounded-md border border-border bg-muted/40 px-3 py-2 text-sm">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  {/* 作者可见的等待面（design §4.6 附表）：阶段 + 版本；非成员永远看不到这里。 */}
                  <span className="text-muted-foreground">
                    {t('plugin.review.awaitingPublish')} · {item.awaitingPublishVersion}
                  </span>
                  <Button
                    size="sm"
                    variant="outline"
                    disabled={retryPublish.isPending}
                    onClick={() => startRetry(item)}
                  >
                    {t('plugin.review.publishRetry')}
                  </Button>
                </div>
                {/* 脱敏原因：publishError 是稳定错误码，文案一律经 plugin-error-codes 的映射表。 */}
                {item.publishError && (
                  <p className="mt-1 text-muted-foreground">
                    {t('plugin.review.awaitingPublishReason', {
                      reason: t(resolvePluginError(item.publishError).i18nKey),
                    })}
                  </p>
                )}
                {retryError?.key === `${item.namespace}/${item.slug}` && (
                  <p role="alert" className="mt-1 text-destructive">{retryError.message}</p>
                )}
              </div>
            )}
          </li>
        ))}
      </ul>
      {plugins.hasNextPage && !plugins.isFetchNextPageError && (
        <Button variant="outline" disabled={plugins.isFetchingNextPage} onClick={() => void plugins.fetchNextPage()}>{t('plugin.pages.more')}</Button>
      )}
    </section>
  )
}

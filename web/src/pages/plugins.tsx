import { Link, useNavigate, useSearch } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { APP_SHELL_PAGE_CLASS_NAME } from '@/app/page-shell-style'
import { PluginLabelChips } from '@/features/plugin/plugin-label-chips'
import { usePluginLabelMarket } from '@/features/plugin/plugin-label-queries'
import { Pagination } from '@/shared/components/pagination'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'

const PAGE_SIZE = 24

export function PluginsPage() {
  const { t, i18n } = useTranslation()
  const navigate = useNavigate({ from: '/plugins' })
  const { label, page } = useSearch({ from: '/plugins' })
  const market = usePluginLabelMarket(label, page, PAGE_SIZE, i18n.resolvedLanguage ?? i18n.language)
  const items = market.data?.items ?? []
  const totalPages = Math.ceil((market.data?.total ?? 0) / PAGE_SIZE)

  return (
    <div className={APP_SHELL_PAGE_CLASS_NAME}>
      <h1 className="font-heading text-3xl font-semibold">{t('plugin.labels.marketTitle')}</h1>
      <PluginLabelChips selected={label} onSelect={next => void navigate({ search: { label: next, page: 0 } })} />
      {market.isPending ? (
        <p role="status">{t('common.loading')}</p>
      ) : market.isError ? (
        <div role="alert" className="flex flex-wrap items-center gap-2">
          {t('plugin.labels.marketFailed')}
          <Button size="sm" variant="outline" onClick={() => void market.refetch()}>{t('plugin.labels.retry')}</Button>
        </div>
      ) : (
        <>
          {items.length === 0 && <p role="status">{t('search.noResults')}</p>}
          <ul className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
            {items.map(item => item.namespace && item.slug && (
              <li key={`${item.namespace}/${item.slug}`}>
                <Card className="h-full p-4">
                  <Link className="break-all font-medium hover:underline" to="/plugins/$namespace/$slug" params={{ namespace: item.namespace, slug: item.slug }}>
                    {item.packageName ?? item.slug}
                  </Link>
                </Card>
              </li>
            ))}
          </ul>
          {(totalPages > 1 || page > 0) && (
            <Pagination mobileCompact page={page} totalPages={Math.max(totalPages, page + 1)}
              onPageChange={next => void navigate({ search: { label, page: next } })} />
          )}
        </>
      )}
    </div>
  )
}

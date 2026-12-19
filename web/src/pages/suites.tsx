import { useState } from 'react'
import { useNavigate } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { ResourceCard } from '@/features/suite/resource-card'
import { useResourceSearch } from '@/shared/hooks/use-suite-queries'
import { useVisibleLabels } from '@/shared/hooks/use-label-queries'
import { EmptyState } from '@/shared/components/empty-state'
import { Pagination } from '@/shared/components/pagination'
import { SkeletonList } from '@/shared/components/skeleton-loader'
import { Input } from '@/shared/ui/input'
import { Button } from '@/shared/ui/button'
import { APP_SHELL_PAGE_CLASS_NAME } from '@/app/page-shell-style'

const PAGE_SIZE = 12

export function SuitesPage() {
  const navigate = useNavigate()
  const { t } = useTranslation()
  const [query, setQuery] = useState('')
  const [queryInput, setQueryInput] = useState('')
  const [selectedLabel, setSelectedLabel] = useState('')
  const [page, setPage] = useState(0)
  const { data: labels, isLoading: isLoadingLabels } = useVisibleLabels()
  const { data, isLoading } = useResourceSearch({
    q: query.trim() || undefined,
    resourceType: 'SUITE',
    labels: selectedLabel ? [selectedLabel] : undefined,
    sort: 'newest',
    page,
    size: PAGE_SIZE,
  })

  return (
    <div className={APP_SHELL_PAGE_CLASS_NAME}>
      <h1 className="sr-only">{t('suite.listTitle')}</h1>
      {/* 目录已在技能市场页的「套件」Tab 下，标题由 Tab 承担，这里只保留说明与创建入口。 */}
      <div className="flex flex-col justify-between gap-4 sm:flex-row sm:items-center">
        <p className="text-muted-foreground">{t('suite.listDescription')}</p>
        <Button data-analytics-id="suite.create.open" onClick={() => navigate({ to: '/dashboard/suites/new' })}>{t('suite.create')}</Button>
      </div>

      <form data-analytics-id="suite.query.submit" className="flex max-w-xl gap-2" onSubmit={event => { event.preventDefault(); setQuery(queryInput.trim()); setPage(0) }}>
      <Input
        value={queryInput}
        placeholder={t('suite.searchPlaceholder')}
        onChange={(event) => setQueryInput(event.target.value)}
      />
      <Button type="submit" variant="outline">{t('nav.search')}</Button>
      </form>

      <section className="space-y-2" aria-labelledby="suite-label-filter-title">
        <div id="suite-label-filter-title" className="text-sm font-medium text-foreground">
          {t('suite.labelFilterTitle')}
        </div>
        <div className="flex flex-wrap gap-2">
          <Button data-analytics-id="suite.label.clear"
            type="button"
            size="sm"
            variant={selectedLabel === '' ? 'default' : 'outline'}
            onClick={() => {
              setSelectedLabel('')
              setPage(0)
            }}
          >
            {t('suite.allLabels')}
          </Button>
          {isLoadingLabels ? (
            <span className="px-2 py-1 text-sm text-muted-foreground">{t('suite.loadingLabels')}</span>
          ) : labels?.map(label => (
            <Button data-analytics-id="suite.label.filter"
              key={label.slug}
              type="button"
              size="sm"
              variant={selectedLabel === label.slug ? 'default' : 'outline'}
              onClick={() => {
                setSelectedLabel(current => current === label.slug ? '' : label.slug)
                setPage(0)
              }}
            >
              {label.displayName}
            </Button>
          ))}
        </div>
      </section>

      {isLoading ? (
        <SkeletonList count={PAGE_SIZE} />
      ) : data?.items.length ? (
        <>
          <div className="grid grid-cols-1 gap-5 md:grid-cols-2 lg:grid-cols-3">
            {data.items.map((suite) => (
              <ResourceCard analyticsId="suite.card.open"
                key={suite.id}
                resource={suite}
                onClick={() => navigate({
                  to: `/suite/${suite.namespace}/${encodeURIComponent(suite.slug)}`,
                })}
              />
            ))}
          </div>
          <Pagination analyticsId="suite.list.paginate"
            page={page}
            totalPages={Math.max(1, Math.ceil(data.total / data.size))}
            onPageChange={setPage}
          />
        </>
      ) : (
        <EmptyState title={t('suite.emptyTitle')} description={t('suite.emptyDescription')} />
      )}
    </div>
  )
}

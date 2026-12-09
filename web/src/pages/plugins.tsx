import { Link, useNavigate, useSearch } from '@tanstack/react-router'
import { useCallback, useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Check, Loader2 } from 'lucide-react'
import { useAuth } from '@/features/auth/use-auth'
import { usePluginIndexUrl } from '@/features/plugin/plugin-index-queries'
import { usePluginLabelMarket } from '@/features/plugin/plugin-label-queries'
import { PluginMarketCard } from '@/features/plugin/plugin-market-card'
import { PluginMarketControls } from '@/features/plugin/plugin-market-controls'
import { PluginCopyButton } from '@/features/plugin/plugin-page-display'
import { PluginSubmitButton } from '@/features/plugin/plugin-submit-button'
import { EmptyState } from '@/shared/components/empty-state'
import { SkeletonList } from '@/shared/components/skeleton-loader'
import { useDebounce } from '@/shared/hooks/use-debounce'
import { Button, buttonVariants } from '@/shared/ui/button'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'

const PAGE_SIZE = 24

/**
 * 插件市场（`/plugins`）：按 PRD §4 与原型 S03 上下平铺两段——① 索引源 ② 插件列表。
 *
 * <p>页面不渲染可见的页标题与"插件列表"小节标题（与技能市场 `SearchPage` 一致）：
 * 身份由导航选中态承担，列表区的可访问标题放在筛选面板内。索引源区块与列表区直接相邻，
 * 不套模块卡片框，也不出现"模块一 / 模块二"字样。
 */
export function PluginsPage() {
  const { t, i18n } = useTranslation()
  const { isAuthenticated } = useAuth()
  const navigate = useNavigate({ from: '/plugins' })
  const { label } = useSearch({ from: '/plugins' })
  const [keywords, setKeywords] = useState('')
  const [sort, setSort] = useState('newest')
  const q = useDebounce(keywords.trim())
  const locale = i18n.resolvedLanguage ?? i18n.language
  const sentinel = useRef<HTMLDivElement>(null)
  // 索引地址按当前源站拼（前端同源反代 /dsh/ 之后才是后端），并真请求一次确认可用；
  // 探不通就明说，不给用户一个复制走也用不了的链接。
  const indexSource = usePluginIndexUrl()

  const market = usePluginLabelMarket({ label, q, sort, size: PAGE_SIZE, locale })
  const items = market.data?.pages.flatMap(page => page.items ?? []) ?? []
  const resultCount = market.data?.pages[0]?.total ?? 0
  const hasFilters = Boolean(q || label)
  const isUpdating = market.isFetching && !market.isPending && !market.isFetchingNextPage
  const hasMore = Boolean(market.hasNextPage)

  const fetchNextPage = market.fetchNextPage
  const loadMore = useCallback(() => {
    if (!hasMore || market.isFetchingNextPage) return
    void fetchNextPage()
  }, [hasMore, fetchNextPage, market.isFetchingNextPage])

  useEffect(() => {
    if (!hasMore || market.isFetchingNextPage || !sentinel.current || typeof IntersectionObserver === 'undefined') return
    const observer = new IntersectionObserver(entries => {
      if (entries.some(entry => entry.isIntersecting)) loadMore()
    }, { rootMargin: '320px' })
    observer.observe(sentinel.current)
    return () => observer.disconnect()
  }, [hasMore, loadMore, market.isFetchingNextPage, items.length])

  function clearFilters() {
    setKeywords('')
    setSort('newest')
    void navigate({ search: { label: undefined, page: 0 } })
  }

  return (
    <div className="space-y-4 sm:space-y-6">
      {isAuthenticated && (
        <div className="flex flex-wrap justify-end gap-2">
          <Link className={buttonVariants({ variant: 'outline' })} to="/dashboard/plugins">{t('plugin.pages.mine')}</Link>
          <PluginSubmitButton />
        </div>
      )}

      {/* ① 索引源：地址可复制 + 三步说明；地址拿不到就只显示错误与重试，不给不可用的链接 */}
      <section aria-label={t('plugin.pages.index')} className="rounded-lg border border-border bg-card p-4 sm:p-6">
        {indexSource.isPending ? (
          <p role="status" className="text-sm text-muted-foreground">{t('common.loading')}</p>
        ) : indexSource.isError || !indexSource.data ? (
          <div role="alert" className="flex flex-wrap items-center gap-3">
            <span className="text-sm">{t('plugin.pages.indexUnavailable')}</span>
            <Button variant="outline" size="sm" onClick={() => void indexSource.refetch()}>
              {t('plugin.labels.retry')}
            </Button>
          </div>
        ) : (
          <>
            <div className="flex flex-wrap items-center gap-2">
              <code className="min-w-0 flex-1 overflow-x-auto rounded-md border border-border bg-background px-3 py-2 font-mono text-sm">{indexSource.data}</code>
              <PluginCopyButton value={indexSource.data} />
            </div>
            <ol className="mt-4 grid gap-2.5 sm:grid-cols-3">
              {[1, 2, 3].map(step => (
                <li key={step} className="rounded-md border border-border/60 bg-background/60 px-3 py-2.5">
                  <p className="font-mono text-[11px] tracking-wide text-muted-foreground">STEP {step}</p>
                  <p className="mt-0.5 text-[13px] leading-5">{t(`plugin.pages.indexStep${step}`)}</p>
                </li>
              ))}
            </ol>
          </>
        )}
      </section>

      {/* ② 插件列表：筛选面板 → 结果行 → 卡片网格 → 加载更多 */}
      <PluginMarketControls
        query={keywords}
        onQueryChange={setKeywords}
        onSearch={value => setKeywords(value)}
        selectedLabel={label}
        onLabelChange={next => void navigate({ search: { label: next, page: 0 } })}
        isUpdating={isUpdating}
      />

      <div className="flex min-w-0 flex-wrap items-center justify-between gap-3">
        <div className="flex min-w-0 flex-wrap items-center gap-3">
          <span className="text-base font-semibold" aria-live="polite">{t('plugin.pages.results', { count: resultCount })}</span>
        </div>
        <div className="flex items-center gap-3">
          <span className="text-xs text-muted-foreground">{t('plugin.pages.sort')}</span>
          <Select value={sort} onValueChange={setSort}>
            <SelectTrigger className="h-8 w-32 text-sm" aria-label={t('plugin.pages.sort')}><SelectValue /></SelectTrigger>
            <SelectContent density="compact" align="end" sideOffset={6} className="w-[var(--radix-select-trigger-width)] min-w-0">
              <SelectItem value="newest" data-analytics-id="plugin.sort.newest">{t('plugin.pages.latest')}</SelectItem>
              <SelectItem value="name" data-analytics-id="plugin.sort.name">{t('plugin.pages.name')}</SelectItem>
              <SelectItem value="copyCount" data-analytics-id="plugin.sort.popular">{t('plugin.pages.popular')}</SelectItem>
            </SelectContent>
          </Select>
        </div>
      </div>

      {market.isPending ? (
        <div role="status" aria-label={t('common.loading')}><SkeletonList count={6} /></div>
      ) : market.isError && !items.length ? (
        <div className="text-center" role="alert">
          <EmptyState title={t('plugin.labels.marketFailed')} />
          <Button variant="outline" onClick={() => void market.refetch()}>{t('plugin.labels.retry')}</Button>
        </div>
      ) : items.length ? (
        <>
          <ul className="grid grid-cols-1 gap-5 md:grid-cols-2 lg:grid-cols-3">
            {items.map(item => {
              if (!item.namespace || !item.slug) return null
              const key = `${item.namespace}/${item.slug}`
              return (
                <li key={key} className="min-w-0">
                  <PluginMarketCard
                    item={item}
                    onOpen={() => void navigate({ to: '/plugins/$namespace/$slug', params: { namespace: item.namespace!, slug: item.slug! } })}
                  />
                </li>
              )
            })}
          </ul>
          <div ref={sentinel} className="flex min-h-16 flex-wrap items-center justify-center gap-3 py-4 text-sm text-muted-foreground">
            {market.isFetchingNextPage ? (
              <span role="status" className="inline-flex items-center gap-2">
                <Loader2 aria-hidden="true" className="h-4 w-4 animate-spin motion-reduce:animate-none" />
                {t('plugin.pages.loadingMore')}
              </span>
            ) : market.isFetchNextPageError ? (
              <div role="alert" className="flex flex-wrap items-center justify-center gap-3">
                <span>{t('plugin.pages.appendFailed')}</span>
                <Button variant="outline" size="sm" onClick={() => void market.fetchNextPage()}>{t('plugin.labels.retry')}</Button>
              </div>
            ) : hasMore ? (
              <Button variant="ghost" size="sm" data-analytics-id="plugin.results.more" onClick={loadMore}>{t('plugin.pages.more')}</Button>
            ) : (
              <span role="status" className="inline-flex items-center gap-2">
                <Check aria-hidden="true" className="h-4 w-4" />
                {t('plugin.pages.allLoaded', { count: items.length })}
              </span>
            )}
          </div>
        </>
      ) : (
        <EmptyState
          title={hasFilters ? t('search.noResults') : t('plugin.pages.emptyTitle')}
          description={hasFilters ? undefined : t('plugin.pages.emptyDescription')}
          action={hasFilters
            ? <Button onClick={clearFilters}>{t('plugin.pages.clear')}</Button>
            : isAuthenticated
              ? <Link className={buttonVariants()} to="/dashboard/plugins/submit">{t('plugin.pages.empty')}</Link>
              : undefined}
        />
      )}
    </div>
  )
}

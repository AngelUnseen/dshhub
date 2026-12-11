import { Link, useNavigate, useSearch } from '@tanstack/react-router'
import { useCallback, useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Check, Loader2 } from 'lucide-react'
import { useAuth } from '@/features/auth/use-auth'
import { PluginIndexConfigDialog } from '@/features/plugin/plugin-index-config-dialog'
import { usePluginLabelMarket } from '@/features/plugin/plugin-label-queries'
import { PluginMarketCard } from '@/features/plugin/plugin-market-card'
import { PluginMarketControls } from '@/features/plugin/plugin-market-controls'
import { PluginSubmitButton } from '@/features/plugin/plugin-submit-button'
import { isPluginMarketSort, type PluginMarketSearch, type PluginMarketSort } from '@/features/plugin/plugin-market-search'
import { EmptyState } from '@/shared/components/empty-state'
import { SkeletonList } from '@/shared/components/skeleton-loader'
import { toRouterPath } from '@/shared/lib/base-path'
import { Button, buttonVariants } from '@/shared/ui/button'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'

const PAGE_SIZE = 24

/**
 * 插件市场（`/plugins`）：顶部操作行 + 筛选面板 + 插件列表。
 *
 * <p>索引源不再占据首屏：配置入口是操作行最左侧的「为 DSH 配置插件索引」按钮，
 * 地址、三步说明与 Agent 提示词都在弹窗里，市场页首屏只留筛选与结果。
 *
 * <p>页面不渲染可见的页标题与"插件列表"小节标题（与技能市场 `SearchPage` 一致）：
 * 身份由导航选中态承担，列表区的可访问标题放在筛选面板内。
 *
 * <p>路由参数与技能市场对齐：`q` / `sort` / `page` 一律由地址承载，页面唯一的结果来源是
 * `useSearch({ from: '/plugins' })`。关键词回车才生效（与技能市场一致），排序与标签即时生效。
 */
export function PluginsPage() {
  const { t, i18n } = useTranslation()
  const { isAuthenticated } = useAuth()
  const navigate = useNavigate({ from: '/plugins' })
  const search = useSearch({ from: '/plugins' })
  const label = search.label
  const q = search.q ?? ''
  const sort: PluginMarketSort = isPluginMarketSort(search.sort) ? search.sort : 'newest'
  // 输入框只是"草稿"：回车 / 点搜索才写进地址；地址变了（前进后退、外链）再回灌。
  const [keywords, setKeywords] = useState(q)
  useEffect(() => { setKeywords(q) }, [q])
  const locale = i18n.resolvedLanguage ?? i18n.language
  const sentinel = useRef<HTMLDivElement>(null)

  const market = usePluginLabelMarket({ label, q, sort, size: PAGE_SIZE, locale })
  const items = market.data?.pages.flatMap(page => page.items ?? []) ?? []
  const resultCount = market.data?.pages[0]?.total ?? 0
  const hasFilters = Boolean(q || label)
  const isUpdating = market.isFetching && !market.isPending && !market.isFetchingNextPage
  const hasMore = Boolean(market.hasNextPage)

  // 与技能市场对齐：落地即把路由参数写全（`/plugins?q=&sort=newest&page=0`），
  // 直链或刷新进来的裸 `/plugins` 也补成同一形态，复制地址时两处不会不一致。
  const searchNormalized = useRef(false)
  useEffect(() => {
    if (searchNormalized.current) return
    searchNormalized.current = true
    if (typeof window === 'undefined') return
    const current = new URLSearchParams(window.location.search)
    if (current.has('q') && current.has('sort') && current.has('page')) return
    void navigate({ search: { q, label, sort, page: 0 }, replace: true })
  }, [label, navigate, q, sort])

  const applySearch = useCallback((next: Partial<PluginMarketSearch>, replace = false) => {
    void navigate({
      search: { q, label, sort, page: 0, ...next },
      ...(replace ? { replace: true } : {}),
    })
  }, [label, navigate, q, sort])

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
    applySearch({ q: '', label: undefined, sort: 'newest' })
  }

  return (
    <div className="space-y-4 sm:space-y-6">
      {/*
        ① 操作行：最左侧是「为 DSH 配置插件索引」（索引内容在弹窗里，匿名也可见——
        索引地址本身就是公开信息）；右侧「我的插件」「提交插件」只由登录态控制。
      */}
      <div className="flex flex-wrap items-center justify-between gap-2">
        <PluginIndexConfigDialog />
        {isAuthenticated && (
          <div className="flex flex-wrap justify-end gap-2">
            <Link className={buttonVariants({ variant: 'outline' })} to="/dashboard/plugins">{t('plugin.pages.mine')}</Link>
            <PluginSubmitButton />
          </div>
        )}
      </div>


      {/* ② 插件列表：筛选面板 → 结果行 → 卡片网格 → 加载更多 */}
      <PluginMarketControls
        query={keywords}
        onQueryChange={setKeywords}
        // 与技能市场一致：关键词回车才提交，提交即写进地址并回到第一页。
        onSearch={value => { setKeywords(value); applySearch({ q: value.trim() }, true) }}
        selectedLabel={label}
        onLabelChange={next => applySearch({ label: next })}
        isUpdating={isUpdating}
      />

      <div className="flex min-w-0 flex-wrap items-center justify-between gap-3">
        <div className="flex min-w-0 flex-wrap items-center gap-3">
          <span className="text-base font-semibold" aria-live="polite">{t('plugin.pages.results', { count: resultCount })}</span>
        </div>
        <div className="flex items-center gap-3">
          <span className="text-xs text-muted-foreground">{t('plugin.pages.sort')}</span>
          <Select value={sort} onValueChange={value => applySearch({ sort: value as PluginMarketSort })}>
            <SelectTrigger className="h-8 w-32 text-sm" aria-label={t('plugin.pages.sort')}><SelectValue /></SelectTrigger>
            <SelectContent density="compact" align="end" sideOffset={6} className="w-[var(--radix-select-trigger-width)] min-w-0">
              <SelectItem value="newest" data-analytics-id="plugin.sort.newest">{t('plugin.pages.latest')}</SelectItem>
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
          {/* 容器与技能市场同一套：div + grid（不用 ul/li），断点与 20px 行间距逐项一致。 */}
          <div className="grid grid-cols-1 gap-5 md:grid-cols-2 lg:grid-cols-3">
            {items.map(item => {
              if (!item.namespace || !item.slug) return null
              const key = `${item.namespace}/${item.slug}`
              return (
                <div key={key} className="min-w-0">
                  <PluginMarketCard
                    item={item}
                    returnTo={toRouterPath(window.location.pathname, window.location.search)}
                    onOpen={() => void navigate({
                      to: '/plugins/$namespace/$slug',
                      params: { namespace: item.namespace!, slug: item.slug! },
                      search: { returnTo: toRouterPath(window.location.pathname, window.location.search) },
                    })}
                  />
                </div>
              )
            })}
          </div>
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
        // 与技能市场严格对齐：0 结果只有一种空态——市场本身没插件、标签没命中、
        // 关键词没命中，都只说「未找到结果」，不再区分「暂无已上架插件」。
        <EmptyState
          title={t('search.noResults')}
          description={q ? t('plugin.pages.noResultsFor', { q }) : undefined}
          action={hasFilters ? <Button onClick={clearFilters}>{t('search.market.reset')}</Button> : undefined}
        />
      )}
    </div>
  )
}

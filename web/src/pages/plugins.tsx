import { Link, useNavigate, useSearch } from '@tanstack/react-router'
import { startTransition, useCallback, useEffect, useRef, useState } from 'react'
import { useQueryClient, type InfiniteData } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { Check, Loader2 } from 'lucide-react'
import type { components } from '@/api/generated/schema'
import { useAuth } from '@/features/auth/use-auth'
import { PluginIndexConfigDialog } from '@/features/plugin/plugin-index-config-dialog'
import { getPluginMarketKey, usePluginLabelMarket } from '@/features/plugin/plugin-label-queries'
import { PluginMarketCard } from '@/features/plugin/plugin-market-card'
import { PluginMarketControls } from '@/features/plugin/plugin-market-controls'
import { PluginSubmitButton } from '@/features/plugin/plugin-submit-button'
import { isPluginMarketSort, type PluginMarketSearch, type PluginMarketSort } from '@/features/plugin/plugin-market-search'
import { clearMarketScroll, saveMarketScroll, useMarketScroll } from '@/features/search/market-scroll'
import { EmptyState } from '@/shared/components/empty-state'
import { SkeletonList } from '@/shared/components/skeleton-loader'
import { useVisibleLabels } from '@/shared/hooks/use-label-queries'
import { toRouterPath } from '@/shared/lib/base-path'
import { Button, buttonVariants } from '@/shared/ui/button'

// 与技能市场同一分页口径（每页 12），两处列表的滚动位置恢复与「已加载几批」才能对齐。
const PAGE_SIZE = 12

type PluginSearchResponse = components['schemas']['PluginSearchResponse']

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
  const queryClient = useQueryClient()
  const search = useSearch({ from: '/plugins' })
  const label = search.label
  const q = search.q ?? ''
  const sort: PluginMarketSort = isPluginMarketSort(search.sort) ? search.sort : 'newest'
  // 输入框只是"草稿"：回车 / 点搜索才写进地址；地址变了（前进后退、外链）再回灌。
  const [keywords, setKeywords] = useState(q)
  useEffect(() => { setKeywords(q) }, [q])
  const locale = i18n.resolvedLanguage ?? i18n.language
  const sentinel = useRef<HTMLDivElement>(null)

  const queryKey = getPluginMarketKey({ label, q, sort, size: PAGE_SIZE, locale })
  // 与技能市场同一把 key：从详情页返回列表时据此恢复滚动位置与已加载批次。
  const scrollKey = JSON.stringify([queryKey])
  const market = usePluginLabelMarket({ label, q, sort, size: PAGE_SIZE, locale })
  const { data: labels } = useVisibleLabels()
  const items = market.data?.pages.flatMap(page => page.items ?? []) ?? []
  const resultCount = market.data?.pages[0]?.total ?? 0
  const hasFilters = Boolean(q || label)
  const isUpdating = market.isFetching && !market.isPending && !market.isFetchingNextPage
  const isFetchingMore = market.isFetchingNextPage
  const hasMore = Boolean(market.hasNextPage)
  const loadFailed = market.isError
  const restoring = useMarketScroll(scrollKey, !market.isPending && items.length > 0)

  // 与技能市场的 `applyFilters` 同形：不用 useCallback，避免把整个查询对象挂进依赖。
  const applySearch = (next: Partial<PluginMarketSearch>, replace = false) => {
    const nextLabel = 'label' in next ? next.label : label
    const nextQuery = next.q ?? q
    const nextSort = (next.sort ?? sort) as PluginMarketSort
    const nextKey = getPluginMarketKey({ label: nextLabel, q: nextQuery, sort: nextSort, size: PAGE_SIZE, locale })
    const nextScrollKey = JSON.stringify([nextKey])
    // 与技能市场一致：换条件即作废旧滚动位置与后续批次，列表从第一批重新开始。
    clearMarketScroll(nextScrollKey)
    queryClient.setQueryData<InfiniteData<PluginSearchResponse, number>>(
      nextKey,
      old => old ? { pages: old.pages.slice(0, 1), pageParams: old.pageParams.slice(0, 1) } : undefined,
    )
    if (JSON.stringify(nextKey) === JSON.stringify(queryKey)) void market.refetch()
    if (typeof window !== 'undefined') window.scrollTo({ top: 0, behavior: 'auto' })
    void navigate({
      search: { q: nextQuery, label: nextLabel, sort: nextSort, page: 0 },
      ...(replace ? { replace: true } : {}),
    })
  }

  const fetchNextPage = market.fetchNextPage
  const loadMore = useCallback(() => {
    // 与技能市场同序：没有下一批、正在取下一批、正在换条件刷新、正在恢复滚动位置时都不再发请求。
    if (!hasMore || isFetchingMore || isUpdating || restoring) return
    void fetchNextPage({ cancelRefetch: false })
  }, [hasMore, fetchNextPage, isFetchingMore, isUpdating, restoring])

  // 技能市场同款：结果尾部的哨兵进入视口下方 320px 即预取下一批，按钮只是键盘/兜底入口。
  useEffect(() => {
    if (!hasMore || isFetchingMore || isUpdating || loadFailed || restoring
      || !sentinel.current || typeof IntersectionObserver === 'undefined') return
    const observer = new IntersectionObserver(entries => {
      if (entries.some(entry => entry.isIntersecting)) loadMore()
    }, { rootMargin: '320px' })
    observer.observe(sentinel.current)
    return () => observer.disconnect()
  }, [hasMore, isUpdating, loadFailed, loadMore, isFetchingMore, restoring, items.length])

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

      {/*
        ② 插件列表：筛选面板（搜索行 / 标签 / 结果计数 / 排序，与技能市场同一组件）
        → 卡片网格 → 加载更多。
      */}
      <PluginMarketControls
        query={keywords}
        onQueryChange={setKeywords}
        // 与技能市场一致：关键词回车才提交，提交即写进地址并回到第一页。
        onSearch={value => { setKeywords(value); startTransition(() => applySearch({ q: value.trim() }, true)) }}
        labels={labels ?? []}
        selectedLabel={label}
        onLabelChange={next => applySearch({ label: next })}
        sort={sort}
        onSortChange={next => applySearch({ sort: next as PluginMarketSort })}
        resultCount={resultCount}
        isUpdating={isUpdating}
      />

      {market.isPending ? (
        <div role="status" aria-label={t('common.loading')}><SkeletonList count={PAGE_SIZE} /></div>
      ) : loadFailed && !items.length ? (
        <div className="text-center" role="alert">
          <EmptyState title={t('plugin.labels.marketFailed')} />
          <Button data-analytics-id="plugin.source.retry" variant="outline" onClick={() => void market.refetch()}>{t('plugin.labels.retry')}</Button>
        </div>
      ) : items.length ? (
        <>
          {/* 容器与技能市场同一套：div + grid（不用 ul/li），断点与 20px 行间距逐项一致。 */}
          <div className="grid grid-cols-1 gap-5 md:grid-cols-2 lg:grid-cols-3" aria-busy={isFetchingMore}>
            {items.map(item => {
              if (!item.namespace || !item.slug) return null
              return (
                <PluginMarketCard
                  key={`${item.namespace}/${item.slug}`}
                  item={item}
                  onOpen={() => {
                    // 与技能卡同一约定：进详情前记住当前位置，返回时原样落回。
                    saveMarketScroll(scrollKey, 0)
                    void navigate({
                      to: '/plugins/$namespace/$slug',
                      params: { namespace: item.namespace!, slug: item.slug! },
                      search: { returnTo: toRouterPath(window.location.pathname, window.location.search) },
                    })
                  }}
                />
              )
            })}
          </div>
          <div ref={sentinel} className="flex min-h-16 flex-wrap items-center justify-center gap-3 py-4 text-sm text-muted-foreground">
            {isFetchingMore ? (
              <span role="status" className="inline-flex items-center gap-2">
                <Loader2 aria-hidden="true" className="h-4 w-4 animate-spin motion-reduce:animate-none" />
                {t('plugin.pages.loadingMore')}
              </span>
            ) : market.isFetchNextPageError ? (
              <div role="alert" className="flex flex-wrap items-center justify-center gap-3">
                <span>{t('plugin.pages.appendFailed')}</span>
                <Button data-analytics-id="plugin.results.retry" variant="outline" size="sm" disabled={isUpdating} onClick={() => void market.fetchNextPage({ cancelRefetch: false })}>{t('plugin.labels.retry')}</Button>
              </div>
            ) : hasMore ? (
              <Button variant="ghost" size="sm" data-analytics-id="plugin.results.more" disabled={isUpdating || restoring} onClick={loadMore}>{t('plugin.pages.more')}</Button>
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

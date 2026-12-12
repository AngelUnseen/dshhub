import type { LabelItem } from '@/api/types'
import { MarketSearchControls } from '@/features/search/market-search-controls'

interface PluginMarketControlsProps {
  query: string
  onQueryChange: (value: string) => void
  onSearch: (value: string) => void
  labels: LabelItem[]
  selectedLabel?: string
  onLabelChange: (slug: string | undefined) => void
  sort: string
  onSortChange: (value: string) => void
  resultCount: number
  isUpdating: boolean
}

/**
 * 插件市场筛选区：不再维护一份精简副本，直接复用技能市场的 `MarketSearchControls`
 * （`surface="plugins"`）。
 *
 * <p>历史副本把标签全量平铺、没有「更多标签」与标签搜索，标签一多就把筛选面板撑成
 * 一堵墙；同源之后搜索行、标签折叠/弹层、结果计数与排序都由共享面板承担，
 * 插件只决定文案键（`plugin.pages.*`）与排序项（最新 / 复制量）。
 *
 * <p>插件没有收藏能力，也不按命名空间检索：`surface="plugins"` 不渲染「仅看收藏」，
 * `namespace` 传空即不出现命名空间清除 chip。
 */
export function PluginMarketControls({
  query, onQueryChange, onSearch, labels, selectedLabel, onLabelChange,
  sort, onSortChange, resultCount, isUpdating,
}: PluginMarketControlsProps) {
  return (
    <MarketSearchControls
      surface="plugins"
      query={query}
      onQueryChange={onQueryChange}
      onSearch={onSearch}
      labels={labels}
      selectedLabel={selectedLabel ?? ''}
      // 共享面板用空串表示「全部标签」，插件路由参数用 undefined。
      onLabelChange={next => onLabelChange(next || undefined)}
      starredOnly={false}
      onStarredToggle={() => undefined}
      sort={sort}
      onSortChange={onSortChange}
      namespace=""
      onNamespaceClear={() => undefined}
      resultCount={resultCount}
      isUpdating={isUpdating}
    />
  )
}

/**
 * 插件市场路由参数（`/plugins`）。
 *
 * <p>与技能市场 `/skills` 同形：关键词、排序、分页都落在地址上，刷新、分享、前进后退
 * 都能还原到同一份结果。技能侧另有 `namespace` / `starredOnly`，插件没有收藏能力，
 * 也不按命名空间检索市场，因此不引入这两个参数。
 *
 * <p>排序只有「最新」与「复制量」两项：名称 A–Z 已下线，旧地址里的 `sort=name`
 * 会被 {@link isPluginMarketSort} 判为非法规值并退回默认的 `newest`。
 */
export const PLUGIN_MARKET_SORTS = ['newest', 'copyCount'] as const

export type PluginMarketSort = typeof PLUGIN_MARKET_SORTS[number]

export interface PluginMarketSearch {
  q: string
  label?: string
  sort: PluginMarketSort
  page: number
}

/** 落地 / 清空筛选后的地址形态：`/plugins?q=&sort=newest&page=0`。 */
export const PLUGIN_MARKET_DEFAULT_SEARCH: PluginMarketSearch = { q: '', sort: 'newest', page: 0 }

export function isPluginMarketSort(value: unknown): value is PluginMarketSort {
  return typeof value === 'string' && (PLUGIN_MARKET_SORTS as readonly string[]).includes(value)
}

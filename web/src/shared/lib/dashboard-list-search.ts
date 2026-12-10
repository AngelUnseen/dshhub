/**
 * 「我的技能」与「我的插件」共用的 URL 参数校验。
 *
 * 两个页面读同一组查询参数（page / q / namespace / filter），校验必须同源：
 * 各写一份会导致同一深链在两侧得到不同结果（例如非法页码一侧回落到第一页、另一侧直接打后端）。
 */
export type DashboardListSearch = {
  page?: number
  q?: string
  namespace?: string
  filter?: string
}

const MAX_PAGE = 2147483647

export function validateDashboardListSearch(search: Record<string, unknown>): DashboardListSearch {
  return {
    // 页码必须是安全的正整数：0 等于未分页，负数会让后端 PageRequest.of 抛异常。
    page: typeof search.page === 'number' && Number.isSafeInteger(search.page) && search.page > 0 && search.page <= MAX_PAGE
      ? search.page
      : undefined,
    q: typeof search.q === 'string' ? search.q.trim() || undefined : undefined,
    namespace: typeof search.namespace === 'string' ? search.namespace.trim() || undefined : undefined,
    filter: typeof search.filter === 'string' && search.filter ? search.filter : undefined,
  }
}

import { useInfiniteQuery, useQuery } from '@tanstack/react-query'
import { fetchJson, labelApi, WEB_API_PREFIX } from '@/api/client'
import type { components } from '@/api/generated/schema'
import type { LabelItem } from '@/api/types'
import { getPluginLabelsQueryKey } from '@/shared/hooks/query-keys'

type PluginSearchResponse = components['schemas']['PluginSearchResponse']
// 草稿口径（resolutionMode / ownerPreviewVersion）与 Git 溯源字段已全部落进生成契约，不再手写扩展。
type PluginDetail = components['schemas']['PluginDetailResponse']

/**
 * 在途状态：命中任意一个就按 5s 轮询，与技能侧 `SCAN_POLL_INTERVAL_MS` 同一节奏。
 *
 * `BUILDING` 必须在列：源码包受理后先构建再扫描，构建期间没有轮询就看不到它变成
 * 待审核 / 构建失败——作者会以为「传上去没反应」。
 * `BUILD_FAILED` 不在列：它是终态，再点重试前不会有新状态，5s 一次只是白打请求。
 */
export const PLUGIN_IN_FLIGHT_STATUSES = ['BUILDING', 'SCANNING', 'PENDING_REVIEW', 'PUBLISHING'] as const
const PLUGIN_POLL_INTERVAL_MS = 5_000

/** 与技能侧同口径：路由参数里可能带 `@` 前缀（`/plugins/@global/x`），请求前统一去掉。 */
function cleanNamespace(namespace: string) {
  return namespace.startsWith('@') ? namespace.slice(1) : namespace
}

function isInFlight(status?: string | null) {
  return status != null && (PLUGIN_IN_FLIGHT_STATUSES as readonly string[]).includes(status)
}

export const pluginLabelQueryKeys = {
  list: ['plugins', 'list'] as const,
  namespace: (namespace: string) => ['plugins', 'namespace', namespace] as const,
  // 命名空间管理页的「插件」页签：与市场列表分开缓存，避免无限滚动与分页两种取数形态互相污染。
  namespaceList: (namespace: string) => ['plugins', 'namespace-list', namespace] as const,
  detail: (namespace: string, slug: string) => ['plugins', 'detail', namespace, slug] as const,
  labels: getPluginLabelsQueryKey,
}

/** 市场无限滚动的缓存 key；滚动位置恢复需要与查询共用同一份标识。 */
export function getPluginMarketKey({ label, q, sort, size, locale }: {
  label?: string
  q: string
  sort: string
  size: number
  locale: string
}) {
  return [...pluginLabelQueryKeys.list, { label, q, sort, size, locale }] as const
}

export function usePluginLabelMarket({
  label, q, sort, size, locale, management,
}: {
  label?: string
  q: string
  sort: string
  size: number
  locale: string
  management?: { namespace: string; userId?: string }
}) {
  return useInfiniteQuery({
    queryKey: management
      ? [...pluginLabelQueryKeys.namespace(management.namespace), { label, q, sort, size, locale, userId: management.userId }]
      : getPluginMarketKey({ label, q, sort, size, locale }),
    enabled: !management || !!management.userId,
    initialPageParam: 0,
    queryFn: ({ pageParam, signal }) => {
      const params = new URLSearchParams({ page: String(pageParam), size: String(size) })
      if (label) params.set('label', label)
      if (q) params.set('q', q)
      if (sort !== 'newest') params.set('sortBy', sort)
      if (management) {
        params.set('namespace', cleanNamespace(management.namespace))
      }
      return fetchJson<PluginSearchResponse>(`${WEB_API_PREFIX}/plugins?${params}`, { signal })
    },
    // 与技能市场同口径：按「已取条数 < total」判断还有没有下一页，不依赖后端是否回填 size。
    getNextPageParam: (last, _pages, page) => {
      const pageSize = last.size || size
      const loaded = last.items?.length ?? 0
      return loaded > 0 && page * pageSize + loaded < (last.total ?? 0) ? page + 1 : undefined
    },
    // 与技能市场一致：回退到列表时先用缓存立即出内容，30 秒内不重复请求。
    staleTime: 30_000,
    // 市场列表是匿名页：与技能侧 `useMarketSkills` 一致，读失败只落在本区块，
    // 不触发全局 401 硬跳登录（否则未登录访客会被整页踢走）。
    meta: { skipGlobalErrorHandler: true },
  })
}

/**
 * 命名空间管理页「插件」页签的分页列表。
 *
 * <p>与技能页签（`NamespaceSkills`）同形：一次取一页、由 `Pagination` 翻页；接口仍是
 * `/api/web/plugins`，可见范围由调用者身份决定，不在前端二次过滤。
 */
export function useNamespacePlugins({
  namespace, page, size, locale, userId,
}: {
  namespace: string
  page: number
  size: number
  locale: string
  userId?: string
}) {
  return useQuery({
    queryKey: [...pluginLabelQueryKeys.namespaceList(namespace), { page, size, locale, userId }],
    enabled: !!userId,
    queryFn: ({ signal }) => {
      const params = new URLSearchParams({ namespace: cleanNamespace(namespace), page: String(page), size: String(size) })
      return fetchJson<PluginSearchResponse>(`${WEB_API_PREFIX}/plugins?${params}`, { signal })
    },
    meta: { skipGlobalErrorHandler: true },
  })
}

export function usePluginLabelDetail(namespace: string, slug: string, locale: string, userId?: string) {
  const resolvedNamespace = cleanNamespace(namespace)
  const path = [resolvedNamespace, slug].map(encodeURIComponent).join('/')
  return useQuery({
    queryKey: [...pluginLabelQueryKeys.detail(resolvedNamespace, slug), { locale, userId }],
    // 详情已随 /api/web 前缀匿名可读（与 /api/v1 同一 controller），与下面的标签读取前缀一致。
    queryFn: ({ signal }) => fetchJson<PluginDetail>(`${WEB_API_PREFIX}/plugins/${path}`, { signal }),
    // 与技能详情页同口径：从别的页面回到详情时总是取一次，不复用上一份快照。
    refetchOnMount: 'always',
    // 404（不存在）/ 403（无权）都由详情页自己成页说明，不再叠一条全局 toast：
    // 错误页就是本查询的展示态，重复提示只会和页面内容抢同一件事。
    meta: { skipGlobalErrorHandler: true },
    // 扫描 / 待审 / 发布中都在服务端异步推进：与技能侧 useSkillDetail 一样按 5s 轮询，
    // 用户不必手动刷新才能看到已上架或扫描完成。
    refetchInterval: query => query.state.status !== 'error'
      && (isInFlight(query.state.data?.headlineVersion?.status)
        || isInFlight(query.state.data?.ownerPreviewVersion?.status))
      ? PLUGIN_POLL_INTERVAL_MS : false,
  })
}

/**
 * 插件已挂载标签（管理面板的权威读取源）。
 *
 * <p>与技能页同形：详情响应里的 `labels` 只做首帧 / 非管理者展示，管理面板以本查询为准。
 * 只在 `canManage` 时发请求——面板本身在 `!canManage` 时不渲染。
 */
export function usePluginLabels(namespace: string, slug: string, enabled = true) {
  return useQuery({
    queryKey: getPluginLabelsQueryKey(namespace, slug),
    queryFn: () => labelApi.listPluginLabels(namespace, slug),
    enabled: enabled && !!namespace && !!slug,
  })
}

export function toPluginLabels(labels: PluginDetail['labels']): LabelItem[] {
  return (labels ?? []).flatMap(label =>
    label.slug && label.type && label.displayName
      ? [{ slug: label.slug, type: label.type, displayName: label.displayName }]
      : [],
  )
}

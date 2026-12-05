import { useInfiniteQuery, useQuery } from '@tanstack/react-query'
import { fetchJson, labelApi, WEB_API_PREFIX } from '@/api/client'
import type { components } from '@/api/generated/schema'
import type { LabelItem } from '@/api/types'
import { getPluginLabelsQueryKey } from '@/shared/hooks/query-keys'

type PluginSearchResponse = components['schemas']['PluginSearchResponse']
// 生成 schema 尚未同步 Git 溯源字段（T13/T14 先例：前端手写扩展，不直接编辑生成文件）。
type PluginDetail = components['schemas']['PluginDetailResponse'] & {
  gitUrl?: string | null
  gitCommit?: string | null
  gitBranch?: string | null
}
type PluginLabelSlug = components['schemas']['PluginLabelSlug']

export const pluginLabelQueryKeys = {
  list: ['plugins', 'list'] as const,
  namespace: (namespace: string) => ['plugins', 'namespace', namespace] as const,
  detail: (namespace: string, slug: string) => ['plugins', 'detail', namespace, slug] as const,
  labels: getPluginLabelsQueryKey,
}

export function usePluginLabelMarket({
  label, q, sort, size, locale, management,
}: {
  label?: PluginLabelSlug
  q: string
  sort: string
  size: number
  locale: string
  management?: { namespace: string; userId?: string }
}) {
  return useInfiniteQuery({
    queryKey: [
      ...(management ? pluginLabelQueryKeys.namespace(management.namespace) : pluginLabelQueryKeys.list),
      { label, q, sort, size, locale, userId: management?.userId },
    ],
    enabled: !management || !!management.userId,
    initialPageParam: 0,
    queryFn: ({ pageParam, signal }) => {
      const params = new URLSearchParams({ page: String(pageParam), size: String(size) })
      if (label) params.set('label', label)
      if (q) params.set('q', q)
      if (sort !== 'newest') params.set('sortBy', sort)
      if (management) {
        params.set('namespace', management.namespace)
      }
      return fetchJson<PluginSearchResponse>(`${WEB_API_PREFIX}/plugins?${params}`, { signal })
    },
    getNextPageParam: (last, pages) => pages.length * size < (last.total ?? 0) ? pages.length : undefined,
  })
}

export function usePluginLabelDetail(namespace: string, slug: string, locale: string, userId?: string) {
  const path = [namespace, slug].map(encodeURIComponent).join('/')
  return useQuery({
    queryKey: [...pluginLabelQueryKeys.detail(namespace, slug), { locale, userId }],
    // 详情已随 /api/web 前缀匿名可读（与 /api/v1 同一 controller），与下面的标签读取前缀一致。
    queryFn: ({ signal }) => fetchJson<PluginDetail>(`${WEB_API_PREFIX}/plugins/${path}`, { signal }),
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

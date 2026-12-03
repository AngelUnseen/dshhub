import { useInfiniteQuery, useQuery } from '@tanstack/react-query'
import { fetchJson, WEB_API_PREFIX } from '@/api/client'
import type { components } from '@/api/generated/schema'
import type { LabelItem } from '@/api/types'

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
    queryFn: ({ signal }) => fetchJson<PluginDetail>(`/api/v1/plugins/${path}`, { signal }),
  })
}

export function toPluginLabels(labels: PluginDetail['labels']): LabelItem[] {
  return (labels ?? []).flatMap(label =>
    label.slug && label.type && label.displayName
      ? [{ slug: label.slug, type: label.type, displayName: label.displayName }]
      : [],
  )
}

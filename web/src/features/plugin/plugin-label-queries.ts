import { useQuery } from '@tanstack/react-query'
import { fetchJson } from '@/api/client'
import type { components } from '@/api/generated/schema'
import type { LabelItem } from '@/api/types'

type PluginPage = components['schemas']['PluginPage']
type PluginDetail = components['schemas']['PluginDetailResponse']
type PluginLabelSlug = components['schemas']['PluginLabelSlug']

export const pluginLabelQueryKeys = {
  list: ['plugins', 'list'] as const,
  detail: (namespace: string, slug: string) => ['plugins', 'detail', namespace, slug] as const,
}

export function usePluginLabelMarket(label: PluginLabelSlug | undefined, page: number, size: number, locale: string) {
  const params = new URLSearchParams({ page: String(page), size: String(size) })
  if (label) params.set('label', label)

  return useQuery({
    queryKey: [...pluginLabelQueryKeys.list, { label, page, size, locale }],
    queryFn: ({ signal }) => fetchJson<PluginPage>(`/api/v1/plugins?${params}`, { signal }),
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

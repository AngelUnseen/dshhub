import { useQuery } from '@tanstack/react-query'
import { fetchJson, getCsrfHeaders } from '@/api/client'
import type { components, paths } from '@/api/generated/schema'
import { useAuth } from '@/features/auth/use-auth'

export type Schema = components['schemas']
export const base = '/api/v1/admin/dsh-sessions'
export type Filter = NonNullable<paths[typeof base]['get']['parameters']['query']>
export type Usage = Schema['DshUsageResponse']
export type { Entry, Turn as ChatTurn } from './trajectory-snapshot-builder'

export type Attachments = Schema['DshAttachmentListResponse']

export function listUrl(filter: Filter) {
  const params = new URLSearchParams()
  for (const [key, value] of Object.entries(filter)) {
    if (Array.isArray(value)) value.forEach((id) => params.append(key, id))
    else if (value !== undefined && value !== '') params.set(key, String(value))
  }
  return base + '?' + params
}

export function useAuditKey() {
  const { user } = useAuth(false)
  return ['dsh-audit', user?.userId] as const
}

export const readOptions = {
  retry: false,
  refetchOnWindowFocus: false,
  refetchOnReconnect: false,
  gcTime: 0,
}

export function useAuditRead<T>(path: string, enabled = true) {
  return useQuery({
    ...readOptions,
    enabled,
    queryKey: [...useAuditKey(), path],
    queryFn: ({ signal }) => fetchJson<T>(path, { signal }),
  })
}

export function reparse(path: string) {
  return fetchJson<Schema['DshReparseResponse']>(path + '/reparse', {
    method: 'POST',
    headers: getCsrfHeaders(),
  })
}

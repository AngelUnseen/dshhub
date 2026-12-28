import { useInfiniteQuery, useQuery } from '@tanstack/react-query'
import { fetchJson, getCsrfHeaders } from '@/api/client'
import type { components, paths } from '@/api/generated/schema'
import { useAuth } from '@/features/auth/use-auth'

export type Schema = components['schemas']
export const base = '/api/v1/admin/dsh-sessions'
export type Filter = NonNullable<paths[typeof base]['get']['parameters']['query']>
export type Usage = Schema['DshUsageResponse']
export type Entry = Schema['Record']

export type ChatTurn = Schema['DshConversationTurn']
export type Attachments = Schema['DshAttachmentListResponse']
type Conversation = Schema['DshConversationResponse']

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

export function useTurns<T extends Conversation | Schema['DshTrajectoryResponse']>(path: string) {
  return useInfiniteQuery({
    ...readOptions,
    queryKey: [...useAuditKey(), path],
    initialPageParam: 0,
    queryFn: ({ pageParam, signal }) => fetchJson<T>(path + '?fromTurn=' + pageParam + '&turnLimit=20', { signal }),
    getNextPageParam: (last, pages) => {
      const tail = last.turns?.at(-1)?.turn
      // fromTurn is an inclusive turn number, not a page offset.
      const count = pages.reduce((sum, p) => sum + (p.turns?.length ?? 0), 0)
      return tail != null && count < (last.totalTurns ?? count) ? tail + 1 : undefined
    },
  })
}
export function useConversation(path: string) {
  return useTurns<Conversation>(path + '/conversation')
}

export function reparse(path: string) {
  return fetchJson<Schema['DshReparseResponse']>(path + '/reparse', {
    method: 'POST',
    headers: getCsrfHeaders(),
  })
}

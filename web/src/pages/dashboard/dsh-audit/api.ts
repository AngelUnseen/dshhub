import { useInfiniteQuery, useQuery } from '@tanstack/react-query'
import { fetchJson, getCsrfHeaders } from '@/api/client'
import type { components, paths } from '@/api/generated/schema'
import { useAuth } from '@/features/auth/use-auth'

export type Schema = components['schemas']
export const base = '/api/v1/admin/dsh-sessions'
export type Filter = NonNullable<paths[typeof base]['get']['parameters']['query']>
export type Usage = Schema['DshUsageResponse']
export type Entry = Schema['Record']

// Springdoc resolves the nested names Turn and Item to trajectory and suite DTOs.
// Keep the two conflicting fields local until the schema exposes distinct names.
export type ChatTurn = Pick<Schema['Turn'], 'turn' | 'startedAt' | 'endedAt' | 'durationMs'> & {
  endReason?: string
  trigger?: { kind?: string; label?: string; text?: string }
  userMessage?: { text?: string; time?: string; attachments?: { name: string }[] }
  process?: {
    durationMs?: number
    items?: { label: string; target?: string; count: number; status?: string; durationMs?: number }[]
  }
  assistantMessages?: {
    status?: string
    content?: (Schema['ToolCallContent'] & { text?: string })[]
  }[]
  usage?: Usage
  routes?: Schema['Route'][]
  cacheHitPercent?: number
}
type Attachment = {
  entryPath: string
  fileName: string
  kind: string
  mediaType?: string
  sizeBytes: number
  sha256?: string
}
export type Attachments = Omit<Schema['DshAttachmentListResponse'], 'items'> & { items?: Attachment[] }
type Conversation = Omit<Schema['DshConversationResponse'], 'turns'> & { turns?: ChatTurn[] }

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

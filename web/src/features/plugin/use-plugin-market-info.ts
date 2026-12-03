import { useQuery } from '@tanstack/react-query'
import { fetchJson } from '@/api/client'
import type { components } from '@/api/generated/schema'

export function usePluginMarketInfo() {
  return useQuery({
    queryKey: ['plugins', 'market-info'],
    queryFn: ({ signal }) => fetchJson<components['schemas']['PluginMarketInfoResponse']>('/api/v1/plugins/market', { signal }),
  })
}

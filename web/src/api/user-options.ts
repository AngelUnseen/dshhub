import { fetchJson } from './client'
import type { components, paths } from './generated/schema'

const endpoint = '/api/v1/admin/users/options'
type Params = NonNullable<paths[typeof endpoint]['get']['parameters']['query']>

export function fetchUserOptions({ q = '', page = 0, size = 20 }: Params, signal?: AbortSignal) {
  const params = new URLSearchParams({ q, page: String(page), size: String(size) })
  return fetchJson<components['schemas']['UserOptionsResponse']>(endpoint + '?' + params, { signal })
}

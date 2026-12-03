/** @vitest-environment jsdom */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { labelApi } from '@/api/client'
import { PluginHeaderLabels, PluginLabelChips } from './plugin-label-chips'
import { PluginLabelPanel } from './plugin-label-panel'
import { pluginLabelQueryKeys, usePluginLabelMarket } from './plugin-label-queries'

const catalog = [
  { slug: 'featured', type: 'RECOMMENDED', displayName: 'Featured' },
  { slug: 'verified', type: 'PRIVILEGED', displayName: 'Verified' },
]

vi.mock('react-i18next', async (original) => ({
  ...await original<typeof import('react-i18next')>(),
  useTranslation: () => ({
    t: (key: string, options?: { label: string }) => options?.label ?? key,
    i18n: { resolvedLanguage: 'en' },
  }),
}))

afterEach(() => {
  cleanup()
  document.cookie = 'XSRF-TOKEN=; Max-Age=0; path=/'
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

function renderWithQueries(component: React.ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return { ...render(<QueryClientProvider client={client}>{component}</QueryClientProvider>), client }
}

describe('plugin labels', () => {
  it('uses the shared plugin search for namespace management and forwards pagination', async () => {
    const request = vi.fn(async () => Response.json({ code: 0, data: { items: [], total: 0 } }))
    vi.stubGlobal('fetch', request)
    function NamespaceManagement() {
      usePluginLabelMarket({
        q: 'demo', label: 'verified', sort: 'name', size: 24, locale: 'en',
        management: { namespace: 'team', userId: 'member' },
      })
      return null
    }
    renderWithQueries(<NamespaceManagement />)
    await waitFor(() => expect(request).toHaveBeenCalledWith(
      '/api/web/plugins?page=0&size=24&label=verified&q=demo&sortBy=name&namespace=team',
      expect.objectContaining({ signal: expect.any(AbortSignal) }),
    ))
  })

  it('uses the skills catalog and forwards one label to the market API', async () => {
    const request = vi.fn(async (url: string) => Response.json({
      code: 0,
      data: url === '/api/v1/labels' ? catalog : { items: [], total: 0 },
    }))
    vi.stubGlobal('fetch', request)
    const select = vi.fn()
    function Market() {
      usePluginLabelMarket({ label: 'verified', q: '', sort: 'newest', size: 24, locale: 'en' })
      return <PluginLabelChips selected="verified" onSelect={select} />
    }

    renderWithQueries(<Market />)
    const verified = await screen.findByRole('button', { name: 'Verified' })
    expect(verified.getAttribute('aria-pressed')).toBe('true')
    expect(screen.getByRole('button', { name: 'Featured' }).getAttribute('aria-pressed')).toBe('false')
    expect(request.mock.calls.map(([url]) => url)).toContain('/api/web/plugins?page=0&size=24&label=verified')
    fireEvent.click(screen.getByRole('button', { name: 'Featured' }))
    fireEvent.click(screen.getByRole('button', { name: 'plugin.labels.all' }))
    expect(select.mock.calls).toEqual([['featured'], [undefined]])
  })

  it('hides actions for unauthorized viewers and reserved labels for regular managers', async () => {
    vi.spyOn(labelApi, 'listVisible').mockResolvedValue(catalog)
    const { rerender, client } = renderWithQueries(
      <PluginLabelPanel namespace="team" slug="demo" labels={catalog.slice(1)} canManage={false} isSuperAdmin={false} />,
    )
    expect(screen.queryByRole('button')).toBeNull()
    expect(labelApi.listVisible).not.toHaveBeenCalled()

    rerender(
      <QueryClientProvider client={client}>
        <PluginLabelPanel namespace="team" slug="demo" labels={catalog.slice(1)} canManage isSuperAdmin={false} />
      </QueryClientProvider>,
    )
    expect(await screen.findByRole('button', { name: 'Featured' })).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'plugin.labels.removeLabel' })).toBeNull()
  })

  it('accepts 204 from attach and refreshes detail and market data', async () => {
    document.cookie = 'XSRF-TOKEN=test; path=/'
    const request = vi.fn(async (_url: string, _init?: RequestInit) => new Response(null, { status: 204 }))
    vi.stubGlobal('fetch', request)
    vi.spyOn(labelApi, 'listVisible').mockResolvedValue(catalog)
    const { client } = renderWithQueries(<PluginLabelPanel namespace="team" slug="demo" labels={[]} canManage isSuperAdmin />)
    const invalidate = vi.spyOn(client, 'invalidateQueries')

    fireEvent.click(await screen.findByRole('button', { name: 'Verified' }))

    await waitFor(() => expect(invalidate).toHaveBeenCalledWith({
      queryKey: pluginLabelQueryKeys.detail('team', 'demo'),
    }))
    expect(invalidate).toHaveBeenCalledWith({ queryKey: pluginLabelQueryKeys.list })
    expect(request).toHaveBeenCalledWith('/api/v1/plugins/team/demo/labels/verified', expect.objectContaining({ method: 'PUT' }))
  })

  it('renders all header labels and omits the empty group', () => {
    const { rerender } = render(<PluginHeaderLabels labels={catalog} />)
    expect(screen.getAllByRole('listitem')).toHaveLength(2)
    rerender(<PluginHeaderLabels labels={[]} />)
    expect(screen.queryByRole('list')).toBeNull()
  })
})

// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { PluginFileBrowser } from './review-files'

vi.mock('react-i18next', async (importOriginal) => ({
  ...await importOriginal<typeof import('react-i18next')>(),
  useTranslation: () => ({ t: (key: string) => key }),
}))

const listing = {
  sha512: 'version-digest',
  limits: { maxTextBytes: 512 * 1024 },
  entries: [
    { path: 'docs/sample.html', size: 17, binary: false, sensitive: false },
    { path: 'large.txt', size: 600 * 1024, binary: false, sensitive: false },
  ],
}

function setup(versionId: number | null = 42) {
  const client = new QueryClient()
  return render(<QueryClientProvider client={client}>
    <PluginFileBrowser versionId={versionId} />
  </QueryClientProvider>)
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('PluginFileBrowser', () => {
  it('waits for selection, expands the existing tree and renders package text as text', async () => {
    const source = '<b>plain text</b>'
    const fetch = vi.fn()
      .mockResolvedValueOnce(Response.json(listing))
      .mockResolvedValueOnce(new Response(source, { headers: { 'Content-Type': 'text/plain; charset=utf-8' } }))
    vi.stubGlobal('fetch', fetch)
    const { container } = setup()

    const folder = await screen.findByRole('button', { name: /docs/ })
    expect(fetch).toHaveBeenCalledTimes(1)
    expect(fetch.mock.calls[0]?.[0]).toContain('/api/web/plugins/versions/42/files')
    expect(within(folder).getByText('plugin.review.files.folderSummary')).toBeTruthy()
    expect(screen.queryByRole('button', { name: /sample.html/ })).toBeNull()
    fireEvent.click(folder)
    fireEvent.click(screen.getByRole('button', { name: /sample.html/ }))
    const download = await screen.findByRole('link', { name: 'plugin.review.files.download' })
    expect(download.getAttribute('href')).toContain('/files/download?path=docs%2Fsample.html')
    await waitFor(() => expect(container.querySelector('code')?.textContent).toBe(source))
    expect(container.querySelector('b')).toBeNull()
    expect(fetch).toHaveBeenCalledTimes(2)

    fireEvent.click(screen.getByRole('button', { name: /large.txt/ }))
    expect(screen.getByText('plugin.review.files.tooLarge')).toBeTruthy()
    expect(fetch).toHaveBeenCalledTimes(2)
  })

  it('leaves the file browser visible without fetching when the version is missing', () => {
    const fetch = vi.fn()
    vi.stubGlobal('fetch', fetch)
    setup(null)
    expect(screen.getByText('plugin.review.files.pending')).toBeTruthy()
    expect(fetch).not.toHaveBeenCalled()
  })
})

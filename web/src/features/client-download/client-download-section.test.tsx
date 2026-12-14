/** @vitest-environment jsdom */
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const PLATFORMS = [
  { id: 'windows', label: 'Windows（64 位）', requirement: 'Windows 10 或更高版本', sortOrder: 0 },
  { id: 'windows7', label: 'Windows 7（64 位）', requirement: 'Windows 7 或更高版本', sortOrder: 1 },
  { id: 'founder', label: '方德（64 位）', requirement: '方德 5.0 或更高版本', sortOrder: 2 },
]

const release = (id: number, platformId: string) => ({
  id,
  platformId,
  version: '1.2.0',
  fileName: `dsh-${platformId}.pkg`,
  sizeBytes: 88_600_000,
  releasedAt: '2026-12-05',
  releaseNotes: '',
  published: true,
  downloadCount: 0,
  downloadUrl: `/api/v1/client-downloads/${id}/file`,
})

const buildDownloads = () =>
  PLATFORMS.map((platform, index) => ({ platform, release: release(index + 1, platform.id) }))

const state = vi.hoisted(() => ({
  downloads: [] as Array<{ platform: Record<string, unknown>; release: Record<string, unknown> }>,
  pending: false,
  error: false,
  refetch: vi.fn(),
}))

vi.mock('react-i18next', () => ({
  // `@/api/client-downloads` pulls in the shared api client, which initialises i18n on import.
  initReactI18next: { type: '3rdParty', init: () => undefined },
  useTranslation: () => ({
    t: (key: string, options?: { platform?: string }) =>
      options?.platform ? `${key}::${options.platform}` : key,
  }),
}))
vi.mock('./use-client-downloads', () => ({
  useClientDownloadCatalogue: () => ({
    // Cached data survives a failed refetch, exactly like TanStack Query keeps the last success.
    data: state.pending ? undefined : { downloads: state.downloads },
    isPending: state.pending,
    isError: state.error,
    refetch: state.refetch,
  }),
}))

import { ClientDownloadSection } from './client-download-section'

Element.prototype.hasPointerCapture = () => false
Element.prototype.releasePointerCapture = vi.fn()
Element.prototype.scrollIntoView = vi.fn()

function openPlatformMenu() {
  fireEvent.pointerDown(screen.getByRole('button', { name: 'landing.download.optionsLabel' }))
}

describe('ClientDownloadSection', () => {
  beforeEach(() => {
    state.pending = false
    state.error = false
    state.downloads = buildDownloads()
    vi.clearAllMocks()
  })
  afterEach(cleanup)

  it('renders the product copy and the first platform release by default', () => {
    render(<ClientDownloadSection />)

    expect(screen.getByText('landing.download.title')).toBeTruthy()
    expect(screen.getByText('landing.download.subtitle')).toBeTruthy()
    expect(screen.getByRole('link', { name: /landing.download.action::Windows/ })).toBeTruthy()
  })

  it('switches the download target through the platform menu', async () => {
    render(<ClientDownloadSection />)
    openPlatformMenu()

    await waitFor(() => expect(screen.getByText('方德（64 位）')).toBeTruthy())
    fireEvent.click(screen.getByText('方德（64 位）'))

    await waitFor(() => expect(screen.getByRole('link', { name: /landing.download.action::方德/ })).toBeTruthy())
  })

  it('renders whatever platforms the catalogue returns, with their requirement', async () => {
    render(<ClientDownloadSection />)
    openPlatformMenu()

    await waitFor(() => expect(screen.getByText('Windows 7（64 位）')).toBeTruthy())
    expect(screen.getByText('Windows 10 或更高版本')).toBeTruthy()
    expect(screen.getByText('Windows 7 或更高版本')).toBeTruthy()
    expect(screen.getByText('方德 5.0 或更高版本')).toBeTruthy()
  })

  it('never exposes a version number or package size', async () => {
    render(<ClientDownloadSection />)
    openPlatformMenu()

    await waitFor(() => expect(screen.getByText('Windows 7（64 位）')).toBeTruthy())
    expect(screen.queryByText(/v\d+\.\d+\.\d+/)).toBeNull()
    expect(screen.queryByText(/MB|GB/)).toBeNull()
  })

  it('downloads from the API file endpoint, not a placeholder link', () => {
    render(<ClientDownloadSection />)

    const link = screen.getByRole('link', { name: /landing.download.action/ })
    expect(link.getAttribute('href')).toContain('/api/v1/client-downloads/1/file')
    expect(link.getAttribute('download')).toBe('dsh-windows.pkg')
  })

  it('keeps the product copy and mutes the button when nothing is published', () => {
    state.downloads = []
    render(<ClientDownloadSection />)

    expect(screen.getByText('landing.download.title')).toBeTruthy()
    expect(screen.getByText('landing.download.description')).toBeTruthy()
    const button = screen.getByRole('button', { name: 'landing.download.actionFallback' })
    expect((button as HTMLButtonElement).disabled).toBe(true)
    expect(screen.getByText('landing.download.comingSoon')).toBeTruthy()
    expect(screen.queryByRole('link')).toBeNull()
  })

  it('shows a skeleton instead of a dead button while the catalogue loads', () => {
    state.pending = true
    render(<ClientDownloadSection />)

    expect(screen.getByText('landing.download.title')).toBeTruthy()
    expect(screen.getByRole('status').textContent).toBe('common.loading')
    expect(screen.queryByRole('link')).toBeNull()
    expect(screen.queryByRole('button')).toBeNull()
  })

  it('keeps the anchor, explains the failure neutrally and retries on demand', () => {
    state.error = true
    state.downloads = []
    render(<ClientDownloadSection />)

    expect(screen.getByText('landing.download.title')).toBeTruthy()
    expect(screen.getByRole('alert').textContent).toBe('landing.download.unavailable')
    expect(screen.queryByRole('link')).toBeNull()

    fireEvent.click(screen.getByRole('button', { name: 'landing.download.retry' }))
    expect(state.refetch).toHaveBeenCalledTimes(1)
  })

  it('keeps cached platforms visible when a refetch fails', () => {
    state.error = true
    render(<ClientDownloadSection />)

    expect(screen.getByRole('link', { name: /landing.download.action::Windows/ })).toBeTruthy()
    expect(screen.queryByRole('alert')).toBeNull()
  })
})

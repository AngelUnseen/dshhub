import { renderToStaticMarkup } from 'react-dom/server'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const overviewMock = vi.fn()

vi.mock('react-i18next', async () => {
  const actual = await vi.importActual<typeof import('react-i18next')>('react-i18next')
  return {
    ...actual,
    useTranslation: () => ({
      t: (key: string, options?: Record<string, unknown>) =>
        options ? `${key}:${JSON.stringify(options)}` : key,
      i18n: { language: 'en' },
    }),
  }
})

vi.mock('@/shared/lib/date-time', () => ({
  formatLocalDateTime: (value: string) => value,
}))

vi.mock('@/shared/lib/toast', () => ({
  toast: { success: vi.fn(), error: vi.fn(), info: vi.fn() },
}))

vi.mock('@tanstack/react-router', () => ({
  Link: ({ children, to }: { children: React.ReactNode; to: string }) => <a href={to}>{children}</a>,
  useParams: () => ({ platformId: 'windows7' }),
}))

vi.mock('@/features/client-download/use-client-downloads', () => {
  const noopMutation = () => ({ mutateAsync: vi.fn(), isPending: false })
  return {
    useAdminClientDownloads: () => overviewMock(),
    useCreateClientRelease: noopMutation,
    useSetClientReleasePublished: noopMutation,
    useDeleteClientRelease: noopMutation,
  }
})

import { AdminDownloadDetailPage } from './download-detail'

const windows = {
  id: 'windows',
  label: 'Windows（64 位）',
  requirement: 'Windows 10 或更高版本',
  sortOrder: 0,
  enabled: true,
}

const windows7 = {
  id: 'windows7',
  label: 'Windows 7（64 位）',
  requirement: 'Windows 7 或更高版本',
  sortOrder: 1,
  enabled: true,
}

const win7Release = {
  id: 3,
  platformId: 'windows7',
  version: '1.1.4',
  fileName: 'DeepSeek-Harness-1.1.4-win7-x64.exe',
  sizeBytes: 82_100_000,
  releasedAt: '2026-11-18',
  releaseNotes: '',
  published: true,
  downloadCount: 317,
  downloadUrl: '#',
}

const winRelease = {
  ...win7Release,
  id: 1,
  platformId: 'windows',
  version: '1.2.0',
  fileName: 'DeepSeek-Harness-1.2.0-win-x64.exe',
}

describe('AdminDownloadDetailPage', () => {
  beforeEach(() => {
    overviewMock.mockReturnValue({
      data: { platforms: [windows, windows7], releases: [win7Release, winRelease] },
      isLoading: false,
    })
  })

  it('shows the platform identity and a way back to the platform list', () => {
    const html = renderToStaticMarkup(<AdminDownloadDetailPage />)

    expect(html).toContain('Windows 7（64 位）')
    expect(html).toContain('Windows 7 或更高版本')
    expect(html).toContain('adminDownloads.backToPlatformsAction')
    expect(html).toContain('href="/admin/downloads"')
  })

  it('only lists packages that belong to this platform', () => {
    const html = renderToStaticMarkup(<AdminDownloadDetailPage />)

    expect(html).toContain('v1.1.4')
    expect(html).toContain('DeepSeek-Harness-1.1.4-win7-x64.exe')
    expect(html).toContain('82.1 MB')
    expect(html).not.toContain('DeepSeek-Harness-1.2.0-win-x64.exe')
  })

  it('summarises this platform instead of the whole catalogue', () => {
    const html = renderToStaticMarkup(<AdminDownloadDetailPage />)

    expect(html).toContain('adminDownloads.summaryReleases')
    expect(html).toContain('>317<')
  })

  it('offers upload and status actions for the platform packages', () => {
    const html = renderToStaticMarkup(<AdminDownloadDetailPage />)

    expect(html).toContain('adminDownloads.uploadAction')
    expect(html).toContain('adminDownloads.unpublishAction')
    expect(html).toContain('adminDownloads.published')
  })

  it('explains an unknown platform instead of rendering an empty table', () => {
    overviewMock.mockReturnValue({ data: { platforms: [windows], releases: [winRelease] }, isLoading: false })

    const html = renderToStaticMarkup(<AdminDownloadDetailPage />)

    expect(html).toContain('adminDownloads.platformMissing')
    expect(html).not.toContain('adminDownloads.colFileName')
  })
})

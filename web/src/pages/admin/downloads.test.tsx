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

vi.mock('@/shared/lib/toast', () => ({
  toast: { success: vi.fn(), error: vi.fn(), info: vi.fn() },
}))

vi.mock('@tanstack/react-router', () => ({
  Link: ({ children, to, params }: { children: React.ReactNode; to: string; params?: Record<string, string> }) => (
    <a href={`${to}#${params?.platformId ?? ''}`}>{children}</a>
  ),
}))

vi.mock('@/features/client-download/use-client-downloads', () => {
  const noopMutation = () => ({ mutateAsync: vi.fn(), isPending: false })
  return {
    useAdminClientDownloads: () => overviewMock(),
    useCreateClientPlatform: noopMutation,
    useUpdateClientPlatform: noopMutation,
    useDeleteClientPlatform: noopMutation,
    useMoveClientPlatform: noopMutation,
  }
})

import { AdminDownloadsPage } from './downloads'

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

const release = {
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

describe('AdminDownloadsPage', () => {
  beforeEach(() => {
    overviewMock.mockReturnValue({
      data: { platforms: [windows, windows7], releases: [release] },
      isLoading: false,
    })
  })

  it('shows the page heading and the platform action only', () => {
    const html = renderToStaticMarkup(<AdminDownloadsPage />)

    expect(html).toContain('adminDownloads.title')
    expect(html).toContain('adminDownloads.subtitle')
    expect(html).toContain('adminDownloads.createPlatformAction')
    expect(html).not.toContain('adminDownloads.uploadAction')
  })

  it('lists configured platforms with their id and package counts', () => {
    const html = renderToStaticMarkup(<AdminDownloadsPage />)

    expect(html).toContain('Windows（64 位）')
    expect(html).toContain('windows7')
    expect(html).toContain('Windows 7 或更高版本')
    expect(html).toContain('adminDownloads.releaseCounts')
  })

  it('links every platform to its own package page', () => {
    const html = renderToStaticMarkup(<AdminDownloadsPage />)

    expect(html).toContain('/admin/downloads/$platformId#windows')
    expect(html).toContain('/admin/downloads/$platformId#windows7')
    expect(html).toContain('adminDownloads.manageReleasesAction')
  })

  it('orders platforms with move buttons instead of a sort input', () => {
    const html = renderToStaticMarkup(<AdminDownloadsPage />)

    expect(html).toContain('adminDownloads.moveUpAction')
    expect(html).toContain('adminDownloads.moveDownAction')
    expect(html).not.toContain('adminDownloads.colSortOrder')
    expect(html).not.toContain('adminDownloads.platformSortOrderLabel')
    expect(html).not.toContain('type="number"')
  })

  it('keeps the move buttons last inside the action cell', () => {
    const html = renderToStaticMarkup(<AdminDownloadsPage />)
    const positions = [
      'adminDownloads.manageReleasesAction',
      'adminDownloads.editAction',
      'adminDownloads.deleteAction',
      'admin.downloads.platform.up',
      'admin.downloads.platform.down',
    ].map((needle) => html.indexOf(needle))

    expect(positions.every((position) => position > 0)).toBe(true)
    expect([...positions].sort((left, right) => left - right)).toEqual(positions)
  })

  it('does not render a package table on the platform page', () => {
    const html = renderToStaticMarkup(<AdminDownloadsPage />)

    expect(html).not.toContain('v1.1.4')
    expect(html).not.toContain('DeepSeek-Harness-1.1.4-win7-x64.exe')
    expect(html).not.toContain('adminDownloads.colFileName')
  })

  it('asks for a platform first when the catalogue is empty', () => {
    overviewMock.mockReturnValue({ data: { platforms: [], releases: [] }, isLoading: false })

    const html = renderToStaticMarkup(<AdminDownloadsPage />)

    expect(html).toContain('adminDownloads.emptyPlatforms')
  })
})

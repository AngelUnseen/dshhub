/** @vitest-environment jsdom */

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { PluginDetailPage } from './plugin-detail'

const prompt = 'Install demo@2.0.0 using the document for 2.0.0'
const copy = vi.fn().mockResolvedValue(undefined)
const refetch = vi.fn()
const toastError = vi.hoisted(() => vi.fn())
let dataUpdatedAt: number
let manager = false
let hidden = false
let active = true

vi.mock('@tanstack/react-router', () => ({
  useParams: () => ({ namespace: 'team', slug: 'demo' }),
}))
vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, options?: { count?: number; version?: string }) =>
      [key, options?.count ?? options?.version].filter(value => value !== undefined).join(' '),
    i18n: { resolvedLanguage: 'en' },
  }),
}))
vi.mock('@/shared/lib/toast', () => ({ toast: { error: toastError } }))
vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => ({ user: manager ? { userId: 'owner' } : null }) }))
vi.mock('@/features/plugin/plugin-label-chips', () => ({ PluginHeaderLabels: () => null }))
vi.mock('@/features/plugin/plugin-label-panel', () => ({ PluginLabelPanel: () => null }))
vi.mock('@/features/plugin/plugin-visibility-dialog', () => ({ PluginVisibilityDialog: () => <button>Change visibility</button> }))
vi.mock('@/features/plugin/plugin-scan-report', () => ({ PluginScanReport: () => <p>Managed scan evidence</p> }))
vi.mock('@/features/plugin/plugin-label-queries', () => ({
  toPluginLabels: () => [],
  usePluginLabelDetail: () => ({
    dataUpdatedAt,
    refetch,
    data: {
      packageName: 'demo',
      latestVersion: '2.0.0',
      installPrompt: prompt,
      promptCopyCount: 4,
      versions: [{ version: '2.0.0', latest: true }, { version: '1.0.0', yanked: true }],
      canManageLifecycle: manager,
      status: active ? 'ACTIVE' : 'ARCHIVED',
      hidden,
      publishedVersion: { id: 1, version: '2.0.0', status: 'PUBLISHED' },
    },
  }),
}))

afterEach(() => {
  manager = false
  hidden = false
  active = true
  refetch.mockReset()
  cleanup()
  vi.unstubAllGlobals()
  vi.clearAllMocks()
})

it('shows visibility editing only for eligible managed details', () => {
  manager = true
  const view = render(<PluginDetailPage />)
  expect(screen.getByRole('button', { name: 'Change visibility' })).toBeTruthy()
  expect(screen.getByText('Managed scan evidence')).toBeTruthy()
  hidden = true
  view.rerender(<PluginDetailPage />)
  expect(screen.queryByRole('button', { name: 'Change visibility' })).toBeNull()
  hidden = false
  active = false
  view.rerender(<PluginDetailPage />)
  expect(screen.queryByRole('button', { name: 'Change visibility' })).toBeNull()
})

it('S19 renders one copy action for the latest version and read-only history', async () => {
  dataUpdatedAt = Date.now()
  vi.stubGlobal('navigator', { clipboard: { writeText: copy } })
  const { container } = render(<PluginDetailPage />)
  expect(container.querySelector('select,[role=listbox],input[type=radio],input[name=version]')).toBeNull()
  expect(screen.getAllByRole('button')).toHaveLength(1)
  expect(screen.queryByText('Managed scan evidence')).toBeNull()
  expect(screen.getByText('plugin.pages.currentVersion 2.0.0')).toBeTruthy()
  expect(screen.getByText('1.0.0')).toBeTruthy()
  expect(screen.getByText('plugin.pages.yanked')).toBeTruthy()
  fireEvent.click(screen.getByRole('button', { name: 'plugin.pages.copyPrompt' }))
  expect(copy).toHaveBeenCalledExactlyOnceWith(prompt)
  expect(await screen.findByText(/plugin\.pages\.copies 5/)).toBeTruthy()
  expect(screen.getByText(/plugin\.pages\.reference/)).toBeTruthy()
})

it('S17 refreshes stale details and copies the replacement prompt verbatim', async () => {
  dataUpdatedAt = Date.now() - 61_000
  const replacement = 'Install demo@1.0.0 using the document for 1.0.0'
  refetch.mockResolvedValue({ data: { latestVersion: '1.0.0', installPrompt: replacement } })
  vi.stubGlobal('navigator', { clipboard: { writeText: copy } })

  render(<PluginDetailPage />)
  fireEvent.click(screen.getByRole('button', { name: 'plugin.pages.copyPrompt' }))

  expect(refetch).toHaveBeenCalledExactlyOnceWith({ throwOnError: true, cancelRefetch: false })
  await waitFor(() => expect(copy).toHaveBeenCalledExactlyOnceWith(replacement))
})

it('S17 does not copy the stale prompt when the refresh fails', async () => {
  dataUpdatedAt = Date.now() - 61_000
  refetch.mockRejectedValue(new Error('offline'))
  vi.stubGlobal('navigator', { clipboard: { writeText: copy } })

  render(<PluginDetailPage />)
  fireEvent.click(screen.getByRole('button', { name: 'plugin.pages.copyPrompt' }))

  await waitFor(() => expect(toastError).toHaveBeenCalledWith('plugin.pages.copyFailed'))
  expect(copy).not.toHaveBeenCalled()
})

/** @vitest-environment jsdom */

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { PluginDetailPage } from './plugin-detail'

const prompt = 'Install demo@2.0.0 using the document for 2.0.0'
const copy = vi.fn().mockResolvedValue(undefined)
const refetch = vi.fn()
const toastError = vi.hoisted(() => vi.fn())
let dataUpdatedAt: number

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
vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => ({ user: null }) }))
vi.mock('@/features/plugin/plugin-label-chips', () => ({ PluginHeaderLabels: () => null }))
vi.mock('@/features/plugin/plugin-report-dialog', () => ({ PluginReportDialog: () => null }))
vi.mock('@/features/plugin/plugin-label-panel', () => ({ PluginLabelPanel: () => null }))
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
    },
  }),
}))

afterEach(() => {
  refetch.mockReset()
  cleanup()
  vi.unstubAllGlobals()
  vi.clearAllMocks()
})

it('S19 renders one copy action for the latest version and read-only history', async () => {
  dataUpdatedAt = Date.now()
  vi.stubGlobal('navigator', { clipboard: { writeText: copy } })
  const { container } = render(<PluginDetailPage />)
  expect(container.querySelector('select,[role=listbox],input[type=radio],input[name=version]')).toBeNull()
  expect(screen.getAllByRole('button')).toHaveLength(1)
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

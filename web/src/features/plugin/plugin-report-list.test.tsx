// @vitest-environment jsdom
import { render, screen } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { expect, it, vi } from 'vitest'
import { fetchJson } from '@/api/client'
import { PluginReportList } from './plugin-report-list'

vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => ({ user: { userId: 'admin' } }) }))
vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key, i18n: { language: 'en' } }),
}))
vi.mock('@/api/client', () => ({ fetchJson: vi.fn() }))

it('shows plug-in report summaries without moderation actions', async () => {
  vi.mocked(fetchJson).mockResolvedValue({
    items: [{ id: 1, packageName: '@team/demo', version: '1.0.0', reporter: 'masked-id',
      reasonCode: 'spam', createdAt: '2026-01-01T00:00:00Z' }],
    total: 1,
    size: 20,
  })

  render(
    <QueryClientProvider client={new QueryClient()}>
      <PluginReportList />
    </QueryClientProvider>,
  )
  expect(await screen.findByText('@team/demo@1.0.0')).toBeTruthy()
  expect(screen.getByText('plugin.report.reasons.spam')).toBeTruthy()
  expect(screen.getByText('masked-id')).toBeTruthy()
  expect(screen.queryByRole('button')).toBeNull()
  expect(fetchJson).toHaveBeenCalledWith('/api/v1/plugins/reports?page=0', { signal: expect.any(AbortSignal) })
})

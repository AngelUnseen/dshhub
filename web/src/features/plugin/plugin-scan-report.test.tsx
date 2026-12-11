/** @vitest-environment jsdom */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { PluginScanReport } from './plugin-scan-report'

// 组件按「状态」分支：404 = 这一版没有报告（常态，整块不渲染），其余错误才在本区块说明。
const { ApiErrorStub, fetchJson } = vi.hoisted(() => {
  class ApiErrorStub extends Error {
    constructor(message: string, public status: number) {
      super(message)
      this.name = 'ApiError'
    }
  }
  return { ApiErrorStub, fetchJson: vi.fn() }
})

vi.mock('@/api/client', () => ({
  ApiError: ApiErrorStub,
  fetchJson,
  WEB_API_PREFIX: '/api/web',
}))
vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => ({ user: { userId: 'owner' } }) }))
vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}))

afterEach(() => {
  cleanup()
  vi.clearAllMocks()
})

function renderReport() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <QueryClientProvider client={client}>
      <PluginScanReport namespace="team" slug="demo" version="1.0.0" />
    </QueryClientProvider>,
  )
}

it('renders nothing when the version has no scan report (404 is a normal state)', async () => {
  fetchJson.mockRejectedValue(new ApiErrorStub('not found', 404))
  const { container } = renderReport()

  await waitFor(() => expect(fetchJson).toHaveBeenCalled())
  await waitFor(() => expect(container.textContent).toBe(''))
})

it('explains the failure in the sidebar card for other errors', async () => {
  fetchJson.mockRejectedValue(new ApiErrorStub('boom', 500))
  renderReport()

  expect(await screen.findByText('plugin.scan.reportUnavailable')).toBeTruthy()
})

it('renders the latest audit verdict and its findings', async () => {
  fetchJson.mockResolvedValue([
    { id: 9, verdict: 'SUSPICIOUS', findings: [{ ruleId: 'install-script' }] },
  ])
  renderReport()

  expect(await screen.findByText('review.scanSummary')).toBeTruthy()
  // 统一审计的 SUSPICIOUS 投影回治理侧沿用多年的 "review" 文案键。
  expect(screen.getByText('plugin.scan.verdict.review')).toBeTruthy()
  expect(screen.getByText('reviewWorkbench.viewScanEvidence')).toBeTruthy()
})

it('renders nothing when the version has audits but no usable verdict', async () => {
  fetchJson.mockResolvedValue([])
  const { container } = renderReport()

  await waitFor(() => expect(fetchJson).toHaveBeenCalled())
  await waitFor(() => expect(container.textContent).toBe(''))
})

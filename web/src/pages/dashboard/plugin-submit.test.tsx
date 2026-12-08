/** @vitest-environment jsdom */

import type { ReactNode } from 'react'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { PluginSubmitPage } from './plugin-submit'

interface FakeSelectProps {
  value?: string
  onValueChange?: (value: string) => void
  disabled?: boolean
  children?: ReactNode
}
interface FakeItemProps {
  value: string
  disabled?: boolean
  children?: ReactNode
}

const capabilities = vi.hoisted(() => vi.fn())
const zipFolder = vi.hoisted(() => vi.fn())

vi.mock('@/features/plugin/plugin-submission-service', async (importOriginal) => ({
  ...await importOriginal<typeof import('@/features/plugin/plugin-submission-service')>(),
  getSubmitCapabilities: (...args: unknown[]) => capabilities(...args),
}))
vi.mock('@/features/publish/folder-zip', () => ({ packageFolderAsZip: (...args: unknown[]) => zipFolder(...args) }))
vi.mock('@tanstack/react-router', () => ({
  Link: ({ to, children }: { to: string; children: ReactNode }) => <a href={to}>{children}</a>,
  useSearch: () => ({ namespace: 'team-a' }),
}))
vi.mock('react-i18next', async () => ({
  ...await vi.importActual<typeof import('react-i18next')>('react-i18next'),
  useTranslation: () => ({ t: (key: string) => key }),
}))
vi.mock('@/shared/ui/select', () => ({
  normalizeSelectValue: (value?: string | null) => (typeof value === 'string' && value.length > 0 ? value : undefined),
  Select: ({ value, onValueChange, disabled, children }: FakeSelectProps) => (
    <select value={value} disabled={disabled} onChange={(event) => onValueChange?.(event.target.value)}>
      {children}
    </select>
  ),
  SelectTrigger: ({ children }: { children?: ReactNode }) => <>{children}</>,
  SelectContent: ({ children }: { children?: ReactNode }) => <>{children}</>,
  SelectItem: ({ value, disabled, children }: FakeItemProps) => (
    <option value={value} disabled={disabled}>{children}</option>
  ),
  SelectValue: () => null,
}))

const ACCEPTED = { versionId: 4242, status: 'DRAFT', pollAfterMs: 2000 }

// 全量 vitest 用 forks worker 并发跑 ~320 个文件时，1s 默认 waitFor 会在慢机器上
// 偶发超时（能力查询尚未渲染出 namespace option）；放宽到 5s，断言本身不变。
const waitForReady: typeof waitFor = (callback, options) => waitFor(callback, { timeout: 5000, ...options })

function jsonResponse(body: unknown, status: number) {
  return {
    ok: status >= 200 && status < 300,
    status,
    json: async () => ({ code: 0, msg: 'ok', data: body }),
  } as unknown as Response
}

const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
  const url = typeof input === 'string' ? input : String(input)
  if (url.includes('/api/web/plugins/submissions') && init?.method === 'POST') {
    return jsonResponse(ACCEPTED, 202)
  }
  if (url.includes('/api/web/plugins/versions/4242/progress')) {
    return jsonResponse({ versionId: 4242, status: 'DRAFT', scanAttempt: 0, scanVerdict: null,
      scanWaived: false, publishAttempt: 0, publishError: null }, 200)
  }
  throw new Error(`unexpected fetch: ${url}`)
})

function submissionPosts() {
  return fetchMock.mock.calls.filter(([input, init]) => {
    const url = typeof input === 'string' ? input : String(input)
    return url.includes('/api/web/plugins/submissions') && (init as RequestInit | undefined)?.method === 'POST'
  })
}

function mount() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  const invalidate = vi.spyOn(client, 'invalidateQueries')
  render(
    <QueryClientProvider client={client}>
      <PluginSubmitPage />
    </QueryClientProvider>,
  )
  return { client, invalidate }
}

beforeEach(() => {
  fetchMock.mockClear()
  zipFolder.mockReset()
  capabilities.mockReset()
  capabilities.mockResolvedValue({
    available: true,
    reasonCode: null,
    namespaces: [{ namespace: 'team-a', kind: 'TEAM', available: true, reasonCode: null }],
  })
  vi.stubGlobal('fetch', fetchMock)
})
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('T05 / S25 two-step submission', () => {
  it('keeps all four source tabs selectable without any capability gate', async () => {
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: 'team-a' })).toBeTruthy())
    for (const tab of ['npm', 'git', 'zip', 'folder']) {
      expect((screen.getByRole('tab', { name: `plugin.submit.source.tab.${tab}` }) as HTMLButtonElement).disabled).toBe(false)
    }
    // 提交页只读能力表与进度两个接口：fetchMock 对未声明的 URL 直接抛错，多余请求会打红。
    expect(fetchMock.mock.calls.map(([input]) => String(input)).filter((url) => url.includes('/plugins/market')))
      .toHaveLength(0)
    expect(screen.queryByText('plugin.error.uploadSourceDisabled')).toBeNull()
  })

  it('shows a forbidden alert for a namespace outside the member capability list', async () => {
    capabilities.mockResolvedValue({
      available: true,
      reasonCode: null,
      namespaces: [{ namespace: 'my-space', kind: 'PERSONAL', available: true, reasonCode: null }],
    })
    mount()
    expect((await screen.findByRole('alert')).textContent).toBe('plugin.pages.spaceUnavailable')
    expect(screen.queryByTestId('plugin-submit-next')).toBeNull()
    expect(submissionPosts()).toHaveLength(0)
  })

  it('sends zero POST on Next, exactly one on Confirm publish', async () => {
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: 'team-a' })).toBeTruthy())
    fireEvent.change(screen.getByLabelText('plugin.submit.source.npm.name'), { target: { value: '@team/demo' } })
    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    expect(screen.getByTestId('plugin-confirm-dialog')).toBeTruthy()
    expect(submissionPosts()).toHaveLength(0)

    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))
    await waitForReady(() => expect(screen.getByText('plugin.submit.progress.stage.DRAFT')).toBeTruthy())
    expect(submissionPosts()).toHaveLength(1)
    const post = submissionPosts()[0]
    expect(post[0]).toBe('/api/web/plugins/submissions')
    const body = JSON.parse(String(post[1]?.body)) as Record<string, unknown>
    expect(body).toEqual({
      namespace: 'team-a',
      visibility: 'PUBLIC',
      sourceType: 'npm',
      packageName: '@team/demo',
    })
    expect(body).not.toHaveProperty('version')
    expect(body).not.toHaveProperty('labels')
  })

  it('sends git source as url in the HTTP contract, never as repositoryUrl', async () => {
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: 'team-a' })).toBeTruthy())
    fireEvent.click(screen.getByRole('tab', { name: 'plugin.submit.source.tab.git' }))
    fireEvent.change(screen.getByLabelText('plugin.submit.source.git.url'), {
      target: { value: 'git@example.test/group/plugin.git' },
    })

    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    expect(screen.getByTestId('plugin-confirm-dialog')).toBeTruthy()
    expect(submissionPosts()).toHaveLength(0)

    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))
    await waitForReady(() => expect(screen.getByText('plugin.submit.progress.stage.DRAFT')).toBeTruthy())
    expect(submissionPosts()).toHaveLength(1)
    const body = JSON.parse(String(submissionPosts()[0][1]?.body)) as Record<string, unknown>
    expect(body.url).toBe('git@example.test/group/plugin.git')
    expect(body).not.toHaveProperty('repositoryUrl')
    expect(body.sourceType).toBe('git')
  })

  it('abandons the confirmation without mutation or inFlight invalidation', async () => {
    const { invalidate } = mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: 'team-a' })).toBeTruthy())
    fireEvent.change(screen.getByLabelText('plugin.submit.source.npm.name'), { target: { value: '@team/demo' } })

    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    expect(screen.getByTestId('plugin-confirm-dialog')).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: 'plugin.submit.confirm.backToEdit' }))
    expect(screen.queryByTestId('plugin-confirm-dialog')).toBeNull()
    expect(submissionPosts()).toHaveLength(0)

    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    fireEvent.click(screen.getByRole('button', { name: 'Close' }))
    expect(screen.queryByTestId('plugin-confirm-dialog')).toBeNull()
    expect(submissionPosts()).toHaveLength(0)
    expect(invalidate).not.toHaveBeenCalled()
  })

  it('keeps the dialog visibility row in sync with the submitted DTO field', async () => {
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: 'team-a' })).toBeTruthy())
    fireEvent.change(screen.getByLabelText('plugin.submit.source.npm.name'), { target: { value: '@team/demo' } })
    fireEvent.click(screen.getByTestId('plugin-submit-next'))

    // Radix 打开弹窗会给页体加 aria-hidden；直接取 DOM 节点以模拟背后的表单仍可响应。
    const visibilitySelect = document.querySelectorAll('select')[1] as HTMLSelectElement
    fireEvent.change(visibilitySelect, { target: { value: 'NAMESPACE_ONLY' } })
    expect(screen.getByTestId('plugin-confirm-visibility').textContent)
      .toContain('publish.visibilityOptions.namespaceOnly')

    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))
    await waitForReady(() => expect(screen.getByText('plugin.submit.progress.stage.DRAFT')).toBeTruthy())
    const body = JSON.parse(String(submissionPosts()[0][1]?.body)) as Record<string, unknown>
    expect(body.visibility).toBe('NAMESPACE_ONLY')
  })

  it('renders one footer action, no label/version inputs, and a fixed back target', async () => {
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: 'team-a' })).toBeTruthy())
    expect(within(screen.getByTestId('plugin-submit-footer')).getAllByRole('button'))
      .toHaveLength(1)
    expect(screen.getByTestId('plugin-submit-footer').textContent)
      .toContain('plugin.submit.action.nextHint')

    for (const input of document.querySelectorAll('input')) {
      const identity = ['name', 'id', 'aria-label', 'placeholder']
        .map((attribute) => input.getAttribute(attribute) ?? '')
        .join(' ')
        .toLowerCase()
      expect(identity).not.toMatch(/version|版本/)
      expect(identity).not.toMatch(/label|标签|category/)
    }
    expect(screen.getByTestId('plugin-autoparsed-version').textContent)
      .toContain('plugin.submit.autoParsed.versionPending')

    const back = screen.getByRole('link', { name: 'plugin.submit.back' })
    expect(back.getAttribute('href')).toBe('/dashboard/plugins')
  })

  it('shows the real 202 payload only, without inventing polling data', async () => {
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: 'team-a' })).toBeTruthy())
    fireEvent.change(screen.getByLabelText('plugin.submit.source.npm.name'), { target: { value: '@team/demo' } })
    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))
    await waitForReady(() => expect(screen.getByText('plugin.submit.progress.stage.DRAFT')).toBeTruthy())
    expect(screen.getByText('4242')).toBeTruthy()
    expect(screen.getByText('2000')).toBeTruthy()
    expect(screen.getByText('plugin.submit.progress.receivedHint')).toBeTruthy()
    expect(screen.queryByText('plugin.submit.progress.stage.SCANNING')).toBeNull()
  })
})

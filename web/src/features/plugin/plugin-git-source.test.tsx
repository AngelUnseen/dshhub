/** @vitest-environment jsdom */

import type { ReactNode } from 'react'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { PluginSubmitPage } from '@/pages/dashboard/plugin-submit'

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
  Select: ({ value, onValueChange, children }: { value?: string; onValueChange?: (v: string) => void; children?: ReactNode }) => (
    <select value={value} onChange={(event) => onValueChange?.(event.target.value)}>{children}</select>
  ),
  SelectTrigger: ({ children }: { children?: ReactNode }) => <>{children}</>,
  SelectContent: ({ children }: { children?: ReactNode }) => <>{children}</>,
  SelectItem: ({ value, children }: { value: string; children?: ReactNode }) => <option value={value}>{children}</option>,
  SelectValue: () => null,
}))

function envelope(body: unknown) {
  return { ok: true, status: 200, json: async () => ({ code: 0, msg: 'ok', data: body }) } as unknown as Response
}

const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
  const url = typeof input === 'string' ? input : String(input)
  if (url.endsWith('/api/v1/plugins/market')) return envelope({ uploadSourcesEnabled: true })
  if (url.includes('/api/v1/plugins/git/preflight')) {
    return envelope({
      ok: false,
      checks: { urlParsed: true, hostAllowed: false, dnsSafe: false, handshakeOk: false,
        hostKeyVerified: false, authOk: false, repoExists: false, defaultBranchFound: false },
      resolved: null,
      transport: 'SSH_KEY',
      errorCode: 'PLUGIN_GIT_HOST_NOT_ALLOWED',
    })
  }
  if (url.includes('/api/web/plugins/submissions') && init?.method === 'POST') {
    return envelope({ versionId: 1, status: 'DRAFT', pollAfterMs: 2000 })
  }
  if (url.includes('/api/web/plugins/versions/1/progress')) {
    return envelope({ versionId: 1, status: 'DRAFT', scanAttempt: 0, scanVerdict: null,
      scanWaived: false, publishAttempt: 0, publishError: null })
  }
  throw new Error(`unexpected fetch: ${url}`)
})

function mount() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(<QueryClientProvider client={client}><PluginSubmitPage /></QueryClientProvider>)
}

beforeEach(() => {
  fetchMock.mockClear()
  zipFolder.mockReset()
  capabilities.mockReset()
  capabilities.mockResolvedValue({
    available: true, reasonCode: null,
    namespaces: [{ namespace: 'team-a', kind: 'TEAM', available: true, reasonCode: null }],
  })
  vi.stubGlobal('fetch', fetchMock)
})
afterEach(() => { cleanup(); vi.unstubAllGlobals() })

describe('T14 Git / folder source panels', () => {
  it('git panel exposes exactly one repository input plus a preflight button', async () => {
    mount()
    await waitFor(() => expect(screen.getByRole('option', { name: 'team-a' })).toBeTruthy())
    fireEvent.click(screen.getByRole('tab', { name: 'plugin.submit.source.tab.git' }))
    const panel = screen.getByLabelText('plugin.submit.source.git.url').closest('div')?.parentElement
    expect(panel).toBeTruthy()
    expect(within(panel as HTMLElement).getAllByRole('textbox')).toHaveLength(1)
    for (const input of document.querySelectorAll('input')) {
      const identity = ['name', 'id', 'aria-label', 'placeholder']
        .map((attribute) => input.getAttribute(attribute) ?? '').join(' ').toLowerCase()
      expect(identity).not.toMatch(/path|ref|tag|commit|token|password|credential|子目录|凭据/)
    }
    expect(screen.getByTestId('plugin-git-preflight')).toBeTruthy()
  })

  it('preflight body carries only url and maps the error through the single error-code table', async () => {
    mount()
    await waitFor(() => expect(screen.getByRole('option', { name: 'team-a' })).toBeTruthy())
    fireEvent.click(screen.getByRole('tab', { name: 'plugin.submit.source.tab.git' }))
    fireEvent.change(screen.getByLabelText('plugin.submit.source.git.url'), {
      target: { value: 'git@git.corp:team/dsh-plugin.git' },
    })
    fireEvent.click(screen.getByTestId('plugin-git-preflight'))
    await waitFor(() => expect(screen.getByTestId('plugin-git-preflight-result')).toBeTruthy())
    const calls = fetchMock.mock.calls.filter(([input]) => String(input).includes('/git/preflight'))
    expect(calls).toHaveLength(1)
    expect(JSON.parse(String(calls[0][1]?.body))).toEqual({ url: 'git@git.corp:team/dsh-plugin.git' })
    expect(screen.getByTestId('plugin-git-preflight-result').textContent)
      .toBe('plugin.error.gitHostNotAllowed')
  })

  it('folder packaging joins the same multipart submission chain as zip', async () => {
    const zipped = new File(['zip'], 'folder.zip', { type: 'application/zip' })
    zipFolder.mockResolvedValue(zipped)
    mount()
    await waitFor(() => expect(screen.getByRole('option', { name: 'team-a' })).toBeTruthy())
    fireEvent.click(screen.getByRole('tab', { name: 'plugin.submit.source.tab.folder' }))
    const folderInput = screen.getByLabelText('plugin.submit.source.folder.drop') as HTMLInputElement
    Object.defineProperty(folderInput, 'files', {
      configurable: true,
      value: { 0: new File(['x'], 'package.json'), length: 1, item: () => new File(['x'], 'package.json') },
    })
    fireEvent.change(folderInput, { target: { files: folderInput.files } })
    await waitFor(() => expect(zipFolder).toHaveBeenCalled())
    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))
    await waitFor(() => expect(screen.getByText('plugin.submit.progress.stage.DRAFT')).toBeTruthy())
    const bodies = fetchMock.mock.calls
      .filter(([input, init]) => String(input).includes('/submissions') && init?.method === 'POST')
      .map(([, init]) => init?.body as FormData)
    expect(bodies).toHaveLength(1)
    expect(bodies[0].get('sourceType')).toBe('folder')
    expect(bodies[0].get('package')).toBe(zipped)
  })
})

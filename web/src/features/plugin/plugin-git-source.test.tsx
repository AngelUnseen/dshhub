/** @vitest-environment jsdom */

/**
 * Git / 文件夹来源面板（T14）。
 *
 * 预检端点已经收敛到 `POST /plugins/package-preview`：git 传 `gitUrl`，文件夹在浏览器里打成 ZIP
 * 后与 zip 完全同形。`/plugins/git/preflight` 这个端点在服务端不存在，测试也不再为它留桩。
 */

import type { ReactNode } from 'react'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { PluginPublishPage } from '@/pages/plugins/publish'

const namespaces = vi.hoisted(() => vi.fn())
const zipFolder = vi.hoisted(() => vi.fn())

vi.mock('@/shared/hooks/use-namespace-queries', () => ({
  useMyNamespaces: (...args: unknown[]) => namespaces(...args),
}))
vi.mock('@/features/publish/folder-zip', () => ({ packageFolderAsZip: (...args: unknown[]) => zipFolder(...args) }))
vi.mock('@tanstack/react-router', () => ({
  Link: ({ to, children }: { to: string; children: ReactNode }) => <a href={to}>{children}</a>,
  useSearch: () => ({ namespace: 'team-a' }),
  useNavigate: () => vi.fn(),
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

/** 预检只有一种成功形态（六项包内默认值）；包不合规与请求故障统一走错误信封。 */
type PreviewReply =
  | { kind: 'ok'; body: unknown }
  | { kind: 'error'; status: number; errorCode: string }

const GIT_ERROR: PreviewReply = { kind: 'error', status: 400, errorCode: 'PLUGIN_GIT_HOST_NOT_ALLOWED' }

const GIT_OK: PreviewReply = {
  kind: 'ok',
  body: {
    name: '@team/git-demo',
    displayName: '@team/git-demo',
    description: 'Git 来源的描述',
    shortDescription: '来自仓库包内的一句话简介',
    overview: '# 概览\n\n来自仓库 README。',
    version: '2.0.0',
  },
}

const ZIP_OK: PreviewReply = {
  kind: 'ok',
  body: { ...(GIT_OK.body as Record<string, unknown>), name: '@team/folder-demo' },
}

let previewReply: PreviewReply = GIT_ERROR

const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
  const url = typeof input === 'string' ? input : String(input)
  if (url.includes('/api/web/plugins/package-preview') && init?.method === 'POST') {
    if (previewReply.kind === 'error') {
      const { status, errorCode } = previewReply
      return {
        ok: false,
        status,
        json: async () => ({ code: status, msg: errorCode, errorCode }),
      } as unknown as Response
    }
    return envelope(previewReply.body)
  }
  if (/\/api\/web\/plugins\/[^/]+\/publish$/.test(url) && init?.method === 'POST') {
    return envelope({ versionId: 1, status: 'DRAFT', pollAfterMs: 2000, guidance: null })
  }
  throw new Error(`unexpected fetch: ${url}`)
})

function previewCalls() {
  return fetchMock.mock.calls.filter(([input, init]) => {
    const url = typeof input === 'string' ? input : String(input)
    return url.includes('/plugins/package-preview') && (init as RequestInit | undefined)?.method === 'POST'
  })
}

function mount() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(<QueryClientProvider client={client}><PluginPublishPage /></QueryClientProvider>)
}

beforeEach(() => {
  previewReply = GIT_ERROR
  fetchMock.mockClear()
  zipFolder.mockReset()
  namespaces.mockReset()
  namespaces.mockReturnValue({
    data: [{ slug: 'team-a', displayName: 'Team A' }],
    isPending: false,
    isError: false,
    isSuccess: true,
  })
  vi.stubGlobal('fetch', fetchMock)
})
afterEach(() => { cleanup(); vi.unstubAllGlobals() })

describe('T14 Git / folder source panels', () => {
  it('git panel exposes exactly one repository input plus a resolve button', async () => {
    mount()
    await waitFor(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    fireEvent.click(screen.getByRole('tab', { name: 'plugin.submit.source.tab.git' }))
    const panel = screen.getByLabelText('plugin.submit.source.git.url').closest('div')?.parentElement
    expect(panel).toBeTruthy()
    expect(within(panel as HTMLElement).getAllByRole('textbox')).toHaveLength(1)
    for (const input of document.querySelectorAll('input')) {
      const identity = ['name', 'id', 'aria-label', 'placeholder']
        .map((attribute) => input.getAttribute(attribute) ?? '').join(' ').toLowerCase()
      expect(identity).not.toMatch(/path|ref|tag|commit|token|password|credential|子目录|凭据/)
    }
    expect(screen.getByTestId('plugin-git-resolve')).toBeTruthy()
  })

  it('sends only gitUrl to preview and maps the failure through the single error table', async () => {
    mount()
    await waitFor(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    fireEvent.click(screen.getByRole('tab', { name: 'plugin.submit.source.tab.git' }))
    fireEvent.change(screen.getByLabelText('plugin.submit.source.git.url'), {
      target: { value: 'git@git.corp:team/dsh-plugin.git' },
    })
    fireEvent.click(screen.getByTestId('plugin-git-resolve'))

    await waitFor(() => expect(screen.getByTestId('plugin-git-resolve-error')).toBeTruthy())
    expect(previewCalls()).toHaveLength(1)
    const body = previewCalls()[0][1]?.body as FormData
    // 来源由唯一一个键决定：不再有 `sourceType`。
    expect([...body.keys()]).toEqual(['gitUrl'])
    expect(body.get('gitUrl')).toBe('git@git.corp:team/dsh-plugin.git')
    expect(screen.getByTestId('plugin-git-resolve-error').textContent).toBe('plugin.error.gitHostNotAllowed')
  })

  it('shows the resolved package coordinate after a successful git preview', async () => {
    previewReply = GIT_OK
    mount()
    await waitFor(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    fireEvent.click(screen.getByRole('tab', { name: 'plugin.submit.source.tab.git' }))
    fireEvent.change(screen.getByLabelText('plugin.submit.source.git.url'), {
      target: { value: 'git@git.corp:team/dsh-plugin.git' },
    })
    fireEvent.click(screen.getByTestId('plugin-git-resolve'))

    await waitFor(() => expect(screen.getByTestId('plugin-git-resolve-result')).toBeTruthy())
    // 解析结果行用插值渲染包名与版本；这里的 t 是恒等 mock，只校验该行确实出现。
    expect(screen.getByTestId('plugin-git-resolve-result').textContent).toBe('plugin.submit.source.git.parsed')
    expect(screen.getByTestId('plugin-package-meta').textContent).toContain('@team/git-demo')
  })

  it('surfaces a rejected package as a preview error without a resolved coordinate', async () => {
    // 包不合规已经没有「检查报告」这种成功形态：服务端 400 + 本地化文案。
    previewReply = { kind: 'error', status: 400, errorCode: '' }
    mount()
    await waitFor(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    fireEvent.click(screen.getByRole('tab', { name: 'plugin.submit.source.tab.git' }))
    fireEvent.change(screen.getByLabelText('plugin.submit.source.git.url'), {
      target: { value: 'git@git.corp:team/dsh-plugin.git' },
    })
    fireEvent.click(screen.getByTestId('plugin-git-resolve'))
    // 没有稳定错误码时统一落到「无法读取插件包」这一句，而不是通用兜底文案。
    await waitFor(() => expect(screen.getByTestId('plugin-git-resolve-error').textContent).toBe('plugin.submit.preview.failed'))
    expect(screen.queryByTestId('plugin-git-resolve-result')).toBeNull()
    expect(screen.queryByTestId('plugin-package-meta')).toBeNull()
  })

  it('folder packaging joins the same preview chain as a ZIP', async () => {
    previewReply = ZIP_OK
    const zipped = new File(['zip'], 'folder.zip', { type: 'application/zip' })
    zipFolder.mockResolvedValue(zipped)
    mount()
    await waitFor(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())

    const folderInput = document.querySelector('input[type="file"][multiple]') as HTMLInputElement
    expect(folderInput).toBeTruthy()
    const picked = new File(['{}'], 'package.json')
    Object.defineProperty(folderInput, 'files', { configurable: true, value: [picked] })
    await act(async () => { fireEvent.change(folderInput, { target: { files: folderInput.files } }) })

    await waitFor(() => expect(zipFolder).toHaveBeenCalled())
    await waitFor(() => expect(previewCalls()).toHaveLength(1))
    const body = previewCalls()[0][1]?.body as FormData
    expect([...body.keys()]).toEqual(['file'])
    expect(body.get('file')).toBe(zipped)
  })
})

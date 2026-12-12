/** @vitest-environment jsdom */

import type { ReactNode } from 'react'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { readFileSync } from 'node:fs'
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
  useSearch: () => ({ namespace: 'qa-space' }),
  useNavigate: () => vi.fn(),
}))
vi.mock('react-i18next', async () => ({
  ...await vi.importActual<typeof import('react-i18next')>('react-i18next'),
  useTranslation: () => ({ t: (key: string) => key }),
}))
vi.mock('@/shared/ui/select', () => ({
  normalizeSelectValue: (value?: string | null) => (typeof value === 'string' && value.length > 0 ? value : undefined),
  Select: ({ value, onValueChange, children }: { value?: string; onValueChange?: (v: string) => void; children?: ReactNode }) => (
    <select value={value} onChange={(e) => onValueChange?.(e.target.value)}>{children}</select>
  ),
  SelectTrigger: ({ children }: { children?: ReactNode }) => <>{children}</>,
  SelectContent: ({ children }: { children?: ReactNode }) => <>{children}</>,
  SelectItem: ({ value, children }: { value: string; children: ReactNode }) => <option value={value}>{children}</option>,
  SelectValue: () => null,
}))

function envelope(body: unknown) {
  return { ok: true, status: 200, json: async () => ({ code: 0, msg: 'ok', data: body }) } as unknown as Response
}

/** 预检只有一种成功形态：git 检查失败按 4xx/5xx 信封返回，不再包成 200 + ok=false。 */
function errorEnvelope(status: number, errorCode: string) {
  return {
    ok: false,
    status,
    json: async () => ({ code: status, msg: errorCode, errorCode }),
  } as unknown as Response
}

const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
  const url = typeof input === 'string' ? input : String(input)
  if (url.includes('/api/web/plugins/package-preview') && init?.method === 'POST') {
    return errorEnvelope(502, 'PLUGIN_GIT_AUTH_FAILED')
  }
  if (/\/api\/web\/plugins\/[^/]+\/publish$/.test(url) && init?.method === 'POST') {
    return envelope({ versionId: 1, status: 'DRAFT', pollAfterMs: 2000, guidance: null })
  }
  throw new Error(`unexpected fetch: ${url}`)
})

function mount() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(<QueryClientProvider client={client}><PluginPublishPage /></QueryClientProvider>)
}

beforeEach(() => {
  fetchMock.mockClear()
  namespaces.mockReset()
  zipFolder.mockReset()
  namespaces.mockReturnValue({
    data: [{ slug: 'qa-space', displayName: 'QA Space' }],
    isPending: false,
    isError: false,
    isSuccess: true,
  })
  vi.stubGlobal('fetch', fetchMock)
})
afterEach(() => { cleanup(); vi.unstubAllGlobals() })

describe('T14 QA 独立探针', () => {
  it('Git 来源面板只有一个仓库地址输入框，且全页没有任何禁用字段的输入元素', async () => {
    mount()
    await waitFor(() => expect(screen.getByRole('option', { name: /QA Space/ })).toBeTruthy())
    fireEvent.click(screen.getByRole('tab', { name: 'plugin.submit.source.tab.git' }))
    const urlInput = await waitFor(() => screen.getByLabelText('plugin.submit.source.git.url'))
    // 验收口径针对 Git 来源面板本身（展示名等是全来源共用的普通字段，不在此列）。
    const panel = urlInput.closest('div')?.parentElement as HTMLElement
    expect(panel).toBeTruthy()
    expect(Array.from(panel.querySelectorAll('input'))).toHaveLength(1)

    // 回归保护 8：全页不能出现 path/ref/tag/commit/凭据 等禁用字段的输入元素。
    for (const input of Array.from(document.querySelectorAll('input'))) {
      const identity = ['name', 'id', 'aria-label', 'placeholder']
        .map((attr) => input.getAttribute(attr) ?? '').join(' ').toLowerCase()
      expect(identity).not.toMatch(/path|ref|tag|commit|token|password|credential|子目录|凭据/)
    }
  })

  it('预检请求体只有 gitUrl，且错误经唯一映射表落到 gitAuthFailed', async () => {
    mount()
    await waitFor(() => expect(screen.getByRole('option', { name: /QA Space/ })).toBeTruthy())
    fireEvent.click(screen.getByRole('tab', { name: 'plugin.submit.source.tab.git' }))
    fireEvent.change(screen.getByLabelText('plugin.submit.source.git.url'), {
      target: { value: 'git@git.qa.example:team/plugin.git' },
    })
    fireEvent.click(screen.getByTestId('plugin-git-resolve'))
    await waitFor(() => expect(screen.getByTestId('plugin-git-resolve-error')).toBeTruthy())

    const calls = fetchMock.mock.calls.filter(([input]) => String(input).includes('/plugins/package-preview'))
    expect(calls).toHaveLength(1)
    const body = calls[0][1]?.body as FormData
    // 与技能侧同构：来源由唯一一个键决定，没有 `sourceType`。
    expect([...body.keys()]).toEqual(['gitUrl'])
    expect(body.get('gitUrl')).toBe('git@git.qa.example:team/plugin.git')
    expect(screen.getByTestId('plugin-git-resolve-error').textContent).toBe('plugin.error.gitAuthFailed')
  })
})

describe('T14 i18n 固定文案四语言逐字符比对', () => {
  type L = 'zh' | 'en' | 'ko' | 'ru'
  const LOCALES: L[] = ['zh', 'en', 'ko', 'ru']
  const bundle = (l: L): Record<string, unknown> =>
    JSON.parse(readFileSync(`src/i18n/locales/${l}.json`, 'utf8')) as Record<string, unknown>
  const readPath = (obj: Record<string, unknown>, path: string): unknown =>
    path.split('.').reduce<unknown>((node, seg) =>
      node && typeof node === 'object' && seg in (node as Record<string, unknown>)
        ? (node as Record<string, unknown>)[seg] : undefined, obj)

  const GIT_KEYS = ['gitFieldNotSupported', 'gitHostNotAllowed', 'gitUnreachable',
    'gitAuthFailed', 'gitRepoNotFound', 'gitDefaultBranchMissing', 'gitPackageNotFound']

  it('四语言都存在全部 git 错误键且非空', () => {
    for (const l of LOCALES) {
      for (const key of GIT_KEYS) {
        const value = readPath(bundle(l), `plugin.error.${key}`)
        expect(typeof value, `${l}/${key}`).toBe('string')
        expect((value as string).length).toBeGreaterThan(0)
      }
    }
  })

  it('中文两条固定文案逐字符等于 design 原文', () => {
    const zh = bundle('zh')
    expect(readPath(zh, 'plugin.error.gitFieldNotSupported'))
      .toBe('本期不支持子目录，请将插件包置于仓库根目录')
    expect(readPath(zh, 'plugin.error.gitPackageNotFound'))
      .toBe('仓库根目录必须包含含 DSH 插件声明的 package.json（一个插件一个仓库），请按规范调整仓库结构后重新提交')
  })
})

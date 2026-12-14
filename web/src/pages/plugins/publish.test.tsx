/** @vitest-environment jsdom */

/**
 * 插件提交页（S25）行为契约。
 *
 * 与技能发布页同构：选完来源即解析（preview 不带空间），点「下一步」只是开确认弹窗，
 * 真正的写操作只有一次 `POST /plugins/{ns}/publish`（multipart，重新携带同一份来源）。
 */

import type { ReactNode } from 'react'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { PluginPublishPage } from './publish'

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

const namespaces = vi.hoisted(() => vi.fn())
const navigate = vi.hoisted(() => vi.fn())
const routeSearch = vi.hoisted(() => ({ value: { namespace: 'team-a' } as Record<string, string> }))

vi.mock('@/shared/hooks/use-namespace-queries', () => ({
  useMyNamespaces: (...args: unknown[]) => namespaces(...args),
}))
// 头像编辑器本身由 `features/skill/skill-avatar-editor.test.tsx` 覆盖；这里只验证发布页的门控与提交体。
vi.mock('@/features/skill/skill-avatar-editor', () => ({
  KEEP_AVATAR: { action: 'KEEP', ready: true },
  SkillAvatarEditor: ({ onChange }: { onChange: (value: unknown) => void }) => (
    <>
      <button type="button" onClick={() => onChange({ action: 'REPLACE', ready: false })}>avatar pending</button>
      <button type="button" onClick={() => onChange({ action: 'REPLACE', ready: true, uploadId: 'private-ref' })}>avatar uploaded</button>
      <button type="button" onClick={() => onChange({ action: 'REMOVE', ready: true })}>avatar removed</button>
    </>
  ),
}))
vi.mock('@tanstack/react-router', () => ({
  Link: ({ to, children }: { to: string; children: ReactNode }) => <a href={to}>{children}</a>,
  useSearch: () => routeSearch.value,
  useNavigate: () => navigate,
}))
vi.mock('react-i18next', async () => ({
  ...await vi.importActual<typeof import('react-i18next')>('react-i18next'),
  // 展开 status（结果面板的阶段）与 value（确认弹窗的可见性行），其余键原样回传。
  useTranslation: () => ({
    t: (key: string, options?: Record<string, unknown>) => {
      if (options && typeof options.status === 'string') return `${key}:${options.status}`
      if (options && typeof options.value === 'string') return `${key}:${options.value}`
      return key
    },
  }),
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

/** 预检响应就是包内自带的六个平铺字段：没有报告、没有指纹、没有来源类型。 */
const PREVIEW = {
  name: '@team/demo',
  displayName: '@team/demo',
  description: '包内自带的描述',
  shortDescription: '来自包内的一句话简介',
  overview: '# 概览\n\n来自包内 README。',
  version: '1.2.3',
}
const ACCEPTED = { versionId: 4242, status: 'DRAFT', pollAfterMs: 2000, guidance: null }

const waitForReady: typeof waitFor = (callback, options) => waitFor(callback, { timeout: 5000, ...options })

function envelope(body: unknown, status = 200) {
  return {
    ok: status >= 200 && status < 300,
    status,
    json: async () => ({ code: 0, msg: 'ok', data: body }),
  } as unknown as Response
}

let previewBody: unknown = PREVIEW
/** 预览失败的响应；默认走成功信封，用例按需覆盖成 400。 */
let previewResponse: (() => Response) | null = null
let targetBody: Record<string, unknown> = { id: 1, slug: 'demo', packageName: '@team/demo', avatarUrl: '/avatar.png' }
let publishResponse: () => Response = () => envelope(ACCEPTED, 202)

const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
  const url = typeof input === 'string' ? input : String(input)
  if (url.includes('/api/web/plugins/package-preview') && init?.method === 'POST') {
    return previewResponse ? previewResponse() : envelope(previewBody)
  }
  if (/\/api\/web\/plugins\/[^/]+\/publish$/.test(url) && init?.method === 'POST') {
    return publishResponse()
  }
  if (url.endsWith('/api/web/plugins/team-a/demo/versions/1.0.0/presentation')) {
    return envelope({ shortDescription: '历史自定义简介', overview: '# 历史概览' })
  }
  if (url.endsWith('/api/web/plugins/team-a/demo')) {
    return envelope(targetBody)
  }
  if (url.endsWith('/api/web/plugins/team-a/demo/avatar')) return envelope(null)
  throw new Error(`unexpected fetch: ${url}`)
})

function callsTo(fragment: string) {
  return fetchMock.mock.calls.filter(([input, init]) => {
    const url = typeof input === 'string' ? input : String(input)
    return url.includes(fragment) && (init as RequestInit | undefined)?.method === 'POST'
  })
}

function mount() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <QueryClientProvider client={client}>
      <PluginPublishPage />
    </QueryClientProvider>,
  )
}

function transfer(files: File[]) {
  return { files, items: files.map(file => ({ kind: 'file', type: file.type, getAsFile: () => file })), types: ['Files'] }
}

async function dropTgz(name = 'demo.tgz') {
  const zone = screen.getByRole('button', { name: 'plugin.submit.upload.dragHint' })
  const file = new File(['tgz-bytes'], name, { type: 'application/gzip' })
  await act(async () => { fireEvent.drop(zone, { dataTransfer: transfer([file]) }) })
  return file
}

beforeEach(() => {
  routeSearch.value = { namespace: 'team-a' }
  previewBody = PREVIEW
  previewResponse = null
  targetBody = { id: 1, slug: 'demo', packageName: '@team/demo', avatarUrl: '/avatar.png' }
  publishResponse = () => envelope(ACCEPTED, 202)
  fetchMock.mockClear()
  navigate.mockClear()
  namespaces.mockReset()
  namespaces.mockReturnValue({
    data: [{ slug: 'team-a', displayName: 'Team A' }],
    isPending: false,
    isError: false,
    isSuccess: true,
  })
  vi.stubGlobal('fetch', fetchMock)
})
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('plugin submit page: two-step flow on the preview contract', () => {
  it.each(['avatar uploaded', 'avatar removed'])('saves %s independently without a package or publishing a version', async action => {
    routeSearch.value = { namespace: 'team-a', updatePlugin: 'demo' }
    mount()
    await waitForReady(() => expect(screen.getByRole('button', { name: 'publish.saveAvatar' })).toBeTruthy())
    fireEvent.click(screen.getByRole('button', { name: action }))
    await waitForReady(() => expect((screen.getByRole('button', { name: 'publish.saveAvatar' }) as HTMLButtonElement).disabled).toBe(false))
    fireEvent.click(screen.getByRole('button', { name: 'publish.saveAvatar' }))
    await waitForReady(() => expect(navigate).toHaveBeenCalledWith({ to: '/dashboard/plugins' }))
    const avatarCall = fetchMock.mock.calls.find(([input]) => String(input).endsWith('/demo/avatar'))
    expect(avatarCall?.[1]?.method).toBe(action === 'avatar removed' ? 'DELETE' : 'POST')
    if (action === 'avatar uploaded') expect(JSON.parse(String(avatarCall?.[1]?.body))).toEqual({ uploadId: 'private-ref' })
    expect(callsTo('/publish')).toHaveLength(0)
    expect(callsTo('/package-preview')).toHaveLength(0)
  })

  it('rejects a different plugin package in update mode', async () => {
    routeSearch.value = { namespace: 'team-a', updatePlugin: 'demo' }
    previewBody = { ...PREVIEW, name: '@other/unrelated' }
    mount()
    await dropTgz()
    await waitForReady(() => expect(screen.getByText('plugin.submit.targetMismatch')).toBeTruthy())
    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    expect(screen.queryByTestId('plugin-confirm-dialog')).toBeNull()
    expect(callsTo('/publish')).toHaveLength(0)
  })

  it('requires the short description and overview before confirmation', async () => {
    previewBody = { ...PREVIEW, displayName: 'Demo', shortDescription: '', overview: '' }
    mount()
    await dropTgz()
    await waitForReady(() => expect(screen.getByLabelText('plugin.submit.displayName').getAttribute('disabled')).toBeNull())
    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    expect(screen.queryByTestId('plugin-confirm-dialog')).toBeNull()
    expect(screen.getByLabelText('publish.shortDescription').getAttribute('aria-invalid')).toBe('true')
    expect(screen.getByRole('button', { name: 'publish.overview' })).toBeTruthy()
  })

  it('prefills the overview from the package README instead of leaving the block blank', async () => {
    // 服务端已按「dsh.overview → 根目录 README 正文」回落：README-only 的包不该卡在必填上。
    previewBody = { ...PREVIEW, overview: '# README 概览\n\n来自 README 正文。' }
    mount()
    await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())

    expect(screen.getByText('来自 README 正文。')).toBeTruthy()
    // 简介与概览两块都来自包内，所以「包内内容」标记出现两次。
    expect(screen.getAllByText('publish.form.packageContent')).toHaveLength(2)
    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    expect(screen.getByTestId('plugin-confirm-dialog')).toBeTruthy()
    // 确认弹窗里的一行必须是「按来源解析后的简介」：作者没自定义时就是包内那句，
    // 只看 state `shortDescription`（此时为空串）会让这一行整行消失。
    expect(screen.getByTestId('plugin-confirm-dialog').textContent).toContain(PREVIEW.shortDescription)
  })

  it('shows the reading state while the package is still being parsed', async () => {
    let resolvePreview: (value: Response) => void = () => {}
    previewResponse = (() => new Promise<Response>((resolve) => { resolvePreview = resolve })) as unknown as () => Response
    mount()
    await dropTgz()

    // 解析中先报「正在读取」，而不是先甩一个「暂无详细概览」的空态出去。
    await waitForReady(() => expect(screen.getByText('publish.readingOverview')).toBeTruthy())
    await act(async () => { resolvePreview(envelope(PREVIEW)) })
    await waitForReady(() => expect(screen.queryByText('publish.readingOverview')).toBeNull())
    expect(screen.getByTestId('plugin-package-meta')).toBeTruthy()
  })

  it('accepts the npm pack tarball as the package source', async () => {
    // npm pack 的产物就是 .tgz：平台按字节头认载体，页面不该把 .tgz 挡在门外。
    mount()
    await dropTgz('scb-dshhub-dsh-0.6.4.tgz')

    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())
    expect(screen.getByText('scb-dshhub-dsh-0.6.4.tgz')).toBeTruthy()
    expect(callsTo('/plugins/package-preview')).toHaveLength(1)
  })

  it('refuses a dropped folder and sends nothing to the server', async () => {
    // 「选文件夹」已从插件页移除：拖文件夹必须当场拒绝，而不是打包后传上去再被 lockfile 判成源码树。
    mount()
    const zone = screen.getByRole('button', { name: 'plugin.submit.upload.dragHint' })
    const directoryItem = { kind: 'file', type: '', getAsFile: () => null, webkitGetAsEntry: () => ({ isDirectory: true }) }
    await act(async () => {
      fireEvent.drop(zone, { dataTransfer: { files: [], items: [directoryItem], types: ['Files'] } })
    })

    expect(screen.getByText('plugin.submit.upload.errors.folderNotSupported')).toBeTruthy()
    expect(callsTo('/plugins/package-preview')).toHaveLength(0)
  })

  it('tells the author up front that only a built artifact is accepted', async () => {
    mount()
    // 还没选包就不预判：提示跟着预检结论走，不跟着页面加载走。
    expect(screen.queryByTestId('plugin-build-hint')).toBeNull()
    await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-build-hint')).toBeTruthy())

    const hint = screen.getByTestId('plugin-build-hint')
    // 提示只有一句「先本地 build + package 再上传」，不涉及任何代构建的说法。
    expect(hint.getAttribute('data-build-required')).toBe('false')
    expect(hint.textContent).toContain('plugin.submit.build.artifact.title')
  })

  it('explains an unreadable package document and offers a retry instead of claiming emptiness', async () => {
    previewResponse = () => ({
      ok: false,
      status: 400,
      json: async () => ({ code: 4000, msg: '插件包无效：Missing required file: package.json at root', data: null }),
    } as unknown as Response)
    mount()
    await dropTgz()

    await waitForReady(() => expect(screen.getByText('publish.overviewPreviewUnavailable')).toBeTruthy())
    expect(screen.getByRole('button', { name: 'publish.retryPackagePreview' })).toBeTruthy()
    expect(screen.queryByText('publish.emptyOverview')).toBeNull()
  })

  it('marks custom text as customized and restores the package value on demand', async () => {
    mount()
    await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())
    expect(screen.getAllByText('publish.form.packageContent')).toHaveLength(2)
    expect(screen.queryByRole('button', { name: 'publish.form.restore' })).toBeNull()

    fireEvent.change(screen.getByLabelText('publish.shortDescription'), { target: { value: '作者改过的简介' } })
    expect(screen.getAllByText('publish.form.customized')).toHaveLength(1)
    fireEvent.click(screen.getByRole('button', { name: 'publish.form.restore' }))
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'publish.form.restore' }))

    // 恢复 = 来源切回包内：展示值重新派生，标记也回到「包内内容」。
    await waitForReady(() => expect(screen.getAllByText('publish.form.packageContent')).toHaveLength(2))
    expect(screen.getByLabelText('publish.shortDescription').textContent).toBe(PREVIEW.shortDescription)
    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))
    await waitForReady(() => expect(callsTo('/publish')).toHaveLength(1))
    expect((callsTo('/publish')[0][1]?.body as FormData).get('shortDescription')).toBeNull()
  })

  it('inherits the previous version custom presentation instead of the new package text', async () => {
    routeSearch.value = { namespace: 'team-a', updatePlugin: 'demo' }
    targetBody = {
      id: 1, slug: 'demo', packageName: '@team/demo', avatarUrl: '/avatar.png',
      publishedVersion: { version: '1.0.0' },
    }
    mount()
    // 历史版本的自定义内容先回填，并标记为「已自定义」：换包不会把它冲成新包的包内文案。
    await waitForReady(() => expect((screen.getByLabelText('publish.shortDescription') as HTMLTextAreaElement).value).toBe('历史自定义简介'))
    await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())
    expect((screen.getByLabelText('publish.shortDescription') as HTMLTextAreaElement).value).toBe('历史自定义简介')
    expect(screen.getAllByText('publish.form.customized').length).toBeGreaterThan(0)

    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))
    await waitForReady(() => expect(callsTo('/publish')).toHaveLength(1))
    const body = callsTo('/publish')[0][1]?.body as FormData
    // 继承的内容按显式覆盖提交，新版本才不会丢作者写过的简介与概览。
    expect(body.get('shortDescription')).toBe('历史自定义简介')
    expect(body.get('overview')).toBe('# 历史概览')
    // 更新目标保护：同时带上预期坐标，服务端据此拒绝换包发布。
    expect(body.get('expectedSlug')).toBe('demo')
    expect(body.get('expectedPackageName')).toBe('@team/demo')
  })

  it('preserves custom short descriptions when replacing the package', async () => {
    mount()
    await dropTgz()
    await waitForReady(() => expect(screen.getByLabelText('publish.shortDescription').textContent).toBe(PREVIEW.shortDescription))
    fireEvent.change(screen.getByLabelText('publish.shortDescription'), { target: { value: 'My custom summary' } })
    previewBody = { ...PREVIEW, shortDescription: 'New package summary' }
    const replacement = new File(['replacement'], 'replacement.tgz', { type: 'application/gzip' })
    await act(async () => { fireEvent.change(document.querySelector('input[type="file"]')!, { target: { files: [replacement] } }) })
    await waitForReady(() => expect(screen.getByLabelText('publish.shortDescription').textContent).toBe('My custom summary'))
    expect(screen.getByText('publish.form.customized')).toBeTruthy()
  })
  it('offers the package source only: the Git repository tab stays hidden', async () => {
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    // 平台已改为「只收构建产物」，从仓库地址拿到的源码树注定在提交时被拒，
    // 因此 Git 来源暂时下线：只留插件包文件一个入口。
    expect(screen.getByRole('tab', { name: 'plugin.submit.source.tab.package' })).toBeTruthy()
    expect(screen.queryByRole('tab', { name: 'plugin.submit.source.tab.git' })).toBeNull()
    expect(screen.queryByLabelText('plugin.submit.source.git.url')).toBeNull()
    expect(screen.queryByRole('tab', { name: 'plugin.submit.source.tab.npm' })).toBeNull()
    expect(screen.queryByLabelText('plugin.submit.source.npm.name')).toBeNull()
    // 页头没有返回入口（两页统一「无返回」）。
    expect(screen.queryByRole('link', { name: 'plugin.submit.back' })).toBeNull()
  })

  it('previews a dropped package without any submit call', async () => {
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    const file = await dropTgz()

    await waitForReady(() => expect(callsTo('/plugins/package-preview')).toHaveLength(1))
    const body = callsTo('/plugins/package-preview')[0][1]?.body as FormData
    // 预检契约只有两个键：ZIP 传 `file`、Git 传 `gitUrl`；不再有 `sourceType`/`package`。
    expect([...body.keys()]).toEqual(['file'])
    expect(body.get('file')).toBe(file)
    expect(callsTo('/publish')).toHaveLength(0)

    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta').textContent).toContain('@team/demo'))
    expect(screen.getByTestId('plugin-package-meta').textContent).toContain('1.2.3')
  })

  it('sends zero publish on Next and exactly one on Confirm, carrying the package again', async () => {
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    const dropped = await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())

    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    expect(screen.getByTestId('plugin-confirm-dialog')).toBeTruthy()
    expect(callsTo('/publish')).toHaveLength(0)

    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))
    await waitForReady(() => expect(callsTo('/publish')).toHaveLength(1))
    const [url, init] = callsTo('/publish')[0]
    expect(String(url)).toContain('/plugins/team-a/publish')
    const body = init?.body as FormData
    expect(body.get('sourceType')).toBe('zip')
    expect(body.get('package')).toBe(dropped)
    expect(body.get('visibility')).toBe('PUBLIC')
    expect(body.getAll('confirmWarnings')).toEqual([])
    // 展示三项随受理一起提交：包内自带值作为预填，用户不改就原样回传。
    expect(body.get('displayName')).toBe('@team/demo')
    expect(body.get('shortDescription')).toBeNull()
    expect(body.get('overview')).toBeNull()
    // 头像默认沿用：不传 uploadId，服务端不会动已生效头像。
    expect(body.get('avatarAction')).toBe('KEEP')
    expect(body.get('avatarUploadId')).toBeNull()
  })

  it('blocks Next until the staged avatar finishes, then submits REPLACE with its uploadId', async () => {
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())

    fireEvent.click(screen.getByRole('button', { name: 'avatar pending' }))
    const next = screen.getByTestId('plugin-submit-next')
    expect(next.hasAttribute('disabled')).toBe(true)
    fireEvent.click(next)
    expect(screen.queryByTestId('plugin-confirm-dialog')).toBeNull()
    expect(callsTo('/publish')).toHaveLength(0)

    fireEvent.click(screen.getByRole('button', { name: 'avatar uploaded' }))
    fireEvent.click(next)
    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))
    await waitForReady(() => expect(callsTo('/publish')).toHaveLength(1))
    const body = callsTo('/publish')[0][1]?.body as FormData
    expect(body.get('avatarAction')).toBe('REPLACE')
    expect(body.get('avatarUploadId')).toBe('private-ref')
  })

  it('renders the accepted receipt with the submitted coordinate and no versionId leak', async () => {
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())
    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))

    await waitForReady(() => expect(screen.getByText('plugin.submit.result.accepted.DRAFT.title')).toBeTruthy())
    // 结果面板的文案粒度是「一个状态一条」：DRAFT 有自己的描述，不再把阶段标签拼进通用句。
    expect(screen.getByText('plugin.submit.result.accepted.DRAFT.description')).toBeTruthy()
    // 坐标与技能侧同排版：包名只取主体段，不重复 scope。
    expect(screen.getByTestId('plugin-result-coordinate').textContent).toBe('@team-a/demo · 1.2.3')
    expect(screen.getByRole('button', { name: 'plugin.submit.result.viewVersion' })).toBeTruthy()
    expect(screen.getByRole('button', { name: 'plugin.submit.result.myPlugins' })).toBeTruthy()
    expect(screen.queryByText('4242')).toBeNull()
    expect(screen.queryByText('2000')).toBeNull()
    expect(screen.queryByText('plugin.submit.progress.versionId')).toBeNull()
    expect(screen.queryByText('plugin.submit.progress.pollAfter')).toBeNull()
  })

  it('shows the derived slug coordinate in the confirm dialog, not the scoped package name', async () => {
    // 包名带 scope 与大写：站内坐标统一是派生 slug（与回执、列表、审核页一致），
    // 确认弹窗不能把 `@team/My_Plugin` 原样摆出来当坐标。
    previewBody = { ...PREVIEW, name: '@team/My_Plugin' }
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())
    fireEvent.click(screen.getByTestId('plugin-submit-next'))

    const dialog = screen.getByTestId('plugin-confirm-dialog')
    expect(dialog.textContent).toContain('@team-a/my-plugin@1.2.3')
    expect(dialog.textContent).not.toContain('@team/My_Plugin')
  })

  it('opens the plugin detail for this submission regardless of version status', async () => {
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())
    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))

    await waitForReady(() => expect(screen.getByTestId('plugin-result-coordinate')).toBeTruthy())
    fireEvent.click(screen.getByRole('button', { name: 'plugin.submit.result.viewVersion' }))
    expect(navigate).toHaveBeenCalledWith({
      to: '/plugins/$namespace/$slug',
      params: { namespace: 'team-a', slug: 'demo' },
      search: { version: '1.2.3' },
    })
  })

  it('keeps the accepted receipt for a PUBLISHED status, with the plugin listed wording', async () => {
    publishResponse = () => envelope({ ...ACCEPTED, status: 'PUBLISHED' }, 202)
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())
    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))

    await waitForReady(() => expect(screen.getByText('plugin.submit.result.accepted.PUBLISHED.title')).toBeTruthy())
    expect(screen.getByRole('button', { name: 'plugin.submit.result.viewVersion' })).toBeTruthy()
  })

  it('turns a failed stage into an alert instead of a neutral「已受理」', async () => {
    publishResponse = () => envelope({ ...ACCEPTED, status: 'SCAN_FAILED', guidance: 'RETRY' }, 202)
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())
    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))

    await waitForReady(() => expect(screen.getByText('plugin.submit.result.accepted.SCAN_FAILED.title')).toBeTruthy())
    expect(screen.getByText('plugin.submit.result.accepted.SCAN_FAILED.description')).toBeTruthy()
    expect(screen.getByRole('alert')).toBeTruthy()
    // 与技能侧一致：失败态不再追加「可重试」提示行。
    expect(screen.queryByText('plugin.submit.result.retryHint')).toBeNull()
  })

  it('falls back to the neutral unrecognized wording for an unknown status', async () => {
    publishResponse = () => envelope({ ...ACCEPTED, status: 'SOMETHING_NEW' }, 202)
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())
    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))

    await waitForReady(() => expect(screen.getByText('plugin.submit.result.accepted.unrecognized.title')).toBeTruthy())
    // 原始英文枚举不再摊到用户面前。
    expect(screen.queryByText('SOMETHING_NEW')).toBeNull()
  })

  it('blocks Next with a clickable missing-field summary when the namespace is cleared', async () => {
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())

    const namespaceSelect = document.querySelectorAll('select')[0] as HTMLSelectElement
    fireEvent.change(namespaceSelect, { target: { value: '__select_namespace__' } })

    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    expect(screen.queryByTestId('plugin-confirm-dialog')).toBeNull()
    const alert = await screen.findByText('plugin.submit.action.missingSummary')
    expect(alert).toBeTruthy()
    expect(within(alert.closest('[role="alert"]') as HTMLElement)
      .getByRole('button', { name: 'plugin.submit.namespace.label' })).toBeTruthy()
    expect(callsTo('/publish')).toHaveLength(0)
  })

  it('asks for confirmation when publish reports unconfirmed warnings, then resends them', async () => {
    let attempts = 0
    publishResponse = () => {
      attempts += 1
      if (attempts === 1) {
        return {
          ok: false,
          status: 400,
          json: async () => ({
            code: 4001,
            msg: 'warnings unconfirmed',
            errorCode: 'PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED',
            details: { unconfirmed: ['ENTRY_COUNT_LARGE'] },
          }),
        } as unknown as Response
      }
      return envelope(ACCEPTED, 202)
    }
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())

    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))

    // 提示码只在 publish 阶段下发：漏确认不是失败态，先弹清单。
    await waitForReady(() => expect(screen.getByText('publish.warningConfirmTitle')).toBeTruthy())
    expect(screen.getByText('plugin.submit.warning.ENTRY_COUNT_LARGE')).toBeTruthy()
    expect(document.getElementById('plugin-result-heading')).toBeNull()
    expect(callsTo('/publish')).toHaveLength(1)
    expect((callsTo('/publish')[0][1]?.body as FormData).getAll('confirmWarnings')).toEqual([])

    fireEvent.click(screen.getByRole('button', { name: 'publish.warningConfirmContinue' }))
    await waitForReady(() => expect(callsTo('/publish')).toHaveLength(2))
    const body = callsTo('/publish')[1][1]?.body as FormData
    expect(body.getAll('confirmWarnings')).toEqual(['ENTRY_COUNT_LARGE'])
    await waitForReady(() => expect(screen.getByText('plugin.submit.result.accepted.DRAFT.title')).toBeTruthy())
  })

  it('keeps the confirm dialog visibility line in sync with the submitted body', async () => {
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())

    const visibilitySelect = document.querySelectorAll('select')[1] as HTMLSelectElement
    fireEvent.change(visibilitySelect, { target: { value: 'NAMESPACE_ONLY' } })

    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    expect(screen.getByTestId('plugin-confirm-dialog').textContent)
      .toContain('publish.confirmVisibilityLine:publish.visibilityOptions.namespaceOnly')

    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))
    await waitForReady(() => expect(callsTo('/publish')).toHaveLength(1))
    const body = callsTo('/publish')[0][1]?.body as FormData
    expect(body.get('visibility')).toBe('NAMESPACE_ONLY')
  })

  it('says「仅登录用户可见」in the confirm dialog for a GLOBAL space, matching the settings panel', async () => {
    namespaces.mockReturnValue({
      data: [{ slug: 'team-a', displayName: 'Team A', type: 'GLOBAL' }],
      isPending: false,
      isError: false,
      isSuccess: true,
    })
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())

    const visibilitySelect = document.querySelectorAll('select')[1] as HTMLSelectElement
    fireEvent.change(visibilitySelect, { target: { value: 'NAMESPACE_ONLY' } })
    fireEvent.click(screen.getByTestId('plugin-submit-next'))

    expect(screen.getByTestId('plugin-confirm-dialog').textContent)
      .toContain('publish.confirmVisibilityLine:publish.visibilityOptions.loggedInUsersOnly')
  })

  it('routes a version conflict to the dedicated panel with the package-replace action', async () => {
    publishResponse = () => ({
      ok: false,
      status: 409,
      json: async () => ({ code: 4090, msg: 'conflict', errorCode: 'PLUGIN_CONFLICT_VERSION_EXISTS' }),
    } as unknown as Response)
    mount()
    await waitForReady(() => expect(screen.getByRole('option', { name: /Team A/ })).toBeTruthy())
    await dropTgz()
    await waitForReady(() => expect(screen.getByTestId('plugin-package-meta')).toBeTruthy())
    fireEvent.click(screen.getByTestId('plugin-submit-next'))
    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))

    // 与技能侧同构：版本冲突有自己的标题与唯一动作，不再是通用错误面板 + 重试。
    await waitForReady(() => expect(screen.getByText('plugin.submit.result.version-conflict.title')).toBeTruthy())
    expect(screen.queryByText('PLUGIN_CONFLICT_VERSION_EXISTS')).toBeNull()
    expect(screen.getByRole('button', { name: 'plugin.submit.result.replacePackage' })).toBeTruthy()
  })

  it('shows the server own reason when a package has to be built first', async () => {
    // 这条码的原因是逐包的（缺哪个入口、是不是 pnpm 工程），码表只能写通用句：
    // 展示服务端原文，作者才知道该改 package.json 还是该本地构建后重传。
    const reason = '这个包无法在服务端构建：the declared entry lib/index.js is missing, and package.json declares no build script。请在本地构建后上传构建产物。'
    previewResponse = () => ({
      ok: false,
      status: 400,
      json: async () => ({
        code: 4000,
        msg: reason,
        errorCode: 'PLUGIN_PACKAGE_BUILD_REQUIRED',
        details: { reason },
      }),
    } as unknown as Response)
    mount()
    await dropTgz()

    await waitForReady(() => expect(screen.getByText(reason)).toBeTruthy())
    // 码表那句不再并排出现：同一件事说两遍，作者会以为是两个问题。
    expect(screen.queryByText('plugin.error.buildRequired')).toBeNull()
  })

  it('shows the server wording when a package is rejected without a stable code', async () => {
    // 服务端只回 msg 时，这句话是作者唯一能看到的真实原因
    // （缺 package.json / JSON 语法错 / 没写 dsh.bundle 都能靠它区分）。
    previewResponse = () => ({
      ok: false,
      status: 400,
      json: async () => ({ code: 4000, msg: '插件包无效：Missing required file: package.json at root', data: null }),
    } as unknown as Response)
    mount()
    await dropTgz()

    await waitForReady(() => expect(
      screen.getByText('插件包无效：Missing required file: package.json at root'),
    ).toBeTruthy())
  })

  it('falls back to the standard sentence when the rejection carries no message', async () => {
    // 没有 msg 时 `message` 会被填成 `HTTP 400`，那是传输层占位符，不能当原因展示。
    previewResponse = () => ({
      ok: false,
      status: 400,
      json: async () => ({ code: 4000, msg: '', data: null }),
    } as unknown as Response)
    mount()
    await dropTgz()

    await waitForReady(() => expect(screen.getByText('plugin.submit.preview.failed')).toBeTruthy())
    expect(screen.queryByText('HTTP 400')).toBeNull()
  })

  it('shows the forbidden alert and hides the footer when the prefilled space is not mine', async () => {
    namespaces.mockReturnValue({
      data: [{ slug: 'my-space', displayName: 'My Space' }],
      isPending: false,
      isError: false,
      isSuccess: true,
    })
    mount()
    await waitForReady(() => expect(screen.getByText('plugin.pages.spaceUnavailable')).toBeTruthy())
    expect(callsTo('/package-preview')).toHaveLength(0)
    expect(callsTo('/publish')).toHaveLength(0)
  })
})

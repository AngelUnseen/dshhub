/** @vitest-environment jsdom */
import { type ReactNode } from 'react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { fetchJson } from '@/api/client'
import { base, listUrl } from './api'
import { bounds } from './filters'
import { DshAuditList } from './list'
import { DshAuditDetail } from './detail'
import { recordedPatch } from './inspector'
import { excerpt } from './trajectory-table'

vi.mock('@tanstack/react-router', () => ({
  useParams: () => ({ id: '42' }),
  Link: ({ children }: { children: ReactNode }) => <a>{children}</a>,
}))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('@/api/client', () => ({
  authApi: { getMe: vi.fn() },
  fetchJson: vi.fn(),
  buildApiUrl: (s: string) => s,
  getCsrfHeaders: () => ({ 'X-XSRF-TOKEN': 'test' }),
  ApiError: class extends Error {},
}))

const request = vi.mocked(fetchJson)
const path = base + '/42'
const failed = {
  sessionId: 'external',
  userName: 'Alice',
  userId: 'uid-99',
  parseStatus: 'FAILED',
  parseError: 'bad archive',
  archiveAvailable: true,
  totalTokens: 12345,
  sessionObjectKey: 'private.zip',
}
const frame = (type: string, data: unknown = {}, time?: string) => ({ type, data, ...(time ? { time } : {}) })
const user = (text: string) => frame('user/message', { text, source: { kind: 'user' } })
const assistant = (text: string) => frame('assistant/message', { message: { content: [{ type: 'text', text }] } })
function mockStream(events: ReturnType<typeof frame>[]) {
  request.mockImplementation(async (url) => {
    if (url === path) return { ...failed, parseStatus: 'PARSED' }
    if (url === path + '/event-stream') return { events }
    return {}
  })
}
function mount(role = 'AUDITOR') {
  const client = new QueryClient()
  client.setQueryData(['auth', 'me'], { userId: 'u', platformRoles: [role] })
  render(
    <QueryClientProvider client={client}>
      <DshAuditDetail />
    </QueryClientProvider>,
  )
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  request.mockReset()
})

describe('audit filters', () => {
  it('preserves repeated string IDs and open local time bounds', () => {
    const filter = bounds({ preset: 'custom', start: '2026-12-28T13:05' })
    const params = new URL(listUrl({ ...filter, userId: ['u&1', '002'], page: 0 }), 'https://example.org')
      .searchParams
    expect(params.getAll('userId')).toEqual(['u&1', '002'])
    expect(params.get('sessionStartFrom')).toBe(new Date(2026, 11, 28, 13, 5).toISOString())
    expect(params.has('sessionStartTo')).toBe(false)
    expect(params.get('page')).toBe('0')
  })
  it('distinguishes local midnight from the last 24 hours', () => {
    const now = new Date(2026, 11, 28, 16)
    expect(bounds({ preset: 'today' }, now).sessionStartFrom).toBe(new Date(2026, 11, 28).toISOString())
    expect(bounds({ preset: 'day' }, now).sessionStartFrom).toBe(new Date(+now - 86400000).toISOString())
  })
  it('bounds only the ledger excerpt', () => {
    expect(excerpt('**hello**\n[there](https://example.org)')).toBe('hello there')
    expect(excerpt('x'.repeat(4000))).toBe('x'.repeat(512) + '…')
  })
})

describe('session audit', () => {
  it('searches and pages through user options independently of session rows', async () => {
    request.mockImplementation(async (url) => {
      if (!String(url).startsWith('/api/v1/admin/users/options?')) {
        return { items: [{ id: 42, displayTitle: 'Demo', userName: 'Bob', userId: 'uid-88' }], total: 1 }
      }
      const params = new URL(String(url), 'https://example.org').searchParams
      if (params.get('q') !== 'Ali') return { items: [] }
      return params.get('page') === '0'
        ? { items: [{ userName: 'Alia', userId: 'uid-77' }], hasNext: true }
        : { items: [{ userName: 'Alice', userId: 'uid-99', avatarUrl: '/alice.png' }], hasNext: false }
    })
    const client = new QueryClient()
    client.setQueryData(['auth', 'me'], { userId: 'u', platformRoles: ['AUDITOR'] })
    render(<QueryClientProvider client={client}><DshAuditList /></QueryClientProvider>)
    await screen.findByText('Demo')
    fireEvent.click(screen.getByText('anyUser'))
    fireEvent.change(screen.getByLabelText('findUser'), { target: { value: 'Ali' } })
    fireEvent.click(await screen.findByText('moreUsers'))
    const option = await screen.findByRole('checkbox', { name: 'Alice' })
    const avatar = option.closest('label')!.querySelector('img')!
    expect(avatar.getAttribute('src')).toBe('/alice.png')
    fireEvent.error(avatar)
    expect(option.closest('label')?.textContent).toBe('AAlice')
    expect(document.body.textContent).not.toContain('uid-99')
    fireEvent.click(option)
    fireEvent.keyDown(screen.getByLabelText('findUser'), { key: 'Escape' })
    fireEvent.click(screen.getByText('query'))
    await waitFor(() => expect(request.mock.calls.some(([url]) => String(url).includes('userId=uid-99'))).toBe(true))
  })
  it('keeps only the view link on each row and clears an empty search', async () => {
    request.mockImplementation(async (url) => String(url).includes('q=none')
      ? { items: [], total: 0 }
      : { items: [{ id: 42, displayTitle: 'Demo', sessionId: 'external' }], total: 1 })
    const client = new QueryClient()
    client.setQueryData(['auth', 'me'], { userId: 'u', platformRoles: ['AUDITOR'] })
    render(<QueryClientProvider client={client}><DshAuditList /></QueryClientProvider>)
    const title = await screen.findByText('Demo')
    expect(title.closest('a')).toBeNull()
    expect(title.closest('tr')?.querySelectorAll('a,button')).toHaveLength(1)
    expect(screen.getByText('view').closest('a')).toBeTruthy()
    fireEvent.change(screen.getByLabelText('search'), { target: { value: 'none' } })
    fireEvent.click(screen.getByText('query'))
    fireEvent.click(await screen.findByText('clearFilters'))
    expect(await screen.findByText('Demo')).toBeTruthy()
    expect((screen.getByLabelText('search') as HTMLInputElement).value).toBe('')
  })
  it('shares one complete stream across chat, trajectory and raw inspection', async () => {
    mockStream([
      frame('turn/start', { turn: 5 }), user('first'), frame('turn/end'),
      frame('turn/start', { turn: 8 }), user('second'), frame('tool/call', {
        name: 'read_file', callId: 'c', arguments: { file: 'redacted' },
      }), frame('turn/end'),
    ])
    mount()
    await screen.findByText('second')
    expect(screen.getByText('first')).toBeTruthy()
    expect(screen.queryByText('more')).toBeNull()
    fireEvent.click(screen.getByText('trajectory'))
    fireEvent.click(await screen.findByText('read_file'))
    fireEvent.click(await screen.findByRole('tab', { name: 'args' }))
    expect(screen.getByRole('tabpanel', { name: 'args' }).textContent).toContain('redacted')
    fireEvent.click(screen.getByText('conversation'))
    expect(request.mock.calls.filter(([url]) => String(url).endsWith('/event-stream'))).toHaveLength(1)
    expect(request.mock.calls.some(([url]) => /trajectory|conversation|turnLimit/.test(String(url)))).toBe(false)
  })
  it('copies only the selected message text, preserving Markdown', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', Object.create(navigator, { clipboard: { value: { writeText } } }))
    mockStream([frame('turn/start', { turn: 1 }), user('redacted question'),
      frame('assistant/message', { message: { content: [
        { type: 'text', text: '**reply**' }, { type: 'reasoning', text: 'private reasoning' },
        { type: 'text', text: ' second block' },
      ] } }), frame('turn/end')])
    mount()
    await screen.findByText('reply')
    const buttons = screen.getAllByRole('button', { name: 'copyButton.copy' })
    expect(buttons).toHaveLength(2)
    fireEvent.click(buttons[0])
    fireEvent.click(buttons[1])
    await waitFor(() => expect(writeText.mock.calls).toEqual([['redacted question'], ['**reply** second block']]))
    expect(screen.getAllByRole('button', { name: 'copyButton.copied' })).toHaveLength(2)
  })
  it('filters records by source and navigates between a tool, its assistant and request', async () => {
    mockStream([
      frame('turn/start', { turn: 1 }), frame('user/message', { text: 'question', source: { kind: 'editor' } }),
      frame('step/start', { step: 1 }), frame('request/header', { options: { model: 'test-model' } }),
      assistant('reply'), frame('tool/call', { callId: 'c', name: 'read_file' }),
      frame('tool/result', { message: { source: { callId: 'c' }, content: 'found' } }),
    ])
    mount()
    fireEvent.click(await screen.findByText('trajectory'))
    const search = await screen.findByRole('searchbox')
    fireEvent.change(search, { target: { value: 'editor' } })
    expect(document.querySelectorAll('[data-search-match="true"]')).toHaveLength(1)
    expect(document.querySelector('[data-search-match="false"]')).toBeTruthy()
    expect(screen.getByText('question')).toBeTruthy()
    expect(screen.queryByText('read_file')).toBeNull()
    fireEvent.change(search, { target: { value: '' } })
    expect(document.querySelector('[data-search-match]')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'collapseCalls' }))
    expect(screen.queryByText('read_file')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'expandCalls' }))
    fireEvent.click(screen.getByText('read_file'))
    fireEvent.click(await screen.findByText('assistantMessage'))
    await screen.findAllByText('reply')
    fireEvent.click(screen.getByText('requestNo'))
    expect(await screen.findByRole('tab', { name: 'options' })).toBeTruthy()
  })
  it('retains archive access without exposing keys, reparse or untrusted usage to auditors', async () => {
    request.mockResolvedValue(failed)
    mount()
    await screen.findByText('bad archive')
    expect(screen.getByText('Alice')).toBeTruthy()
    expect(document.body.textContent).not.toContain('uid-99')
    expect(screen.getByText('archive').getAttribute('href')).toBe(path + '/archive')
    expect(screen.queryByText('reparse')).toBeNull()
    expect(document.body.textContent).not.toContain('private.zip')
    expect(document.body.textContent).not.toContain((12345).toLocaleString())
    fireEvent.click(screen.getByText('trajectory'))
    expect(request).toHaveBeenCalledTimes(1)
  })
  it('posts reparse with CSRF and refreshes metadata and projections', async () => {
    request
      .mockResolvedValueOnce(failed)
      .mockResolvedValueOnce({ parseStatus: 'PARSED' })
      .mockResolvedValueOnce({ ...failed, parseStatus: 'PARSED' })
      .mockResolvedValue({})
    mount('SUPER_ADMIN')
    fireEvent.click(await screen.findByText('reparse'))
    await screen.findByText('PARSED')
    expect(request).toHaveBeenCalledWith(path + '/reparse', { method: 'POST', headers: { 'X-XSRF-TOKEN': 'test' } })
    await waitFor(() =>
      expect(request.mock.calls.some(([url]) => String(url).includes('/event-stream'))).toBe(true),
    )
  })
  it('renders inbox-woken notifications as turn trigger cards instead of user bubbles', async () => {
    mockStream([
      frame('turn/start', { turn: 1 }),
      frame('agent/inbox/spliced', { target: 'next-turn', start: 0, inserted: [{ id: 'n1', source: { kind: 'schedule' } }] }),
      frame('agent/inbox/spliced', { target: 'next-turn', start: 0, removedCount: 1, inserted: [] }),
      frame('user/message', { id: 'n1', source: { kind: 'schedule' }, text: 'job body' }),
      assistant('job reply'), frame('turn/end'), frame('turn/start', { turn: 2 }),
      user('user question'), assistant('partial reply'), frame('turn/end', { reason: { kind: 'error' } }),
    ])
    mount()
    const trigger = await screen.findByRole('button', { name: /triggerSchedule/ })
    expect(screen.queryByText('job body')).toBeNull()
    fireEvent.click(trigger)
    expect(screen.getByText('notify')).toBeTruthy()
    expect(screen.getByText('job body')).toBeTruthy()
    expect(screen.getByText('user question')).toBeTruthy()
    expect(screen.getByText('processFailed')).toBeTruthy()
  })
  it('folds runtime, skill and time context into the process group like DSH chat', async () => {
    mockStream([
      frame('turn/start', { turn: 1 }),
      frame('user/message', { source: { kind: 'runtime-context', form: 'snapshot' }, text: 'runtime body' }),
      frame('user/message', { source: { kind: 'skill-catalog', form: 'catalog' }, text: 'skill body' }),
      frame('user/message', { source: { kind: 'time-context', form: 'snapshot' }, text: 'time body' }),
      assistant('reply'), frame('turn/end'),
    ])
    mount()
    await screen.findByText('reply')
    expect(screen.queryByText('contextInjection')).toBeNull()
    expect(screen.queryByText('runtime body')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: /completed/ }))
    const group = await screen.findByText('activities.context')
    expect(group.closest('details')?.open).toBe(false)
    fireEvent.click(group)
    const rows = screen.getAllByText('contextInjection')
    expect(rows).toHaveLength(3)
    expect(screen.getByText('runtime-context')).toBeTruthy()
    expect(screen.getByText('skill-catalog')).toBeTruthy()
    expect(screen.getByText('time-context')).toBeTruthy()
    fireEvent.click(rows[0])
    expect(screen.getByText('runtime body')).toBeTruthy()
    fireEvent.click(rows[1])
    expect(screen.getByText('skill body')).toBeTruthy()
    fireEvent.click(rows[2])
    expect(screen.getByText('time body')).toBeTruthy()
    fireEvent.click(screen.getByText('trajectory'))
    fireEvent.click(await screen.findByText('runtime body'))
    expect(await screen.findByRole('tab', { name: 'source' })).toBeTruthy()
    fireEvent.click(screen.getByRole('tab', { name: 'source' }))
    expect(screen.getByRole('tabpanel', { name: 'source' }).textContent).toContain('runtime-context')
  })
  it('renders DSH context forms, notice summaries and hides raw text of structured forms', async () => {
    mockStream([
      frame('turn/start', { turn: 1 }),
      frame('user/message', { source: { kind: 'subagent-settled', form: 'notice', summary: 'short notice' },
        content: [{ type: 'text', text: 'notice detail' }] }),
      frame('user/message', { source: { kind: 'runtime-context', form: 'snapshot',
        sections: [{ name: 'Session', text: 'section body' }] }, content: [{ type: 'text', text: 'raw snapshot text' }] }),
      frame('user/message', { source: { kind: 'skill-catalog', form: 'catalog',
        entries: [{ name: 'demo', description: 'demo desc' }] }, content: [{ type: 'text', text: 'raw catalog text' }] }),
      frame('user/message', { source: { kind: 'agent-instructions', form: 'instructions', baseline: true,
        changes: [{ action: 'set', path: 'AGENTS.md' }] }, content: [{ type: 'text', text: 'instruction text' }] }),
      frame('user/message', { source: { kind: 'session-reference', form: 'recall',
        references: [{ label: 'Prior session', retainedMessages: 3, omittedMessages: 2, truncated: true }] },
        content: [{ type: 'text', text: 'recall text' }] }),
      assistant('reply'), frame('turn/end'),
    ])
    mount()
    await screen.findByText('reply')
    fireEvent.click(screen.getByRole('button', { name: /completed/ }))
    fireEvent.click(await screen.findByText('activities.context'))
    expect(screen.getByText('short notice')).toBeTruthy()
    expect(screen.getByText('notice detail')).toBeTruthy()
    expect(screen.getByText('section body')).toBeTruthy()
    expect(screen.getByText('contextSnapshotSupersedes')).toBeTruthy()
    expect(screen.getByText('demo')).toBeTruthy()
    expect(screen.getByText('demo desc')).toBeTruthy()
    expect(screen.getAllByText('AGENTS.md')).toHaveLength(2)
    expect(screen.getByText('contextInstructionsLoaded')).toBeTruthy()
    expect(screen.getAllByText('Prior session')).toHaveLength(2)
    expect(screen.getByText('contextRecallCounts')).toBeTruthy()
    expect(screen.getByText('contextRecallTruncated')).toBeTruthy()
    expect(screen.queryByText('raw snapshot text')).toBeNull()
    expect(screen.queryByText('raw catalog text')).toBeNull()
  })
  it('warns on token truncation and exposes failed requests even without a reply', async () => {
    mockStream([
      frame('turn/start', { turn: 1 }), frame('step/start', { step: 1 }), assistant('partial'),
      frame('step/end'), frame('turn/end', { reason: { kind: 'max-tokens' } }),
      frame('turn/start', { turn: 2 }), frame('step/start', { step: 1 }), frame('step/end'),
      frame('turn/end', { reason: { kind: 'error', error: { code: 'E1', message: 'failed request' } } }),
    ])
    mount()
    expect(await screen.findByText('tokenLimit')).toBeTruthy()
    expect(screen.getByText('E1 · failed request')).toBeTruthy()
    fireEvent.click(screen.getByText('trajectory'))
    fireEvent.click(screen.getAllByRole('button', { name: 'requestNo' }).at(-1)!)
    expect(await screen.findByRole('tab', { name: 'usage' })).toBeTruthy()
  })
  it('renders stopped turns with neutral process row and collapsed process group like harness', async () => {
    mockStream([
      frame('turn/start', { turn: 1 }), user('测试'),
      frame('tool/call', { callId: 'a', name: 'bash' }), frame('tool/call', { callId: 'b', name: 'read_file' }),
      frame('turn/end', { reason: { kind: 'aborted' } }),
    ])
    mount()
    const stopped = await screen.findByText('stopped')
    expect(stopped.className).not.toContain('text-destructive')
    expect(stopped.closest('button')?.disabled).toBe(true)
    const group = screen.getByText('processJoinTwo')
    expect(group.closest('details')?.open).toBe(false)
    expect(screen.getByText('bash').closest('details')?.open).toBe(false)
    fireEvent.click(group)
    expect(group.closest('details')?.open).toBe(true)
    expect(screen.getByText('bash')).toBeTruthy()
    expect(screen.getByText('read_file')).toBeTruthy()
  })
  it('keeps replies between process groups and opens usage without fetching the session again', async () => {
    mockStream([
      frame('turn/start', { turn: 1 }), user('investigate'), frame('step/start', { step: 1 }),
      frame('assistant/message', { usage: { inputTokens: 0, outputTokens: 42, totalTokens: 42 }, message: { content: [
        { type: 'reasoning', text: 'check logs' }, { type: 'text', text: 'opening logs' },
        { type: 'tool-call', name: 'read_file', id: 'a' },
      ] } }),
      frame('tool/call', { callId: 'a', name: 'read_file' }),
      frame('tool/result', { message: { toolCallId: 'a', isError: true, content: 'missing log' } }),
      frame('step/end'), frame('step/start', { step: 2 }),
      frame('assistant/message', { text: 'no logs', usage: { inputTokens: 0, outputTokens: 0, totalTokens: 0 } }),
      frame('step/end'), frame('turn/end'),
    ])
    mount()
    await screen.findByText('opening logs')
    expect(screen.getByText('no logs')).toBeTruthy()
    expect(screen.queryByText('activities.thinking')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: /completed/ }))
    const rows = ['activities.thinking', 'opening logs', 'activities.read', 'no logs'].map(label => screen.getByText(label))
    rows.slice(1).forEach((row, i) => {
      expect(rows[i].compareDocumentPosition(row) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
    })
    fireEvent.click(rows[2])
    fireEvent.click(screen.getByText('read_file'))
    expect(screen.getByText('missing log').closest('details')?.open).toBe(true)
    fireEvent.click(screen.getByRole('button', { name: /completed/ }))
    expect(screen.queryByText('read_file')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: /tokens 42 tok/ }))
    expect(await screen.findByRole('dialog', { name: 'tokens' })).toBeTruthy()
    fireEvent.keyDown(document, { key: 'Escape' })
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(request.mock.calls.filter(([url]) => url === path)).toHaveLength(1)
  })
  it('maps v4 attachment IDs to unique archive paths without matching names', async () => {
    const hash = 'a'.repeat(64)
    const other = 'b'.repeat(64)
    const photo = 'media/sha256:' + hash + '.png'
    const pdf = 'files/bb/' + other + '/report.pdf'
    request.mockImplementation(async url => url === path ? { ...failed, parseStatus: 'PARSED' } : {
      attachments: [{ entryPath: photo, mediaType: 'image/png' }, { entryPath: pdf }],
      events: [frame('turn/start'), frame('user/message', { source: { kind: 'user' }, content: [
        { type: 'image', attachment: { attachmentId: 'sha256:' + hash, name: 'image.png' } },
        { type: 'attachment', attachment: { attachmentId: 'sha256:' + other, name: 'report.pdf' } },
      ] }), assistant('answer'), frame('turn/end')],
    })
    mount()
    const picture = await screen.findByRole('img', { name: 'image.png' })
    expect(picture.getAttribute('src')).toBe(path + '/attachments/preview?entryPath=' + encodeURIComponent(photo))
    expect(screen.queryByText(/unlinkedFiles/)).toBeNull()
    expect(screen.getByText('report.pdf')).toBeTruthy()
  })

  it('resolves explicit paths only and opens a keyboard navigable image viewer', async () => {
    const attachments = ['media/one.png', 'media/two.png'].map(entryPath => ({
      entryPath, fileName: entryPath.split('/')[1], mediaType: 'image/png', sizeBytes: 10,
    }))
    request.mockImplementation(async url => url === path ? { ...failed, parseStatus: 'PARSED' } : {
      attachments, events: [
        frame('turn/start', { turn: 0 }),
        frame('user/message', { source: { kind: 'user' }, content: [
          { type: 'image', attachment: { entryPath: 'media/one.png' } },
          { type: 'attachment', name: 'two.png' },
          { type: 'image', path: 'media/missing.png' },
        ] }),
        assistant('answer'), frame('turn/end'),
      ],
    })
    mount()
    const picture = await screen.findByRole('img', { name: 'one.png' })
    expect(picture.getAttribute('src')).toBe(path + '/attachments/preview?entryPath=media%2Fone.png')
    expect(screen.getByText(/unlinkedFiles/).textContent).toContain('(1)')
    expect(screen.getByText(/unresolvedFile/)).toBeTruthy()
    expect(screen.getByText(/missingFile/)).toBeTruthy()
    fireEvent.click(picture)
    const dialog = await screen.findByRole('dialog')
    fireEvent.keyDown(dialog, { key: 'ArrowRight' })
    expect(dialog.querySelector('img')?.alt).toBe('two.png')
    fireEvent.keyDown(document, { key: 'Escape' })
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    fireEvent.error(picture)
    fireEvent.click(screen.getByText(/previewFailed/))
    expect(screen.getByRole('img', { name: 'one.png' })).toBeTruthy()
  })

  it('retries the projection without re-auditing detail and encodes attachment paths', async () => {
    let reads = 0
    request.mockImplementation(async (url) => {
      if (url === path) return { ...failed, parseStatus: 'PARSED' }
      if (++reads === 1) throw new Error()
      return { attachmentsMissing: true, attachments: [{ entryPath: 'media/a & b#1', fileName: 'test', sizeBytes: 100 }], events: [
        frame('turn/start', { turn: 0 }), user('question'),
        { ...frame('step/start', { step: 1 }), time: '2026-01-01T00:00:00Z' },
        { ...assistant('reply'), time: '2026-01-01T00:00:01Z' }, frame('turn/end'),
      ] }
    })
    mount()
    fireEvent.click(await screen.findByText('retry'))
    await screen.findByText('reply')
    fireEvent.click(screen.getByRole('button', { name: 'scale' }))
    expect(screen.getByText('llm')).toBeTruthy()
    fireEvent.keyDown(document, { key: 'Escape' })
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    fireEvent.mouseEnter(screen.getByRole('button', { name: 'turn' }))
    expect(screen.getByRole('tooltip').textContent).toContain('reply')
    expect(request.mock.calls.filter(([url]) => url === path)).toHaveLength(1)
    expect(screen.queryByRole('tab', { name: 'attachments' })).toBeNull()
    fireEvent.click(screen.getByText(/unlinkedFiles/))
    expect(await screen.findByText('missingFiles')).toBeTruthy()
    const href = screen.getByText('download').getAttribute('href')
    expect(href).toBe(path + '/attachments/download?entryPath=media%2Fa+%26+b%231')
  })

  it('omits non-trajectory session events and chat-only rows like DSH Trajectory', async () => {
    mockStream([
      frame('permission/preset'), frame('sandbox/mode'), frame('approval/policy'),
      frame('turn/start', { turn: 1 }), user('hello'),
      frame('job/registered'), frame('job/settled'), frame('approval/asked'), frame('approval/decided'),
      frame('session/title'), frame('request/context'), frame('todo/write'),
      frame('command/run', { name: 'compact', args: '/compact' }), frame('command/done', { name: 'compact' }),
      frame('step/start', { step: 1 }), frame('llm/retry', { failure: { message: 'temporary' } }),
      assistant('answer'), frame('step/end'), frame('turn/end'),
    ])
    mount()
    await screen.findByText('hello')
    fireEvent.click(screen.getByText('trajectory'))
    expect(await screen.findByText('answer')).toBeTruthy()
    expect(screen.queryByText('unknownEvent')).toBeNull()
    for (const text of ['job/registered', 'approval/asked', 'session/title', 'request/context', 'sandbox/mode',
      'todo/write', '/compact', 'temporary']) {
      expect(screen.queryByText(text)).toBeNull()
    }
    expect(screen.getAllByRole('button', { name: 'requestNo' })).toHaveLength(1)
    expect(request.mock.calls.filter(([url]) => String(url).endsWith('/event-stream'))).toHaveLength(1)
  })

  it('aligns event detail tabs with DSH trajectory detailTabs', async () => {
    mockStream([
      frame('system/message', { message: { content: [{ type: 'text', text: 'system rules' }] } }),
      frame('turn/start', { turn: 1 }), user('question'),
      frame('step/start', { step: 1 }), frame('request/header', { options: { model: 'test' }, systemPrompt: 'system rules' }),
      assistant('reply'),
      frame('tool/call', { callId: 'c', name: 'read_file', arguments: { path: 'a.ts' } }),
      frame('tool/result', { callId: 'c', result: 'ok' }),
      frame('step/end'), frame('turn/end'),
      frame('compaction/start', { compactionId: 'k' }),
      frame('compaction/summary', { compactionId: 'k', summary: [{ type: 'text', text: 'summary text' }] }),
      frame('compaction/end', { compactionId: 'k' }),
    ])
    mount()
    fireEvent.click(await screen.findByText('trajectory'))
    const tabNames = () => screen.getAllByRole('tab').map(el => el.textContent)
      .filter(name => name !== 'conversation' && name !== 'trajectory')
    fireEvent.click(await screen.findByText('read_file'))
    expect(tabNames()).toEqual(['overview', 'args', 'result', 'schema', 'timing'])
    fireEvent.click(screen.getByText('question'))
    expect(tabNames()).toEqual(['overview', 'preview', 'raw', 'source'])
    fireEvent.click(screen.getAllByRole('button', { name: 'requestNo' })[0])
    expect(tabNames()).toEqual(['overview', 'options', 'usage', 'timing'])
    fireEvent.click(screen.getAllByText('system')[0])
    expect(tabNames()).toEqual(['systemPrompt', 'tools'])
    fireEvent.click(screen.getByText(/summary text/))
    expect(tabNames()).toEqual(['overview', 'rawOutput'])
  })

  it('aligns request overview, grouped usage and assistant timing with DSH', async () => {
    mockStream([
      frame('turn/start', { turn: 1 }), user('question'),
      frame('step/start', { step: 1 }, '2026-01-01T00:00:00Z'),
      frame('request/header', { options: { model: 'demo-model' } }),
      { type: 'assistant/message', time: '2026-01-01T00:00:02Z', data: {
        message: { content: [{ type: 'text', text: 'reply' }] },
        usage: { uncachedInputTokens: 100, cacheReadTokens: 200, cacheWriteTokens: 50,
          outputTokens: 80, reasoningTokens: 20, totalTokens: 430 },
      } },
      frame('tool/call', { callId: 'c', name: 'bash', arguments: { cmd: 'ls' } }),
      frame('tool/result', { callId: 'c', result: 'done' }),
      frame('step/end'), frame('turn/end'),
    ])
    mount()
    fireEvent.click(await screen.findByText('trajectory'))
    fireEvent.click(await screen.findByText('reply'))
    fireEvent.click(await screen.findByText('requestNo'))
    expect(screen.getByText('toolCalls')).toBeTruthy()
    expect(screen.getAllByText('demo-model').length).toBeGreaterThan(0)
    fireEvent.click(screen.getByRole('tab', { name: 'usage' }))
    expect(screen.getByText('thisRequest')).toBeTruthy()
    expect(screen.getByText('sessionCumulative')).toBeTruthy()
    expect(screen.getAllByText('inputTotal')).toHaveLength(2)
    expect(screen.getAllByText('cacheRead')).toHaveLength(2)
    expect(screen.getAllByText('cacheWrite')).toHaveLength(2)
    expect(screen.getAllByText('inputOther')).toHaveLength(2)
    expect(screen.getAllByText('usageReasoning')).toHaveLength(2)
    expect(screen.getAllByText('content')).toHaveLength(2)
    fireEvent.click(screen.getByRole('tab', { name: 'timing' }))
    expect(screen.getByText('startedAt')).toBeTruthy()
    expect(screen.getByText('totalDuration')).toBeTruthy()
    expect(screen.getByText('ttft')).toBeTruthy()
    expect(screen.getByText('generation')).toBeTruthy()
    expect(screen.getByText('throughput')).toBeTruthy()
  })

  it('renders instantaneous input and a clean source tree with nested disclosure only', async () => {
    mockStream([frame('turn/start', { turn: 1 }), frame('user/message', {
      text: 'inspect source', source: { kind: 'user', nested: { reason: 'example' } },
    }), assistant('reply'), frame('turn/end')])
    mount()
    fireEvent.click(await screen.findByText('trajectory'))
    fireEvent.click(await screen.findByText('inspect source'))
    expect(screen.getByText('milliseconds')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'scrollMore' })).toBeNull()
    fireEvent.click(screen.getByRole('tab', { name: 'source' }))
    const panel = screen.getByText('kind:').closest('[role="tabpanel"]')!
    expect(panel.textContent).not.toContain('messageSourceJson')
    const expanders = panel.querySelectorAll<HTMLElement>('[data-json-expander]')
    expect(expanders).toHaveLength(1)
    expect(panel.querySelectorAll('button')).toHaveLength(0)
    fireEvent.click(expanders[0]!)
    expect(panel.textContent).toContain('"example"')
  })

  it('uses the measured compaction time and reported output instead of placeholders', async () => {
    mockStream([frame('turn/start', { turn: 1 }), user('question'), assistant('reply'), frame('turn/end'),
      frame('compaction/start', { compactionId: 'k' }, new Date(100).toISOString()),
      frame('compaction/summary', { compactionId: 'k', summary: [{ type: 'text', text: 'compressed' }],
        usage: { inputTokens: 70, outputTokens: 12 } }, new Date(200).toISOString()),
      frame('compaction/end', { compactionId: 'k' }, new Date(300).toISOString())])
    mount()
    fireEvent.click(await screen.findByText('trajectory'))
    fireEvent.click(await screen.findByText('compressed'))
    expect(screen.getByText('milliseconds')).toBeTruthy()
    expect(screen.getByText('12 tok')).toBeTruthy()
  })

  it('keeps image-only messages visible without exposing their storage metadata', async () => {
    const entryPath = 'media/one.png'
    request.mockImplementation(async url => url === path ? { ...failed, parseStatus: 'PARSED' } : {
      attachments: [{ entryPath, fileName: 'one.png', mediaType: 'image/png' }],
      events: [frame('turn/start', { turn: 1 }), frame('user/message', {
        source: { kind: 'user' }, content: [{ type: 'image', attachment: { entryPath } }],
      }), assistant('answer'), frame('turn/end')],
    })
    mount()
    fireEvent.click(await screen.findByText('trajectory'))
    fireEvent.click(await screen.findByText('trajectoryImage'))
    for (const tab of ['overview', 'preview']) {
      fireEvent.click(screen.getByRole('tab', { name: tab }))
      expect(await screen.findByRole('img', { name: 'one.png' })).toBeTruthy()
      expect(screen.queryByText(/media\/one.png|unrecorded|wrapLines/)).toBeNull()
    }
  })

  it('preserves markup-like prefixes and all text blocks without executing HTML', async () => {
    mockStream([frame('turn/start', { turn: 1 }), frame('user/message', {
      source: { kind: 'user' }, content: [
        { type: 'text', text: '<div>first</div>' }, { type: 'text', text: 'second' },
      ],
    }), assistant('answer'), frame('turn/end')])
    mount()
    fireEvent.click(await screen.findByText('trajectory'))
    fireEvent.click(await screen.findByText(/first.*second/))
    expect(screen.getByText('<div>first</div>')).toBeTruthy()
    expect(screen.getByText('second')).toBeTruthy()
    fireEvent.click(screen.getByRole('tab', { name: 'raw' }))
    expect(screen.getByText('second').className).not.toContain('max-h-')
  })

  it('uses reported output for throughput even when total and cache writes are absent', async () => {
    mockStream([frame('turn/start', { turn: 1 }), user('question'),
      frame('step/start', { step: 1 }, new Date(1000).toISOString()),
      frame('assistant/message', {
        usage: { inputTokens: 931, outputTokens: 149, cacheReadTokens: 14080, reasoningTokens: 45 },
        stream: [{ time0: 1200, texts: ['hello'] }],
        message: { content: [{ type: 'text', text: 'hello' }] },
      }, new Date(3200).toISOString()), frame('step/end'), frame('turn/end')])
    mount()
    fireEvent.click(await screen.findByText('trajectory'))
    fireEvent.click(await screen.findByText('hello'))
    expect(screen.getByText('149 tok')).toBeTruthy()
    expect(screen.getByText('tokensPerSecond')).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: 'requestTiming' }))
    expect(screen.getByText('tokensPerSecond')).toBeTruthy()
  })

  it('shows request metrics for a tool-only assistant without empty payload controls', async () => {
    mockStream([frame('turn/start', { turn: 1 }), user('question'),
      frame('step/start', { step: 1 }), frame('request/header', {}),
      frame('assistant/message', { message: { content: [{ type: 'tool-call', id: 'a', name: 'read_file', arguments: { path: 'foo.ts' } }] } }),
      frame('step/end'), frame('turn/end')])
    mount()
    fireEvent.click(await screen.findByText('trajectory'))
    fireEvent.click(await screen.findByTitle('read_file'))
    for (const key of ['startedAt', 'totalDuration', 'ttft', 'generation', 'throughput']) {
      expect(screen.getAllByText(key).length).toBeGreaterThan(0)
    }
    expect(screen.queryByText(/unrecorded|wrapLines|timingSource/)).toBeNull()
    fireEvent.click(screen.getByRole('tab', { name: 'preview' }))
    expect(screen.queryByText(/unrecorded|wrapLines/)).toBeNull()
    const call = screen.getByRole('button', { name: /read_file.*foo.ts/ })
    expect(call.querySelectorAll('svg')).toHaveLength(1)
    fireEvent.click(call)
    expect(screen.getByRole('tab', { name: 'args' })).toBeTruthy()
  })

  it('renders structured tool schema and both result sections like DSH', async () => {
    mockStream([
      frame('turn/start', { turn: 1 }), user('question'),
      frame('step/start', { step: 1 }),
      frame('request/header', { tools: [{ name: 'bash', description: 'run shell',
        parameters: { type: 'object', properties: { cmd: { type: 'string' } } } }] }),
      assistant('reply'),
      frame('tool/call', { callId: 'c', name: 'bash', arguments: { cmd: 'ls' } }),
      frame('tool/result', { callId: 'c', result: 'file.txt' }),
      frame('step/end'), frame('turn/end'),
    ])
    mount()
    fireEvent.click(await screen.findByText('trajectory'))
    fireEvent.click(await screen.findByText('bash'))
    expect(screen.getByRole('button', { name: 'result' })).toBeTruthy()
    expect(screen.queryByText(/timingSource|wrapLines|codeOutput/)).toBeNull()
    fireEvent.click(await screen.findByRole('tab', { name: 'schema' }))
    expect(screen.getByText('run shell')).toBeTruthy()
    expect(screen.getByText('parameters')).toBeTruthy()
    fireEvent.click(screen.getByRole('tab', { name: 'result' }))
    expect(screen.getByText('rawResult')).toBeTruthy()
    expect(screen.getByText('renderedResult')).toBeTruthy()
    expect(screen.getAllByText('file.txt')).toHaveLength(2)
  })

  it('renders unified system prompt diff and collapsible tool catalog', async () => {
    mockStream([
      frame('turn/start', { turn: 1 }), user('question'),
      frame('step/start', { step: 1 }),
      frame('request/header', { systemPrompt: 'old rules', tools: [{ name: 'old_tool', description: 'old' }] }),
      assistant('reply'), frame('step/end'),
      frame('step/start', { step: 2 }),
      frame('request/header', { systemPrompt: 'new rules', tools: [{ name: 'new_tool', description: 'new' }] }),
      assistant('reply again'), frame('step/end'), frame('turn/end'),
    ])
    mount()
    fireEvent.click(await screen.findByText('trajectory'))
    expect(await screen.findByText('initialSystemPrompt')).toBeTruthy()
    fireEvent.click(await screen.findByText('systemPromptAndToolsUpdated'))
    fireEvent.click(await screen.findByRole('tab', { name: 'tools' }))
    expect(screen.getByText('new_tool')).toBeTruthy()
    fireEvent.click(screen.getByRole('tab', { name: 'diff' }))
    const diffPanel = screen.getAllByRole('tabpanel').at(-1)!
    expect(diffPanel.textContent).toContain('-old rules')
    expect(diffPanel.textContent).toContain('+new rules')
    expect(diffPanel.textContent).toContain('"name": "new_tool"')
  })

  it('remembers the last visited detail tab across records like DSH', async () => {
    mockStream([
      frame('turn/start', { turn: 1 }), user('question'),
      frame('step/start', { step: 1 }), assistant('reply'), frame('step/end'), frame('turn/end'),
    ])
    mount()
    fireEvent.click(await screen.findByText('trajectory'))
    fireEvent.click(await screen.findByText('question'))
    fireEvent.click(screen.getByRole('tab', { name: 'preview' }))
    fireEvent.click(screen.getByText('reply'))
    expect(screen.getByRole('tab', { name: 'preview', selected: true })).toBeTruthy()
  })

  it('shows 20px collapsed summaries and preserves fold state across searches', async () => {
    mockStream([
      frame('turn/start', { turn: 1 }), user('question'),
      frame('step/start', { step: 1 }), assistant('reply'),
      frame('tool/call', { callId: 'c', name: 'read_file', arguments: { path: 'alpha.ts' } }),
      frame('tool/result', { callId: 'c', result: 'ok' }),
      frame('step/end'), frame('turn/end'),
    ])
    mount()
    await screen.findByText('question')
    fireEvent.click(screen.getByText('trajectory'))
    fireEvent.click(await screen.findByRole('button', { name: 'collapseTurns' }))
    expect(screen.queryByText('read_file')).toBeNull()
    const summary = screen.getByText(/summaryStepsOne · summaryToolCalls/)
    expect(summary.closest('tr')?.getAttribute('data-collapsed-summary')).toBe('turn')
    const search = screen.getByRole('searchbox')
    fireEvent.change(search, { target: { value: 'alpha.ts' } })
    expect(screen.getByText('read_file')).toBeTruthy()
    fireEvent.change(search, { target: { value: '' } })
    expect(screen.queryByText('read_file')).toBeNull()
    fireEvent.click(screen.getByText(/summaryStepsOne · summaryToolCalls/))
    expect(screen.getByText('read_file')).toBeTruthy()
  })

  it('navigates from hierarchy links and expands folded calls', async () => {
    mockStream([
      frame('turn/start', { turn: 1 }), user('question'),
      frame('step/start', { step: 1 }),
      frame('assistant/message', { message: { content: [
        { type: 'text', text: 'reply' }, { type: 'tool-call', id: 'c', name: 'read_file' },
      ] } }),
      frame('tool/call', { callId: 'c', name: 'read_file', arguments: { path: 'a.ts' } }),
      frame('tool/result', { callId: 'c', result: 'ok' }),
      frame('step/end'), frame('turn/end'),
    ])
    mount()
    await screen.findByText('question')
    fireEvent.click(screen.getByText('trajectory'))
    fireEvent.click(await screen.findByRole('button', { name: 'collapseCalls' }))
    expect(screen.queryByText('read_file')).toBeNull()
    const summary = screen.getByText(/summaryToolCalls · read_file/)
    fireEvent.click(summary)
    fireEvent.click(screen.getByText('read_file'))
    expect(screen.getByRole('tab', { name: 'overview', selected: true })).toBeTruthy()
    fireEvent.click(screen.getAllByText('assistantMessage')[0])
    expect((await screen.findAllByText('reply')).length).toBeGreaterThan(0)
  })

  it('derives run_code language from the recorded schema and exposes path copy', async () => {
    mockStream([
      frame('turn/start', { turn: 1 }),
      frame('step/start', { step: 1 }),
      frame('request/header', { tools: [{ name: 'run_code',
        description: 'Execute a program in `python` with tools',
        parameters: { type: 'object', properties: { code: { type: 'string', description: 'Python source' } } },
      }] }),
      frame('tool/call', { callId: 'x', name: 'run_code', arguments: { code: 'print(42)', description: 'demo' } }),
      frame('step/end'), frame('turn/end'),
    ])
    mount()
    fireEvent.click(await screen.findByText('trajectory'))
    fireEvent.click(await screen.findByText('run_code'))
    expect(await screen.findByText('python')).toBeTruthy()
    expect(screen.getByText('demo')).toBeTruthy()
    fireEvent.click(screen.getByRole('tab', { name: 'schema' }))
    const row = screen.getByText('type:').closest('[role="treeitem"]')!
    fireEvent.mouseOver(row)
    const copy = row.querySelector<HTMLButtonElement>('[data-json-copy-button]')!
    expect(copy).toBeTruthy()
    fireEvent.contextMenu(copy)
    expect(screen.getByRole('menuitem', { name: 'copyPath' })).toBeTruthy()
  })
})

it('only renders recorded patches and keeps context', () => {
  const patch = '--- a/a.ts\n+++ b/a.ts\n@@ -1,2 +1,2 @@\n context\n-old\n+new'
  expect(recordedPatch({ patch })).toBe(patch)
  expect(recordedPatch('git diff a.ts')).toBeUndefined()
  expect(recordedPatch({ patch: patch + '[truncated]' })).toBeUndefined()
})

it('remembers wrapping when the inspector is reopened', async () => {
  const storage = new Map<string, string>()
  vi.stubGlobal('localStorage', {
    getItem: (key: string) => storage.get(key) ?? null,
    setItem: (key: string, value: string) => storage.set(key, value),
  })
  mockStream([frame('turn/start', { turn: 1 }), frame('tool/call', {
    callId: 'x', name: 'run_code', arguments: { code: 'print(42)' },
  })])
  async function openCode() {
    mount()
    fireEvent.click(await screen.findByText('trajectory'))
    fireEvent.click(await screen.findByText('run_code'))
    await screen.findAllByText('print(42)')
    return screen.getAllByRole('button', { name: 'wrapLines' })[0]
  }
  const toggle = await openCode()
  expect(toggle.getAttribute('aria-pressed')).toBe('false')
  fireEvent.click(toggle)
  cleanup()
  expect((await openCode()).getAttribute('aria-pressed')).toBe('true')
})

it('switches between recorded code and arguments without fetching another stream', async () => {
  mockStream([frame('turn/start', { turn: 1 }), frame('tool/call', {
    callId: 'x', name: 'run_code', arguments: { code: 'print(42)', description: 'demo' },
  })])
  mount()
  fireEvent.click(await screen.findByText('trajectory'))
  fireEvent.click(await screen.findByText('run_code'))
  expect(await screen.findByText('print(42)')).toBeTruthy()
  fireEvent.click(screen.getByRole('tab', { name: 'sourceCode' }))
  fireEvent.click(screen.getByRole('button', { name: 'JSON' }))
  expect(screen.getByText(/"description": "demo"/)).toBeTruthy()
  expect(request.mock.calls.filter(([url]) => String(url).endsWith('/event-stream'))).toHaveLength(1)
})

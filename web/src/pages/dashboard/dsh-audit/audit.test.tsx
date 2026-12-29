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
import { excerpt } from './trajectory'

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
  parseStatus: 'FAILED',
  parseError: 'bad archive',
  archiveAvailable: true,
  totalTokens: 12345,
  sessionObjectKey: 'private.zip',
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
  it('uses inclusive turn cursors and loads only the selected tool record', async () => {
    request.mockImplementation(async (url) => {
      if (url === path) return { ...failed, parseStatus: 'PARSED' }
      if (String(url).endsWith('/records/e-7'))
        return {
          record: { type: 'tool' },
          toolCall: { arguments: { file: 'test' }, result: 'ok' },
          raw: { payload: { redacted: true } },
        }
      if (String(url).includes('/trajectory?'))
        return {
          turns: [{ turn: 5, records: [{ id: 'e-7', type: 'tool', tool: { name: 'read_file' } }] }],
        }
      if (String(url).includes('/conversation?')) {
        const next = String(url).includes('fromTurn=6')
        return { totalTurns: 2, turns: [{ turn: next ? 8 : 5, userMessage: { text: next ? 'second' : 'first' } }] }
      }
      return {}
    })
    mount()
    fireEvent.click(await screen.findByText('more'))
    await screen.findByText('second')
    expect(screen.getByText('first')).toBeTruthy()
    fireEvent.click(screen.getByText('trajectory'))
    fireEvent.click(await screen.findByText('read_file'))
    fireEvent.click(await screen.findByText('raw'))
    expect(screen.getByText(/redacted/)).toBeTruthy()
  })
  it('filters loaded records by source and navigates between a tool, its assistant and request', async () => {
    const records = [
      { id: 'u', type: 'user', turn: 1, preview: 'question', messageSource: { kind: 'editor' } },
      { id: 'a', type: 'assistant', turn: 1, step: 1, preview: 'answer', requestNumber: 3 },
      { id: 'b', type: 'tool', turn: 1, step: 1, tool: { name: 'read_file', callId: 'c' } },
    ]
    request.mockImplementation(async (url) => {
      if (url === path) return { ...failed, parseStatus: 'PARSED' }
      if (String(url).includes('/trajectory?')) return { turns: [{ turn: 1, records }] }
      if (String(url).endsWith('/records/b')) return { record: records[2], toolCall: { result: 'found' } }
      if (String(url).endsWith('/records/a')) return { record: records[1], assistant: { text: 'reply' } }
      return {}
    })
    mount()
    fireEvent.click(await screen.findByText('trajectory'))
    const search = await screen.findByRole('searchbox')
    fireEvent.change(search, { target: { value: 'editor' } })
    expect(screen.getByText('question')).toBeTruthy()
    expect(screen.queryByText('read_file')).toBeNull()
    fireEvent.change(search, { target: { value: '' } })
    fireEvent.click(screen.getByText('hideTools'))
    expect(screen.queryByText('read_file')).toBeNull()
    fireEvent.click(screen.getByText('showTools'))
    fireEvent.click(screen.getByText('read_file'))
    fireEvent.click(await screen.findByText('assistantMessage'))
    await screen.findByText('reply')
    fireEvent.click(screen.getByText('requestNo'))
    expect(await screen.findByRole('tab', { name: 'options' })).toBeTruthy()
  })
  it('retains archive access without exposing keys, reparse or untrusted usage to auditors', async () => {
    request.mockResolvedValue(failed)
    mount()
    await screen.findByText('bad archive')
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
      expect(request.mock.calls.some(([url]) => String(url).includes('/conversation?'))).toBe(true),
    )
  })
  it('renders non-user triggers as notification cards instead of user bubbles', async () => {
    request.mockImplementation(async (url) => {
      if (url === path) return { ...failed, parseStatus: 'PARSED' }
      if (String(url).includes('/conversation?'))
        return {
          turns: [
            {
              turn: 1,
              trigger: { kind: 'job', label: 'job label', text: 'job body' },
              userMessage: { text: 'job user message' },
              assistantMessages: [{ content: [{ kind: 'text', text: 'job reply' }] }],
            },
            {
              turn: 2,
              trigger: { kind: 'user', label: '收到执行请求' },
              userMessage: { text: 'user question' },
              endReason: 'error',
              assistantMessages: [{ content: [{ kind: 'text', text: 'partial reply' }] }],
            },
          ],
        }
      return {}
    })
    mount()
    const trigger = await screen.findByRole('button', { name: /job label/ })
    expect(screen.queryByText('job user message')).toBeNull()
    fireEvent.click(trigger)
    expect(screen.getByText('notify')).toBeTruthy()
    expect(screen.getByText('job body')).toBeTruthy()
    expect(screen.getByText('user question')).toBeTruthy()
    expect(screen.getByText('processFailed')).toBeTruthy()
  })
  it('renders stopped turns with neutral process row and collapsed process group like harness', async () => {
    request.mockImplementation(async (url) => {
      if (url === path) return { ...failed, parseStatus: 'PARSED' }
      if (String(url).includes('/conversation?'))
        return {
          turns: [{
            turn: 1,
            userMessage: { text: '测试' },
            endReason: 'aborted',
            process: {
              items: [
                { label: '已执行命令', count: 1 },
                { label: '已读取文件', count: 1 },
              ],
            },
          }],
        }
      return {}
    })
    mount()
    const stopped = await screen.findByText('stopped')
    expect(stopped.className).not.toContain('text-destructive')
    expect(stopped.closest('summary')?.className).toContain('border-b')
    const group = screen.getByText('已执行命令并读取文件')
    expect(group.closest('details')?.open).toBe(false)
    expect(screen.getByText('已执行命令 ×1').closest('details')?.open).toBe(false)
    fireEvent.click(group)
    expect(group.closest('details')?.open).toBe(true)
    expect(screen.getByText('已执行命令 ×1')).toBeTruthy()
    expect(screen.getByText('已读取文件 ×1')).toBeTruthy()
  })
  it('retries the projection without re-auditing detail and encodes attachment paths', async () => {
    let reads = 0
    request.mockImplementation(async (url) => {
      if (url === path) return { ...failed, parseStatus: 'PARSED' }
      if (String(url).includes('/attachments'))
        return {
          attachmentsMissing: true,
          total: 1,
          items: [{ entryPath: 'media/a & b#1', fileName: 'test', kind: 'MEDIA', sizeBytes: 100 }],
        }
      if (++reads === 1) throw new Error()
      return {
        turns: [
          {
            turn: 0,
            userMessage: { text: 'question' },
            assistantMessages: [{ content: [{ kind: 'text', text: 'reply' }] }],
          },
        ],
      }
    })
    mount()
    fireEvent.click(await screen.findByText('retry'))
    await screen.findByText('reply')
    fireEvent.click(screen.getByRole('button', { name: 'stats' }))
    expect(screen.getByText('llm')).toBeTruthy()
    fireEvent.mouseEnter(screen.getByRole('button', { name: 'turn' }))
    expect(screen.getByRole('tooltip').textContent).toContain('reply')
    expect(request.mock.calls.filter(([url]) => url === path)).toHaveLength(1)
    fireEvent.click(screen.getByText('attachments'))
    expect(await screen.findByText('missingFiles')).toBeTruthy()
    const href = screen.getByText('download').getAttribute('href')
    expect(href).toBe(path + '/attachments/download?entryPath=media%2Fa+%26+b%231')
  })
})

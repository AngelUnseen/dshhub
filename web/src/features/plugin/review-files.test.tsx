// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { components } from '@/api/generated/schema'
import { PluginFileBrowser } from './review-files'

vi.mock('react-i18next', async (importOriginal) => ({
  ...await importOriginal<typeof import('react-i18next')>(),
  useTranslation: () => ({ t: (key: string) => key }),
}))

const files: components['schemas']['PluginFileResponse'][] = [
  { id: 1, filePath: 'docs/sample.html', fileSize: 17, contentType: 'text/html', sha256: 'a'.repeat(64), binary: false },
  { id: 2, filePath: 'large.txt', fileSize: 600 * 1024, contentType: 'text/plain', sha256: 'b'.repeat(64), binary: false },
]

function setup(reviewId: number | null = 42, packageFiles: components['schemas']['PluginFileResponse'][] = files) {
  const client = new QueryClient()
  return render(<QueryClientProvider client={client}>
    <PluginFileBrowser reviewId={reviewId} files={packageFiles} documentation={null} />
  </QueryClientProvider>)
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('PluginFileBrowser', () => {
  it('opens the shared preview dialog, renders package text as text and downloads through it', async () => {
    const source = '<b>plain text</b>'
    const fetch = vi.fn()
      .mockResolvedValueOnce(new Response(source, { headers: { 'Content-Type': 'text/plain; charset=utf-8' } }))
    vi.stubGlobal('fetch', fetch)
    setup()

    const folder = await screen.findByRole('button', { name: /docs/ })
    expect(within(folder).getByText('plugin.review.files.folderSummary')).toBeTruthy()
    expect(screen.queryByRole('button', { name: /sample.html/ })).toBeNull()
    fireEvent.click(folder)
    fireEvent.click(screen.getByRole('button', { name: /sample.html/ }))

    // 与技能侧同一个预览弹窗：包内 HTML 按纯文本渲染，不执行、不注入。
    const dialog = await screen.findByRole('dialog')
    await waitFor(() => expect(dialog.querySelector('code')?.textContent).toBe(source))
    expect(dialog.querySelector('b')).toBeNull()
    expect(fetch).toHaveBeenCalledTimes(1)
    expect(fetch.mock.calls[0]?.[0]).toContain('/api/web/reviews/42/file?path=docs%2Fsample.html&preview=true')

    // 下载仍走同一个暂存包端点，只是入口从页内锚点换成弹窗里的按钮。
    let downloaded = ''
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click')
      .mockImplementation(function (this: HTMLAnchorElement) { downloaded = this.href })
    fireEvent.click(within(dialog).getByRole('button', { name: 'filePreview.downloadHint' }))
    expect(downloaded).toContain('/api/web/reviews/42/file?path=docs%2Fsample.html')
    click.mockRestore()
  })

  it('does not fetch a file over the preview limit and offers the dialog download instead', async () => {
    const fetch = vi.fn()
    vi.stubGlobal('fetch', fetch)
    setup()

    await screen.findByRole('button', { name: /large.txt/ })
    fireEvent.click(screen.getByRole('button', { name: /large.txt/ }))
    const dialog = await screen.findByRole('dialog')
    expect(within(dialog).getByText('filePreview.tooLarge')).toBeTruthy()
    expect(fetch).not.toHaveBeenCalled()
  })

  it('leaves the file browser visible without fetching when the review id is missing', () => {
    const fetch = vi.fn()
    vi.stubGlobal('fetch', fetch)
    setup(null)
    expect(screen.getByText('plugin.review.files.pending')).toBeTruthy()
    expect(fetch).not.toHaveBeenCalled()
  })
})

import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it, vi } from 'vitest'
import { UploadField, acceptsFile } from './upload-field'

const base = {
  id: 'installer',
  file: null,
  title: '把安装包拖到这里',
  description: '支持 .exe / .msi',
  actionLabel: '选择文件',
  onSelect: vi.fn(),
}

describe('UploadField', () => {
  it('renders the empty state as a labelled file input plus one action', () => {
    const html = renderToStaticMarkup(<UploadField {...base} accept=".exe" />)

    expect(html).toContain('把安装包拖到这里')
    expect(html).toContain('支持 .exe / .msi')
    expect(html).toContain('id="installer"')
    expect(html).toContain('type="file"')
    expect(html).toContain('accept=".exe"')
    expect(html).toContain('>选择文件</button>')
    // 虚线容器是 UploadField 的识别特征；拖拽与就绪态只改描边和底色。
    expect(html).toContain('border-dashed')
    expect(html).not.toContain('移除')
  })

  it('swaps the title for the file name and the action for removal once a file is chosen', () => {
    const file = new File(['x'], 'DeepSeek-Harness-1.2.0-win-x64.exe')
    const html = renderToStaticMarkup(
      <UploadField {...base} file={file} fileMeta="82.1 MB" removeLabel="移除" onRemove={vi.fn()} />,
    )

    expect(html).toContain('DeepSeek-Harness-1.2.0-win-x64.exe')
    expect(html).toContain('82.1 MB')
    expect(html).toContain('>移除</button>')
    expect(html).not.toContain('把安装包拖到这里')
  })

  it('reports a field problem inline and offers the picker again', () => {
    const file = new File(['x'], 'installer.exe')
    const html = renderToStaticMarkup(
      <UploadField {...base} file={file} error="安装包不能超过 500MB。" onRemove={vi.fn()} />,
    )

    expect(html).toContain('安装包不能超过 500MB。')
    expect(html).toContain('role="alert"')
    expect(html).toContain('border-destructive')
    expect(html).toContain('>选择文件</button>')
    expect(html).not.toContain('>移除</button>')
  })

  it('keeps the whole field inert while disabled', () => {
    const html = renderToStaticMarkup(<UploadField {...base} disabled />)

    expect(html).toContain('pointer-events-none')
    expect(html).toContain('opacity-60')
    expect(html).toMatch(/<button[^>]*disabled[^>]*>选择文件<\/button>/)
  })

  it('marks the input required for assistive tech without stealing a tab stop', () => {
    const html = renderToStaticMarkup(<UploadField {...base} required />)

    expect(html).toMatch(/<input[^>]*required/)
    expect(html).toMatch(/<input[^>]*tabindex="-1"/)
  })
})

describe('acceptsFile', () => {
  it('matches suffixes and MIME wildcards the way the native accept attribute does', () => {
    const accept = '.exe,.AppImage,application/*'

    expect(acceptsFile(new File(['x'], 'setup.EXE'), accept)).toBe(true)
    expect(acceptsFile(new File(['x'], 'app-1.AppImage'), accept)).toBe(true)
    expect(acceptsFile(new File(['x'], 'notes.txt'), accept)).toBe(false)
    expect(acceptsFile(new File(['x'], 'pkg.deb'), 'application/octet-stream')).toBe(false)
    expect(acceptsFile(new File(['x'], 'anything.bin'))).toBe(true)
  })
})

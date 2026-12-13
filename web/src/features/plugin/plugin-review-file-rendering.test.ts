import { readdirSync, readFileSync, statSync } from 'node:fs'
import path from 'node:path'
import { describe, expect, it } from 'vitest'

const directory = path.join(process.cwd(), 'src', 'features', 'plugin')
const browser = readFileSync(path.join(directory, 'review-files.tsx'), 'utf8')

function sourceFiles(folder: string): string[] {
  return readdirSync(folder).flatMap(name => {
    const file = path.join(folder, name)
    return statSync(file).isDirectory() ? sourceFiles(file) : [file]
  })
}

describe('S4 plugin file browser rendering restrictions', () => {
  it('uses the skill file tree, preview dialog and file type helpers', () => {
    // 高亮与预览分支由共享的 FilePreviewDialog 拥有（它内部才引用 code-renderer），
    // 插件侧只负责清单与取数，因此这里检查的是「用了共享件」，而不是自己再实现一套渲染。
    for (const module of ['file-tree', 'file-type-utils', 'file-preview-dialog']) {
      expect(browser).toMatch(new RegExp(`from ['"][^'"]*/skill/${module}['"]`))
    }
  })

  it('keeps archived files out of executable, embedded and image rendering paths', () => {
    expect(browser).not.toMatch(/\b(?:dangerouslySetInnerHTML|innerHTML)\b|<\s*(?:script|iframe|object|embed|img)\b/i)
  })

  it('does not implement file type detection or syntax highlighting inside the plugin feature', () => {
    for (const entry of sourceFiles(directory)) {
      if (!/\.tsx?$/.test(entry) || /\.(?:test|spec)\.tsx?$/.test(entry)) continue
      const source = readFileSync(entry, 'utf8')
      expect(source, entry).not.toMatch(/\b(?:function|const|let|var)\s+(?:isPreviewable|getLanguageForHighlight)\b/)
      expect(source, entry).not.toMatch(/['"](?:highlight\.js|shiki|prismjs|react-syntax-highlighter)(?:\/[^'"]*)?['"]/)
    }
  })
})

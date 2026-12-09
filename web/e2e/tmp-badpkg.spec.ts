import { test } from '@playwright/test'
import { mkdtempSync, mkdirSync, writeFileSync, rmSync, readFileSync } from 'node:fs'
import { execFileSync } from 'node:child_process'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { registerSession } from './helpers/session'
import { csrfHeaders } from './helpers/csrf'

test.use({ channel: 'chrome' })

function makeDirZip(files: Record<string, string>, name: string): { zip: string; cleanup: () => void } {
  const root = mkdtempSync(join(tmpdir(), 'badpkg-'))
  const dir = join(root, 'pkg')
  mkdirSync(dir, { recursive: true })
  for (const [p, content] of Object.entries(files)) {
    const full = join(dir, p)
    mkdirSync(join(full, '..'), { recursive: true })
    writeFileSync(full, content)
  }
  const zip = join(root, name)
  execFileSync('powershell', ['-NoProfile', '-Command',
    `Compress-Archive -Path '${dir}\\*' -DestinationPath '${zip}' -Force`])
  return { zip, cleanup: () => rmSync(root, { recursive: true, force: true }) }
}

test('probe several bad packages', async ({ page }, testInfo) => {
  await registerSession(page, testInfo)
  await page.goto('/dashboard/plugins/submit')
  await page.waitForTimeout(1200)
  const headers = await csrfHeaders(page)

  const cases: Array<[string, string]> = []
  const c1 = makeDirZip({ 'query-db.db': 'SQLite format 3\0', 'README.md': '# q' }, 'only-db.zip')
  const c2 = makeDirZip({ 'package.json': '{"name":"query-db","version":"1.0.0"}' }, 'no-bundle.zip')
  const c3 = makeDirZip({ 'package.json': '{ not json ' }, 'broken-json.zip')
  const c4 = makeDirZip({ 'package.json': '{"name":"query-db","version":"1.0.0","dsh":{"bundle":true}}' }, 'no-patch.zip')
  const c5 = makeDirZip({ 'package.json': '{"name":"query-db","version":"1.0.0","dsh":{"bundle":true}}', 'cordis.patch.yml': 'patch: []\n' }, 'ok.zip')

  // 非 zip 文件
  const root = mkdtempSync(join(tmpdir(), 'badpkg-'))
  const fakeZip = join(root, 'fake.zip')
  writeFileSync(fakeZip, 'this is definitely not a zip archive')

  const list: Array<{ label: string; zip: string }> = [
    { label: 'only-db', zip: c1.zip },
    { label: 'no-bundle', zip: c2.zip },
    { label: 'broken-json', zip: c3.zip },
    { label: 'no-patch', zip: c4.zip },
    { label: 'ok', zip: c5.zip },
    { label: 'not-a-zip', zip: fakeZip },
  ]

  for (const item of list) {
    const bytes = Array.from(new Uint8Array(readFileSync(item.zip)))
    const res = await page.evaluate(async ({ bytes, extraHeaders }: { bytes: number[]; extraHeaders: Record<string, string> }) => {
      const form = new FormData()
      form.append('sourceType', 'zip')
      form.append('package', new File([new Uint8Array(bytes)], 'x.zip', { type: 'application/zip' }))
      const r = await fetch('/api/web/plugins/preview', {
        method: 'POST', credentials: 'include', headers: extraHeaders, body: form,
      })
      const text = await r.text()
      let code = 'NO_BODY'
      try { code = JSON.parse(text).errorCode ?? 'EMPTY_CODE' } catch { code = 'NOT_JSON:' + text.slice(0, 80) }
      return { status: r.status, code, snippet: text.slice(0, 200) }
    }, { bytes, extraHeaders: headers })
    console.log(`CASE ${item.label} -> ${res.status} ${res.code} | ${res.snippet.replace(/\n/g, ' ')}`)
  }

  ;[c1, c2, c3, c4, c5].forEach(c => c.cleanup())
  rmSync(root, { recursive: true, force: true })
})

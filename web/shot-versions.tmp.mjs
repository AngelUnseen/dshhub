import pw from './node_modules/.pnpm/playwright@1.58.2/node_modules/playwright/index.js'
const { chromium } = pw

const BASE = 'http://127.0.0.1:3000'
const ok = (data) => ({ status: 200, contentType: 'application/json', body: JSON.stringify({ code: 0, msg: 'ok', data }) })

const versions = [
  {
    id: 305, version: '2.3.0', status: 'PUBLISHED', changelog: '新增批量导出与表格预览，修复大文件上传超时。',
    fileCount: 14, totalSize: 48213, publishedAt: '2026-11-28T10:12:00Z', downloadAvailable: true,
    complianceSnapshot: { schemaVersion: '1', items: [{ standard: 'SCB-AI-SEC', controlId: 'AI-04', title: '数据外发管控', version: '1.2' }], digest: 'abc123' },
  },
  {
    id: 288, version: '2.2.1', status: 'PUBLISHED', changelog: '修复 SKILL.md 解析在 Windows 换行下的问题。',
    fileCount: 13, totalSize: 46720, publishedAt: '2026-10-09T03:40:00Z', downloadAvailable: true,
  },
  {
    id: 271, version: '2.2.0', status: 'PUBLISHED', changelog: '支持从 Git 仓库同步元数据。',
    fileCount: 12, totalSize: 44102, publishedAt: '2026-08-21T08:05:00Z', downloadAvailable: true,
  },
  {
    id: 302, version: '2.4.0', status: 'PENDING_REVIEW', changelog: '草稿：增加审计日志导出。',
    fileCount: 15, totalSize: 51020, publishedAt: '2026-12-05T09:30:00Z', downloadAvailable: false,
  },
  {
    id: 299, version: '2.3.1', status: 'SCAN_FAILED', changelog: '安全扫描未通过，等待重新上传。',
    fileCount: 14, totalSize: 48233, publishedAt: '2026-12-01T11:20:00Z', downloadAvailable: false,
  },
]

const detail = {
  id: 77, slug: 'report-builder', displayName: '报表生成器', ownerId: 'u-1001', ownerDisplayName: '张伟',
  summary: '把结构化数据转成可交付的报表，支持 Excel / PDF 双格式导出。', visibility: 'PUBLIC', status: 'ACTIVE',
  downloadCount: 1824, starCount: 96, subscriptionCount: 41, ratingAvg: 4.6, ratingCount: 23, hidden: false,
  namespace: 'team', labels: [{ id: 1, name: '数据', color: '#2f6fed' }],
  canManageLifecycle: true, canSubmitPromotion: false, canInteract: false, canReport: false,
  headlineVersion: { id: 305, version: '2.3.0', status: 'PUBLISHED', displayName: '报表生成器', summary: '把结构化数据转成可交付的报表' },
  publishedVersion: { id: 305, version: '2.3.0', status: 'PUBLISHED', displayName: '报表生成器', summary: '把结构化数据转成可交付的报表' },
  resolutionMode: 'PUBLISHED', webUrl: `${BASE}/space/team/report-builder`, avatarUrl: null, ownerReadOnly: false,
}

const versionDetail = {
  id: 305, version: '2.3.0', status: 'PUBLISHED', changelog: versions[0].changelog, fileCount: 14, totalSize: 48213,
  publishedAt: versions[0].publishedAt, downloadAvailable: true, syncRevision: 1,
  parsedMetadataJson: JSON.stringify({ displayName: '报表生成器', summary: '把结构化数据转成可交付的报表', overview: '报表生成器把结构化数据转成可交付的报表。' }),
  documentationPath: 'SKILL.md',
}

const files = [
  { filePath: 'SKILL.md', size: 2140, contentType: 'text/markdown' },
  { filePath: 'scripts/build.py', size: 5321, contentType: 'text/x-python' },
]

const hits = []

const browser = await chromium.launch({ channel: 'chrome' })
const context = await browser.newContext({ viewport: { width: 1440, height: 1200 }, deviceScaleFactor: 2, locale: 'zh-CN' })
const page = await context.newPage()
page.on('console', (m) => { if (m.type() === 'error') console.log('[console.error]', m.text().slice(0, 160)) })

await context.route((u) => u.pathname.startsWith('/api/'), async (route) => {
  const url = new URL(route.request().url())
  const path = url.pathname
  hits.push(`${route.request().method()} ${path}${url.search}`)

  if (path === '/api/v1/auth/me') {
    return route.fulfill({ status: 401, contentType: 'application/json', body: JSON.stringify({ code: 401, msg: 'unauthorized' }) })
  }
  if (path === '/api/web/skills/team/report-builder/versions') return route.fulfill(ok({ items: versions, total: versions.length, page: 0, size: 20 }))
  if (path === '/api/web/skills/team/report-builder/versions/2.3.0') return route.fulfill(ok(versionDetail))
  if (path === '/api/web/skills/team/report-builder/versions/2.3.0/files') return route.fulfill(ok(files))
  if (path === '/api/web/skills/team/report-builder/versions/2.3.0/file') {
    return route.fulfill({ status: 200, contentType: 'text/markdown', body: '# 报表生成器\n\n把结构化数据转成可交付的报表。\n' })
  }
  if (path === '/api/web/skills/team/report-builder') return route.fulfill(ok(detail))
  if (path.startsWith('/api/web/skills/team/report-builder/versions/')) return route.fulfill(ok({}))
  if (path.includes('/reviews') || path.includes('/ratings')) return route.fulfill(ok({ items: [], total: 0, page: 0, size: 20 }))
  if (path.includes('/stars') || path.includes('/subscriptions')) return route.fulfill(ok({ starred: false, subscribed: false, count: 0 }))
  return route.fulfill(ok({ items: [], total: 0, page: 0, size: 20 }))
})

await page.goto(`${BASE}/space/team/report-builder`, { waitUntil: 'domcontentloaded' })
await page.waitForTimeout(3000)
console.log('URL:', page.url())
await page.screenshot({ path: 'D:/projects/dshhub/.dev/debug-landing.png' })
console.log('--- hits so far ---')
console.log([...new Set(hits)].join('\n'))
console.log('--- body text ---')
console.log((await page.locator('body').innerText()).slice(0, 600))
const tab = page.getByRole('tab', { name: '版本' })
await tab.click()
await page.waitForTimeout(1200)
await page.screenshot({ path: 'D:/projects/dshhub/.dev/shot-version-tab.png', fullPage: false })

const card = page.locator('[role="tabpanel"]')
await card.screenshot({ path: 'D:/projects/dshhub/.dev/shot-version-panel.png' }).catch(() => {})

console.log('--- intercepted requests ---')
console.log([...new Set(hits)].join('\n'))
await browser.close()

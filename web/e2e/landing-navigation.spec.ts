import { expect, test } from '@playwright/test'
import { setEnglishLocale } from './helpers/auth-fixtures'

test.describe('Landing Navigation (Real API)', () => {
  test.beforeEach(async ({ page }) => {
    await setEnglishLocale(page)
  })

  test('submits the hero search to the search page', async ({ page }) => {
    await page.goto('/')

    await expect(page.getByRole('heading', { name: 'Turn team expertise into Agent-ready skills' })).toBeVisible()

    const searchInput = page.getByPlaceholder('Search skills...')
    await searchInput.fill('agent ops')
    await searchInput.press('Enter')

    await expect(page).toHaveURL(/\/skills\?q=agent(\+|%20)ops&sort=relevance&page=0&starredOnly=false$/)
  })

  test('redirects anonymous publish attempts to login', async ({ page }) => {
    await page.goto('/')
    await page.locator('footer').getByRole('link', { name: 'Publish skill', exact: true }).click()
    await expect(page).toHaveURL(/\/login\?returnTo=%2Fdashboard%2Fskills%2Fpublish$/)
  })

  test('opens the plugin market without anonymous submission entries', async ({ page }) => {
    await page.route('**/dsh/index.json', route => route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: '{}',
    }))
    await page.goto('/')
    await page.getByRole('link', { name: 'Plugin market', exact: true }).click()
    await expect(page.getByPlaceholder('Search plugin name or description…')).toBeVisible()
    await expect(page.getByRole('link', { name: 'My plugins' })).toHaveCount(0)
    await expect(page.getByRole('link', { name: 'Submit a plugin' })).toHaveCount(0)
    await expect(page.getByRole('button', { name: 'Submit a plugin' })).toHaveCount(0)

    // 索引源内容在弹窗里，匿名也可见；市场首屏只保留配置入口。
    await page.getByRole('button', { name: 'Configure plugin index for DSH' }).click()
    const dialog = page.getByRole('dialog')
    await expect(dialog.getByRole('heading', { name: 'Configure plugin index for DSH' })).toBeVisible()
    await expect(dialog.getByRole('tab', { name: 'Manual setup' })).toBeVisible()
    await expect(dialog.getByRole('tab', { name: 'Agent setup' })).toBeVisible()
  })

  test('keeps scan fields off the public market and detail pages', async ({ page }) => {
    const plugin = { namespace: 'team', slug: 'demo', displayName: 'dsh-demo', packageName: 'dsh-demo', latestVersion: '2.0.0', promptCopyCount: 5 }
    const hiddenFields = {
      verdict: 'fixture-verdict',
      capabilities: ['fixture-capability'],
      redLineCodes: ['fixture-red-line'],
      evidence: ['fixture-evidence'],
      viewCount: 987654,
    }
    await page.route('**/api/web/plugins?*', route => route.fulfill({
      json: { code: 0, data: { items: [{ ...plugin, ...hiddenFields }], total: 1 } },
    }))
    await page.route('**/api/web/plugins/team/demo', route => route.fulfill({
      json: {
        code: 0,
        data: {
          ...plugin,
          ...hiddenFields,
          // 安装提示词由前端按 packageName + 已上架版本 + registry 组装：夹具只给事实字段。
          visibility: 'PUBLIC',
          npmRegistry: 'https://npm.corp.example/repository/npm/',
          publishedVersion: { version: '2.0.0', status: 'PUBLISHED' },
          versions: [{ version: '2.0.0', latest: true }, { version: '1.0.0', yanked: true }],
        },
      },
    }))

    await page.goto('/plugins')
    const cardLink = page.getByRole('link', { name: 'dsh-demo' })
    await expect(cardLink).toBeVisible()
    // 市场卡片把完整文案放在 title/aria-label 上，可见文本只有格式化后的数字。
    await expect(page.getByTitle('Prompt copies: 5')).toBeVisible()
    const hidden = /fixture-(verdict|capability|red-line|evidence)|987654/
    await expect(page.locator('main')).not.toContainText(hidden)
    await expect(page.getByTestId('install-for-dsh-button')).toHaveCount(0)
    await cardLink.click()

    await expect(page.getByRole('heading', { name: 'dsh-demo' })).toBeVisible()
    // 当前详情页用侧栏整宽按钮，文案为 plugin.detail.copyForDsh.button。
    await expect(page.getByTestId('install-for-dsh-button')).toHaveCount(1)
    await expect(page.getByRole('button', { name: 'Copy for DSH install' })).toBeVisible()
    await expect(page.locator('main').getByText('v2.0.0', { exact: true }).first()).toBeVisible()
    await expect(page.locator('select,[role=listbox],input[type=radio],input[name=version]')).toHaveCount(0)
    // 详情页把标签和数值分成两个节点渲染，不再使用卡片上的 title 文案。
    await expect(page.locator('main').getByText('Prompt copies', { exact: true })).toBeVisible()
    await expect(page.getByTestId('plugin-copy-count')).toHaveText('5')
    await expect(page.locator('main')).not.toContainText(hidden)
  })

  test('keeps the landing page within a 390px viewport', async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto('/')

    await expect(page.getByRole('heading', { name: 'Turn team expertise into Agent-ready skills' })).toBeVisible()
    await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
  })
})

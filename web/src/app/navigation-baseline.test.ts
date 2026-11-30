import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'

/**
 * 回归保护 6（激活任务 T09）。
 * 插件市场改造导航时，必须保留基线导航顺序、发布项的登录守卫与页脚发布链接。
 * T09 新增的插件入口插在首页之后，不得重排既有技能导航。
 */

const layoutSource = readFileSync('src/app/layout.tsx', 'utf8')

describe('regression guard 6: home/navigation baseline (activation T09)', () => {
  it('keeps the existing nav items in their original order', () => {
    const navBlock = layoutSource.slice(
      layoutSource.indexOf('const navItems'),
      layoutSource.indexOf('const isActive'),
    )
    const targets = [...navBlock.matchAll(/to:\s*'([^']+)'/g)].map((match) => match[1])
    expect(targets).toEqual(['/', '/dashboard/publish', '/search', '/suites', '/dashboard'])
  })

  it('keeps the publish nav item auth-guarded and skips it for anonymous users', () => {
    expect(layoutSource).toMatch(/\{ label: t\('nav\.publish'\), to: '\/dashboard\/publish',[^\n]*auth: true \}/)
    expect(layoutSource).toContain('if (item.auth && !user) return null')
  })

  it('keeps the footer publish link reachable', () => {
    expect(layoutSource).toContain('to="/dashboard/publish"')
    expect(layoutSource).toContain('skill.publish.open')
  })

  it('does not expose a plugin submit entry before T09 activates it', () => {
    expect(layoutSource).not.toContain('/dashboard/plugins/submit')
    expect(layoutSource).not.toContain('plugin.submit.action.next')
  })
})

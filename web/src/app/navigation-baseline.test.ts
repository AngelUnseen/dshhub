import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'

/**
 * 回归保护 6（激活任务 T09）。
 * 插件市场改造导航时，必须保留基线导航顺序、发布项的登录守卫与页脚发布链接。
 * T09 新增的插件入口插在首页之后，不得重排既有技能导航。
 * 套件目录收进技能市场页的 Tab 后，顶层导航不再保留 `/suites` 入口。
 */

const layoutSource = readFileSync('src/app/layout.tsx', 'utf8')

describe('regression guard 6: home/navigation baseline (activation T09)', () => {
  it('keeps the existing nav items in their original order', () => {
    const navBlock = layoutSource.slice(
      layoutSource.indexOf('const navItems'),
      layoutSource.indexOf('const isActive'),
    )
    const targets = [...navBlock.matchAll(/to:\s*'([^']+)'/g)].map((match) => match[1])
    expect(targets).toEqual(['/', '/plugins', '/skills', '/dashboard'])
  })

  it('keeps authenticated navigation gated', () => {
    expect(layoutSource).toContain('if (item.auth && !user) return null')
  })

  it('keeps the footer publish link reachable', () => {
    expect(layoutSource).toContain('to="/dashboard/skills/publish"')
    expect(layoutSource).toContain('skill.publish.open')
  })

  it('does not expose a plugin submit entry in global navigation', () => {
    expect(layoutSource).not.toContain('/dashboard/plugins/publish')
    expect(layoutSource).not.toContain('plugin.submit.action.next')
  })
})

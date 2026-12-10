import { describe, expect, it } from 'vitest'
import { PLUGIN_SLUG_MAX_LENGTH, pluginSlugFromPackageName } from './plugin-slug'

/**
 * 与后端 `PluginSlugRulesTest` 同一组用例：前端镜像的规则必须逐条对齐，
 * 否则「查看本次提交」会跳到一个不存在的 slug。
 */
describe('pluginSlugFromPackageName mirrors PluginSlugRules', () => {
  it('keeps a plain name and drops the scope segment', () => {
    expect(pluginSlugFromPackageName('my-plugin')).toBe('my-plugin')
    expect(pluginSlugFromPackageName('@team/bar')).toBe('bar')
    expect(pluginSlugFromPackageName('com.example/demo-plugin')).toBe('demo-plugin')
  })

  it('folds anything outside [a-z0-9-] into a dash, like the server', () => {
    expect(pluginSlugFromPackageName('@team/My_Tool.v2')).toBe('my-tool-v2')
    expect(pluginSlugFromPackageName('  @team/--edge--  ')).toBe('edge')
  })

  it('truncates to 64 characters and never ends with a dash', () => {
    const long = `@team/${'a'.repeat(70)}`
    const slug = pluginSlugFromPackageName(long)
    expect(slug).toHaveLength(PLUGIN_SLUG_MAX_LENGTH)
    expect(slug.endsWith('-')).toBe(false)

    const dashed = `@team/${'b'.repeat(63)}-tail`
    expect(pluginSlugFromPackageName(dashed).endsWith('-')).toBe(false)
  })

  it('returns an empty string instead of throwing when nothing usable remains', () => {
    expect(pluginSlugFromPackageName('')).toBe('')
    expect(pluginSlugFromPackageName('@team/___')).toBe('')
  })
})

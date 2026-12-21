import { describe, expect, it } from 'vitest'
import { INSTALL_PROMPT_MAX_AGE_MS, pluginInstallCommand, pluginInstallCoordinate } from './plugin-install-prompt'

describe('plugin install prompt inputs', () => {
  it('拼出 pkg@version 坐标；包名或版本缺一即为 null（页面据此不渲染安装块）', () => {
    expect(pluginInstallCoordinate('demo', '2.0.0')).toBe('demo@2.0.0')
    expect(pluginInstallCoordinate('@team/demo', '1.0.0-beta.1')).toBe('@team/demo@1.0.0-beta.1')
    expect(pluginInstallCoordinate('demo', null)).toBeNull()
    expect(pluginInstallCoordinate('', '2.0.0')).toBeNull()
    expect(pluginInstallCoordinate(undefined, undefined)).toBeNull()
  })

  it('命令退回 DSH 插件命令，<profile> 逐字保留为占位符', () => {
    expect(pluginInstallCommand('demo@2.0.0'))
      .toBe('dsh plugin --profile <profile> add demo@2.0.0')
    // 与安装文档同口径：两边都不带 --ignore-scripts（安装脚本按 npm 默认语义执行）。
    expect(pluginInstallCommand('demo@2.0.0')).not.toContain('--ignore-scripts')
  })

  it('有 registry 就用 --registry=<url> 追加；没有则保持裸命令（不留空参数）', () => {
    expect(pluginInstallCommand('demo@2.0.0', 'https://npm.corp.example/repository/npm/'))
      .toBe('dsh plugin --profile <profile> add demo@2.0.0 --registry=https://npm.corp.example/repository/npm/')
    expect(pluginInstallCommand('demo@2.0.0', null)).toBe('dsh plugin --profile <profile> add demo@2.0.0')
    expect(pluginInstallCommand('demo@2.0.0', '')).toBe('dsh plugin --profile <profile> add demo@2.0.0')
  })

  it('续命窗口保持 60s（与后端原 S17 口径一致）', () => {
    expect(INSTALL_PROMPT_MAX_AGE_MS).toBe(60_000)
  })
})

/** @vitest-environment jsdom */
/**
 * 结果面板必须给出「下一步」而不只是「出错了」。
 *
 * 回归的缺陷：服务端受理冲突抛 `PLUGIN_CONFLICT_BUMP_VERSION`，
 * 前端码表没登记它 → 面板只显示通用文案，PRD §6.4 要求的那句
 * 「请先在仓库中升级版本号再提交」/「改 package.json 的 version」从未渲染过。
 *
 * 断言口径：动作句按 `details.sourceType` 分流，**只认 guidance、不读文案**。
 */

import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'
import { createInstance } from 'i18next'
import { I18nextProvider } from 'react-i18next'
import en from '@/i18n/locales/en.json'
import { PluginSubmitResult, type PluginSubmitState } from './plugin-submit-result'

const copy = en.plugin.error.versionExists

async function mount(state: PluginSubmitState) {
  const i18n = createInstance()
  await i18n.init({ lng: 'en', fallbackLng: false, resources: { en: { translation: en } } })
  render(
    <I18nextProvider i18n={i18n}>
      <PluginSubmitResult
        state={state}
        onReturnToForm={() => undefined}
        onRetry={() => undefined}
        onViewMyPlugins={() => undefined}
        onViewSubmission={() => undefined}
      />
    </I18nextProvider>,
  )
}

function bumpVersionError(sourceType: string | null): PluginSubmitState {
  return {
    kind: 'error',
    descriptor: {
      errorCode: 'PLUGIN_CONFLICT_BUMP_VERSION',
      i18nKey: 'plugin.error.versionExists.title',
      guidance: 'BUMP_VERSION',
      known: true,
      details: sourceType === null ? {} : { sourceType },
    },
  }
}

describe('plugin submit result: the version-conflict next step', () => {
  afterEach(cleanup)

  it('sends a git author to bump the version in the repository', async () => {
    await mount(bumpVersionError('git'))
    expect(screen.getByText(copy.title)).toBeTruthy()
    expect(screen.getByTestId('plugin-result-next-step').textContent).toBe(copy.hint)
  })

  it('sends a bundled (zip / folder) author to package.json instead of a repository', async () => {
    await mount(bumpVersionError('zip'))
    // 压缩包作者手上没有"仓库可改"，复用 git 那句会把用户指向不存在的入口。
    expect(screen.getByTestId('plugin-result-next-step').textContent).toBe(copy.publishHint)
  })

  it('falls back to the bundled sentence when the server sends no sourceType', async () => {
    await mount(bumpVersionError(null))
    expect(screen.getByTestId('plugin-result-next-step').textContent).toBe(copy.publishHint)
  })

  it('renders no next step for failures that have no executable action', async () => {
    await mount({
      kind: 'error',
      descriptor: {
        errorCode: 'PLUGIN_AUTH_NO_PERMISSION',
        i18nKey: 'plugin.error.noPermission',
        guidance: 'NONE',
        known: true,
        details: {},
      },
    })
    expect(screen.queryByTestId('plugin-result-next-step')).toBeNull()
  })
})

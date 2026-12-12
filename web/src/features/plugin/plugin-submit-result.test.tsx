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

  it('shows the server wording when the failure carries no stable code', async () => {
    // 服务端只回 msg、不回 errorCode 时，通用文案会把「缺清单 / 语法错 / 没写 dsh.bundle」
    // 塌成同一句；原文是作者唯一能看到的真实原因。
    await mount({
      kind: 'error',
      descriptor: {
        errorCode: null,
        i18nKey: 'plugin.error.unknown',
        guidance: 'NONE',
        known: false,
        details: {},
        upstreamMessage: '插件包无效：Missing required file: package.json at root',
      },
    })
    expect(screen.getByText('插件包无效：Missing required file: package.json at root')).toBeTruthy()
  })

  it('keeps the code-table wording when a stable code is present', async () => {
    // 有码时码表文案已经足够准确，原文不再上屏，避免两句话互相打架。
    await mount({
      kind: 'error',
      descriptor: {
        errorCode: 'PLUGIN_AUTH_NO_PERMISSION',
        i18nKey: 'plugin.error.noPermission',
        guidance: 'NONE',
        known: true,
        details: {},
        upstreamMessage: 'should not be rendered',
      },
    })
    expect(screen.getByText(en.plugin.error.noPermission)).toBeTruthy()
    expect(screen.queryByText('should not be rendered')).toBeNull()
  })
})

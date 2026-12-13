/** @vitest-environment jsdom */
/**
 * 插件结果面板与技能页 `PublishResultPanel` 同构的口径锁定。
 *
 * 三个容易复发的缺陷：
 * 1. 受理成功曾共用一句「提交已受理 / 当前状态：{{status}}」，DRAFT 的阶段标签也叫「已受理」，
 *    标题与描述互为同义反复；现在一个状态一条文案。
 * 2. 「该版本已存在」曾被塞进通用错误面板；现在与技能一致走 `version-conflict` 专用态 + 更换包按钮。
 * 3. 未知状态曾借用技能侧文案，把用户指去「我的技能」；现在是插件自己的句子。
 */

import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createInstance } from 'i18next'
import { I18nextProvider } from 'react-i18next'
import en from '@/i18n/locales/en.json'
import { PluginSubmitResult, type PluginSubmissionSnapshot, type PluginSubmitState } from './plugin-submit-result'

const copy = en.plugin.submit.result
const acceptedCopy = copy.accepted as unknown as Record<string, { title: string; description: string }>

const PHASES = [
  'DRAFT', 'BUILDING', 'BUILD_FAILED', 'SCANNING', 'UPLOADED', 'PENDING_REVIEW', 'PUBLISHING',
  'PUBLISHED', 'SCAN_FAILED', 'PUBLISH_FAILED', 'REJECTED', 'YANKED',
] as const

const FAILED_PHASES = ['BUILD_FAILED', 'SCAN_FAILED', 'PUBLISH_FAILED', 'REJECTED', 'YANKED'] as const

const SNAPSHOT: PluginSubmissionSnapshot = {
  namespace: 'private-team',
  packageName: '@private-team/fixture',
  version: '1.0.0',
}

const noop = () => undefined

async function mount(
  state: PluginSubmitState,
  overrides: {
    onReturnToForm?: () => void
    onReplacePackage?: () => void
    onViewMyPlugins?: () => void
    onViewSubmission?: (submitted: PluginSubmissionSnapshot) => void
  } = {},
) {
  const i18n = createInstance()
  await i18n.init({ lng: 'en', fallbackLng: false, resources: { en: { translation: en } } })
  render(
    <I18nextProvider i18n={i18n}>
      <PluginSubmitResult
        state={state}
        onReturnToForm={overrides.onReturnToForm ?? noop}
        onReplacePackage={overrides.onReplacePackage ?? noop}
        onViewMyPlugins={overrides.onViewMyPlugins ?? noop}
        onViewSubmission={overrides.onViewSubmission ?? noop}
      />
    </I18nextProvider>,
  )
}

function acceptedState(status: string, submitted: PluginSubmissionSnapshot = SNAPSHOT): PluginSubmitState {
  return { kind: 'accepted', result: { versionId: 7, status, pollAfterMs: 1000, guidance: null }, submitted }
}

describe('plugin submit result: one sentence per version status', () => {
  afterEach(cleanup)

  it.each(PHASES)('renders %s with its own title and description', async (status) => {
    await mount(acceptedState(status))
    expect(screen.getByRole('heading').textContent).toBe(acceptedCopy[status].title)
    expect(screen.getByText(acceptedCopy[status].description)).toBeTruthy()
    // 标题必须能区分状态，否则又回到「一句话套所有阶段」。
    const others = PHASES.filter(value => value !== status)
    expect(others.some(value => acceptedCopy[value].title === acceptedCopy[status].title)).toBe(false)
  })

  it.each(FAILED_PHASES)('treats %s as a closed conclusion, not a cheerful receipt', async (status) => {
    await mount(acceptedState(status))
    expect(screen.getByRole('alert')).toBeTruthy()
  })

  it('falls back to the plugin wording for an unknown status, never to "My skills"', async () => {
    await mount(acceptedState('SOMETHING_NEW'))
    expect(screen.getByRole('heading').textContent).toBe(acceptedCopy.unrecognized.title)
    const panel = screen.getByRole('status').textContent ?? ''
    expect(panel).toContain(acceptedCopy.unrecognized.description)
    expect(panel).not.toMatch(/My skills/i)
    expect(screen.queryByText('SOMETHING_NEW')).toBeNull()
  })

  it('prints the receipt hint before the coordinate, like the skill panel', async () => {
    await mount(acceptedState('DRAFT'))
    const panel = screen.getByRole('status').textContent ?? ''
    const hint = panel.indexOf(copy.receiptHint)
    expect(hint).toBeGreaterThan(-1)
    expect(hint).toBeLessThan(panel.indexOf('@private-team/fixture'))
  })

  it('shows the coordinate as a slug, not the raw package name', async () => {
    await mount(acceptedState('SCANNING', { namespace: 'private-team', packageName: '@private-team/My_Plugin', version: '2.1.0' }))
    expect(screen.getByTestId('plugin-result-coordinate').textContent).toBe('@private-team/my-plugin · 2.1.0')
  })

  it('keeps the accepted buttons: view this version plus back to my plugins', async () => {
    const onViewSubmission = vi.fn()
    const onViewMyPlugins = vi.fn()
    await mount(acceptedState('PENDING_REVIEW'), { onViewSubmission, onViewMyPlugins })
    screen.getByRole('button', { name: copy.viewVersion }).click()
    expect(onViewSubmission).toHaveBeenCalledWith(SNAPSHOT)
    screen.getByRole('button', { name: copy.myPlugins }).click()
    expect(onViewMyPlugins).toHaveBeenCalled()
  })
})

describe('plugin submit result: server-side build states', () => {
  afterEach(cleanup)

  it('says the build is still running instead of borrowing the scan wording', async () => {
    await mount(acceptedState('BUILDING'))
    // 构建是扫描的前置步骤：这一态借用 SCANNING 的说法，作者会去等一场还没开始的扫描。
    expect(screen.getByRole('heading').textContent).toBe(acceptedCopy.BUILDING.title)
    expect(screen.queryByRole('alert')).toBeNull()
    expect(screen.getByRole('status').textContent).toContain(acceptedCopy.BUILDING.description)
  })

  it('treats a failed build as nothing published, and names the repair action', async () => {
    await mount(acceptedState('BUILD_FAILED'))
    const panel = screen.getByRole('alert').textContent ?? ''
    expect(panel).toContain(acceptedCopy.BUILD_FAILED.description)
    // 作者要知道下一步在哪：面板本身不给按钮，修复入口是本次版本生命周期卡里的「重试构建」。
    expect(panel).toContain('Retry build')
    expect(screen.getByRole('button', { name: copy.viewVersion })).toBeTruthy()
  })
})

describe('plugin submit result: version conflict mirrors the skill panel', () => {
  afterEach(cleanup)

  it('uses the shared title and the package-replace action', async () => {
    const onReplacePackage = vi.fn()
    await mount({ kind: 'version-conflict', version: '1.2.3', sourceType: 'zip' }, { onReplacePackage })
    expect(screen.getByRole('heading').textContent).toBe(copy['version-conflict'].title.replace('{{version}}', '1.2.3'))
    expect(screen.getByText(copy['version-conflict'].description)).toBeTruthy()
    // 技能侧同样只有一个动作按钮，不再并列「重试 / 返回继续编辑」。
    expect(screen.getAllByRole('button')).toHaveLength(1)
    screen.getByRole('button', { name: copy.replacePackage }).click()
    expect(onReplacePackage).toHaveBeenCalled()
    expect(screen.getByRole('alert')).toBeTruthy()
  })

  it('appends the source-specific bump step for git, keeping PRD §6.4 actionable', async () => {
    await mount({ kind: 'version-conflict', version: '1.2.3', sourceType: 'git' })
    const panel = screen.getByRole('alert').textContent ?? ''
    expect(panel).toContain(copy['version-conflict'].description)
    expect(panel).toContain(en.plugin.error.versionExists.hint)
  })

  it('sends an npm author upstream instead of to a repository', async () => {
    await mount({ kind: 'version-conflict', version: '1.2.3', sourceType: 'npm' })
    expect(screen.getByRole('alert').textContent).toContain(en.plugin.error.versionExists.npmHint)
  })
})

describe('plugin submit result: unknown and error states', () => {
  afterEach(cleanup)

  it('offers the same two actions as the skill unknown state', async () => {
    const onViewMyPlugins = vi.fn()
    const onReturnToForm = vi.fn()
    await mount({ kind: 'unknown' }, { onViewMyPlugins, onReturnToForm })
    expect(screen.getByRole('heading').textContent).toBe(copy.unknown.title)
    expect(screen.getByText(copy.unknown.description)).toBeTruthy()
    screen.getByRole('button', { name: copy.checkMyPlugins }).click()
    expect(onViewMyPlugins).toHaveBeenCalled()
    screen.getByRole('button', { name: copy.returnToForm }).click()
    expect(onReturnToForm).toHaveBeenCalled()
  })

  it.each(['forbidden', 'invalid', 'failed'] as const)('titles the %s tier like the skill panel', async (reason) => {
    await mount({
      kind: 'error',
      reason,
      descriptor: {
        errorCode: 'PLUGIN_AUTH_NO_PERMISSION',
        i18nKey: 'plugin.error.noPermission',
        guidance: 'NONE',
        known: true,
        details: {},
      },
    })
    expect(screen.getByRole('heading').textContent).toBe(copy.error[reason].title)
    // 有码时描述保留码表那句（比通用句更准），但不再出现额外的错误码行。
    expect(screen.getByText(en.plugin.error.noPermission)).toBeTruthy()
    expect(screen.queryByText('PLUGIN_AUTH_NO_PERMISSION')).toBeNull()
    expect(screen.queryByTestId('plugin-result-next-step')).toBeNull()
  })

  it('shows the server wording when the failure carries no stable code', async () => {
    // 服务端只回 msg、不回 errorCode 时，通用文案会把「缺清单 / 语法错 / 没写 dsh.bundle」
    // 塌成同一句；原文是作者唯一能看到的真实原因。
    await mount({
      kind: 'error',
      reason: 'invalid',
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
})

describe('plugin submit result: submitting', () => {
  afterEach(cleanup)

  it('interpolates the label and version like the skill panel', async () => {
    await mount({ kind: 'submitting', label: 'Plugin Market', version: '1.2.3' })
    expect(screen.getByRole('heading').textContent).toBe(copy.submitting.title)
    expect(screen.getByText('Sending Plugin Market 1.2.3. Please wait.')).toBeTruthy()
    expect(screen.getByRole('button', { name: copy.submitting.button }).hasAttribute('disabled')).toBe(true)
  })
})

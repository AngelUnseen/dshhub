import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import {
  PLUGIN_SUBMIT_DISABLED_FALLBACK_I18N_KEY,
  PLUGIN_SUBMIT_DISABLED_I18N_PREFIX,
  PLUGIN_SUBMIT_DISABLED_REASON_CODES,
  pluginSubmitDisabledHintKey,
  pluginSubmitDisabledHintKeyForSpace,
} from './plugin-submit-capability'

type Locale = 'zh' | 'en' | 'ko' | 'ru'
const LOCALES: readonly Locale[] = ['zh', 'en', 'ko', 'ru']

function loadLocale(locale: Locale): Record<string, unknown> {
  return JSON.parse(readFileSync(`src/i18n/locales/${locale}.json`, 'utf8')) as Record<string, unknown>
}

function readPath(bundle: Record<string, unknown>, path: string): unknown {
  return path.split('.').reduce<unknown>((node, key) => {
    if (node && typeof node === 'object' && key in (node as Record<string, unknown>)) {
      return (node as Record<string, unknown>)[key]
    }
    return undefined
  }, bundle)
}

const bundles = Object.fromEntries(LOCALES.map((locale) => [locale, loadLocale(locale)])) as
  Record<Locale, Record<string, unknown>>

describe('plugin submit capability mapping (T04)', () => {
  it('maps every server reasonCode to plugin.submit.capability.disabled.{reasonCode}', () => {
    expect(PLUGIN_SUBMIT_DISABLED_REASON_CODES).toEqual([
      'publishDisabled',
      'reviewNotReady',
      'spaceNotEnabled',
    ])
    for (const reasonCode of PLUGIN_SUBMIT_DISABLED_REASON_CODES) {
      expect(pluginSubmitDisabledHintKey(reasonCode))
        .toBe(`${PLUGIN_SUBMIT_DISABLED_I18N_PREFIX}${reasonCode}`)
    }
  })

  it('resolves every reasonCode to an existing key in all four languages', () => {
    for (const reasonCode of PLUGIN_SUBMIT_DISABLED_REASON_CODES) {
      const key = pluginSubmitDisabledHintKey(reasonCode)
      for (const locale of LOCALES) {
        const text = readPath(bundles[locale], key)
        expect(typeof text, `${locale} missing ${key}`).toBe('string')
        expect((text as string).length, `${locale} has empty ${key}`).toBeGreaterThan(0)
      }
    }
  })

  it('keeps the P0 team-space wording verbatim in zh (PRD §12 v2.11)', () => {
    expect(readPath(bundles.zh, 'plugin.submit.capability.disabled.reviewNotReady'))
      .toBe('审核将在治理阶段开放')
  })

  it('degrades unknown / missing reasonCodes to the generic key without throwing', () => {
    for (const unknown of [undefined, null, '', 'phaseP0', 'REVIEW_NOT_READY', 42, {}]) {
      expect(pluginSubmitDisabledHintKey(unknown)).toBe(PLUGIN_SUBMIT_DISABLED_FALLBACK_I18N_KEY)
    }
    for (const locale of LOCALES) {
      expect(typeof readPath(bundles[locale], PLUGIN_SUBMIT_DISABLED_FALLBACK_I18N_KEY)).toBe('string')
    }
  })

  it('prefers the per-space reasonCode and falls back to the top-level one', () => {
    expect(pluginSubmitDisabledHintKeyForSpace({ reasonCode: 'spaceNotEnabled' }, 'publishDisabled'))
      .toBe(`${PLUGIN_SUBMIT_DISABLED_I18N_PREFIX}spaceNotEnabled`)
    expect(pluginSubmitDisabledHintKeyForSpace({ reasonCode: null }, 'reviewNotReady'))
      .toBe(`${PLUGIN_SUBMIT_DISABLED_I18N_PREFIX}reviewNotReady`)
    expect(pluginSubmitDisabledHintKeyForSpace({}, null))
      .toBe(PLUGIN_SUBMIT_DISABLED_FALLBACK_I18N_KEY)
  })

  // 内部动作措辞（design §16 S20）由 `make web-lint-gate` 直接扫四语言 JSON 守住：
  // 这里不再重复一份禁用词表，避免在受扫描目录里出现这些字面量本身。
})

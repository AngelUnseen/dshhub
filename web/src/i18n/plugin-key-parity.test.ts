import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import { PLUGIN_ERROR_CODES, resolvePluginError } from '../features/plugin/plugin-error-codes'

type Locale = 'zh' | 'en' | 'ko' | 'ru'
const LOCALES: readonly Locale[] = ['zh', 'en', 'ko', 'ru']
const PLURAL_SUFFIX = /_(zero|one|two|few|many|other)$/

/** i18next plural variants are one logical key, so parity compares normalized keys. */
function flattenKeys(value: unknown, prefix = '', target: Set<string> = new Set<string>()): Set<string> {
  if (value === null || typeof value !== 'object' || Array.isArray(value)) {
    target.add(prefix.replace(PLURAL_SUFFIX, ''))
    return target
  }
  for (const [key, child] of Object.entries(value as Record<string, unknown>)) {
    flattenKeys(child, prefix ? `${prefix}.${key}` : key, target)
  }
  return target
}

function loadKeys(locale: Locale): Set<string> {
  const content = readFileSync(`src/i18n/locales/${locale}.json`, 'utf8')
  return flattenKeys(JSON.parse(content) as unknown)
}

const bundles = Object.fromEntries(LOCALES.map((locale) => [locale, loadKeys(locale)])) as Record<Locale, Set<string>>

describe('T01 i18n snapshot: plugin.* namespace is four-language even', () => {
  it('has no missing or extra logical keys in any locale (bidirectional)', () => {
    for (const locale of LOCALES) {
      const missing = [...bundles.en].filter((key) => !bundles[locale].has(key))
      const extra = [...bundles[locale]].filter((key) => !bundles.en.has(key))
      expect({ locale, missing, extra }).toEqual({ locale, missing: [], extra: [] })
    }
  })

  it('keeps every frozen errorCode i18n key in all four languages', () => {
    for (const code of PLUGIN_ERROR_CODES) {
      const key = resolvePluginError(code).i18nKey
      for (const locale of LOCALES) {
        expect(bundles[locale].has(key), `${locale} missing ${key}`).toBe(true)
      }
    }
  })

  it('retains governance/submitter-only scan disclosure keys in all four languages', () => {
    const required = [
      'plugin.scan.verdict.clear',
      'plugin.scan.verdict.review',
      'plugin.scan.verdict.red',
      'plugin.scan.verdict.waived',
      'plugin.scan.capability.shell',
      'plugin.scan.capability.fs-read',
      'plugin.scan.capability.fs-write',
      'plugin.scan.capability.network',
      'plugin.scan.capability.credentials',
      'plugin.scan.capability.env',
      'plugin.scan.capability.subagent',
      'plugin.scan.capability.host-runtime',
      'plugin.scan.capability.llm',
      'plugin.scan.capability.dynamic-code',
      'plugin.scan.redLine.install-script',
      'plugin.scan.redLine.core-tamper',
      'plugin.scan.redLine.creds-network',
      'plugin.scan.redLine.plaintext-http',
      'plugin.scan.redLine.literal-ip',
      'plugin.scan.evidence.title',
      'plugin.scan.disclaimer.title',
      'plugin.scan.disclaimer.body',
      'plugin.scan.disclaimer.limitation1',
      'plugin.scan.disclaimer.limitation2',
      'plugin.scan.disclaimer.limitation3',
      'plugin.scan.disclaimer.limitation4',
      'plugin.scan.disclaimer.limitation5',
      'plugin.scan.toolVersion',
      'plugin.scan.scannedAt',
      'plugin.scan.fingerprint',
      'plugin.scan.falsePositive.link',
    ]
    for (const key of required) {
      for (const locale of LOCALES) {
        expect(bundles[locale].has(key), `${locale} missing ${key}`).toBe(true)
      }
    }
  })

  it('does not introduce the forbidden npm version input keys', () => {
    for (const key of ['plugin.submit.source.npm.version', 'plugin.submit.source.npm.versionPlaceholder']) {
      for (const locale of LOCALES) {
        expect(bundles[locale].has(key), `${locale} must not define ${key}`).toBe(false)
      }
    }
    expect(bundles.en.has('plugin.error.unknown')).toBe(true)
  })
})

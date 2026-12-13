import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'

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

const T05_KEYS = [
  'plugin.submit.action.next',
  'plugin.submit.action.nextHint',
  'plugin.submit.action.missingSummary',
  'plugin.submit.action.submitting',
  'plugin.submit.source.tab.git',
  'plugin.submit.source.tab.package',
  'plugin.submit.source.git.resolve',
  'plugin.submit.source.git.resolving',
  'plugin.submit.source.git.resolved',
  'plugin.submit.preview.failed',
  'plugin.submit.preview.retry',
  'plugin.submit.warning.ENTRY_COUNT_LARGE',
  'plugin.submit.warning.UNCOMPRESSED_LARGE',
  'plugin.submit.result.submitting.title',
  'plugin.submit.result.submitting.button',
  'plugin.submit.result.version-conflict.title',
  'plugin.submit.result.version-conflict.description',
  'plugin.submit.result.unknown.title',
  'plugin.submit.result.unknown.description',
  'plugin.submit.result.error.forbidden.title',
  'plugin.submit.result.error.invalid.title',
  'plugin.submit.result.error.failed.title',
  'plugin.submit.result.accepted.DRAFT.title',
  'plugin.submit.result.accepted.DRAFT.description',
  'plugin.submit.result.accepted.SCANNING.title',
  'plugin.submit.result.accepted.PENDING_REVIEW.description',
  'plugin.submit.result.accepted.PUBLISH_FAILED.title',
  'plugin.submit.result.accepted.SCAN_FAILED.description',
  'plugin.submit.result.accepted.YANKED.description',
  'plugin.submit.result.accepted.unrecognized.title',
  'plugin.submit.result.previousPublished',
  'plugin.submit.result.viewVersion',
  'plugin.submit.result.myPlugins',
  'plugin.submit.result.replacePackage',
  'plugin.submit.result.checkMyPlugins',
  'plugin.submit.result.returnToForm',
  'plugin.submit.result.receiptHint',
  'plugin.visibility.formHint.public',
  'plugin.visibility.formHint.namespaceOnly',
  'plugin.visibility.formHint.private',
]

const PLURAL_SUFFIX = /_(zero|one|two|few|many|other)$/

function allKeys(value: unknown, prefix = '', target: Set<string> = new Set<string>()): Set<string> {
  if (value === null || typeof value !== 'object' || Array.isArray(value)) {
    target.add(prefix.replace(PLURAL_SUFFIX, ''))
    return target
  }
  for (const [key, child] of Object.entries(value as Record<string, unknown>)) {
    allKeys(child, prefix ? `${prefix}.${key}` : key, target)
  }
  return target
}

describe('T05 i18n keys', () => {
  it('defines every new key in all four languages', () => {
    for (const key of T05_KEYS) {
      for (const locale of LOCALES) {
        const value = readPath(bundles[locale], key)
        expect(typeof value, `${locale} missing ${key}`).toBe('string')
        expect((value as string).length, `${locale} empty ${key}`).toBeGreaterThan(0)
      }
    }
  })

  it('keeps the four locales bidirectionally identical', () => {
    const en = allKeys(bundles.en)
    for (const locale of LOCALES) {
      const keys = allKeys(bundles[locale])
      const missing = [...en].filter((key) => !keys.has(key))
      const extra = [...keys].filter((key) => !en.has(key))
      expect({ locale, missing, extra }).toEqual({ locale, missing: [], extra: [] })
    }
  })

  it('reuses the existing skill publish keys rather than inventing synonyms', () => {
    for (const locale of LOCALES) {
      expect(typeof readPath(bundles[locale], 'publish.settings')).toBe('string')
      expect(typeof readPath(bundles[locale], 'publish.visibilityOptions.public')).toBe('string')
      expect(typeof readPath(bundles[locale], 'publish.visibilityOptions.namespaceOnly')).toBe('string')
      expect(typeof readPath(bundles[locale], 'publish.visibilityOptions.private')).toBe('string')
      expect(typeof readPath(bundles[locale], 'publish.reviewNotice.description')).toBe('string')
    }
  })

  it('does not reintroduce npm version input keys', () => {
    for (const locale of LOCALES) {
      expect(readPath(bundles[locale], 'plugin.submit.source.npm.version')).toBeUndefined()
      expect(readPath(bundles[locale], 'plugin.submit.source.npm.versionPlaceholder')).toBeUndefined()
    }
  })
})

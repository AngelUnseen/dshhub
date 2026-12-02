import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import { PLUGIN_ERROR_CODES, resolvePluginError } from '../features/plugin/plugin-error-codes'

type Locale = 'zh' | 'en' | 'ko' | 'ru'
const LOCALES: readonly Locale[] = ['zh', 'en', 'ko', 'ru']
const PLURAL_SUFFIX = /_(zero|one|two|few|many|other)$/

/** i18next 的复数变体属于同一个逻辑键，四语言一致性比较前先做后缀归一化。 */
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

function loadBundle(locale: Locale): Record<string, unknown> {
  return JSON.parse(readFileSync(`src/i18n/locales/${locale}.json`, 'utf8')) as Record<string, unknown>
}

/** 按点分路径取原始文案；缺键返回 undefined（用于断言"存在且非空"，而不只是"键名在集合里"）。 */
function readPath(bundle: Record<string, unknown>, key: string): unknown {
  return key.split('.').reduce<unknown>((node, segment) => {
    if (node && typeof node === 'object' && segment in (node as Record<string, unknown>)) {
      return (node as Record<string, unknown>)[segment]
    }
    return undefined
  }, bundle)
}

/** design/frontend/04-i18n-keys.md 逐键规定的用户可见可见性文案（§8.4 三档终态 + 空间私有）。 */
const VISIBILITY_STATUS_KEYS = ['listed', 'namespaceOnly', 'private', 'spacePrivate'] as const
const VISIBILITY_NOTICE_KEYS = ['namespaceOnly', 'private', 'spacePrivate'] as const
const VISIBILITY_REQUIRED_KEYS = [
  ...VISIBILITY_STATUS_KEYS.map((key) => `plugin.visibility.status.${key}`),
  ...VISIBILITY_NOTICE_KEYS.map((key) => `plugin.visibility.notice.${key}`),
  'plugin.visibility.indexStatus.notPublic',
] as const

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

  it('carries the eight user-visible plugin.visibility.* keys as non-empty text in all four languages', () => {
    for (const locale of LOCALES) {
      const bundle = loadBundle(locale)
      for (const key of VISIBILITY_REQUIRED_KEYS) {
        const value = readPath(bundle, key)
        expect(typeof value, `${locale} missing ${key}`).toBe('string')
        expect((value as string).trim().length, `${locale} has an empty ${key}`).toBeGreaterThan(0)
      }
      // 四档状态文案必须互不相同：复制粘贴四份一样的会让「已上架 / 仅命名空间 / 私有 /
      // 已通过（仅空间内可见）」失去区分度，用户根本判断不出自己的插件在哪一档（PRD §8.4）。
      const labels = VISIBILITY_STATUS_KEYS.map((key) => readPath(bundle, `plugin.visibility.status.${key}`))
      expect(new Set(labels).size, `${locale} plugin.visibility.status.* must be four distinct labels`).toBe(4)
    }
  })

  it('keeps the S20 review notice fixed in every supported locale', () => {
    const expected: Record<Locale, string> = {
      zh: '该版本尚未上架，通过后才会进入插件市场与索引',
      en: 'This version is not listed yet. It can enter the plugin marketplace and index only after approval.',
      ko: '이 버전은 아직 등록되지 않았습니다. 승인된 후에만 플러그인 마켓과 인덱스에 추가될 수 있습니다.',
      ru: 'Эта версия ещё не размещена. Она сможет попасть в каталог плагинов и индекс только после одобрения.',
    }
    for (const language of LOCALES) {
      expect(readPath(loadBundle(language), 'plugin.review.notListed'), language).toBe(expected[language])
    }
  })

  it('ships the S13 file browser and review permission wording in all four locales', () => {
    const required = [
      ...['title', 'notice', 'empty', 'binary', 'sensitive', 'tooLarge', 'download',
        'purged', 'limitExceeded', 'mismatch', 'loading', 'error', 'pending']
        .map((key) => `plugin.review.files.${key}`),
      'plugin.review.authorSelfNotice',
      'plugin.review.canReview.reason.notSpaceAdmin',
      'plugin.review.canReview.reason.notPending',
      ...['stagedSubmissionNotFound', 'stagedFilePathInvalid', 'stagedFileNotFound',
        'stagedFileTooLarge', 'stagedArchiveLimitExceeded', 'stagedPackagePurged',
        'stagedPackageMismatch', 'fileBrowseDisabled'].map((key) => `plugin.error.${key}`),
    ]
    for (const locale of LOCALES) {
      const bundle = loadBundle(locale)
      for (const key of required) {
        expect(readPath(bundle, key), `${locale} missing ${key}`).toMatch(/\S/)
      }
      expect(Object.keys(readPath(bundle, 'plugin.review.canReview.reason') as object).sort())
        .toEqual(['notPending', 'notSpaceAdmin'])
      expect(PLUGIN_ERROR_CODES.some((code) => /SELF_?REVIEW/.test(code))).toBe(false)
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

  it('carries the T13 publish-chain keys as non-empty text in all four languages', () => {
    const required = [
      'plugin.review.awaitingPublish',
      'plugin.review.awaitingPublishReason',
      'plugin.review.publishRetry',
      ...['PENDING', 'PUBLISHING', 'FAILED', 'LISTED']
        .map((key) => `plugin.review.publishState.${key}`),
      ...['SCAN_PASSED', 'REVIEW_PENDING', 'APPROVED', 'PUBLISHING', 'LISTED', 'REJECTED', 'YANKED']
        .map((key) => `plugin.versionStatus.${key}`),
    ] as const
    for (const locale of LOCALES) {
      const bundle = loadBundle(locale)
      for (const key of required) {
        expect(readPath(bundle, key), `${locale} missing ${key}`).toMatch(/\S/)
      }
    }
  })

  it('never exposes 代发/内部源/私服 wording in any user-visible plugin copy (S-clean)', () => {
    const forbidden = ['代发', '内部源', '私服']
    for (const locale of LOCALES) {
      const bundle = loadBundle(locale)
      const pluginNode = readPath(bundle, 'plugin') as Record<string, unknown>
      const texts: string[] = []
      const collect = (value: unknown): void => {
        if (typeof value === 'string') {
          texts.push(value)
        } else if (value && typeof value === 'object') {
          for (const child of Object.values(value as Record<string, unknown>)) {
            collect(child)
          }
        }
      }
      collect(pluginNode)
      for (const text of texts) {
        for (const word of forbidden) {
          expect(text.includes(word), `${locale} plugin.* copy must not contain "${word}": ${text}`).toBe(false)
        }
      }
    }
  })
})

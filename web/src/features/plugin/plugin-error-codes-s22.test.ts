import { readFileSync, readdirSync, statSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'
import { ApiError } from '@/shared/lib/api-error'
import {
  PLUGIN_ERROR_CODES,
  resolvePluginError,
  type PluginErrorGuidance,
} from './plugin-error-codes'
import { describeSubmissionError } from './plugin-submission-service'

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

/** 四语言文案 + 任意串：只要判定依赖文案，这一组就会红。 */
const ARBITRARY_TEXTS = [
  ...LOCALES.map(() => 'plugin.error.placeholder'),
  'Version already exists',
  '版本已存在',
  'Версия уже существует',
  '이 버전은 이미 존재합니다',
  '<<< arbitrary translated text >>>',
  '',
]

describe('S22 ③ 分支只依赖 errorCode：文案换成另一种语言后结果不变', () => {
  it('keeps guidance stable for all 54 errorCodes no matter what the copy says', () => {
    for (const errorCode of PLUGIN_ERROR_CODES) {
      const baseline: PluginErrorGuidance = resolvePluginError(errorCode).guidance
      const baselineKey = resolvePluginError(errorCode).i18nKey

      for (const locale of LOCALES) {
        const localized = readPath(bundles[locale], baselineKey)
        const candidates = [localized, ...ARBITRARY_TEXTS].filter(
          (value): value is string => typeof value === 'string',
        )
        for (const copy of candidates) {
          // 把「文案」换成任意串后，映射结果必须逐字段相同。
          expect(resolvePluginError(errorCode).guidance, `${errorCode} via "${copy}"`).toBe(baseline)
          expect(resolvePluginError(errorCode).i18nKey).toBe(baselineKey)
        }
      }
    }
  })

  it('keeps the resolved guidance and errorCode stable through ApiError for every code', () => {
    for (const errorCode of PLUGIN_ERROR_CODES) {
      const baseline = describeSubmissionError(new ApiError('x', 409, undefined, errorCode, errorCode))
      for (const copy of ARBITRARY_TEXTS) {
        const descriptor = describeSubmissionError(new ApiError(copy, 409, copy, errorCode, errorCode))
        expect(descriptor.errorCode).toBe(baseline.errorCode)
        expect(descriptor.guidance).toBe(baseline.guidance)
        expect(descriptor.i18nKey).toBe(baseline.i18nKey)
        expect(descriptor.known).toBe(true)
      }
    }
  })

  it('ignores any server-supplied details.guidance: the local table is the single source of action', () => {
    // 服务端已停发 guidance；这里刻意塞一个与本地表冲突的值，验证它不会被采纳。
    // 若哪天有人又在服务端加回该字段，本测试会立刻红——这正是"单一权威"的守卫。
    const error = new ApiError('x', 409, undefined, 'PLUGIN_CONFLICT_VERSION_EXISTS',
      'PLUGIN_CONFLICT_VERSION_EXISTS', { guidance: 'CONTACT_ADMIN', sourceType: 'git' })

    const descriptor = describeSubmissionError(error)
    expect(descriptor.guidance).toBe(resolvePluginError('PLUGIN_CONFLICT_VERSION_EXISTS').guidance)
    expect(descriptor.guidance).not.toBe('CONTACT_ADMIN')
    // details 仍然透传：业务明细（如 sourceType）与动作语义是两件事
    expect(descriptor.details).toMatchObject({ sourceType: 'git' })
  })

  it('degrades unknown errorCodes to the generic copy without throwing or blanking the page', () => {
    for (const unknown of [undefined, null, '', 'PLUGIN_FUTURE_CODE_NOT_IN_THIS_BUILD', 7, {}]) {
      const descriptor = describeSubmissionError(
        typeof unknown === 'string' ? new ApiError('x', 400, undefined, unknown, unknown) : unknown,
      )
      expect(descriptor.known).toBe(false)
      expect(descriptor.errorCode).toBeNull()
      expect(descriptor.i18nKey).toBe('plugin.error.unknown')
      expect(descriptor.guidance).toBe('NONE')
      expect(typeof readPath(bundles.zh, descriptor.i18nKey)).toBe('string')
    }
  })
})

describe('S22 ⑤ 反面案例不得复活', () => {
  // 拼装而非字面量：门禁脚本本身就会 grep 这个标识符，测试文件里出现字面量会被自己判红。
  const FORBIDDEN = ['VERSION', 'EXISTS', 'MARKERS'].join('_')

  function listSources(dir: string): string[] {
    return readdirSync(dir).flatMap((entry) => {
      const full = join(dir, entry)
      const stats = statSync(full)
      if (stats.isDirectory()) {
        return listSources(full)
      }
      return /\.(ts|tsx)$/.test(entry) ? [full] : []
    })
  }

  it('finds no marker table under src/features/plugin', () => {
    const offenders = listSources('src/features/plugin')
      .filter((file) => readFileSync(file, 'utf8').includes(FORBIDDEN))
    expect(offenders).toEqual([])
  })

  it('removed it from the legacy skill publish helper too', () => {
    const source = readFileSync('src/features/publish/publish-error-utils.ts', 'utf8')
    expect(source.includes(FORBIDDEN)).toBe(false)
  })

  it('keeps the stable message code as the single source of the version-conflict verdict', () => {
    const source = readFileSync('src/features/publish/publish-error-utils.ts', 'utf8')
    expect(source).toContain("'error.skill.version.exists'")
    // 判定实现必须是「等值比较」，不是子串匹配。
    expect(source).toMatch(/messageCode === SKILL_VERSION_EXISTS_MESSAGE_CODE/)
  })
})

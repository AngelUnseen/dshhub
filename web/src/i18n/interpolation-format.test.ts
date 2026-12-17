import i18next from 'i18next'
import { describe, expect, it } from 'vitest'
import en from './locales/en.json'
import ko from './locales/ko.json'
import ru from './locales/ru.json'
import zh from './locales/zh.json'

/**
 * i18next v21.3 之后把默认插值定回 `{{name}}`；单个花括号不会被替换，会原样显示给用户
 * （插件删除弹窗一度写成 `{plugin}` / `{slug}`，界面上就真的显示大括号和变量名）。
 * 这两条用例把「写法」和「真的能渲染」一起钉住，避免再靠肉眼看界面发现。
 */
const bundles = { zh, en, ko, ru } as const
type Locale = keyof typeof bundles
const LOCALES: readonly Locale[] = ['zh', 'en', 'ko', 'ru']

/** 只认「标识符形状」的单花括号，避免把代码示例里的裸 `{}` 误判。 */
const SINGLE_BRACE = /(?<!\{)\{[a-zA-Z_][a-zA-Z0-9_]*\}(?!\})/g

function flatten(value: unknown, prefix = ''): Array<[string, string]> {
  if (typeof value === 'string') return [[prefix, value]]
  if (!value || typeof value !== 'object' || Array.isArray(value)) return []
  return Object.entries(value as Record<string, unknown>).flatMap(([key, child]) =>
    flatten(child, prefix ? `${prefix}.${key}` : key),
  )
}

/** 取一层文案；点分路径与嵌套对象并存（`skillDetail` 里还有 `revocationStatus` 这类子对象）。 */
function readCopy(node: unknown, key: string): string {
  const value = (node as Record<string, unknown> | undefined)?.[key]
  if (typeof value !== 'string') throw new Error(`${key} is not a flat string key`)
  return value
}

/** 中西文之间是否留空格属于排版细节，比较句式时不参与；「npm 包」两边都归一后相等。 */
function normalizeSpacing(text: string): string {
  return text.replace(/\s+(?=[A-Za-z])/g, '')
}

describe('i18n interpolation placeholders', () => {
  it('never leaves a single-brace placeholder in any locale', () => {
    const offences: string[] = []
    for (const locale of LOCALES) {
      for (const [key, text] of flatten(bundles[locale])) {
        const matches = text.match(SINGLE_BRACE)
        if (matches) offences.push(`${locale}:${key} -> ${matches.join(', ')}`)
      }
    }
    expect(offences).toEqual([])
  })

  it('renders the plugin delete copy with the real plugin name and slug', async () => {
    const instance = i18next.createInstance()
    await instance.init({ lng: 'zh', resources: { zh: { translation: zh } } })

    const values = { plugin: 'my-plugin', slug: 'my-plugin', version: '1.2.0' }
    // 只要文案里还留着单花括号，这里就会原样吐出 `{plugin}` 之类，断言立刻失败。
    for (const key of [
      'plugin.delete.confirmDescription',
      'plugin.delete.inputDescription',
      'plugin.delete.successDescription',
      'detail.deleteVersionConfirmDescription',
      'plugin.delete.versionSuccessDescription',
    ] as const) {
      const rendered = instance.t(key, values)
      expect(rendered, key).not.toContain('{')
      expect(rendered, key).not.toContain('}')
    }
    expect(instance.t('plugin.delete.confirmDescription', values))
      .toBe('删除后会彻底移除“my-plugin”的所有版本、文件和 npm 包，且无法恢复。')
    expect(instance.t('plugin.delete.inputDescription', values)).toBe('请输入插件 slug“my-plugin”后继续。')
  })

  /**
   * 插件删除的两级确认必须与技能详情页逐句同形：用户在同站的两个同类操作里
   * 不该看到两套措辞（「即将彻底删除 X。此操作不可撤销」vs「删除后会彻底移除…」）。
   * 只钉中文——它是文案基准，三种译文各自跟随。
   */
  it('mirrors the skill delete copy with 技能 renamed to 插件', () => {
    const pairs: Array<[string, string]> = [
      ['deletePluginHard', 'deleteSkillHard'],
      ['continue', 'deleteContinue'],
      ['final', 'deleteFinal'],
      ['confirmTitle', 'deleteSkillConfirmTitle'],
      ['confirmDescription', 'deleteSkillConfirmDescription'],
      ['inputTitle', 'deleteSkillInputTitle'],
      ['inputDescription', 'deleteSkillInputDescription'],
      ['inputPlaceholder', 'deleteSkillInputPlaceholder'],
      ['warning', 'deleteSkillWarning'],
      ['successTitle', 'deleteSkillSuccessTitle'],
      ['successDescription', 'deleteSkillSuccessDescription'],
      ['errorTitle', 'deleteSkillErrorTitle'],
    ]
    for (const [pluginKey, skillKey] of pairs) {
      const source = skillKey === 'deleteContinue' ? zh.detail.deleteContinue
        : skillKey === 'deleteFinal' ? zh.detail.deleteFinal
        : skillKey === 'deleteSkillHard' ? readCopy(zh.auditAction, skillKey)
        : readCopy(zh.skillDetail, skillKey)
      const expected = normalizeSpacing(
        source
          .replaceAll('技能', '插件')
          .replaceAll('{{skill}}', '{{plugin}}')
          // 只换名词：插件的制品是 npm tarball（技能侧叫「下载包」），句式仍与技能侧同形。
          .replaceAll('下载包', ' npm 包'),
      )
      const actual = pluginKey === 'continue' ? zh.detail.deleteContinue
        : pluginKey === 'final' ? zh.detail.deleteFinal
        : readCopy(zh.plugin.delete, pluginKey)
      expect(normalizeSpacing(actual), pluginKey).toBe(expected)
    }
  })
})

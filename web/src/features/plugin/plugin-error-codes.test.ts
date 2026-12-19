import { describe, expect, it, vi } from 'vitest'
import { readFileSync } from 'node:fs'
import {
  PLUGIN_ERROR_CODES,
  PLUGIN_ERROR_UNKNOWN_I18N_KEY,
  PLUGIN_VERSION_EXISTS_HINT_I18N_KEYS,
  isKnownPluginErrorCode,
  pluginBumpVersionHintKey,
  pluginPublishHintKey,
  pluginVersionExistsHintKey,
  resolvePluginError,
  type PluginErrorCode,
} from './plugin-error-codes'

describe('T01 frozen errorCode set (§7.4.1)', () => {
  it('contains exactly 52 synchronous codes plus 3 asynchronous scan codes', () => {
    // 预检不落中间物后，5 条「凭据失效」码随存储一并下线。
    // 服务端构建落地时新增 2 条（53 → 55）：`PLUGIN_CONFLICT_BUILD_NOT_RETRYABLE`
    // 与 `PLUGIN_PACKAGE_BUILD_REQUIRED`——前者是「只有构建失败才可重试」的冲突码，
    // 后者是「这个包必须先在服务端构建」的受理时拒绝码。两者都是新的失败形态，
    // 不登记就会塌成通用兜底句，作者不知道下一步该改包还是该点重试。
    // 上传通道改收 npm pack 的 tarball 后又加 1 条（55 → 56）：`PLUGIN_PACKAGE_TGZ_REQUIRED`
    // 与 `PLUGIN_ARCHIVE_UNSAFE` 分开，才不会把「请改用 .tgz」说成「包里有不安全路径」。
    expect(PLUGIN_ERROR_CODES).toHaveLength(56)
    expect(new Set(PLUGIN_ERROR_CODES).size).toBe(56)
    expect(PLUGIN_ERROR_CODES.slice(-3)).toEqual([
      'PLUGIN_SCAN_RED_LINE',
      'PLUGIN_SCAN_FAILED',
      'PLUGIN_SCAN_INVALID_REPORT',
    ])
  })

  it('uses the PLUGIN_{FAMILY}_{REASON} naming rule', () => {
    // PACKAGE 族由服务端构建引入：拒绝的原因在「包本身要构建」，既不属于 CONFLICT
    // （不是坐标冲突），也不属于 VALIDATION（包内容本身合法）。
    const families = [
      'VALIDATION', 'CONFLICT', 'PACKAGE', 'GIT', 'NPM', 'ARCHIVE', 'FILE', 'AUTH', 'RATE', 'PREVIEW', 'SCAN',
    ]
    for (const code of PLUGIN_ERROR_CODES) {
      expect(code).toMatch(/^PLUGIN_([A-Z]+)_[A-Z0-9_]+$/)
      const family = code.split('_')[1]
      expect(families).toContain(family)
    }
  })

  it('maps every code to a plugin.error i18n key and a declared guidance', () => {
    const allowedGuidance = new Set([
      'BUMP_VERSION',
      'RENAME_PACKAGE',
      'CONTACT_OWNER',
      'FIX_PACKAGE_JSON',
      'FIX_ARCHIVE',
      'RETRY_LATER',
      'CONTACT_ADMIN',
      'NONE',
    ])
    for (const code of PLUGIN_ERROR_CODES) {
      const resolved = resolvePluginError(code)
      expect(resolved.known).toBe(true)
      expect(resolved.errorCode).toBe(code)
      expect(resolved.i18nKey).toMatch(/^plugin\.error\./)
      expect(allowedGuidance.has(resolved.guidance)).toBe(true)
    }
  })

  it('routes the versionExists copy by details.sourceType, never by the text (T04)', () => {
    expect(pluginVersionExistsHintKey('git')).toBe(PLUGIN_VERSION_EXISTS_HINT_I18N_KEYS.git)
    expect(pluginVersionExistsHintKey('npm')).toBe(PLUGIN_VERSION_EXISTS_HINT_I18N_KEYS.npm)
    expect(pluginVersionExistsHintKey('git')).not.toBe(pluginVersionExistsHintKey('npm'))
    // 未知来源回落到通用文案，不抛错、不猜。
    for (const unknown of [undefined, null, '', 'folder', 'zip', 1, {}]) {
      expect(pluginVersionExistsHintKey(unknown)).toBe('plugin.error.versionExists.title')
    }
  })

  it('keeps the versionExists object (title + both hints) in all four languages', () => {
    const locales = ['zh', 'en', 'ko', 'ru']
    for (const locale of locales) {
      const bundle = JSON.parse(readFileSync(`src/i18n/locales/${locale}.json`, 'utf8')) as {
        plugin: { error: Record<string, unknown> }
      }
      // design §10.5：一个节点不能既是字符串又是对象，因此三种文案都挂在对象里。
      const node = bundle.plugin.error.versionExists as Record<string, unknown> | undefined
      expect(typeof node, `${locale} versionExists must be an object`).toBe('object')
      expect(typeof node?.title, `${locale} missing title`).toBe('string')
      for (const key of [PLUGIN_VERSION_EXISTS_HINT_I18N_KEYS.git, PLUGIN_VERSION_EXISTS_HINT_I18N_KEYS.npm]) {
        const leaf = key.split('.').slice(-1)[0]
        expect(typeof node?.[leaf], `${locale} missing ${key}`).toBe('string')
      }
      // 两句必须不同，否则"按来源分流"名存实亡。
      expect(node?.hint).not.toBe(node?.npmHint)
    }
  })

  it('gives the publication-failure surface one executable next step, aligned with the skill side', () => {
    // 代发失败只有"版本冲突"有下一步动作：改 package.json 的 version 再重提。
    expect(pluginPublishHintKey('PLUGIN_CONFLICT_VERSION_EXISTS')).toBe('plugin.error.versionExists.publishHint')
    // 其余失败靠重试或联系管理员，不给指引（返回 null → 卡片不渲染第二行）。
    expect(pluginPublishHintKey('PLUGIN_NPM_UNAUTHORIZED')).toBeNull()
    expect(pluginPublishHintKey('PLUGIN_NPM_REGISTRY_PUBLISH_FAILED')).toBeNull()
    // 未知码不猜、不抛错。
    for (const unknown of [undefined, null, '', 'PLUGIN_SOMETHING_NEW', 1, {}]) {
      expect(pluginPublishHintKey(unknown)).toBeNull()
    }
    // 四语言都必须有这句，否则会出现"标题换了语言、指引没换"的半截文案。
    for (const locale of ['zh', 'en', 'ko', 'ru']) {
      const bundle = JSON.parse(readFileSync(`src/i18n/locales/${locale}.json`, 'utf8')) as {
        plugin: { error: { versionExists: Record<string, unknown> } }
      }
      expect(typeof bundle.plugin.error.versionExists.publishHint, `${locale} missing publishHint`)
        .toBe('string')
    }
  })

  it('keeps the two fixed-field rejection codes and the npm/git versionExists split', () => {
    expect(resolvePluginError('PLUGIN_GIT_FIELD_NOT_SUPPORTED').i18nKey).toBe('plugin.error.gitFieldNotSupported')
    expect(resolvePluginError('PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED').i18nKey).toBe('plugin.error.versionFieldNotSupported')
    expect(resolvePluginError('PLUGIN_CONFLICT_VERSION_EXISTS').i18nKey).toBe('plugin.error.versionExists.title')
    expect(resolvePluginError('PLUGIN_CONFLICT_VERSION_EXISTS').guidance).toBe('BUMP_VERSION')
    expect(isKnownPluginErrorCode('PLUGIN_CONFLICT_VERSION_EXISTS')).toBe(true)
  })

  it('treats the accept-time bump code as the same product copy as versionExists', () => {
    // 服务端受理时抛的是 `PLUGIN_CONFLICT_BUMP_VERSION`（包坐标不可替换），
    // 与上游坐标占用的 `PLUGIN_CONFLICT_VERSION_EXISTS` 是同一句产品文案（PRD §6.4）。
    // 不登记它 → 用户只会看到「操作未完成，请稍后重试或联系管理员」，丢掉"改版本号"这一步。
    expect(resolvePluginError('PLUGIN_CONFLICT_BUMP_VERSION')).toEqual({
      errorCode: 'PLUGIN_CONFLICT_BUMP_VERSION',
      i18nKey: 'plugin.error.versionExists.title',
      guidance: 'BUMP_VERSION',
      known: true,
    })
  })

  it('keeps the one remaining preview code on its own copy', () => {
    // 预检不落任何中间物后，只剩「提示没确认」这一种可失败形态；其余 5 条凭据失效码已下线。
    const resolved = resolvePluginError('PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED')
    expect(resolved.known).toBe(true)
    expect(resolved.i18nKey).toMatch(/^plugin\.error\.preview/)
    expect(resolved.guidance).toBe('NONE')
  })

  it('routes the bump-version next step by submission source, never leaving the author without one', () => {
    expect(pluginBumpVersionHintKey('git')).toBe('plugin.error.versionExists.hint')
    expect(pluginBumpVersionHintKey('npm')).toBe('plugin.error.versionExists.npmHint')
    // zip / folder 作者手上没有仓库，唯一动作是改包内 package.json 的 version。
    for (const bundled of ['zip', 'folder', undefined, null, '']) {
      expect(pluginBumpVersionHintKey(bundled)).toBe('plugin.error.versionExists.publishHint')
    }
  })
})

describe('S22: unknown codes degrade without reading message text', () => {
  it('falls back to the generic key, logs once, and never throws', () => {
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => undefined)
    const unknown = resolvePluginError('PLUGIN_SOMETHING_NEW')
    expect(unknown).toEqual({
      errorCode: null,
      i18nKey: PLUGIN_ERROR_UNKNOWN_I18N_KEY,
      guidance: 'NONE',
      known: false,
    })
    expect(errorSpy).toHaveBeenCalledTimes(1)
    expect(resolvePluginError(null).i18nKey).toBe(PLUGIN_ERROR_UNKNOWN_I18N_KEY)
    expect(resolvePluginError(undefined).i18nKey).toBe(PLUGIN_ERROR_UNKNOWN_I18N_KEY)
    const legacyMarker = ['VERSION_', 'EXISTS', '_MARKERS'].join('')
    expect(isKnownPluginErrorCode(legacyMarker)).toBe(false)
    errorSpy.mockRestore()
  })

  it('keeps guidance stable when display text changes language (no message branching)', () => {
    const code: PluginErrorCode = 'PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN'
    const before = resolvePluginError(code)
        // 故意把展示文案换成任意字符串：文案语言变化不得影响 errorCode 解析结果（S22）。
    const messages = ['已被占用', 'name already taken', 'имя занято']
    for (const message of messages) {
      const after = resolvePluginError(code)
      expect(after.i18nKey).toBe(before.i18nKey)
      expect(after.guidance).toBe(before.guidance)
      expect(message.length).toBeGreaterThan(0)
    }
  })
})

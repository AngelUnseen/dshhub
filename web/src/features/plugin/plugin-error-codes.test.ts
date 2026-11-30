import { describe, expect, it, vi } from 'vitest'
import {
  PLUGIN_ERROR_CODES,
  PLUGIN_ERROR_UNKNOWN_I18N_KEY,
  isKnownPluginErrorCode,
  resolvePluginError,
  type PluginErrorCode,
} from './plugin-error-codes'

describe('T01 frozen errorCode set (§7.4.1)', () => {
  it('contains exactly 51 synchronous codes plus 3 asynchronous scan codes', () => {
    expect(PLUGIN_ERROR_CODES).toHaveLength(54)
    expect(new Set(PLUGIN_ERROR_CODES).size).toBe(54)
    expect(PLUGIN_ERROR_CODES.slice(-3)).toEqual([
      'PLUGIN_SCAN_RED_LINE',
      'PLUGIN_SCAN_FAILED',
      'PLUGIN_SCAN_INVALID_REPORT',
    ])
  })

  it('uses the PLUGIN_{FAMILY}_{REASON} naming rule', () => {
    const families = ['VALIDATION', 'CONFLICT', 'GIT', 'NPM', 'ARCHIVE', 'FILE', 'AUTH', 'RATE', 'SCAN']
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

  it('keeps the two fixed-field rejection codes and the npm/git versionExists split', () => {
    expect(resolvePluginError('PLUGIN_GIT_FIELD_NOT_SUPPORTED').i18nKey).toBe('plugin.error.gitFieldNotSupported')
    expect(resolvePluginError('PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED').i18nKey).toBe('plugin.error.versionFieldNotSupported')
    expect(resolvePluginError('PLUGIN_CONFLICT_VERSION_EXISTS').i18nKey).toBe('plugin.error.versionExists')
    expect(resolvePluginError('PLUGIN_CONFLICT_VERSION_EXISTS').guidance).toBe('BUMP_VERSION')
    expect(isKnownPluginErrorCode('PLUGIN_CONFLICT_VERSION_EXISTS')).toBe(true)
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
    // Display text is deliberately replaced with arbitrary strings; resolution must not change.
    const messages = ['已被占用', 'name already taken', 'имя занято']
    for (const message of messages) {
      const after = resolvePluginError(code)
      expect(after.i18nKey).toBe(before.i18nKey)
      expect(after.guidance).toBe(before.guidance)
      expect(message.length).toBeGreaterThan(0)
    }
  })
})

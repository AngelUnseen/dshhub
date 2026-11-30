import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import {
  PLUGIN_GIT_ALLOWED_INPUT_FIELDS,
  PLUGIN_GIT_FIELD_ERROR_CODE,
  PLUGIN_GIT_FORBIDDEN_PAYLOAD_FIELDS,
  PLUGIN_NPM_ALLOWED_INPUT_FIELDS,
  PLUGIN_NPM_FORBIDDEN_PAYLOAD_FIELDS,
  PLUGIN_NPM_VERSION_ERROR_CODE,
  findUnsupportedSubmissionFields,
  freezeNpmVersion,
} from './plugin-submit-field-contract'

const locale = (name: string): string =>
  readFileSync(`src/i18n/locales/${name}.json`, 'utf8')

describe('regression guard 8 (activation: T04 / T14): git form has one input only', () => {
  it('freezes the allowed field set to repositoryUrl', () => {
    expect([...PLUGIN_GIT_ALLOWED_INPUT_FIELDS]).toEqual(['repositoryUrl'])
    expect(PLUGIN_GIT_ALLOWED_INPUT_FIELDS).toHaveLength(1)
    expect(PLUGIN_GIT_FIELD_ERROR_CODE).toBe('PLUGIN_GIT_FIELD_NOT_SUPPORTED')
  })

  it('rejects path/ref/tag/commit/credentials when a caller bypasses the form', () => {
    for (const field of PLUGIN_GIT_FORBIDDEN_PAYLOAD_FIELDS) {
      expect(findUnsupportedSubmissionFields('git', { repositoryUrl: 'git@example.test/a.git', [field]: 'x' }))
        .toEqual([field])
    }
    expect(findUnsupportedSubmissionFields('git', { repositoryUrl: 'git@example.test/a.git' })).toEqual([])
  })
})

describe('regression guard 9 (activation: T03 / T04): npm version never comes from the user', () => {
  it('freezes the allowed field set to packageName and rejects version/ref/tag/credentials', () => {
    expect([...PLUGIN_NPM_ALLOWED_INPUT_FIELDS]).toEqual(['packageName'])
    expect(PLUGIN_NPM_ALLOWED_INPUT_FIELDS).toHaveLength(1)
    expect(PLUGIN_NPM_VERSION_ERROR_CODE).toBe('PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED')
    for (const field of PLUGIN_NPM_FORBIDDEN_PAYLOAD_FIELDS) {
      expect(findUnsupportedSubmissionFields('npm', { packageName: '@team/pkg', [field]: 'x' }))
        .toEqual([field])
    }
  })

  it('freezes resolvedVersion and resolvedAt at submit time and ignores later registry changes', () => {
    const frozen = freezeNpmVersion('@team/pkg', '1.0.0', '2026-11-25T10:12:31Z', { packageName: '@team/pkg' })
    expect(frozen).toEqual({
      packageName: '@team/pkg',
      resolvedVersion: '1.0.0',
      resolvedAt: '2026-11-25T10:12:31Z',
    })
    expect(Object.isFrozen(frozen)).toBe(true)
    // A later registry latest of 1.0.1 must not alter the captured snapshot.
    expect(frozen.resolvedVersion).toBe('1.0.0')
    expect(() => freezeNpmVersion('@team/pkg', '1.0.0', '2026-11-25T10:12:31Z', { version: '1.0.1' }))
      .toThrow(TypeError)
  })

  it('has no npm version input keys in any locale (frontend DOM guard anchor)', () => {
    for (const name of ['zh', 'en', 'ko', 'ru']) {
      const content = locale(name)
      expect(content).not.toContain('"versionPlaceholder"')
      expect(content).not.toMatch(/"source"\s*:\s*\{[^}]*"version"\s*:/)
    }
  })
})

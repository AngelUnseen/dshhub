import { describe, expect, it } from 'vitest'
import {
  extractPrecheckWarnings,
  isFrontmatterFailureMessage,
  isPrecheckConfirmationMessage,
  isPrecheckFailureMessage,
  isVersionExistsMessage,
  SKILL_VERSION_EXISTS_MESSAGE_CODE,
} from './publish-error-utils'

/**
 * S22 的口径变更（T04）：`isVersionExistsMessage` 只认**稳定消息码**，不再匹配任何文案。
 *
 * 正向用例守住技能发布链路：服务端把 `error.skill.version.exists` 作为 `errorCode`
 * 回填进响应信封 → `ApiError.serverMessageKey` 取到它 → 判定为版本冲突。
 * 负向用例守住 S22：把文案换成四语言中的任意一种、或换成任意串，判定结果必须不变（false）。
 */
describe('publish-error-utils', () => {
  it('detects confirmation-required warnings in English', () => {
    expect(isPrecheckConfirmationMessage('Pre-publish warnings require confirmation before publishing:\n- warning')).toBe(true)
  })

  it('detects confirmation-required warnings in Chinese', () => {
    expect(isPrecheckConfirmationMessage('预发布发现以下风险提醒，确认后仍可继续发布：\n- 风险提醒')).toBe(true)
  })

  it('extracts warning lines from a confirmation message', () => {
    expect(extractPrecheckWarnings(
      'Pre-publish warnings require confirmation before publishing:\n- Disallowed file extension: malware.exe\n- SKILL.md line 5 contains a value that looks like a secret or token.'
    )).toEqual([
      'Disallowed file extension: malware.exe',
      'SKILL.md line 5 contains a value that looks like a secret or token.',
    ])
  })

  it('keeps existing blocking precheck detection', () => {
    expect(isPrecheckFailureMessage('Pre-publish validation failed: validator blocked publish')).toBe(true)
  })

  it('keeps frontmatter detection helpers', () => {
    expect(isFrontmatterFailureMessage('Invalid SKILL.md frontmatter')).toBe(true)
  })

  it('detects version conflicts by the stable message code', () => {
    expect(isVersionExistsMessage(SKILL_VERSION_EXISTS_MESSAGE_CODE)).toBe(true)
    expect(SKILL_VERSION_EXISTS_MESSAGE_CODE).toBe('error.skill.version.exists')
  })

  it('no longer branches on any localized copy (S22 negative cases)', () => {
    const localizedCopies = [
      'Version already exists: 1.0.0',
      '版本已存在：1.0.0',
      'Версия уже существует: 1.0.0',
      '이 버전은 이미 존재합니다: 1.0.0',
      'Version already exists',
      '版本已存在',
      'Версия уже существует',
    ]
    for (const copy of localizedCopies) {
      expect(isVersionExistsMessage(copy), `must not match copy: ${copy}`).toBe(false)
    }
  })

  it('is an exact match: no substring, no case folding, no trimming', () => {
    for (const variant of [
      'error.skill.version.exists ',
      'ERROR.SKILL.VERSION.EXISTS',
      'error.skill.version.exists.v2',
      'prefix error.skill.version.exists',
      '',
      undefined,
    ]) {
      expect(isVersionExistsMessage(variant), `must not match: ${String(variant)}`).toBe(false)
    }
  })
})

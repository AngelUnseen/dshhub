import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import { AUDIT_ACTION_LABEL_KEYS, resolveAuditActionLabel } from './audit-action-label'

type Locale = 'zh' | 'en' | 'ko' | 'ru'
const LOCALES: readonly Locale[] = ['zh', 'en', 'ko', 'ru']

const entries = Object.entries(AUDIT_ACTION_LABEL_KEYS)
const identity = (key: string) => `t:${key}`

function readPath(bundle: Record<string, unknown>, key: string): unknown {
  return key.split('.').reduce<unknown>((node, segment) => {
    if (node && typeof node === 'object' && segment in (node as Record<string, unknown>)) {
      return (node as Record<string, unknown>)[segment]
    }
    return undefined
  }, bundle)
}

describe('audit action label map', () => {
  it('maps every action to a unique key inside the auditAction namespace', () => {
    const keys = entries.map(([, key]) => key)
    expect(new Set(keys).size).toBe(keys.length)
    for (const key of keys) {
      expect(key.startsWith('auditAction.')).toBe(true)
    }
  })

  it('covers skill and plugin governance actions symmetrically in verb-first order', () => {
    for (const pair of [
      ['SUBMIT_SKILL_REVIEW', 'SUBMIT_PLUGIN_REVIEW'],
      ['CONFIRM_SKILL_PUBLISH', 'CONFIRM_PLUGIN_PUBLISH'],
      ['RERELEASE_SKILL_VERSION', 'RERELEASE_PLUGIN_VERSION'],
      ['DELETE_SKILL_VERSION', 'DELETE_PLUGIN_VERSION'],
      ['CHANGE_SKILL_VISIBILITY', 'CHANGE_PLUGIN_VISIBILITY'],
      ['SUBMIT_SKILL_VISIBILITY', 'SUBMIT_PLUGIN_VISIBILITY'],
      ['ATTACH_SKILL_LABEL', 'ATTACH_PLUGIN_LABEL'],
      ['DETACH_SKILL_LABEL', 'DETACH_PLUGIN_LABEL'],
      ['YANK_SKILL_VERSION', 'YANK_PLUGIN_VERSION'],
    ]) {
      for (const action of pair) {
        expect(AUDIT_ACTION_LABEL_KEYS[action], action).toBeDefined()
      }
    }
    for (const action of ['HIDE', 'UNHIDE', 'ARCHIVE', 'UNARCHIVE']) {
      expect(AUDIT_ACTION_LABEL_KEYS[`${action}_SKILL`]).toBeDefined()
      expect(AUDIT_ACTION_LABEL_KEYS[`${action}_PLUGIN`]).toBeDefined()
    }
    // 撤回审核已统一为通用动作，技能与插件不再各自保留专属动作码。
    expect(AUDIT_ACTION_LABEL_KEYS.REVIEW_WITHDRAW).toBeDefined()
    expect(AUDIT_ACTION_LABEL_KEYS.SKILL_REVIEW_WITHDRAW).toBeUndefined()
    expect(AUDIT_ACTION_LABEL_KEYS.PLUGIN_REVIEW_WITHDRAW).toBeUndefined()
  })

  it('drops the retired CLI publish action', () => {
    expect(AUDIT_ACTION_LABEL_KEYS.CLI_PUBLISH).toBeUndefined()
    expect(resolveAuditActionLabel('CLI_PUBLISH', identity)).toBe('CLI_PUBLISH')
  })

  it('translates known codes and keeps unknown codes readable instead of blank', () => {
    expect(resolveAuditActionLabel('HIDE_PLUGIN', identity)).toBe('t:auditAction.hidePlugin')
    expect(resolveAuditActionLabel('REVIEW_WITHDRAW', identity)).toBe('t:auditAction.reviewWithdraw')
    expect(resolveAuditActionLabel('SUBMIT_REVIEW', identity)).toBe('SUBMIT_REVIEW')
    expect(resolveAuditActionLabel('', identity)).toBe('')
  })

  it('maps legacy review codes to the generic review actions', () => {
    expect(resolveAuditActionLabel('PLUGIN_REVIEW_APPROVED', identity))
      .toBe('t:auditAction.reviewApprove')
    expect(resolveAuditActionLabel('PLUGIN_VERSION_REJECTED', identity))
      .toBe('t:auditAction.reviewReject')
    expect(resolveAuditActionLabel('SKILL_REVIEW_WITHDRAW', identity))
      .toBe('t:auditAction.reviewWithdraw')
    expect(resolveAuditActionLabel('PLUGIN_REVIEW_WITHDRAW', identity))
      .toBe('t:auditAction.reviewWithdraw')
  })

  it('maps renamed legacy codes to their verb-first labels', () => {
    expect(resolveAuditActionLabel('SKILL_REVIEW_HIDE', identity))
      .toBe('t:auditAction.hideSkillRating')
    expect(resolveAuditActionLabel('PLUGIN_AVATAR_SAVED', identity))
      .toBe('t:auditAction.submitPluginAvatar')
    expect(resolveAuditActionLabel('DELETE_PLUGIN', identity))
      .toBe('t:auditAction.deletePluginHard')
    expect(resolveAuditActionLabel('PLUGIN_VERSION_PUBLISH_RETRIED', identity))
      .toBe('t:auditAction.republishPluginPackage')
  })

  it('maps the shared security scan retry action and its legacy plugin code', () => {
    expect(AUDIT_ACTION_LABEL_KEYS.RETRY_SECURITY_SCAN).toBe('auditAction.retrySecurityScan')
    expect(resolveAuditActionLabel('PLUGIN_SECURITY_SCAN_RETRY', identity))
      .toBe('t:auditAction.retrySecurityScan')
  })

  it('drops retired system-state actions and their labels', () => {
    for (const action of [
      'PLUGIN_VERSION_LISTED',
      'PLUGIN_LISTED',
      'PLUGIN_SCAN_FAILED',
      'PLUGIN_VERSION_PUBLISH_RETRY',
      'PLUGIN_VERSION_PUBLISH_FAILED',
      'PLUGIN_VERSION_PUBLISH_SCHEDULED',
      'PLUGIN_VERSION_AWAITING_REVIEW',
      'PLUGIN_VERSION_UPLOADED',
      'PLUGIN_INDEX_BUILD_FAILED',
    ]) {
      expect(AUDIT_ACTION_LABEL_KEYS[action], action).toBeUndefined()
      expect(resolveAuditActionLabel(action, identity)).toBe(action)
    }
    for (const action of [
      'PLUGIN_VERSION_REVIEW_APPROVED',
      'PLUGIN_VERSION_REVIEW_REJECTED',
      'PLUGIN_VISIBILITY_APPROVED',
      'PLUGIN_VISIBILITY_REJECTED',
    ]) {
      expect(AUDIT_ACTION_LABEL_KEYS[action], action).toBeUndefined()
    }
  })

  it('has non-empty copy for every mapped action in all four locales', () => {
    for (const locale of LOCALES) {
      const bundle = JSON.parse(
        readFileSync(`src/i18n/locales/${locale}.json`, 'utf8')
      ) as Record<string, unknown>
      for (const [action, key] of entries) {
        const value = readPath(bundle, key)
        expect(typeof value, `${locale}.${action} -> ${key} missing`).toBe('string')
        expect(String(value).trim().length, `${locale}.${action} -> ${key} empty`).toBeGreaterThan(0)
      }
    }
  })
})

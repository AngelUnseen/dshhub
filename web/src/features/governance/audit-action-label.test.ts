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

  it('covers skill and plugin governance actions symmetrically', () => {
    for (const action of ['HIDE', 'UNHIDE', 'ARCHIVE', 'UNARCHIVE']) {
      expect(AUDIT_ACTION_LABEL_KEYS[`${action}_SKILL`]).toBeDefined()
      expect(AUDIT_ACTION_LABEL_KEYS[`${action}_PLUGIN`]).toBeDefined()
    }
    expect(AUDIT_ACTION_LABEL_KEYS.YANK_SKILL_VERSION).toBeDefined()
    expect(AUDIT_ACTION_LABEL_KEYS.YANK_PLUGIN_VERSION).toBeDefined()
    // 工作台活动流会采集撤回审核，而审计页筛选项没有它；映射必须覆盖并集。
    expect(AUDIT_ACTION_LABEL_KEYS.REVIEW_WITHDRAW).toBeDefined()
  })

  it('translates known codes and keeps unknown codes readable instead of blank', () => {
    expect(resolveAuditActionLabel('HIDE_PLUGIN', identity)).toBe('t:auditAction.hidePlugin')
    expect(resolveAuditActionLabel('REVIEW_WITHDRAW', identity)).toBe('t:auditAction.reviewWithdraw')
    expect(resolveAuditActionLabel('CONFIRM_PUBLISH', identity)).toBe('CONFIRM_PUBLISH')
    expect(resolveAuditActionLabel('', identity)).toBe('')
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

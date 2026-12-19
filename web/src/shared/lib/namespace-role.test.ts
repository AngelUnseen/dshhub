import { describe, expect, it } from 'vitest'
import { namespaceRoleLabel } from './namespace-role'

const translator = (key: string) => `t:${key}`

describe('命名空间成员角色文案', () => {
  it('三种角色都走 i18n 文案，不再直接返回枚举值', () => {
    expect(namespaceRoleLabel(translator, 'OWNER')).toBe('t:members.roleOwner')
    expect(namespaceRoleLabel(translator, 'ADMIN')).toBe('t:members.roleAdmin')
    expect(namespaceRoleLabel(translator, 'MEMBER')).toBe('t:members.roleMember')
  })

  it('容忍小写与服务端附属字段（如 currentUserRole 透传）', () => {
    expect(namespaceRoleLabel(translator, 'admin')).toBe('t:members.roleAdmin')
  })

  it('空角色显示未知，而不是空白单元格', () => {
    expect(namespaceRoleLabel(translator, null)).toBe('t:members.roleUnknown')
    expect(namespaceRoleLabel(translator, undefined)).toBe('t:members.roleUnknown')
    expect(namespaceRoleLabel(translator, '')).toBe('t:members.roleUnknown')
  })

  it('无法识别的枚举原样返回，保留排查线索', () => {
    expect(namespaceRoleLabel(translator, 'AUDITOR')).toBe('AUDITOR')
  })
})

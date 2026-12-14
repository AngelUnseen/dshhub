/**
 * 命名空间成员角色的展示文案。
 *
 * 接口返回的是枚举值（OWNER / ADMIN / MEMBER），界面一律通过
 * `members.role*` 文案渲染，避免中文/韩文/俄文界面直接露出英文枚举。
 */
export type RoleLabelTranslator = (key: string, options?: Record<string, unknown>) => string

const ROLE_LABEL_KEYS: Record<string, string> = {
  OWNER: 'members.roleOwner',
  ADMIN: 'members.roleAdmin',
  MEMBER: 'members.roleMember',
}

/**
 * 角色枚举 → 本地化文案。空值显示「未知」，无法识别的枚举原样返回，
 * 以免把后端新增的角色悄悄显示成「未知」而丢失信息。
 */
export function namespaceRoleLabel(t: RoleLabelTranslator, role?: string | null): string {
  if (!role) return t('members.roleUnknown')
  const key = ROLE_LABEL_KEYS[role.toUpperCase()]
  return key ? t(key) : role
}

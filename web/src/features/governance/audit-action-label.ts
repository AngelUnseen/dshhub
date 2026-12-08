/**
 * 审计动作码 -> i18n 键的唯一映射，审计日志页筛选器与治理活动流共用。
 *
 * 规则：
 * - 键名按「动作 + 资源」命名（`hideSkill` / `hidePlugin` / `yankSkillVersion`），
 *   与后端 action 码一一对应；技能与插件两侧必须成对出现（见 AGENTS.md 的对称性要求）。
 * - 后端新增动作码时先补本表与四语言文案；漏补不会白屏——`resolveAuditActionLabel`
 *   对未知码原样回显，运营仍能在活动流里看到原始码。
 * - 活动流比审计页筛选项多一个 `REVIEW_WITHDRAW`（工作台采集但筛不下拉），因此本表是
 *   两侧的并集，而非某一张页面清单的子集。
 */

/** 动作码 -> i18n 键。键在 `auditAction.*` 命名空间，四语言必须齐备。 */
export const AUDIT_ACTION_LABEL_KEYS: Readonly<Record<string, string>> = {
  CLI_PUBLISH: 'auditAction.cliPublish',
  COMPAT_PUBLISH: 'auditAction.compatPublish',
  REVIEW_SUBMIT: 'auditAction.reviewSubmit',
  REVIEW_APPROVE: 'auditAction.reviewApprove',
  REVIEW_REJECT: 'auditAction.reviewReject',
  REVIEW_WITHDRAW: 'auditAction.reviewWithdraw',
  PROMOTION_SUBMIT: 'auditAction.promotionSubmit',
  PROMOTION_APPROVE: 'auditAction.promotionApprove',
  PROMOTION_REJECT: 'auditAction.promotionReject',
  REPORT_SKILL: 'auditAction.reportSkill',
  RESOLVE_SKILL_REPORT: 'auditAction.resolveSkillReport',
  DISMISS_SKILL_REPORT: 'auditAction.dismissSkillReport',
  HIDE_SKILL: 'auditAction.hideSkill',
  UNHIDE_SKILL: 'auditAction.unhideSkill',
  ARCHIVE_SKILL: 'auditAction.archiveSkill',
  UNARCHIVE_SKILL: 'auditAction.unarchiveSkill',
  YANK_SKILL_VERSION: 'auditAction.yankSkillVersion',
  HIDE_PLUGIN: 'auditAction.hidePlugin',
  UNHIDE_PLUGIN: 'auditAction.unhidePlugin',
  ARCHIVE_PLUGIN: 'auditAction.archivePlugin',
  UNARCHIVE_PLUGIN: 'auditAction.unarchivePlugin',
  YANK_PLUGIN_VERSION: 'auditAction.yankPluginVersion',
  REBUILD_SEARCH_INDEX: 'auditAction.rebuildSearchIndex',
}

type Translate = (key: string) => string

/**
 * 解析动作码对应的本地化文案；未知码返回原始码。
 *
 * 返回原始码而不是空串或通用占位，是为了让"后端已上线、文案未补"的新动作仍然可读，
 * 同时一眼能看出漏了哪条文案。
 */
export function resolveAuditActionLabel(action: string, t: Translate): string {
  const key = AUDIT_ACTION_LABEL_KEYS[action]
  return key ? t(key) : action
}

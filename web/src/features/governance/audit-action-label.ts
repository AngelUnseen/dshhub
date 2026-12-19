/**
 * 审计动作码 -> i18n 键的唯一映射，审计日志页筛选器与治理活动流共用。
 *
 * 规则：
 * - 键名与后端 `AuditAction` 枚举一一对应（camelCase），枚举分块顺序即本表顺序；
 *   后端新增动作码时先补枚举，再补本表与四语言文案。
 * - 漏补不会白屏：`resolveAuditActionLabel` 对未知码原样回显，运营仍能看到原始码。
 * - 历史行保留写入当时的旧码（见 `LEGACY_AUDIT_ACTION_LABEL_KEYS`）；`SUBMIT_REVIEW`、
 *   `CONFIRM_PUBLISH`、`REVIEW_WITHDRAW` 三个旧码无法区分技能与插件，刻意不映射，回显原码。
 */

/** 动作码 -> i18n 键。键在 `auditAction.*` 命名空间，四语言必须齐备。 */
export const AUDIT_ACTION_LABEL_KEYS: Readonly<Record<string, string>> = {
  // 技能版本与治理
  SUBMIT_SKILL_REVIEW: 'auditAction.submitSkillReview',
  CONFIRM_SKILL_PUBLISH: 'auditAction.confirmSkillPublish',
  RERELEASE_SKILL_VERSION: 'auditAction.rereleaseSkillVersion',
  DELETE_SKILL_VERSION: 'auditAction.deleteSkillVersion',
  DELETE_SKILL_HARD: 'auditAction.deleteSkillHard',
  REVOKE_SKILL_PROMOTION_TARGET: 'auditAction.revokeSkillPromotionTarget',
  HIDE_SKILL: 'auditAction.hideSkill',
  UNHIDE_SKILL: 'auditAction.unhideSkill',
  ARCHIVE_SKILL: 'auditAction.archiveSkill',
  UNARCHIVE_SKILL: 'auditAction.unarchiveSkill',
  YANK_SKILL_VERSION: 'auditAction.yankSkillVersion',
  CHANGE_SKILL_VISIBILITY: 'auditAction.changeSkillVisibility',
  SUBMIT_SKILL_VISIBILITY: 'auditAction.submitSkillVisibility',
  ATTACH_SKILL_LABEL: 'auditAction.attachSkillLabel',
  DETACH_SKILL_LABEL: 'auditAction.detachSkillLabel',
  HIDE_SKILL_RATING: 'auditAction.hideSkillRating',
  RESTORE_SKILL_RATING: 'auditAction.restoreSkillRating',
  PUBLISH_SKILL_COMPAT: 'auditAction.publishSkillCompat',
  // 技能头像（含机审链路）
  SKILL_AVATAR_SETTINGS_UPDATE: 'auditAction.skillAvatarSettingsUpdate',
  SKILL_AVATAR_SUBMIT: 'auditAction.skillAvatarSubmit',
  SKILL_AVATAR_SCOPE_REVIEW: 'auditAction.skillAvatarScopeReview',
  SKILL_AVATAR_MACHINE_CLAIM: 'auditAction.skillAvatarMachineClaim',
  SKILL_AVATAR_MACHINE_RESULT: 'auditAction.skillAvatarMachineResult',
  SKILL_AVATAR_APPEAL: 'auditAction.skillAvatarAppeal',
  SKILL_AVATAR_APPROVE: 'auditAction.skillAvatarApprove',
  SKILL_AVATAR_REJECT: 'auditAction.skillAvatarReject',
  SKILL_AVATAR_TAKEDOWN: 'auditAction.skillAvatarTakedown',
  SKILL_AVATAR_DELETE: 'auditAction.skillAvatarDelete',
  SKILL_AVATAR_SUPERSEDE: 'auditAction.skillAvatarSupersede',
  SKILL_AVATAR_WITHDRAW: 'auditAction.skillAvatarWithdraw',
  // 插件版本与治理
  SUBMIT_PLUGIN_REVIEW: 'auditAction.submitPluginReview',
  CONFIRM_PLUGIN_PUBLISH: 'auditAction.confirmPluginPublish',
  RERELEASE_PLUGIN_VERSION: 'auditAction.rereleasePluginVersion',
  DELETE_PLUGIN_VERSION: 'auditAction.deletePluginVersion',
  DELETE_PLUGIN_HARD: 'auditAction.deletePluginHard',
  REPUBLISH_PLUGIN_PACKAGE: 'auditAction.republishPluginPackage',
  HIDE_PLUGIN: 'auditAction.hidePlugin',
  UNHIDE_PLUGIN: 'auditAction.unhidePlugin',
  ARCHIVE_PLUGIN: 'auditAction.archivePlugin',
  UNARCHIVE_PLUGIN: 'auditAction.unarchivePlugin',
  YANK_PLUGIN_VERSION: 'auditAction.yankPluginVersion',
  SUBMIT_PLUGIN_VISIBILITY: 'auditAction.submitPluginVisibility',
  CHANGE_PLUGIN_VISIBILITY: 'auditAction.changePluginVisibility',
  ATTACH_PLUGIN_LABEL: 'auditAction.attachPluginLabel',
  DETACH_PLUGIN_LABEL: 'auditAction.detachPluginLabel',
  SUBMIT_PLUGIN_AVATAR: 'auditAction.submitPluginAvatar',
  DELETE_PLUGIN_AVATAR: 'auditAction.deletePluginAvatar',
  // 安全扫描重试（技能版本与插件版本共用）
  RETRY_SECURITY_SCAN: 'auditAction.retrySecurityScan',
  // 插件审核详情浏览
  PLUGIN_VERSION_FILES_VIEWED: 'auditAction.pluginVersionFilesViewed',
  PLUGIN_VERSION_FILE_VIEWED: 'auditAction.pluginVersionFileViewed',
  PLUGIN_VERSION_FILE_DOWNLOADED: 'auditAction.pluginVersionFileDownloaded',
  PLUGIN_VERSION_PACKAGE_DOWNLOADED: 'auditAction.pluginVersionPackageDownloaded',
  // 审核任务与举报
  REVIEW_SUBMIT: 'auditAction.reviewSubmit',
  REVIEW_APPROVE: 'auditAction.reviewApprove',
  REVIEW_REJECT: 'auditAction.reviewReject',
  REVIEW_WITHDRAW: 'auditAction.reviewWithdraw',
  REPORT_SKILL: 'auditAction.reportSkill',
  RESOLVE_SKILL_REPORT: 'auditAction.resolveSkillReport',
  DISMISS_SKILL_REPORT: 'auditAction.dismissSkillReport',
  TEAM_AUTO_PUBLICATION_APPROVE: 'auditAction.teamAutoPublicationApprove',
  TEAM_AUTO_PUBLICATION_FALLBACK: 'auditAction.teamAutoPublicationFallback',
  // 提升与撤销提升
  PROMOTION_SUBMIT: 'auditAction.promotionSubmit',
  PROMOTION_APPROVE: 'auditAction.promotionApprove',
  PROMOTION_REJECT: 'auditAction.promotionReject',
  PROMOTION_REVOCATION_SUBMIT: 'auditAction.promotionRevocationSubmit',
  PROMOTION_REVOCATION_APPROVE: 'auditAction.promotionRevocationApprove',
  PROMOTION_REVOCATION_REJECT: 'auditAction.promotionRevocationReject',
  PROMOTION_REVOCATION_DIRECT: 'auditAction.promotionRevocationDirect',
  // 空间与成员
  FREEZE_NAMESPACE: 'auditAction.freezeNamespace',
  UNFREEZE_NAMESPACE: 'auditAction.unfreezeNamespace',
  ARCHIVE_NAMESPACE: 'auditAction.archiveNamespace',
  RESTORE_NAMESPACE: 'auditAction.restoreNamespace',
  NAMESPACE_INVITE_CREATED: 'auditAction.namespaceInviteCreated',
  NAMESPACE_INVITE_REPLACED: 'auditAction.namespaceInviteReplaced',
  NAMESPACE_INVITE_REVOKED: 'auditAction.namespaceInviteRevoked',
  NAMESPACE_INVITE_ACCEPTED: 'auditAction.namespaceInviteAccepted',
  TEAM_AUTO_PUBLICATION_CHANGE: 'auditAction.teamAutoPublicationChange',
  // 技能套件
  CREATE_SKILL_SUITE_DRAFT: 'auditAction.createSkillSuiteDraft',
  UPDATE_SKILL_SUITE_DRAFT: 'auditAction.updateSkillSuiteDraft',
  CREATE_SKILL_SUITE_VERSION_DRAFT: 'auditAction.createSkillSuiteVersionDraft',
  SUBMIT_SKILL_SUITE_REVIEW: 'auditAction.submitSkillSuiteReview',
  APPROVE_SKILL_SUITE_REVIEW: 'auditAction.approveSkillSuiteReview',
  REJECT_SKILL_SUITE_REVIEW: 'auditAction.rejectSkillSuiteReview',
  WITHDRAW_SKILL_SUITE_REVIEW: 'auditAction.withdrawSkillSuiteReview',
  PUBLISH_SKILL_SUITE_VERSION: 'auditAction.publishSkillSuiteVersion',
  REOPEN_SKILL_SUITE_VERSION: 'auditAction.reopenSkillSuiteVersion',
  YANK_SKILL_SUITE_VERSION: 'auditAction.yankSkillSuiteVersion',
  HIDE_SKILL_SUITE: 'auditAction.hideSkillSuite',
  RESTORE_SKILL_SUITE: 'auditAction.restoreSkillSuite',
  ARCHIVE_SKILL_SUITE: 'auditAction.archiveSkillSuite',
  UNARCHIVE_SKILL_SUITE: 'auditAction.unarchiveSkillSuite',
  DELETE_SKILL_SUITE: 'auditAction.deleteSkillSuite',
  SKILL_SUITE_LABEL_ATTACH: 'auditAction.skillSuiteLabelAttach',
  SKILL_SUITE_LABEL_DETACH: 'auditAction.skillSuiteLabelDetach',
  ISSUE_SKILL_SUITE_INSTALL_PLAN: 'auditAction.issueSkillSuiteInstallPlan',
  ISSUE_SKILL_DOWNLOAD: 'auditAction.issueSkillDownload',
  // 用户与档案
  PROFILE_UPDATE: 'auditAction.profileUpdate',
  PROFILE_REVIEW_APPROVE: 'auditAction.profileReviewApprove',
  PROFILE_REVIEW_REJECT: 'auditAction.profileReviewReject',
  // 系统配置与运维
  SYSTEM_AUTH_SETTINGS_UPDATE: 'auditAction.systemAuthSettingsUpdate',
  INITIAL_ROLE_RULE_CREATE: 'auditAction.initialRoleRuleCreate',
  INITIAL_ROLE_RULE_UPDATE: 'auditAction.initialRoleRuleUpdate',
  INITIAL_ROLE_RULE_DISABLE: 'auditAction.initialRoleRuleDisable',
  INITIAL_ROLE_GRANTED: 'auditAction.initialRoleGranted',
  SITE_PRESENTATION_UPDATE: 'auditAction.sitePresentationUpdate',
  NOTIFICATION_EMAIL_SETTINGS_UPDATE: 'auditAction.notificationEmailSettingsUpdate',
  NOTIFICATION_EMAIL_RETRY: 'auditAction.notificationEmailRetry',
  RECOMMENDATIONS_DRAFT_SAVE: 'auditAction.recommendationsDraftSave',
  RECOMMENDATIONS_PUBLISH: 'auditAction.recommendationsPublish',
  LABEL_CREATE: 'auditAction.labelCreate',
  LABEL_UPDATE: 'auditAction.labelUpdate',
  LABEL_DELETE: 'auditAction.labelDelete',
  LABEL_SORT_ORDER_UPDATE: 'auditAction.labelSortOrderUpdate',
  REBUILD_SEARCH_INDEX: 'auditAction.rebuildSearchIndex',
  CLIENT_PLATFORM_CREATE: 'auditAction.clientPlatformCreate',
  CLIENT_PLATFORM_UPDATE: 'auditAction.clientPlatformUpdate',
  CLIENT_PLATFORM_DELETE: 'auditAction.clientPlatformDelete',
  CLIENT_PLATFORM_MOVE: 'auditAction.clientPlatformMove',
  CLIENT_RELEASE_CREATE: 'auditAction.clientReleaseCreate',
  CLIENT_RELEASE_DELETE: 'auditAction.clientReleaseDelete',
  CLIENT_RELEASE_PUBLISH: 'auditAction.clientReleasePublish',
  CLIENT_RELEASE_UNPUBLISH: 'auditAction.clientReleaseUnpublish',
  ORGANIZATION_CREATED: 'auditAction.organizationCreated',
  DEVICE_AUTHORIZE: 'auditAction.deviceAuthorize',
}

/**
 * 历史行旧码 -> 现行文案：只收录能无歧义归一的重命名，避免旧数据在页面上显示英文原码。
 * 语义已拆分的旧码（如 `SUBMIT_REVIEW`）不在其中，宁可回显原码也不猜错归属。
 * 插件审核已统一为通用的 `REVIEW_APPROVE` / `REVIEW_REJECT` / `REVIEW_WITHDRAW`；
 * 已下线的系统状态动作（如 `PLUGIN_VERSION_LISTED`）不再翻译，按未知码原样回显。
 */
const LEGACY_AUDIT_ACTION_LABEL_KEYS: Readonly<Record<string, string>> = {
  // 历史重命名（动作码统一为动作在前、技能评价与审核拆分）
  SKILL_SUBMIT_REVIEW: 'auditAction.submitSkillReview',
  SKILL_CONFIRM_PUBLISH: 'auditAction.confirmSkillPublish',
  SKILL_REVIEW_WITHDRAW: 'auditAction.reviewWithdraw',
  REVOKE_PROMOTION_TARGET: 'auditAction.revokeSkillPromotionTarget',
  SKILL_VISIBILITY_CHANGED: 'auditAction.changeSkillVisibility',
  SKILL_VISIBILITY_SUBMITTED: 'auditAction.submitSkillVisibility',
  SKILL_LABEL_ATTACH: 'auditAction.attachSkillLabel',
  SKILL_LABEL_DETACH: 'auditAction.detachSkillLabel',
  SKILL_REVIEW_HIDE: 'auditAction.hideSkillRating',
  SKILL_REVIEW_RESTORE: 'auditAction.restoreSkillRating',
  COMPAT_PUBLISH: 'auditAction.publishSkillCompat',
  PLUGIN_SUBMIT_REVIEW: 'auditAction.submitPluginReview',
  PLUGIN_CONFIRM_PUBLISH: 'auditAction.confirmPluginPublish',
  PLUGIN_REVIEW_WITHDRAW: 'auditAction.reviewWithdraw',
  DELETE_PLUGIN: 'auditAction.deletePluginHard',
  PLUGIN_VERSION_PUBLISH_RETRIED: 'auditAction.republishPluginPackage',
  PLUGIN_VISIBILITY_SUBMITTED: 'auditAction.submitPluginVisibility',
  PLUGIN_VISIBILITY_CHANGED: 'auditAction.changePluginVisibility',
  PLUGIN_LABEL_ATTACH: 'auditAction.attachPluginLabel',
  PLUGIN_LABEL_DETACH: 'auditAction.detachPluginLabel',
  PLUGIN_AVATAR_SAVED: 'auditAction.submitPluginAvatar',
  PLUGIN_AVATAR_REMOVED: 'auditAction.deletePluginAvatar',
  // 插件审核统一为通用审核动作后的旧码
  PLUGIN_REVIEW_APPROVED: 'auditAction.reviewApprove',
  PLUGIN_VERSION_REJECTED: 'auditAction.reviewReject',
  PLUGIN_VERSION_REVIEW_APPROVED: 'auditAction.reviewApprove',
  PLUGIN_VERSION_REVIEW_REJECTED: 'auditAction.reviewReject',
  PLUGIN_VISIBILITY_APPROVED: 'auditAction.reviewApprove',
  PLUGIN_VISIBILITY_REJECTED: 'auditAction.reviewReject',
  PLUGIN_VISIBILITY_REQUESTED: 'auditAction.submitPluginVisibility',
  // 安全扫描重试旧码（当年技能与插件同写 PLUGIN_SECURITY_SCAN_RETRY）
  PLUGIN_SECURITY_SCAN_RETRY: 'auditAction.retrySecurityScan',
}

type Translate = (key: string) => string

/**
 * 解析动作码对应的本地化文案；未知码返回原始码。
 *
 * 返回原始码而不是空串或通用占位，是为了让"后端已上线、文案未补"的新动作仍然可读，
 * 同时一眼能看出漏了哪条文案。
 */
export function resolveAuditActionLabel(action: string, t: Translate): string {
  const key = AUDIT_ACTION_LABEL_KEYS[action] ?? LEGACY_AUDIT_ACTION_LABEL_KEYS[action]
  return key ? t(key) : action
}

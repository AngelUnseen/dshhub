import type { Namespace } from '@/api/types'

/**
 * 可见范围选项的 i18n 键。
 *
 * GLOBAL 空间没有「空间成员」这层，`NAMESPACE_ONLY` 对它等于「仅登录用户可见」——这条判定原先在
 * `PublishSettingsPanel` 与技能发布页各写一份，确认弹窗又各写一份（插件侧干脆缺了它，恒显示
 * 「仅命名空间」）。收敛到这一处，选择器与确认弹窗不会再各说一套。
 *
 * 返回的是 i18n 键而不是已翻译串：调用方负责 `t()`，本函数保持纯函数、可直接单测。
 */
export function visibilityOptionLabelKey(
  visibility: string,
  namespaceType: Namespace['type'] | undefined,
): string {
  switch (visibility) {
    case 'PUBLIC':
      return 'publish.visibilityOptions.public'
    case 'PRIVATE':
      return 'publish.visibilityOptions.private'
    case 'NAMESPACE_ONLY':
    default:
      return namespaceType === 'GLOBAL'
        ? 'publish.visibilityOptions.loggedInUsersOnly'
        : 'publish.visibilityOptions.namespaceOnly'
  }
}

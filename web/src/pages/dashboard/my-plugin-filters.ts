/**
 * 「我的插件」状态筛选与空态取词。
 *
 * 筛选档位与「我的技能」取值相同（服务端 filter 参数同一套枚举），但这里独立声明
 * 插件侧的档位与文案键：插件的筛选口径和空态文案可以单独演进，不需要跟着技能页改。
 */
export type MyPluginFilter = 'ALL' | 'PENDING_REVIEW' | 'PUBLISHED' | 'REJECTED' | 'ARCHIVED' | 'HIDDEN'

/** 超管看待治理视图（已发布/已隐藏/已归档），普通作者看待审核/已发布/已拒绝/已归档。 */
export function getMyPluginFilters(isSuperAdmin: boolean): MyPluginFilter[] {
  if (isSuperAdmin) {
    return ['ALL', 'PUBLISHED', 'HIDDEN', 'ARCHIVED']
  }
  return ['ALL', 'PENDING_REVIEW', 'PUBLISHED', 'REJECTED', 'ARCHIVED']
}

/** 空态取词：键名与技能侧的 mySkills.empty* 一一对应，前缀换成 myPlugins。 */
export function getMyPluginEmptyStateKey(filter: MyPluginFilter): { title: string; description: string } {
  if (filter === 'ALL') {
    return {
      title: 'myPlugins.emptyTitle',
      description: 'myPlugins.emptyDescription',
    }
  }

  return {
    title: 'myPlugins.emptyFilteredTitle',
    description: `myPlugins.emptyFilteredDescription.${filter}`,
  }
}

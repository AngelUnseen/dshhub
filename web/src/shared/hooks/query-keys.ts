import i18n from '@/i18n/config'

export function getI18nCacheKey() {
  return i18n.resolvedLanguage || i18n.language || 'en'
}

export function getSkillDetailQueryKey(namespace: string, slug: string) {
  return ['skills', namespace, slug, getI18nCacheKey()] as const
}

export function getVisibleLabelsQueryKey() {
  return ['labels', 'visible', getI18nCacheKey()] as const
}

export function getSkillLabelsQueryKey(namespace: string, slug: string) {
  return ['labels', 'skill', namespace, slug, getI18nCacheKey()] as const
}

export function getSuiteLabelsQueryKey(namespace: string, slug: string) {
  return ['labels', 'suite', namespace, slug, getI18nCacheKey()] as const
}

/** 插件已挂载标签：与技能 / 套件同形状，locale 进键（displayName 由服务端按请求 Locale 解析）。 */
export function getPluginLabelsQueryKey(namespace: string, slug: string) {
  return ['labels', 'plugin', namespace, slug, getI18nCacheKey()] as const
}

/** 插件版本历史：与技能侧 `['skills', ns, slug, 'versions']` 同形，详情响应不再内联。 */
export function getPluginVersionsQueryKey(namespace: string, slug: string) {
  return ['plugins', 'versions', namespace, slug] as const
}

/** 索引源地址：部署配置的纯函数，与语言无关，故不带 locale。 */
/** 索引源可用性探测：键里带地址，换域名或端口（含子路径部署）就重新探一次。 */
export function getPluginIndexSourceQueryKey(indexUrl: string) {
  return ['plugins', 'market', 'index-source', indexUrl] as const
}

export function getAdminLabelDefinitionsQueryKey() {
  return ['labels', 'admin', getI18nCacheKey()] as const
}

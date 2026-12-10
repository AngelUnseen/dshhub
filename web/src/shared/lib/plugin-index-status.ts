/**
 * 插件的「索引状态」——回答「为什么在市场里搜不到」。
 *
 * 与市场同源：市场只收「有已上架版本 + 可见范围为公开 + 所属空间公开」的插件。
 * 判定顺序按 PRD §3.4：先看有没有可上架的版本，再看空间、最后看可见范围，返回第一个拦住它的原因。
 *
 * 两档**故意不下结论**：PRD 还列了「待重建」与「未收录：最新版本裁决为有红线」。前者是全局
 * 索引脏标记（`plugin_index_state.dirty`），后者是版本裁决结果，当前插件摘要响应都不下发这两个
 * 字段；与其在列表里猜一个「已收录」，不如先不显示更细的档位——补字段后再扩这里。
 */
export type PluginIndexStatus = 'listed' | 'noListedVersion' | 'privateNamespace' | 'notPublic'

export function pluginIndexStatus(item: {
  publishedVersion?: { version?: string | null } | null
  namespaceIsPublic?: boolean | null
  visibility?: string | null
}): PluginIndexStatus {
  if (!item.publishedVersion) return 'noListedVersion'
  if (item.namespaceIsPublic === false) return 'privateNamespace'
  if (item.visibility && item.visibility !== 'PUBLIC') return 'notPublic'
  return 'listed'
}

/** 索引状态 → i18n key；六档文案由 PRD 冻结，四语言文件已齐。 */
export function pluginIndexStatusKey(status: PluginIndexStatus): string {
  return `plugin.visibility.indexStatus.${status}`
}

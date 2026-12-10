import { packageBareName } from '@/features/publish/package-name'

export const PLUGIN_SLUG_MAX_LENGTH = 64

/**
 * 由 npm 包名派生插件 slug —— 与后端 `PluginSlugRules#fromPackageName` 同一条最小规则：
 * 取最后一个 `/` 之后的段 → NFKD 归一 → 小写 → 非 `[a-z0-9-]` 折叠为 `-` → 去首尾 `-` → 截断 64。
 *
 * <p><b>这是刻意的镜像，不是第二份权威</b>：202 受理响应目前只回
 * `versionId / status / pollAfterMs / guidance`，不带 slug，而结果页的「查看本次提交」要跳到
 * `/plugins/{namespace}/{slug}`。等后端在响应里补上 slug，删除本文件并直接用响应字段。
 *
 * <p>派生不出合法 slug 时返回空串（不抛错）：调用方应退回「我的插件」列表，
 * 而不是把一个必然 404 的链接交给用户。
 */
export function pluginSlugFromPackageName(packageName: string): string {
  const normalized = packageBareName(packageName)
    .normalize('NFKD')
    .toLowerCase()
    .replace(/[^a-z0-9-]+/g, '-')
    .replace(/^-+|-+$/g, '')
  if (!normalized) return ''
  return normalized.length <= PLUGIN_SLUG_MAX_LENGTH
    ? normalized
    : normalized.slice(0, PLUGIN_SLUG_MAX_LENGTH).replace(/-+$/, '')
}

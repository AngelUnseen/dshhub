/**
 * 插件删除的薄客户端层（与 `plugin-publish.ts` 同一套纪律）。
 *
 * <p>两个动作都是**彻底删除**（服务端 `PluginDeleteAppService`：插件行、版本、提交、扫描报告与
 * 制品一起清除，包名与 slug 因此可复用），权限由服务端裁决：
 * <ul>
 *   <li>{@code DELETE /api/web/plugins/{namespace}/{slug}} —— 作者本人或平台超管；</li>
 *   <li>{@code DELETE /api/web/plugins/{namespace}/{slug}/versions/{version}} —— 生命周期可管理者。</li>
 * </ul>
 *
 * <p>生成契约尚未同步这两个端点（禁止手改 `api/generated/*`），因此类型在这里手写；
 * 一旦重新生成 OpenAPI，本文件可退化为一次转调，语义不变。
 */

import { fetchJson, getCsrfHeaders, WEB_API_PREFIX } from '@/api/client'

/** 与技能侧同口径：路由参数里可能带 `@` 前缀（`/plugins/@global/x`），请求前统一去掉。 */
function cleanNamespace(namespace: string) {
  return namespace.startsWith('@') ? namespace.slice(1) : namespace
}

/** 可彻底删除的版本状态：与技能侧 `canDeleteVersion` 同一组（已出版/在审的版本先撤再删）。 */
export const DELETABLE_VERSION_STATUSES = ['DRAFT', 'REJECTED', 'SCAN_FAILED', 'UPLOADED'] as const

export function canDeletePluginVersion(status?: string | null) {
  return DELETABLE_VERSION_STATUSES.includes(status as (typeof DELETABLE_VERSION_STATUSES)[number])
}

/** 彻底删除整个插件。 */
export async function deletePlugin(namespace: string, slug: string): Promise<void> {
  await fetchJson<null>(
    `${WEB_API_PREFIX}/plugins/${cleanNamespace(namespace)}/${encodeURIComponent(slug)}`,
    { method: 'DELETE', headers: getCsrfHeaders() },
  )
}

/** 彻底删除一个插件版本。 */
export async function deletePluginVersion(namespace: string, slug: string, version: string): Promise<void> {
  await fetchJson<null>(
    `${WEB_API_PREFIX}/plugins/${cleanNamespace(namespace)}/${encodeURIComponent(slug)}/versions/${encodeURIComponent(version)}`,
    { method: 'DELETE', headers: getCsrfHeaders() },
  )
}

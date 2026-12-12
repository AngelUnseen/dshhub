/**
 * 复制提示词计数上报的薄客户端（与 `plugin-delete.ts` 同一套纪律）。
 *
 * <p>口径与技能侧下载计数一致：**发生即 +1，不去重、不记日期**。服务端只写两处——
 * `plugin.prompt_copy_count`（跨版本合计，页面展示的唯一值）与
 * `plugin_version_stats.prompt_copy_count`（版本明细）。
 *
 * <p>接口要求登录：它是一条没有去重的写路由，对匿名开放等于给刷计数留免费入口。
 * 详情页本身匿名可读，匿名访客点复制时前端只在本地 +1、不发请求。
 *
 * <p>生成契约尚未同步这个端点（禁止手改 `api/generated/*`），类型在这里手写。
 */

import { fetchJson, getCsrfHeaders, WEB_API_PREFIX } from '@/api/client'

/** 与技能侧同口径：路由参数里可能带 `@` 前缀（`/plugins/@global/x`），请求前统一去掉。 */
function cleanNamespace(namespace: string) {
  return namespace.startsWith('@') ? namespace.slice(1) : namespace
}

/** 记录一次复制安装提示词。 */
export async function recordPromptCopy(namespace: string, slug: string): Promise<void> {
  await fetchJson<null>(
    `${WEB_API_PREFIX}/plugins/${cleanNamespace(namespace)}/${encodeURIComponent(slug)}/prompt-copies`,
    { method: 'POST', headers: getCsrfHeaders() },
  )
}

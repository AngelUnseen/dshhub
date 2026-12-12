/**
 * 复制提示词计数上报的薄客户端（与 `plugin-delete.ts` 同一套纪律）。
 *
 * <p>口径与技能侧下载计数一致：**发生即 +1，不去重、不记日期**，匿名访客的复制同样上报——
 * 服务端统计的是请求次数，不是登录用户数。防刷不靠登录墙，靠服务端
 * `@RateLimit(category = "prompt-copy")`：匿名按 IP + 签名 Cookie、每个插件一个配额。
 *
 * <p>写路由仍走浏览器会话的 CSRF 头（匿名访问也会拿到 XSRF-TOKEN cookie），
 * 不需要登录态，因此这里没有 `user` 判断。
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

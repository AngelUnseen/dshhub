/**
 * 手动重试发布的薄客户端层（tasks.md T13；design §5.2 手动重试行）。
 *
 * 与 `plugin-submission-service.ts` 同一套纪律：
 * 1. **传输**：`retryPluginPublish()` 只负责打端点、解信封；**不带请求体**；
 * 2. **错误翻译**：`describePublishRetryError()` 一律走 `plugin-error-codes.ts` 的唯一映射表，
 *    按 `errorCode` 决定文案与动作引导，**绝不读文案**（S22）。
 *
 * 端点协议：`POST ${WEB_API_PREFIX}/plugins/{ns}/{slug}/versions/{version}/retry`，
 * 成功返回 200 空载荷（服务端幂等：已在队列中时重复调用不再追加审计）。
 *
 * 注意路径是 `.../retry` 而不是 `.../publish`：代发重试已归到生命周期侧，与归档/撤下/重发
 * 并列，动词也只表示「把这个失败版本再代发一次」。旧路径 `.../publish` 服务端已不再提供，
 * 打过去是 404。构建重试则是另一个端点 `.../build/retry`（见 `retryPluginBuild`）。
 */

import { fetchJson, getCsrfHeaders, WEB_API_PREFIX } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { describeSubmissionError, type PluginSubmissionErrorDescriptor } from './plugin-submission-service'

/** Personal plugin lists use the shared summary, including publication retry fields. */
export type PluginDashboardItemWithPublish = components['schemas']['PluginSummaryResponse']

/**
 * 发起一次手动重试发布。调用方负责权限语义（服务端裁决：作者 / 空间管理员 /
 * 平台管理员可用，其余 403；npm/git 来源恒 409 不可重试）。
 */
export async function retryPluginPublish(namespace: string, slug: string, version: string): Promise<void> {
  await fetchJson<null>(`${WEB_API_PREFIX}/plugins/${encodeURIComponent(namespace)}/${encodeURIComponent(slug)}/versions/${encodeURIComponent(version)}/retry`, {
    method: 'POST',
    headers: getCsrfHeaders(),
  })
}

/**
 * 发起一次服务端构建的重试。
 *
 * 与 `retryPluginPublish` 并列但语义不同：那个重发已有产物，这个重跑构建（源码包专用）。
 * 端点不带请求体——重试没有参数，动作本身就是参数；服务端对「已在构建中」幂等返回 200。
 */
export async function retryPluginBuild(namespace: string, slug: string, version: string): Promise<void> {
  await fetchJson<null>(`${WEB_API_PREFIX}/plugins/${encodeURIComponent(namespace)}/${encodeURIComponent(slug)}/versions/${encodeURIComponent(version)}/build/retry`, {
    method: 'POST',
    headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
  })
}

/** 把重试请求的失败翻译成「错误码 + i18n key + 动作引导」（与提交错误同一套映射）。 */
export function describePublishRetryError(error: unknown): PluginSubmissionErrorDescriptor {
  return describeSubmissionError(error)
}

/**
 * 手动重试发布的薄客户端层（tasks.md T13；design §5.2 手动重试行）。
 *
 * 与 `plugin-submission-service.ts` 同一套纪律：
 * 1. **传输**：`retryPluginPublish()` 只负责打端点、解信封；请求体固定 `{ action: "RETRY" }`；
 * 2. **错误翻译**：`describePublishRetryError()` 一律走 `plugin-error-codes.ts` 的唯一映射表，
 *    按 `errorCode` 决定文案与动作引导，**绝不读文案**（S22）。
 *
 * 端点协议：`POST ${WEB_API_PREFIX}/plugins/{ns}/{slug}/versions/{version}/publish`，
 * 成功返回 200 空载荷（服务端幂等：已在队列中时重复调用不再追加审计）。
 * 本层的类型全部手写（生成文件未同步该端点，禁止手改 `api/generated/*`）。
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
  await fetchJson<null>(`${WEB_API_PREFIX}/plugins/${encodeURIComponent(namespace)}/${encodeURIComponent(slug)}/versions/${encodeURIComponent(version)}/publish`, {
    method: 'POST',
    headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
    body: JSON.stringify({ action: 'RETRY' }),
  })
}

/** 把重试请求的失败翻译成「错误码 + i18n key + 动作引导」（与提交错误同一套映射）。 */
export function describePublishRetryError(error: unknown): PluginSubmissionErrorDescriptor {
  return describeSubmissionError(error)
}

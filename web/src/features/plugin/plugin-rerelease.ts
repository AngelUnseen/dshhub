/**
 * 插件重发的薄客户端层（与 `plugin-publish.ts` / `plugin-delete.ts` 同一套纪律）。
 *
 * <p>端点：`POST ${WEB_API_PREFIX}/plugins/{ns}/{slug}/versions/{version}/rerelease`，
 * 请求体 `{ targetVersion, confirmWarnings }`，成功返回 200（`LifecycleMutationResponse`，
 * 本层只关心状态码）。服务端行为与技能侧 `SkillPublishService#rereleasePublishedVersion`
 * 逐行同构：从 `plugin_file` 行重建包 → 只改 `package.json.version` → 走与首次发布同一条
 * 受理流水线，因此警告确认协议与发布完全一致（`PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED`
 * + `details.unconfirmed`）。
 *
 * <p>生成契约尚未同步该端点（禁止手改 `api/generated/*`），类型在这里手写。
 */

import { fetchJson, getCsrfHeaders, WEB_API_PREFIX } from '@/api/client'
import { describeSubmissionError, type PluginSubmissionErrorDescriptor } from './plugin-submission-service'

/** 与技能侧同口径：路由参数里可能带 `@` 前缀（`/plugins/@global/x`），请求前统一去掉。 */
function cleanNamespace(namespace: string) {
  return namespace.startsWith('@') ? namespace.slice(1) : namespace
}

/** 可重发的版本状态：与技能详情页 `canRereleaseVersion` 是同一个集合（只有已上架版本能再上一次架）。 */
export const RERELEASABLE_VERSION_STATUSES = ['PUBLISHED'] as const

/**
 * 判断版本行能不能重发。
 *
 * <p>除状态外还要看来源：`git` 版本按「仓库地址 + 冻结 commit」分发，平台手里没有可重发的制品
 * （服务端 `plugin.error.rereleaseUnsupportedSource`），按钮不该出现——点了才报错等于让用户
 * 走一趟一无所获的确认流程。
 */
export function canRereleasePluginVersion(version: { status?: string | null; sourceType?: string | null }) {
  const rereleasable = RERELEASABLE_VERSION_STATUSES.includes(
    version.status as (typeof RERELEASABLE_VERSION_STATUSES)[number],
  )
  return rereleasable && version.sourceType !== 'git'
}

/**
 * 预填下一个版本号：与技能详情页 `suggestNextVersion` 同一规则。
 *
 * 三段式 semver 只把 patch +1；其余形态（带预发布后缀、只有两段）退化为追加 `.1`，
 * 因为「猜主次版本」比让用户自己改更危险。
 */
export function suggestNextPluginVersion(version: string) {
  const semverMatch = version.match(/^(\d+)\.(\d+)\.(\d+)$/)
  if (semverMatch) {
    const [, major, minor, patch] = semverMatch
    return `${major}.${minor}.${Number.parseInt(patch, 10) + 1}`
  }
  return `${version}.1`
}

/**
 * 基于一个已上架版本重新发布。
 *
 * <p>`confirmWarnings` 为 `false` 时服务端会在存在未确认提示时 400；调用方按
 * `describeRereleaseError` 取出 `details.unconfirmed` 弹清单，用户确认后带 `true` 再发一次。
 */
export async function rereleasePluginVersion(
  namespace: string,
  slug: string,
  version: string,
  targetVersion: string,
  confirmWarnings = false,
): Promise<void> {
  const path = [cleanNamespace(namespace), slug, 'versions', version].map(encodeURIComponent).join('/')
  await fetchJson<null>(`${WEB_API_PREFIX}/plugins/${path}/rerelease`, {
    method: 'POST',
    headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
    body: JSON.stringify({ targetVersion, confirmWarnings }),
  })
}

/** 把重发请求的失败翻译成「错误码 + i18n key + 动作引导」（与发布 / 重试同一套映射）。 */
export function describeRereleaseError(error: unknown): PluginSubmissionErrorDescriptor {
  return describeSubmissionError(error)
}

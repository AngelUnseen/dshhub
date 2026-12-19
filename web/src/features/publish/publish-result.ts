import type { PublishResult } from '@/api/types'
import { ApiError } from '@/shared/lib/api-error'
import { isPrecheckConfirmationMessage, isVersionExistsMessage } from './publish-error-utils'

export type PublishSubmissionState =
  | { kind: 'submitting'; label: string; version?: string }
  | { kind: 'accepted'; result: PublishResult; hadPublishedVersion?: boolean }
  | { kind: 'version-conflict'; version?: string }
  | { kind: 'unknown' }
  | { kind: 'error'; reason: 'forbidden' | 'invalid' | 'failed' }

/** Warning confirmation stays with the existing precheck flow. Never retry here. */
export function classifyPublishFailure(error: unknown, version?: string): PublishSubmissionState | null {
  if (!(error instanceof ApiError)) return { kind: 'unknown' }
  const message = error.serverMessage || error.message
  // 只认稳定消息码：文案换语言、换措辞都不影响「版本已存在」这一分支（S22）。
  if (isVersionExistsMessage(error.serverMessageKey)) return { kind: 'version-conflict', version }
  if (isPrecheckConfirmationMessage(message)) return null
  if (error.status === 0 || error.status === 408 || error.status >= 500 || (error.status >= 200 && error.status < 300)) {
    return { kind: 'unknown' }
  }
  if (error.status === 401 || error.status === 403) return { kind: 'error', reason: 'forbidden' }
  // 422 桶已拆：插件/技能的输入非法统一 400，超限 413，依赖故障走 502/503（落进上面的 5xx 分支）。
  if (error.status === 400 || error.status === 413) return { kind: 'error', reason: 'invalid' }
  return { kind: 'error', reason: 'failed' }
}

const versionStates = ['SCANNING', 'PENDING_REVIEW', 'UPLOADED', 'PUBLISHED', 'SCAN_FAILED', 'REJECTED', 'YANKED', 'DRAFT'] as const
export function publishResultPhase(status: string): typeof versionStates[number] | 'unrecognized' {
  return versionStates.find(value => value === status) ?? 'unrecognized'
}

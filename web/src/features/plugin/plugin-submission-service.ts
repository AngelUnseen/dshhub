/**
 * 插件提交的薄客户端层（tasks.md T04；T05/T09 复用）。
 *
 * 两层职责，刻意分开：
 * 1. **传输**：`getSubmitCapabilities()` / `submitPlugin()` 只负责打接口、解信封；
 * 2. **错误翻译**：`describeSubmissionError()` 一律走 `plugin-error-codes.ts` 的唯一映射表，
 *    按 `errorCode`（以及服务端下发的 `details.guidance`）决定动作，**绝不读文案**（S22）。
 *
 * 为什么不在这一层渲染任何 UI：三处入口（`/plugins`、`/dashboard/plugins`、命名空间插件 tab）
 * 与提交页的空间选择器共用本层，样式与按钮在各页面自己的组件里，避免同一逻辑出现三份。
 */

import { fetchJson, getCsrfHeaders, WEB_API_PREFIX } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { ApiError } from '@/shared/lib/api-error'
import {
  resolvePluginError,
  type PluginErrorGuidance,
  type PluginErrorResolution,
} from './plugin-error-codes'
import type { PluginSubmitCapabilities } from './plugin-submit-capability'

/** 提交来源；与 `plugin-submit-field-contract.ts` 的冻结清单一致。 */
export type PluginSubmissionSourceType = 'npm' | 'git' | 'zip' | 'folder'

/** 可见范围：三档必选，无默认（服务端不接受缺失，绝不兜底成 PUBLIC）。 */
export type PluginSubmissionVisibility = 'PUBLIC' | 'NAMESPACE_ONLY' | 'PRIVATE'

/**
 * 提交请求。`npm` 只有包名、`git` 只有仓库地址——**任何来源都没有版本字段**：
 * 版本由服务端 `resolveLatest` 取最新非预发布版本并在提交那一刻冻结（回归保护 9）。
 */
export interface PluginSubmitRequest {
  namespace: string
  visibility: PluginSubmissionVisibility
  sourceType: PluginSubmissionSourceType
  /** npm 来源的包名（可 scoped）。 */
  packageName?: string
  /** git 来源的仓库地址；HTTP 契约字段名固定为 `url`（design backend/11）。 */
  url?: string
  /** zip / folder 来源的包文件。 */
  packageFile?: File
}

type AcceptedWire = components['schemas']['PluginSubmissionAcceptedResponse']
type ProgressWire = components['schemas']['PluginVersionProgressResponse']

/** `POST /api/web/plugins/submissions` 的已验证 202 载荷。 */
export interface PluginSubmissionAccepted {
  versionId: number
  status: string
  pollAfterMs: number
}

/** 版本状态以服务端当前记录为准；扫描和代发轮次可用于展示与诊断。 */
export interface PluginVersionProgress {
  versionId: number
  status: string
  scanAttempt: number
  scanVerdict: string | null
  scanWaived: boolean
  publishAttempt: number
  publishError: string | null
}

export function getPluginVersionProgress(versionId: number): Promise<PluginVersionProgress> {
  return fetchJson<ProgressWire>(`${WEB_API_PREFIX}/plugins/versions/${versionId}/progress`).then((payload) => {
    if (payload.versionId !== versionId || typeof payload.status !== 'string'
      || typeof payload.scanAttempt !== 'number' || typeof payload.publishAttempt !== 'number'
      || typeof payload.scanWaived !== 'boolean') {
      throw new Error('Invalid plugin version progress response')
    }
    return { versionId, status: payload.status, scanAttempt: payload.scanAttempt,
      scanVerdict: payload.scanVerdict ?? null, scanWaived: payload.scanWaived,
      publishAttempt: payload.publishAttempt, publishError: payload.publishError ?? null }
  })
}

function acceptedReceipt(payload: AcceptedWire): PluginSubmissionAccepted {
  if (typeof payload.versionId !== 'number' || typeof payload.status !== 'string'
    || typeof payload.pollAfterMs !== 'number') {
    throw new Error('Invalid plugin submission response')
  }
  return { versionId: payload.versionId, status: payload.status, pollAfterMs: payload.pollAfterMs }
}

/** 带动作引导的插件错误描述；`guidance` 决定渲染哪个按钮。 */
export interface PluginSubmissionErrorDescriptor extends PluginErrorResolution {
  /** 服务端下发的 `details`（结构化上下文，例如 `sourceType` / `forbiddenFields`）。 */
  details: Record<string, unknown>
}

const PLUGIN_KNOWN_GUIDANCES: readonly PluginErrorGuidance[] = [
  'BUMP_VERSION',
  'RENAME_PACKAGE',
  'CONTACT_OWNER',
  'FIX_PACKAGE_JSON',
  'FIX_ARCHIVE',
  'RETRY_LATER',
  'CONTACT_ADMIN',
  'NONE',
]

function isGuidance(value: unknown): value is PluginErrorGuidance {
  return typeof value === 'string' && (PLUGIN_KNOWN_GUIDANCES as readonly string[]).includes(value)
}

function pluginDetails(error: unknown): Record<string, unknown> {
  if (error instanceof ApiError && error.details && typeof error.details === 'object') {
    return error.details
  }
  return {}
}

function pluginErrorCode(error: unknown): string | null {
  if (error instanceof ApiError && typeof error.errorCode === 'string' && error.errorCode.length > 0) {
    return error.errorCode
  }
  return null
}

/**
 * 把任意异常翻译成「错误码 + i18n key + 动作引导」。
 *
 * 取舍顺序（全部是机器可读字段，没有一处读文案）：
 * 1. `errorCode` 来自响应体（`ApiError.errorCode`）；未知码 → 通用文案 + 一条前端日志；
 * 2. `guidance` 优先取服务端 `details.guidance`（服务端才是动作的权威），
 *    非法/缺失时回落到冻结映射表里的同码取值。
 */
export function describeSubmissionError(error: unknown): PluginSubmissionErrorDescriptor {
  const details = pluginDetails(error)
  const resolution = resolvePluginError(pluginErrorCode(error))
  const guidance = isGuidance(details.guidance) ? details.guidance : resolution.guidance
  return {
    errorCode: resolution.errorCode,
    i18nKey: resolution.i18nKey,
    guidance,
    known: resolution.known,
    details,
  }
}

/** 读提交入口可用性（三处入口与空间选择器的唯一数据来源）。 */
export async function getSubmitCapabilities(): Promise<PluginSubmitCapabilities> {
  const payload = await fetchJson<PluginSubmitCapabilities>(`${WEB_API_PREFIX}/plugins/submit-capabilities`)
  return {
    available: Boolean(payload?.available),
    reasonCode: payload?.reasonCode ?? null,
    namespaces: Array.isArray(payload?.namespaces) ? payload.namespaces : [],
  }
}

/** Git 预检报告：ok=false 也是 200 的正常检查报告，errorCode 逐类区分。 */
export interface PluginGitPreflightChecks {
  urlParsed: boolean
  hostAllowed: boolean
  dnsSafe: boolean
  handshakeOk: boolean
  hostKeyVerified: boolean
  authOk: boolean
  repoExists: boolean
  defaultBranchFound: boolean
}

export interface PluginGitPreflightResult {
  ok: boolean
  checks: PluginGitPreflightChecks
  resolved: { defaultBranch: string; headCommit: string } | null
  transport: 'SSH_KEY'
  errorCode: string | null
}

/**
 * Git 仓库预检：只做 ls-remote 级别检查，不克隆、不读 package.json。
 * 错误翻译统一走 plugin-error-codes.ts，调用方不得按文案分支（S22）。
 */
export async function preflightGitRepository(url: string): Promise<PluginGitPreflightResult> {
  // PluginGitController 只映射 /api/v1/plugins/git（没有 web 前缀），这里保持 v1。
  const payload = await fetchJson<PluginGitPreflightResult>('/api/v1/plugins/git/preflight', {
    method: 'POST',
    headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
    body: JSON.stringify({ url }),
  })
  return {
    ok: Boolean(payload?.ok),
    checks: payload?.checks ?? {
      urlParsed: false, hostAllowed: false, dnsSafe: false, handshakeOk: false,
      hostKeyVerified: false, authOk: false, repoExists: false, defaultBranchFound: false,
    },
    resolved: payload?.resolved ?? null,
    transport: 'SSH_KEY',
    errorCode: payload?.errorCode ?? null,
  }
}

/**
 * 发一次提交。**调用方必须保证只在用户点「确认发布」时调它**——
 * 第一步「下一步：确认」只打开确认弹窗，不发请求（S25）。
 */
export async function submitPlugin(request: PluginSubmitRequest): Promise<PluginSubmissionAccepted> {
  const isUpload = request.sourceType === 'zip' || request.sourceType === 'folder'
  if (isUpload) {
    const form = new FormData()
    form.append('namespace', request.namespace)
    form.append('visibility', request.visibility)
    form.append('sourceType', request.sourceType)
    if (request.packageFile) {
      form.append('package', request.packageFile)
    }
    return acceptedReceipt(await fetchJson<AcceptedWire>(`${WEB_API_PREFIX}/plugins/submissions`, {
      method: 'POST',
      headers: getCsrfHeaders(),
      body: form,
    }))
  }

  // JSON 来源：只有包名或 url，绝不带 version/path/ref/tag（服务端会 400）。
  const body: Record<string, string> = {
    namespace: request.namespace,
    visibility: request.visibility,
    sourceType: request.sourceType,
  }
  if (request.packageName) {
    body.packageName = request.packageName
  }
  if (request.url) {
    body.url = request.url
  }
  return acceptedReceipt(await fetchJson<AcceptedWire>(`${WEB_API_PREFIX}/plugins/submissions`, {
    method: 'POST',
    headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
    body: JSON.stringify(body),
  }))
}

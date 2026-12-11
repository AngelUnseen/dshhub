/**
 * 插件发布两段式的薄客户端层：preview 冻结制品 → publish 受理。
 *
 * 两层职责，刻意分开：
 * 1. **传输**：`previewPlugin()` / `publishPlugin()` 只负责打接口、解信封；
 * 2. **错误翻译**：`describeSubmissionError()` 一律走 `plugin-error-codes.ts` 的唯一映射表，
 *    按 `errorCode` 决定动作，**绝不读文案**（S22）。
 *
 * 为什么不在这一层渲染任何 UI：提交页、我的插件、命名空间插件 tab 共用本层，
 * 样式与按钮在各页面自己的组件里，避免同一逻辑出现多份。
 *
 * 契约要点：
 * - preview **不带空间、不落任何中间物**，只回包坐标 + 指纹 + warnings；
 * - publish **重新携带同一份来源**（multipart），包名与版本一律取服务端的解析结果。
 */

import { fetchJson, getCsrfHeaders, WEB_API_PREFIX } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { ApiError } from '@/shared/lib/api-error'
import { resolvePluginError, type PluginErrorResolution } from './plugin-error-codes'

/**
 * 预检来源。
 *
 * 只有两种：`folder` 在浏览器里先打成一个 ZIP，与 `zip` 完全同形（服务端也按 zip 记录），
 * 因此它不是一种独立来源，只是 UI 上的第二个选包按钮。
 */
export type PluginSubmissionSourceType = 'git' | 'zip'

/** 可见范围：三档必选，无默认（服务端不接受缺失，绝不兜底成 PUBLIC）。 */
export type PluginSubmissionVisibility = 'PUBLIC' | 'NAMESPACE_ONLY' | 'PRIVATE'

type PreviewWire = components['schemas']['PluginPreviewResponse']
type AcceptedWire = components['schemas']['PluginSubmissionAcceptedResponse']

/** 包内自带的展示信息，用于预填发布页；三项都可能为空（包内没写也没 README）。 */
export interface PluginPreviewPresentation {
  displayName: string | null
  shortDescription: string | null
  overview: string | null
}

/** 预检结果：只是「这个包是什么」，不携带任何凭据（服务端不保存中间物）。 */
export interface PluginPreviewResult {
  sha512: string | null
  packageName: string
  version: string
  sourceType: string
  entryCount: number
  uncompressedBytes: number
  /** 需要用户确认的提示码（`ENTRY_COUNT_LARGE` / `UNCOMPRESSED_LARGE`）。 */
  warnings: string[]
  /** git 侧解析出的分支与 commit；zip 侧为 null。 */
  resolved: { branch: string; commit: string } | null
  /** 包内自带的标题 / 简介 / 概览，仅作预填建议。 */
  presentation: PluginPreviewPresentation
}

/** 预检入参：两个来源互斥，调用方保证只填一个。 */
export interface PluginPreviewRequest {
  sourceType: PluginSubmissionSourceType
  packageFile?: File | null
  gitUrl?: string
}

/**
 * 受理请求：<b>重新携带包来源</b>，与技能侧一致。
 *
 * 包坐标不传（全部由服务端解析结果决定），这里只传「用户选了什么来源」与「用户写了什么」。
 * 展示三项留空（`undefined` / 空串）表示沿用包内自带值，不是清空。
 */
export interface PluginPublishRequest {
  namespace: string
  sourceType: PluginSubmissionSourceType
  packageFile?: File | null
  gitUrl?: string
  visibility: PluginSubmissionVisibility
  /** 用户确认过的预检提示码；漏确认会被服务端 400 拒绝。 */
  confirmWarnings?: string[]
  displayName?: string
  shortDescription?: string
  overview?: string
  /** 头像动作：与技能侧同名字段（`KEEP` 沿用；`REPLACE` 必须带 uploadId）。 */
  expectedSlug?: string
  expectedPackageName?: string
  avatarAction?: 'KEEP' | 'REPLACE' | 'REMOVE'
  avatarUploadId?: string
}

/** `POST /api/web/plugins/{ns}/publish` 的已验证 202 载荷。 */
export interface PluginSubmissionAccepted {
  versionId: number
  status: string
  pollAfterMs: number
  /** `RETRY` 表示该版本上架失败、可人工重试；其余为 null。 */
  guidance: string | null
}

/** 带动作引导的插件错误描述；`guidance` 决定渲染哪个按钮。 */
export interface PluginSubmissionErrorDescriptor extends PluginErrorResolution {
  /** 服务端下发的 `details`（结构化上下文，例如 `sourceType` / `forbiddenFields`）。 */
  details: Record<string, unknown>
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
 * 2. `guidance` <b>只</b>取前端 `CODE_TO_GUIDANCE` 的码→动作表。
 *
 * 服务端只给稳定码，动作语义是消费方的解释责任：即便旧版服务端带 `details.guidance`
 * 也刻意忽略，避免出现第二份权威。
 */
export function describeSubmissionError(error: unknown): PluginSubmissionErrorDescriptor {
  const details = pluginDetails(error)
  const resolution = resolvePluginError(pluginErrorCode(error))
  return {
    errorCode: resolution.errorCode,
    i18nKey: resolution.i18nKey,
    guidance: resolution.guidance,
    known: resolution.known,
    details,
  }
}

/**
 * 预检一次来源：zip 传字节，git 传仓库地址。
 *
 * **不带空间**：预检只冻结制品，写权限在 publish 时校验。因此「选完包就解析」是合法的，
 * 与技能侧「选包即解析」的节奏一致。
 *
 * **失败一律抛 {@link ApiError}**：预检只有一种成功形态，git 的 `PLUGIN_GIT_*` 与
 * zip 的结构性错误都走 4xx/5xx，调用方统一经 `describeSubmissionError` 取文案与动作。
 */
export async function previewPlugin(request: PluginPreviewRequest): Promise<PluginPreviewResult> {
  const form = new FormData()
  form.append('sourceType', request.sourceType)
  if (request.sourceType === 'zip') {
    if (!request.packageFile) {
      throw new Error('preview requires a package file')
    }
    form.append('package', request.packageFile)
  } else {
    form.append('gitUrl', request.gitUrl ?? '')
  }
  const payload = await fetchJson<PreviewWire>(`${WEB_API_PREFIX}/plugins/preview`, {
    method: 'POST',
    headers: getCsrfHeaders(),
    body: form,
  })
  return toPreviewResult(payload)
}

/** 形状校验：服务端契约漂移时宁可报错，也不把 `undefined` 写进表单。 */
function toPreviewResult(payload: PreviewWire): PluginPreviewResult {
  if (typeof payload.packageName !== 'string' || payload.packageName.length === 0
    || typeof payload.version !== 'string' || payload.version.length === 0) {
    throw new Error('Invalid plugin preview response')
  }
  return {
    sha512: payload.sha512 ?? null,
    packageName: payload.packageName,
    version: payload.version,
    sourceType: payload.sourceType ?? 'zip',
    entryCount: payload.entryCount ?? 0,
    uncompressedBytes: payload.uncompressedBytes ?? 0,
    warnings: payload.warnings ?? [],
    resolved: payload.resolved?.branch && payload.resolved?.commit
      ? { branch: payload.resolved.branch, commit: payload.resolved.commit }
      : null,
    presentation: {
      displayName: payload.presentation?.displayName ?? null,
      shortDescription: payload.presentation?.shortDescription ?? null,
      overview: payload.presentation?.overview ?? null,
    },
  }
}

/**
 * 受理一次发布：一个请求完成「上传 → 解析 → 建版本」，异步进入扫描。
 *
 * 与预检同形：同一个 `sourceType`、同一份字节。服务端重新解析并重新计算指纹，
 * 因此不存在「预览看到的包」与「发布的包」不是同一份的可能。
 */
export async function publishPlugin(request: PluginPublishRequest): Promise<PluginSubmissionAccepted> {
  const form = new FormData()
  form.append('sourceType', request.sourceType)
  form.append('visibility', request.visibility)
  if (request.expectedSlug) form.append('expectedSlug', request.expectedSlug)
  if (request.expectedPackageName) form.append('expectedPackageName', request.expectedPackageName)
  if (request.sourceType === 'git') {
    form.append('gitUrl', request.gitUrl ?? '')
  } else {
    if (!request.packageFile) {
      throw new Error('publish requires a package file')
    }
    form.append('package', request.packageFile)
  }
  for (const warning of request.confirmWarnings ?? []) {
    form.append('confirmWarnings', warning)
  }
  if (request.displayName) form.append('displayName', request.displayName)
  if (request.shortDescription) form.append('shortDescription', request.shortDescription)
  if (request.overview) form.append('overview', request.overview)
  if (request.avatarAction) form.append('avatarAction', request.avatarAction)
  if (request.avatarUploadId) form.append('avatarUploadId', request.avatarUploadId)

  const payload = await fetchJson<AcceptedWire>(
    `${WEB_API_PREFIX}/plugins/${encodeURIComponent(request.namespace)}/publish`,
    { method: 'POST', headers: getCsrfHeaders(), body: form },
  )
  if (typeof payload?.versionId !== 'number' || typeof payload?.status !== 'string') {
    throw new Error('Invalid plugin publish response')
  }
  return {
    versionId: payload.versionId,
    status: payload.status,
    pollAfterMs: typeof payload.pollAfterMs === 'number' ? payload.pollAfterMs : 0,
    guidance: typeof payload.guidance === 'string' ? payload.guidance : null,
  }
}

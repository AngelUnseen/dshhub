/**
 * 插件发布两段式的薄客户端层：preview 解析来源 → publish 受理。
 *
 * 两层职责，刻意分开：
 * 1. **传输**：`previewPlugin()` / `publishPlugin()` 只负责打接口、解信封；
 * 2. **错误翻译**：`describeSubmissionError()` 一律走 `plugin-error-codes.ts` 的唯一映射表，
 *    按 `errorCode` 决定动作，**绝不读文案**（S22）。
 *
 * 为什么不在这一层渲染任何 UI：提交页、我的插件、命名空间插件 tab 共用本层，
 * 样式与按钮都在各页面自己的组件里，避免同一逻辑出现多份。
 *
 * 契约要点（与技能侧 `POST /skills/package-preview` 逐字段对齐）：
 * - preview **不带空间、不落任何中间物**，只回包内自带的六项默认值；
 * - publish **重新携带同一份来源**（multipart），包名与版本一律取服务端的解析结果；
 * - 预检不再回传提示码：需要确认的提示在 publish 时以
 *   `PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED` + `details.unconfirmed` 下发。
 */

import { fetchJson, getCsrfHeaders, WEB_API_PREFIX } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { ApiError, displayableServerMessage } from '@/shared/lib/api-error'
import { resolvePluginError, PLUGIN_SERVER_COPY_CODES, type PluginErrorResolution } from './plugin-error-codes'

/**
 * 预检来源。
 *
 * 只有两种。`'zip'` 是「上传一个包文件」这条通道的**历史值**，线上载荷与存量
 * `source_payload` 都写着它，所以不改名；它收到的字节现在只有 `npm pack` 的 tarball
 * （服务端按字节头拒 zip），`folder` 作为更早的第三个值已不再由页面产生。
 */
export type PluginSubmissionSourceType = 'git' | 'zip'

/** 可见范围：三档必选，无默认（服务端不接受缺失，绝不兜底成 PUBLIC）。 */
export type PluginSubmissionVisibility = 'PUBLIC' | 'NAMESPACE_ONLY' | 'PRIVATE'

/**
 * 预检响应：包内自带的六项默认值 + 一句「要不要服务端构建」的判定，没有报告、没有指纹、没有来源类型。
 *
 * `name` / `version` 是 publish 的包坐标来源，服务端必然给值，{@link previewPlugin}
 * 拿到响应后也做了一次运行时断言，所以只在这两个字段上收窄为必填；
 * 其余四项是可缺省的展示默认值，由消费方各自回落，不在这里编造空串。
 *
 * `buildRequired` 不在客户端声明：它随 `PluginPackagePreviewResponse` 一起由
 * `pnpm run generate-api` 生成，服务端会明确回布尔（`false` 也表示「已判过，不用构建」），
 * 客户端只读不猜。
 */
export type PluginPackagePreview = components['schemas']['PluginPackagePreviewResponse']
  & { name: string; version: string }
type AcceptedWire = components['schemas']['PluginSubmissionAcceptedResponse']

/** 预检结果就是服务端的六个平铺字段：客户端不额外拼装中间形态。 */
export type PluginPreviewResult = PluginPackagePreview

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
  /**
   * 服务端已本地化的失败原文（响应信封的 `msg`，在 `ApiError` 上就是 `message`）。
   *
   * <p>**只用于展示，绝不参与分支**：`known === false` 时用它替代通用兜底句，
   * 让用户至少能区分「缺 package.json / JSON 语法错 / 没写 dsh.bundle」。
   * 分类与动作判定仍然只认 `errorCode`（S22）。
   */
  upstreamMessage?: string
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
 * 服务端已本地化的失败原文，**仅 4xx** 才采用。
 *
 * <p>取值在 {@link displayableServerMessage}：它只认信封里真正下发的 `msg`，
 * 不会把 `HTTP 400` 这类传输层占位符当成原因展示，也不会拿 5xx 的内部措辞当用户错误。
 */
function pluginUpstreamMessage(error: unknown): string | undefined {
  return displayableServerMessage(error)
}

/**
 * 把任意异常翻译成「错误码 + i18n key + 动作引导」。
 *
 * 取舍顺序（判定全部用机器可读字段，没有一处按文案分支）：
 * 1. `errorCode` 来自响应体（`ApiError.errorCode`）；未知码 → 通用文案 + 一条前端日志；
 * 2. `guidance` <b>只</b>取前端 `CODE_TO_GUIDANCE` 的码→动作表；
 * 3. `upstreamMessage` 在没有码时携带，供界面展示服务端原文；{@link PLUGIN_SERVER_COPY_CODES}
 *    里的码也携带——那几条的原因逐包不同，只有服务端能拼完整。
 *
 * 服务端只给稳定码，动作语义是消费方的解释责任：即便旧版服务端带 `details.guidance`
 * 也刻意忽略，避免出现第二份权威。
 */
export function describeSubmissionError(error: unknown): PluginSubmissionErrorDescriptor {
  const details = pluginDetails(error)
  const resolution = resolvePluginError(pluginErrorCode(error))
  // 两种情形才采用服务端原文：没有稳定码（原文是唯一能看到的真实原因），
  // 或该码的原因只能由服务端拼。其余稳定码用码表文案，避免中文界面冒出英文句子。
  const serverCopyWins = !resolution.known
    || (resolution.errorCode !== null && PLUGIN_SERVER_COPY_CODES.has(resolution.errorCode))
  return {
    errorCode: resolution.errorCode,
    i18nKey: resolution.i18nKey,
    guidance: resolution.guidance,
    known: resolution.known,
    details,
    upstreamMessage: serverCopyWins ? pluginUpstreamMessage(error) : undefined,
  }
}

/**
 * 从错误 `details` 里取「未确认的提示码」。
 *
 * <p>`details.unconfirmed` 是提示码的唯一来源；形状不对就当没有，绝不猜。发布与重发共用这一份
 * 读取规则——两处各写一份的话，补一条新的确认协议时必然漏改一处。
 */
export function warningCodesOf(details: Record<string, unknown>): string[] {
  const value = details.unconfirmed
  return Array.isArray(value)
    ? value.filter((code): code is string => typeof code === 'string' && code.length > 0)
    : []
}

/**
 * 预检一次来源：zip 传文件，git 传仓库地址。
 *
 * **不带空间**：预检只解析包内容，写权限在 publish 时校验。因此「选完包就解析」是合法的，
 * 与技能侧「选包即解析」的节奏一致。
 *
 * **失败一律抛 {@link ApiError}**：预检只有一种成功形态，包内容不合规也是 4xx，
 * 调用方统一经 `describeSubmissionError` 取文案与动作。
 */
export async function previewPlugin(request: PluginPreviewRequest): Promise<PluginPreviewResult> {
  const form = new FormData()
  if (request.sourceType === 'zip') {
    if (!request.packageFile) {
      throw new Error('preview requires a package file')
    }
    form.append('file', request.packageFile)
  } else {
    const gitUrl = request.gitUrl?.trim()
    if (!gitUrl) {
      throw new Error('preview requires a git repository url')
    }
    form.append('gitUrl', gitUrl)
  }
  const payload = await fetchJson<PluginPreviewResult>(`${WEB_API_PREFIX}/plugins/package-preview`, {
    method: 'POST',
    headers: getCsrfHeaders(),
    body: form,
  })
  if (typeof payload?.name !== 'string' || payload.name.length === 0
    || typeof payload.version !== 'string' || payload.version.length === 0) {
    throw new Error('Invalid plugin preview response')
  }
  return payload as PluginPreviewResult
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

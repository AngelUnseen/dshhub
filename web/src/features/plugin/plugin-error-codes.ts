/**
 * 插件市场错误码的唯一 `errorCode -> i18nKey / guidance` 映射
 * （tasks.md T01 第 4 项，design §7.4.1 与 §16 S22）。
 *
 * 规则：
 * - 同步错误码 56 条 + 3 条异步扫描终态码，共 59 条，与服务端
 *   `PluginMarketContract#ERROR_CODES` 逐条对齐（差集必须为空，见 `plugin-error-codes-parity.test.ts`）；
 *   发布后名称冻结，只能新增、不能改名。
 *   黑名单 / 软删 / 释放包名三条随能力下线一并删除（V10004），归档冲突补齐一条。
 * - 分支只能读 `errorCode`；`guidance` 由本文件的码→动作表给出（服务端不下发）。
 *   绝不解析面向人的 `message`，
 *   它只用于展示和日志，语言可能随四语言切换而变化。
 * - 未知码降级为通用文案并写一条 console.error：不抛错、不白屏。
 */

export const PLUGIN_ERROR_CODES = [
    // A. 包与元数据（9 条）
  'PLUGIN_VALIDATION_PACKAGE_JSON_MISSING',
  'PLUGIN_VALIDATION_PACKAGE_JSON_INVALID',
  'PLUGIN_VALIDATION_BUNDLE_DECL_MISSING',
  'PLUGIN_VALIDATION_BUNDLE_PATCH_MISSING',
  'PLUGIN_VALIDATION_ICON_INVALID',
  'PLUGIN_VALIDATION_NAME_MISMATCH',
  'PLUGIN_VALIDATION_VERSION_MISMATCH',
  'PLUGIN_VALIDATION_REPORT_DETAILS_REQUIRED',
  'PLUGIN_VALIDATION_VISIBILITY_INVALID',
    // B. 冲突（11 条）
  'PLUGIN_CONFLICT_VERSION_EXISTS',
  'PLUGIN_CONFLICT_BUMP_VERSION',
  'PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN',
  'PLUGIN_CONFLICT_PACKAGE_NAME_ARCHIVED',
  'PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT',
  'PLUGIN_CONFLICT_VERSION_NOT_YANKABLE',
  'PLUGIN_CONFLICT_VERSION_NOT_REVIEWABLE',
  'PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE',
  'PLUGIN_CONFLICT_BUILD_NOT_RETRYABLE',
  'PLUGIN_PACKAGE_BUILD_REQUIRED',
  // 上传通道只收 npm pack 的 tarball：交 .zip 是「换个格式」，不是「包不安全」。
  // 两者都是 400，但分开的码才指向对的下一步（作者要跑 npm pack，不是去查路径）。
  'PLUGIN_PACKAGE_TGZ_REQUIRED',
  'PLUGIN_CONFLICT_PUBLISH_ARTIFACT_MISSING',
  'PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH',
  'PLUGIN_CONFLICT_VISIBILITY_WIDEN_PENDING',
    // C. Git（8 条）
  'PLUGIN_GIT_FIELD_NOT_SUPPORTED',
  'PLUGIN_GIT_HOST_NOT_ALLOWED',
  'PLUGIN_GIT_UNREACHABLE',
  'PLUGIN_GIT_AUTH_FAILED',
  'PLUGIN_GIT_REPO_NOT_FOUND',
  'PLUGIN_GIT_DEFAULT_BRANCH_MISSING',
  'PLUGIN_GIT_COMMIT_UNRESOLVED',
  'PLUGIN_GIT_PACKAGE_NOT_FOUND',
    // D. npm（6 条）
  'PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED',
  'PLUGIN_NPM_PACKAGE_NOT_FOUND',
  'PLUGIN_NPM_UNAUTHORIZED',
  'PLUGIN_NPM_REGISTRY_UNREACHABLE',
  'PLUGIN_NPM_PRERELEASE_ONLY',
  'PLUGIN_NPM_REGISTRY_PUBLISH_FAILED',
    // E. 归档与暂存文件（9 条）
  'PLUGIN_ARCHIVE_TOO_LARGE',
  'PLUGIN_ARCHIVE_UNSAFE',
  'PLUGIN_ARCHIVE_LIMIT_EXCEEDED',
  'PLUGIN_FILE_SUBMISSION_NOT_FOUND',
  'PLUGIN_FILE_PATH_INVALID',
  'PLUGIN_FILE_NOT_FOUND',
  'PLUGIN_FILE_TOO_LARGE',
  'PLUGIN_FILE_PACKAGE_PURGED',
  'PLUGIN_FILE_BROWSE_DISABLED',
    // F. 鉴权与限流（6 条）
  'PLUGIN_AUTH_UNAUTHENTICATED',
  'PLUGIN_AUTH_NO_PERMISSION',
  'PLUGIN_AUTH_UPLOAD_SOURCE_DISABLED',
  'PLUGIN_RATE_SUBMIT_LIMITED',
  'PLUGIN_RATE_REPORT_LIMITED',
  'PLUGIN_RATE_SCAN_LIMITED',
    // G. 预检提示（1 条）——预检不落任何中间物，因此只剩「提示没确认」这一种可失败形态。
    // 动作是先确认再重发，没有可点拨的按钮，guidance 为 NONE。
  'PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED',
    // 异步扫描终态错误码（3 条）
  'PLUGIN_SCAN_RED_LINE',
  'PLUGIN_SCAN_FAILED',
  'PLUGIN_SCAN_INVALID_REPORT',
] as const

export type PluginErrorCode = (typeof PLUGIN_ERROR_CODES)[number]

export type PluginErrorGuidance =
  | 'BUMP_VERSION'
  | 'RENAME_PACKAGE'
  | 'CONTACT_OWNER'
  | 'FIX_PACKAGE_JSON'
  | 'FIX_ARCHIVE'
  | 'RETRY_LATER'
  | 'CONTACT_ADMIN'
  | 'NONE'

export const PLUGIN_ERROR_UNKNOWN_I18N_KEY = 'plugin.error.unknown'

export interface PluginErrorResolution {
  errorCode: PluginErrorCode | null
  i18nKey: string
  guidance: PluginErrorGuidance
  known: boolean
}

const CODE_TO_I18N_KEY: Readonly<Record<PluginErrorCode, string>> = {
  PLUGIN_VALIDATION_PACKAGE_JSON_MISSING: 'plugin.error.invalidPackage',
  PLUGIN_VALIDATION_PACKAGE_JSON_INVALID: 'plugin.error.invalidPackage',
  PLUGIN_VALIDATION_BUNDLE_DECL_MISSING: 'plugin.error.invalidPackage',
  PLUGIN_VALIDATION_BUNDLE_PATCH_MISSING: 'plugin.error.bundlePatchMissing',
  PLUGIN_VALIDATION_ICON_INVALID: 'plugin.error.iconInvalid',
  PLUGIN_VALIDATION_NAME_MISMATCH: 'plugin.error.packageNameMismatch',
  PLUGIN_VALIDATION_VERSION_MISMATCH: 'plugin.error.packageNameMismatch',
  PLUGIN_VALIDATION_REPORT_DETAILS_REQUIRED: 'plugin.error.reportDetailsRequired',
  PLUGIN_VALIDATION_VISIBILITY_INVALID: 'plugin.error.visibilityInvalid',
  PLUGIN_CONFLICT_VERSION_EXISTS: 'plugin.error.versionExists.title',
  // 受理时"版本号没升"与上面的"该版本已存在"是同一句产品文案（PRD §6.4），
  // 但服务端是两个码：`PLUGIN_CONFLICT_VERSION_EXISTS` 来自上游坐标占用，
  // `PLUGIN_CONFLICT_BUMP_VERSION` 来自本地同坐标不可替换（已上架 / 代发中）。
  PLUGIN_CONFLICT_BUMP_VERSION: 'plugin.error.versionExists.title',
  PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN: 'plugin.error.packageNameTaken',
  PLUGIN_CONFLICT_PACKAGE_NAME_ARCHIVED: 'plugin.error.packageNameArchived',
  PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT: 'plugin.error.submissionInFlight',
  PLUGIN_CONFLICT_VERSION_NOT_YANKABLE: 'plugin.error.versionNotYankable',
  PLUGIN_CONFLICT_VERSION_NOT_REVIEWABLE: 'plugin.error.versionNotReviewable',
  PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE: 'plugin.error.publishNotRetryable',
  PLUGIN_CONFLICT_BUILD_NOT_RETRYABLE: 'plugin.error.buildNotRetryable',
  // 服务端已把「缺哪个入口 / 要跑什么命令」写进 msg；前端只借键补一句动作引导。
  PLUGIN_PACKAGE_BUILD_REQUIRED: 'plugin.error.buildRequired',
  PLUGIN_PACKAGE_TGZ_REQUIRED: 'plugin.error.tgzRequired',
  PLUGIN_CONFLICT_PUBLISH_ARTIFACT_MISSING: 'plugin.error.publishArtifactMissing',
  PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH: 'plugin.error.stagedPackageMismatch',
  PLUGIN_CONFLICT_VISIBILITY_WIDEN_PENDING: 'plugin.error.visibilityWidenPending',
  PLUGIN_GIT_FIELD_NOT_SUPPORTED: 'plugin.error.gitFieldNotSupported',
  PLUGIN_GIT_HOST_NOT_ALLOWED: 'plugin.error.gitHostNotAllowed',
  PLUGIN_GIT_UNREACHABLE: 'plugin.error.gitUnreachable',
  PLUGIN_GIT_AUTH_FAILED: 'plugin.error.gitAuthFailed',
  PLUGIN_GIT_REPO_NOT_FOUND: 'plugin.error.gitRepoNotFound',
  PLUGIN_GIT_DEFAULT_BRANCH_MISSING: 'plugin.error.gitDefaultBranchMissing',
  PLUGIN_GIT_COMMIT_UNRESOLVED: 'plugin.error.gitUnresolved',
  PLUGIN_GIT_PACKAGE_NOT_FOUND: 'plugin.error.gitPackageNotFound',
  PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED: 'plugin.error.versionFieldNotSupported',
  PLUGIN_NPM_PACKAGE_NOT_FOUND: 'plugin.error.npmPackageNotFound',
  PLUGIN_NPM_UNAUTHORIZED: 'plugin.error.npmUnauthorized',
  PLUGIN_NPM_REGISTRY_UNREACHABLE: 'plugin.error.npmRegistryUnreachable',
  PLUGIN_NPM_PRERELEASE_ONLY: 'plugin.error.npmPrereleaseOnly',
  PLUGIN_NPM_REGISTRY_PUBLISH_FAILED: 'plugin.error.registryPublishFailed',
  PLUGIN_ARCHIVE_TOO_LARGE: 'plugin.error.archiveTooLarge',
  PLUGIN_ARCHIVE_UNSAFE: 'plugin.error.archiveUnsafe',
  PLUGIN_ARCHIVE_LIMIT_EXCEEDED: 'plugin.error.stagedArchiveLimitExceeded',
  PLUGIN_FILE_SUBMISSION_NOT_FOUND: 'plugin.error.stagedSubmissionNotFound',
  PLUGIN_FILE_PATH_INVALID: 'plugin.error.stagedFilePathInvalid',
  PLUGIN_FILE_NOT_FOUND: 'plugin.error.stagedFileNotFound',
  PLUGIN_FILE_TOO_LARGE: 'plugin.error.stagedFileTooLarge',
  PLUGIN_FILE_PACKAGE_PURGED: 'plugin.error.stagedPackagePurged',
  PLUGIN_FILE_BROWSE_DISABLED: 'plugin.error.fileBrowseDisabled',
  PLUGIN_AUTH_UNAUTHENTICATED: 'plugin.error.unauthenticated',
  PLUGIN_AUTH_NO_PERMISSION: 'plugin.error.noPermission',
  PLUGIN_AUTH_UPLOAD_SOURCE_DISABLED: 'plugin.error.uploadSourceDisabled',
  PLUGIN_RATE_SUBMIT_LIMITED: 'plugin.error.submitRateLimited',
  PLUGIN_RATE_REPORT_LIMITED: 'plugin.error.reportRateLimited',
  PLUGIN_RATE_SCAN_LIMITED: 'plugin.error.scanRateLimited',
  PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED: 'plugin.error.previewWarningsUnconfirmed',
  PLUGIN_SCAN_RED_LINE: 'plugin.error.scanRedLine',
  PLUGIN_SCAN_FAILED: 'plugin.error.scanFailed',
  PLUGIN_SCAN_INVALID_REPORT: 'plugin.error.scanInvalidReport',
}

const CODE_TO_GUIDANCE: Readonly<Record<PluginErrorCode, PluginErrorGuidance>> = {
  PLUGIN_VALIDATION_PACKAGE_JSON_MISSING: 'FIX_PACKAGE_JSON',
  PLUGIN_VALIDATION_PACKAGE_JSON_INVALID: 'FIX_PACKAGE_JSON',
  PLUGIN_VALIDATION_BUNDLE_DECL_MISSING: 'FIX_PACKAGE_JSON',
  PLUGIN_VALIDATION_BUNDLE_PATCH_MISSING: 'FIX_ARCHIVE',
  PLUGIN_VALIDATION_ICON_INVALID: 'FIX_PACKAGE_JSON',
  PLUGIN_VALIDATION_NAME_MISMATCH: 'NONE',
  PLUGIN_VALIDATION_VERSION_MISMATCH: 'NONE',
  PLUGIN_VALIDATION_REPORT_DETAILS_REQUIRED: 'NONE',
  PLUGIN_VALIDATION_VISIBILITY_INVALID: 'NONE',
  PLUGIN_CONFLICT_VERSION_EXISTS: 'BUMP_VERSION',
  PLUGIN_CONFLICT_BUMP_VERSION: 'BUMP_VERSION',
  PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN: 'CONTACT_OWNER',
  PLUGIN_CONFLICT_PACKAGE_NAME_ARCHIVED: 'CONTACT_ADMIN',
  PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT: 'NONE',
  PLUGIN_CONFLICT_VERSION_NOT_YANKABLE: 'NONE',
  PLUGIN_CONFLICT_VERSION_NOT_REVIEWABLE: 'NONE',
  PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE: 'NONE',
  // 构建失败只能用「重试构建」按钮修，没有别的动作可引导。
  PLUGIN_CONFLICT_BUILD_NOT_RETRYABLE: 'NONE',
  PLUGIN_PACKAGE_BUILD_REQUIRED: 'FIX_PACKAGE_JSON',
  // 动作是「重打一个包」，与补丁/格式类同属 FIX_ARCHIVE。
  PLUGIN_PACKAGE_TGZ_REQUIRED: 'FIX_ARCHIVE',
  PLUGIN_CONFLICT_PUBLISH_ARTIFACT_MISSING: 'CONTACT_ADMIN',
  PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH: 'CONTACT_ADMIN',
  PLUGIN_CONFLICT_VISIBILITY_WIDEN_PENDING: 'NONE',
  PLUGIN_GIT_FIELD_NOT_SUPPORTED: 'NONE',
  PLUGIN_GIT_HOST_NOT_ALLOWED: 'CONTACT_ADMIN',
  PLUGIN_GIT_UNREACHABLE: 'RETRY_LATER',
  PLUGIN_GIT_AUTH_FAILED: 'CONTACT_ADMIN',
  PLUGIN_GIT_REPO_NOT_FOUND: 'NONE',
  PLUGIN_GIT_DEFAULT_BRANCH_MISSING: 'NONE',
  PLUGIN_GIT_COMMIT_UNRESOLVED: 'RETRY_LATER',
  PLUGIN_GIT_PACKAGE_NOT_FOUND: 'NONE',
  PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED: 'NONE',
  PLUGIN_NPM_PACKAGE_NOT_FOUND: 'NONE',
  PLUGIN_NPM_UNAUTHORIZED: 'CONTACT_ADMIN',
  PLUGIN_NPM_REGISTRY_UNREACHABLE: 'RETRY_LATER',
  PLUGIN_NPM_PRERELEASE_ONLY: 'NONE',
  PLUGIN_NPM_REGISTRY_PUBLISH_FAILED: 'RETRY_LATER',
  PLUGIN_ARCHIVE_TOO_LARGE: 'FIX_ARCHIVE',
  PLUGIN_ARCHIVE_UNSAFE: 'FIX_ARCHIVE',
  PLUGIN_ARCHIVE_LIMIT_EXCEEDED: 'NONE',
  PLUGIN_FILE_SUBMISSION_NOT_FOUND: 'NONE',
  PLUGIN_FILE_PATH_INVALID: 'NONE',
  PLUGIN_FILE_NOT_FOUND: 'NONE',
  PLUGIN_FILE_TOO_LARGE: 'NONE',
  PLUGIN_FILE_PACKAGE_PURGED: 'NONE',
  PLUGIN_FILE_BROWSE_DISABLED: 'CONTACT_ADMIN',
  PLUGIN_AUTH_UNAUTHENTICATED: 'NONE',
  PLUGIN_AUTH_NO_PERMISSION: 'NONE',
  PLUGIN_AUTH_UPLOAD_SOURCE_DISABLED: 'CONTACT_ADMIN',
  PLUGIN_RATE_SUBMIT_LIMITED: 'RETRY_LATER',
  PLUGIN_RATE_REPORT_LIMITED: 'RETRY_LATER',
  PLUGIN_RATE_SCAN_LIMITED: 'RETRY_LATER',
  PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED: 'NONE',
  PLUGIN_SCAN_RED_LINE: 'NONE',
  PLUGIN_SCAN_FAILED: 'RETRY_LATER',
  PLUGIN_SCAN_INVALID_REPORT: 'NONE',
}

const KNOWN_CODES: ReadonlySet<string> = new Set<string>(PLUGIN_ERROR_CODES)

/** 把协议中的 errorCode 解析为展示用 i18n key 与动作引导。 */
export function resolvePluginError(errorCode: unknown): PluginErrorResolution {
  if (typeof errorCode !== 'string' || !KNOWN_CODES.has(errorCode)) {
    console.error('[plugin] unknown errorCode; falling back to generic message', errorCode ?? null)
    return {
      errorCode: null,
      i18nKey: PLUGIN_ERROR_UNKNOWN_I18N_KEY,
      guidance: 'NONE',
      known: false,
    }
  }
  const code = errorCode as PluginErrorCode
  return {
    errorCode: code,
    i18nKey: CODE_TO_I18N_KEY[code],
    guidance: CODE_TO_GUIDANCE[code],
    known: true,
  }
}

/** 判断协议值是否属于冻结的已知 errorCode。 */
export function isKnownPluginErrorCode(errorCode: unknown): errorCode is PluginErrorCode {
  return typeof errorCode === 'string' && KNOWN_CODES.has(errorCode)
}

/**
 * 「该版本已存在」的**双文案**（design §7.4.1 B 族 `PLUGIN_CONFLICT_VERSION_EXISTS`）。
 *
 * 两句提示由 `details.sourceType` 决定，**绝不由文案反推来源**：
 * - `git`：该版本已存在，请先在仓库中升级版本号再提交；
 * - `npm`：该版本已存在，请先在上游 npm 发布新版本后重新提交。
 *
 * 键布局按 design §10.5：`plugin.error.versionExists` 是一个**对象**
 * `{ title, hint, npmHint }`。i18next 里一个节点不可能既是字符串又是对象，因此
 * 错误码本身映射到 `.title`（稳定键，供列表/提示标题使用），两句提示各自一个子键。
 */
export const PLUGIN_VERSION_EXISTS_HINT_I18N_KEYS = {
  git: 'plugin.error.versionExists.hint',
  npm: 'plugin.error.versionExists.npmHint',
} as const

export type PluginVersionExistsSourceType = keyof typeof PLUGIN_VERSION_EXISTS_HINT_I18N_KEYS

/** `details.sourceType → 提示文案键`；来源未知时回落到通用文案，不抛错。 */
export function pluginVersionExistsHintKey(sourceType: unknown): string {
  if (typeof sourceType === 'string' && sourceType in PLUGIN_VERSION_EXISTS_HINT_I18N_KEYS) {
    return PLUGIN_VERSION_EXISTS_HINT_I18N_KEYS[sourceType as PluginVersionExistsSourceType]
  }
  return CODE_TO_I18N_KEY.PLUGIN_CONFLICT_VERSION_EXISTS
}

/**
 * 代发失败面的**统一指引**（与技能侧 `publish.versionExistsDescription` 同构）。
 *
 * 为什么不复用上面的 `hint` / `npmHint`：那两句按**提交来源**分流（"在仓库里升版本"
 * vs "去上游 npm 发"，对应提交时的冲突）。而代发失败发生在四源收敛之后——zip / folder 作者
 * 手上没有"仓库"，git 作者也不该被指去配凭据，唯一共通的下一步动作就是**改 `package.json`
 * 里的 version 再重新提交**，措辞与技能侧「改 SKILL.md 里的 version 再重传」逐句对齐。
 *
 * 只有"版本冲突"这一类有下一步动作；registry 5xx / 401 之类靠重试，不给指引。
 */
const VERSION_EXISTS_PUBLISH_HINT_KEY = 'plugin.error.versionExists.publishHint'

const PLUGIN_PUBLISH_HINT_BY_CODE: Partial<Record<PluginErrorCode, string>> = {
  PLUGIN_CONFLICT_VERSION_EXISTS: VERSION_EXISTS_PUBLISH_HINT_KEY,
}

/** `errorCode → 代发失败指引键`；没有可执行指引时返回 `null`（调用方不渲染第二行）。 */
export function pluginPublishHintKey(errorCode: unknown): string | null {
  if (typeof errorCode !== 'string' || !isKnownPluginErrorCode(errorCode)) return null
  return PLUGIN_PUBLISH_HINT_BY_CODE[errorCode] ?? null
}

/**
 * **受理**冲突面「该版本已存在，请改用新的版本号」的可执行指引键。
 *
 * 与 {@link pluginVersionExistsHintKey} 的分工：那个函数的兜底返回的是**标题**（供只需要一句话的
 * 调用方），本函数必须给出**下一步动作**，所以三档都是动作句：
 * - `git`：在仓库里升版本号再提交（作者有仓库可改）；
 * - `npm`：去上游 npm 发新版本再提交（作者没有仓库可改，不能复用 git 那句）；
 * - `zip` / folder（以及来源缺失）：改包内 `package.json` 的 version 再重传。
 *
 * 为什么 zip 能复用 `publishHint`：那句写的正是"改 `package.json` 里的 version 后重新提交"，
 * 与代发失败面同一条动作，不需要第四份文案。
 */
export function pluginBumpVersionHintKey(sourceType: unknown): string {
  if (typeof sourceType === 'string' && sourceType in PLUGIN_VERSION_EXISTS_HINT_I18N_KEYS) {
    return pluginVersionExistsHintKey(sourceType)
  }
  return VERSION_EXISTS_PUBLISH_HINT_KEY
}

/**
 * **服务端原文才是权威文案**的错误码（展示口径，不参与分类）。
 *
 * 这几条失败的原因是**逐包的动态细节**：缺哪个入口、是谁声明的、要不要跑 build——
 * 只有服务端在读包时才知道，码表那句只能写通用句。所以展示时用服务端已本地化的 `msg`，
 * 码表文案仅在没有 `msg` 时兜底；`guidance` 与错误分类仍然只看 `errorCode`（S22），
 * 否则等于把文案又变回了判定依据。
 *
 * 为什么不一律采用服务端原文：其余稳定码的 `msg` 是英文句子或更粗的表述，
 * 采用它会让界面出现「有中文键却显示英文」的半截文案。
 */
/**
 * 原文由服务端拼的码：原因逐包不同，前端给不出更准的一句。
 *
 * <p>`PLUGIN_PACKAGE_TGZ_REQUIRED` 也在这里——服务端已经本地化「只接受 npm pack 的 .tgz」，
 * 前端再写一句只会变成第二份文案。
 */
export const PLUGIN_SERVER_COPY_CODES: ReadonlySet<string> = new Set([
  'PLUGIN_PACKAGE_BUILD_REQUIRED',
  'PLUGIN_PACKAGE_TGZ_REQUIRED',
])

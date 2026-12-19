/**
 * 提交表单与请求载荷的字段冻结契约（tasks.md T01，回归保护 8、9；激活任务 T04 / T14 / T03）。
 *
 * 每种来源的 UI 只能渲染一个输入框；即使请求绕过 UI，服务端也必须拒绝所有不支持的字段。
 * 后续任务直接引用这些常量，不得再维护第二份清单。
 */

/** Git 提交载荷唯一允许的仓库地址字段：HTTP 契约用 `url`，domain 内部仍叫 repositoryUrl。 */
export const PLUGIN_GIT_ALLOWED_INPUT_FIELDS = ['url'] as const
export const PLUGIN_NPM_ALLOWED_INPUT_FIELDS = ['packageName'] as const

/** Git v1 只支持 SSH、包位于仓库根目录；不允许子目录或 ref/tag/commit 选择。 */
export const PLUGIN_GIT_FORBIDDEN_PAYLOAD_FIELDS = [
  'path',
  'ref',
  'tag',
  'commit',
  'username',
  'password',
  'token',
  'credential',
  'credentials',
] as const

/** npm 版本始终由服务端从 latest 解析，提交那一刻即冻结，请求里不允许出现 version。 */
export const PLUGIN_NPM_FORBIDDEN_PAYLOAD_FIELDS = [
  'version',
  'ref',
  'tag',
  'username',
  'password',
  'token',
  'credential',
  'credentials',
] as const

export type PluginSubmissionSource = 'git' | 'npm'

export const PLUGIN_GIT_FIELD_ERROR_CODE = 'PLUGIN_GIT_FIELD_NOT_SUPPORTED'
export const PLUGIN_NPM_VERSION_ERROR_CODE = 'PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED'

/** 返回用户载荷中实际出现的不支持字段名。 */
export function findUnsupportedSubmissionFields(
  source: PluginSubmissionSource,
  payload: Readonly<Record<string, unknown>>,
): string[] {
  const forbidden: readonly string[] = source === 'git'
    ? PLUGIN_GIT_FORBIDDEN_PAYLOAD_FIELDS
    : PLUGIN_NPM_FORBIDDEN_PAYLOAD_FIELDS
  return forbidden.filter((field) => Object.prototype.hasOwnProperty.call(payload, field))
}

/** 服务端 npm 版本冻结入口：任何用户提供的 version 都不得进入载荷。 */
export interface FrozenNpmVersion {
  packageName: string
  resolvedVersion: string
  resolvedAt: string
}

/** 用服务端解析出的 latest 元数据构造不可变版本快照。 */
export function freezeNpmVersion(
  packageName: string,
  resolvedVersion: string,
  resolvedAt: string,
  userPayload: Readonly<Record<string, unknown>>,
): FrozenNpmVersion {
  const unsupported = findUnsupportedSubmissionFields('npm', userPayload)
  if (unsupported.length > 0) {
    throw new TypeError(`unsupported npm fields: ${unsupported.join(',')}`)
  }
  return Object.freeze({ packageName, resolvedVersion, resolvedAt })
}

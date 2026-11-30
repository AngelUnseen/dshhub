/**
 * Frozen submission-form and request-payload field contract (tasks.md T01,
 * regression guards 8 and 9; activation: T04 / T14 / T03).
 *
 * The UI must render exactly one input per source, and the server must reject
 * every unsupported field even when the request bypasses the UI. Later tasks
 * import these constants instead of maintaining a second list.
 */

export const PLUGIN_GIT_ALLOWED_INPUT_FIELDS = ['repositoryUrl'] as const
export const PLUGIN_NPM_ALLOWED_INPUT_FIELDS = ['packageName'] as const

/** Git v1 has SSH-only root-of-repo packages; no sub-directory or ref selection. */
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

/** npm version is always resolved server-side from latest and frozen at submit time. */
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

/** Returns the unsupported field names present in a user-supplied payload. */
export function findUnsupportedSubmissionFields(
  source: PluginSubmissionSource,
  payload: Readonly<Record<string, unknown>>,
): string[] {
  const forbidden: readonly string[] = source === 'git'
    ? PLUGIN_GIT_FORBIDDEN_PAYLOAD_FIELDS
    : PLUGIN_NPM_FORBIDDEN_PAYLOAD_FIELDS
  return forbidden.filter((field) => Object.prototype.hasOwnProperty.call(payload, field))
}

/** Server-side npm freeze point: no user-supplied version may enter the payload. */
export interface FrozenNpmVersion {
  packageName: string
  resolvedVersion: string
  resolvedAt: string
}

/** Builds the immutable npm version snapshot from server-resolved latest metadata. */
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

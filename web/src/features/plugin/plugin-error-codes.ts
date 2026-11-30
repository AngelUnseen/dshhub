/**
 * The single errorCode -> i18nKey / guidance mapping for plugin-market errors
 * (tasks.md T01 item 4, design §7.4.1 and §16 S22).
 *
 * Rules:
 * - 51 synchronous codes + 3 asynchronous scan terminal codes; names are frozen
 *   after release and may only be added to, never renamed.
 * - Branches must use `errorCode` and `details.guidance` only. Never inspect the
 *   human-readable `message`; it is for display and logs and may change language.
 * - An unknown code degrades to a generic message plus one console.error entry;
 *   it never throws and never blanks the screen.
 */

export const PLUGIN_ERROR_CODES = [
  // A. Package and metadata (8)
  'PLUGIN_VALIDATION_PACKAGE_JSON_MISSING',
  'PLUGIN_VALIDATION_PACKAGE_JSON_INVALID',
  'PLUGIN_VALIDATION_BUNDLE_DECL_MISSING',
  'PLUGIN_VALIDATION_ICON_INVALID',
  'PLUGIN_VALIDATION_NAME_MISMATCH',
  'PLUGIN_VALIDATION_VERSION_MISMATCH',
  'PLUGIN_VALIDATION_REPORT_DETAILS_REQUIRED',
  'PLUGIN_VALIDATION_VISIBILITY_INVALID',
  // B. Conflicts (12)
  'PLUGIN_CONFLICT_VERSION_EXISTS',
  'PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN',
  'PLUGIN_CONFLICT_PACKAGE_NAME_RESERVED',
  'PLUGIN_CONFLICT_PACKAGE_NAME_BLOCKED',
  'PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT',
  'PLUGIN_CONFLICT_VERSION_NOT_YANKABLE',
  'PLUGIN_CONFLICT_VERSION_NOT_REVIEWABLE',
  'PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE',
  'PLUGIN_CONFLICT_PUBLISH_ARTIFACT_MISSING',
  'PLUGIN_CONFLICT_NOT_REMOVED',
  'PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH',
  'PLUGIN_CONFLICT_VISIBILITY_WIDEN_PENDING',
  // C. Git (8)
  'PLUGIN_GIT_FIELD_NOT_SUPPORTED',
  'PLUGIN_GIT_HOST_NOT_ALLOWED',
  'PLUGIN_GIT_UNREACHABLE',
  'PLUGIN_GIT_AUTH_FAILED',
  'PLUGIN_GIT_REPO_NOT_FOUND',
  'PLUGIN_GIT_DEFAULT_BRANCH_MISSING',
  'PLUGIN_GIT_COMMIT_UNRESOLVED',
  'PLUGIN_GIT_PACKAGE_NOT_FOUND',
  // D. npm (6)
  'PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED',
  'PLUGIN_NPM_PACKAGE_NOT_FOUND',
  'PLUGIN_NPM_UNAUTHORIZED',
  'PLUGIN_NPM_REGISTRY_UNREACHABLE',
  'PLUGIN_NPM_PRERELEASE_ONLY',
  'PLUGIN_NPM_REGISTRY_PUBLISH_FAILED',
  // E. Archive and staged file (9)
  'PLUGIN_ARCHIVE_TOO_LARGE',
  'PLUGIN_ARCHIVE_UNSAFE',
  'PLUGIN_ARCHIVE_LIMIT_EXCEEDED',
  'PLUGIN_FILE_SUBMISSION_NOT_FOUND',
  'PLUGIN_FILE_PATH_INVALID',
  'PLUGIN_FILE_NOT_FOUND',
  'PLUGIN_FILE_TOO_LARGE',
  'PLUGIN_FILE_PACKAGE_PURGED',
  'PLUGIN_FILE_BROWSE_DISABLED',
  // F. Auth and rate limit (8)
  'PLUGIN_AUTH_UNAUTHENTICATED',
  'PLUGIN_AUTH_NO_PERMISSION',
  'PLUGIN_AUTH_UPLOAD_SOURCE_DISABLED',
  'PLUGIN_AUTH_PUBLISH_DISABLED',
  'PLUGIN_AUTH_REVIEW_NOT_READY',
  'PLUGIN_RATE_SUBMIT_LIMITED',
  'PLUGIN_RATE_REPORT_LIMITED',
  'PLUGIN_RATE_SCAN_LIMITED',
  // Async scan terminal codes (3)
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
  PLUGIN_VALIDATION_ICON_INVALID: 'plugin.error.iconInvalid',
  PLUGIN_VALIDATION_NAME_MISMATCH: 'plugin.error.packageNameMismatch',
  PLUGIN_VALIDATION_VERSION_MISMATCH: 'plugin.error.packageNameMismatch',
  PLUGIN_VALIDATION_REPORT_DETAILS_REQUIRED: 'plugin.error.reportDetailsRequired',
  PLUGIN_VALIDATION_VISIBILITY_INVALID: 'plugin.error.visibilityInvalid',
  PLUGIN_CONFLICT_VERSION_EXISTS: 'plugin.error.versionExists',
  PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN: 'plugin.error.packageNameTaken',
  PLUGIN_CONFLICT_PACKAGE_NAME_RESERVED: 'plugin.error.packageNameReserved',
  PLUGIN_CONFLICT_PACKAGE_NAME_BLOCKED: 'plugin.error.packageNameBlocked',
  PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT: 'plugin.error.submissionInFlight',
  PLUGIN_CONFLICT_VERSION_NOT_YANKABLE: 'plugin.error.versionNotYankable',
  PLUGIN_CONFLICT_VERSION_NOT_REVIEWABLE: 'plugin.error.versionNotReviewable',
  PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE: 'plugin.error.publishNotRetryable',
  PLUGIN_CONFLICT_PUBLISH_ARTIFACT_MISSING: 'plugin.error.publishArtifactMissing',
  PLUGIN_CONFLICT_NOT_REMOVED: 'plugin.error.notRemoved',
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
  PLUGIN_AUTH_PUBLISH_DISABLED: 'plugin.error.uploadSourceDisabled',
  PLUGIN_AUTH_REVIEW_NOT_READY: 'plugin.error.uploadSourceDisabled',
  PLUGIN_RATE_SUBMIT_LIMITED: 'plugin.error.submitRateLimited',
  PLUGIN_RATE_REPORT_LIMITED: 'plugin.error.reportRateLimited',
  PLUGIN_RATE_SCAN_LIMITED: 'plugin.error.scanRateLimited',
  PLUGIN_SCAN_RED_LINE: 'plugin.error.scanRedLine',
  PLUGIN_SCAN_FAILED: 'plugin.error.scanFailed',
  PLUGIN_SCAN_INVALID_REPORT: 'plugin.error.scanInvalidReport',
}

const CODE_TO_GUIDANCE: Readonly<Record<PluginErrorCode, PluginErrorGuidance>> = {
  PLUGIN_VALIDATION_PACKAGE_JSON_MISSING: 'FIX_PACKAGE_JSON',
  PLUGIN_VALIDATION_PACKAGE_JSON_INVALID: 'FIX_PACKAGE_JSON',
  PLUGIN_VALIDATION_BUNDLE_DECL_MISSING: 'FIX_PACKAGE_JSON',
  PLUGIN_VALIDATION_ICON_INVALID: 'FIX_PACKAGE_JSON',
  PLUGIN_VALIDATION_NAME_MISMATCH: 'NONE',
  PLUGIN_VALIDATION_VERSION_MISMATCH: 'NONE',
  PLUGIN_VALIDATION_REPORT_DETAILS_REQUIRED: 'NONE',
  PLUGIN_VALIDATION_VISIBILITY_INVALID: 'NONE',
  PLUGIN_CONFLICT_VERSION_EXISTS: 'BUMP_VERSION',
  PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN: 'CONTACT_OWNER',
  PLUGIN_CONFLICT_PACKAGE_NAME_RESERVED: 'CONTACT_ADMIN',
  PLUGIN_CONFLICT_PACKAGE_NAME_BLOCKED: 'CONTACT_ADMIN',
  PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT: 'NONE',
  PLUGIN_CONFLICT_VERSION_NOT_YANKABLE: 'NONE',
  PLUGIN_CONFLICT_VERSION_NOT_REVIEWABLE: 'NONE',
  PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE: 'NONE',
  PLUGIN_CONFLICT_PUBLISH_ARTIFACT_MISSING: 'CONTACT_ADMIN',
  PLUGIN_CONFLICT_NOT_REMOVED: 'NONE',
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
  PLUGIN_AUTH_PUBLISH_DISABLED: 'CONTACT_ADMIN',
  PLUGIN_AUTH_REVIEW_NOT_READY: 'NONE',
  PLUGIN_RATE_SUBMIT_LIMITED: 'RETRY_LATER',
  PLUGIN_RATE_REPORT_LIMITED: 'RETRY_LATER',
  PLUGIN_RATE_SCAN_LIMITED: 'RETRY_LATER',
  PLUGIN_SCAN_RED_LINE: 'NONE',
  PLUGIN_SCAN_FAILED: 'RETRY_LATER',
  PLUGIN_SCAN_INVALID_REPORT: 'NONE',
}

const KNOWN_CODES: ReadonlySet<string> = new Set<string>(PLUGIN_ERROR_CODES)

/** Resolves a wire errorCode to display key and action guidance. */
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

/** Returns true when a wire value is a frozen, known errorCode. */
export function isKnownPluginErrorCode(errorCode: unknown): errorCode is PluginErrorCode {
  return typeof errorCode === 'string' && KNOWN_CODES.has(errorCode)
}

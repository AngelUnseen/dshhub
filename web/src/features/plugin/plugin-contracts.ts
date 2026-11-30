/**
 * Frozen cross-task contract for the plugin market (tasks.md T01, §16 item 5).
 *
 * Every constant here is shared by later tasks (T02/T03/T04/T06/T14). Changing a
 * value changes persisted object keys or client-visible identifiers, so the
 * accompanying unit test treats these values as a snapshot.
 */

/** `pluginKey = lower(hex(sha1(utf8(package_name))))[0:16]` (design §8.2). */
export const PLUGIN_KEY_HEX_LENGTH = 16

/** Index protocol version. Never configurable (design §8.1). */
export const PLUGIN_INDEX_FORMAT = 1

/** Immutable index body key template: `dsh/index/v{gen:010d}.json` (design §8.3). */
export const PLUGIN_INDEX_OBJECT_KEY_PREFIX = 'dsh/index/'
export const PLUGIN_INDEX_OBJECT_KEY_SUFFIX = '.json'
export const PLUGIN_INDEX_GENERATION_DIGITS = 10

/** Overwritten pointer key (design §8.3). */
export const PLUGIN_INDEX_POINTER_KEY = 'dsh/index/current.json'

/** Icon object key: `dsh/icons/{pluginKey}.{svg|png|jpg|webp}` (design §8.3). */
export const PLUGIN_ICON_KEY_PREFIX = 'dsh/icons/'
export const PLUGIN_ICON_EXTENSIONS = ['svg', 'png', 'jpg', 'webp'] as const
export type PluginIconExtension = (typeof PLUGIN_ICON_EXTENSIONS)[number]

/** Staged package key: `plugin/staging/{submissionId}/package.tgz` (design §8.3). */
export const PLUGIN_STAGING_KEY_PREFIX = 'plugin/staging/'
export const PLUGIN_STAGING_KEY_SUFFIX = '/package.tgz'

/** Pointer object field names in protocol order (design §8.3). */
export const PLUGIN_INDEX_POINTER_FIELDS = [
  'format',
  'gen',
  'key',
  'sha256',
  'size',
  'builtAt',
  'previous',
] as const

/** i18n namespace shared by all plugin-market UI text (design §10.5). */
export const PLUGIN_I18N_NAMESPACE = 'plugin'

/** Governance/submitter-only disclosure keys; never rendered on public surfaces (PRD v2.20). */
export const PLUGIN_GOVERNANCE_ONLY_I18N_PREFIX = 'plugin.scan.'

const PLUGIN_KEY_PATTERN = /^[0-9a-f]{16}$/
const SUBMISSION_ID_PATTERN = /^[A-Za-z0-9_-]+$/

export interface PluginIndexPointer {
  format: number
  gen: number
  key: string
  sha256: string
  size: number
  builtAt: string
  previous: string | null
}

export interface BuildIndexPointerInput {
  gen: number
  sha256: string
  size: number
  builtAt: string
  previous?: string | null
}

/**
 * Hashes a package name into the stable 16-hex-character plugin key.
 * Web Crypto is async by design; callers must not compute this during render.
 */
export async function computePluginKey(packageName: string): Promise<string> {
  if (typeof packageName !== 'string' || packageName.length === 0) {
    throw new TypeError('packageName must be a non-empty string')
  }
  const digest: ArrayBuffer = await globalThis.crypto.subtle.digest(
    'SHA-1',
    new TextEncoder().encode(packageName),
  )
  return Array.from(new Uint8Array(digest))
    .map((byte) => byte.toString(16).padStart(2, '0'))
    .join('')
    .slice(0, PLUGIN_KEY_HEX_LENGTH)
}

/** Builds the immutable generation object key. Generation is zero-padded to 10 digits. */
export function buildIndexObjectKey(gen: number): string {
  if (!Number.isSafeInteger(gen) || gen < 0) {
    throw new RangeError('gen must be a non-negative safe integer')
  }
  return `${PLUGIN_INDEX_OBJECT_KEY_PREFIX}v${String(gen).padStart(PLUGIN_INDEX_GENERATION_DIGITS, '0')}${PLUGIN_INDEX_OBJECT_KEY_SUFFIX}`
}

/** Builds the icon object key for a known plugin key and allowed extension. */
export function buildIconObjectKey(pluginKey: string, extension: PluginIconExtension): string {
  if (!PLUGIN_KEY_PATTERN.test(pluginKey)) {
    throw new TypeError('pluginKey must be 16 lowercase hex characters')
  }
  if (!PLUGIN_ICON_EXTENSIONS.includes(extension)) {
    throw new TypeError(`unsupported icon extension: ${extension}`)
  }
  return `${PLUGIN_ICON_KEY_PREFIX}${pluginKey}.${extension}`
}

/** Builds the staging object key for one submission. */
export function buildStagingObjectKey(submissionId: string | number): string {
  const value = String(submissionId)
  if (!SUBMISSION_ID_PATTERN.test(value)) {
    throw new TypeError('submissionId contains unsupported characters')
  }
  return `${PLUGIN_STAGING_KEY_PREFIX}${value}${PLUGIN_STAGING_KEY_SUFFIX}`
}

/** Builds a pointer object with exactly the frozen field set and no extra keys. */
export function buildIndexPointer(input: BuildIndexPointerInput): PluginIndexPointer {
  if (!Number.isSafeInteger(input.gen) || input.gen < 0) {
    throw new RangeError('gen must be a non-negative safe integer')
  }
  const pointer: PluginIndexPointer = {
    format: PLUGIN_INDEX_FORMAT,
    gen: input.gen,
    key: buildIndexObjectKey(input.gen),
    sha256: input.sha256,
    size: input.size,
    builtAt: input.builtAt,
    previous: input.previous ?? null,
  }
  return Object.freeze(pointer)
}

/**
 * 插件市场跨任务冻结契约（tasks.md T01，§16 第 5 条）。
 *
 * 这里每个常量都被后续任务（T02/T03/T04/T06/T14）共用。改值就等于改持久化对象键或
 * 客户端可见标识，因此配套单测把这些值当作快照来锁定。
 */

/** `pluginKey = lower(hex(sha1(utf8(package_name))))[0:16]`（design §8.2）。 */
export const PLUGIN_KEY_HEX_LENGTH = 16

/** 索引协议版本，不可配置（design §8.1）。 */
export const PLUGIN_INDEX_FORMAT = 1

/** 不可变索引正文键模板：`plugin-index/v{gen:010d}.json`。 */
export const PLUGIN_INDEX_OBJECT_KEY_PREFIX = 'plugin-index/'
export const PLUGIN_INDEX_OBJECT_KEY_SUFFIX = '.json'
export const PLUGIN_INDEX_GENERATION_DIGITS = 10

/** 会被覆盖写入的指针键 `plugin-index/current.json`。 */
export const PLUGIN_INDEX_POINTER_KEY = 'plugin-index/current.json'

/** 公开头像对象键与 HTTP 路径：`plugin-avatars/{pluginId}/{uuid}.{svg|png|jpg|webp}`。 */
export const PLUGIN_AVATAR_KEY_PREFIX = 'plugin-avatars/'
export const PLUGIN_AVATAR_PATH_PREFIX = '/plugin-avatars/'
export const PLUGIN_ICON_EXTENSIONS = ['svg', 'png', 'jpg', 'webp'] as const
export type PluginIconExtension = (typeof PLUGIN_ICON_EXTENSIONS)[number]

/** 存量公开图标对象键前缀：只兼容读取，不再新写。 */
export const LEGACY_PLUGIN_ICON_KEY_PREFIX = 'dsh/icons/'

/** 暂存包键：`plugin/staging/{versionId}/package.tgz`。 */
export const PLUGIN_STAGING_KEY_PREFIX = 'plugin/staging/'
export const PLUGIN_STAGING_KEY_SUFFIX = '/package.tgz'

/** 指针对象字段名及协议顺序（design §8.3），顺序冻结。 */
export const PLUGIN_INDEX_POINTER_FIELDS = [
  'format',
  'gen',
  'key',
  'sha256',
  'size',
  'builtAt',
  'previous',
] as const

/** 插件市场所有用户可见文案共用的 i18n 命名空间（design §10.5）。 */
export const PLUGIN_I18N_NAMESPACE = 'plugin'

/** 仅限治理侧/提交者视图的能力披露键；公共表面一律不渲染（PRD v2.20）。 */
export const PLUGIN_GOVERNANCE_ONLY_I18N_PREFIX = 'plugin.scan.'

const PLUGIN_ID_PATTERN = /^[1-9][0-9]*$/
const AVATAR_UUID_PATTERN = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i
const STAGING_ID_PATTERN = /^[A-Za-z0-9_-]+$/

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
 * 把包名哈希为稳定的 16 位十六进制 pluginKey。
 * Web Crypto 本身就是异步的，调用方不得在渲染过程中同步计算它。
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

/** 生成不可变的世代对象键，世代号左侧补零到 10 位。 */
export function buildIndexObjectKey(gen: number): string {
  if (!Number.isSafeInteger(gen) || gen < 0) {
    throw new RangeError('gen must be a non-negative safe integer')
  }
  return `${PLUGIN_INDEX_OBJECT_KEY_PREFIX}v${String(gen).padStart(PLUGIN_INDEX_GENERATION_DIGITS, '0')}${PLUGIN_INDEX_OBJECT_KEY_SUFFIX}`
}

/** 用 pluginId、UUID 与允许的扩展名生成公开头像对象键（与 HTTP 路径同构）。 */
export function buildAvatarObjectKey(
  pluginId: number | string,
  uuid: string,
  extension: PluginIconExtension,
): string {
  const id = String(pluginId)
  if (!PLUGIN_ID_PATTERN.test(id)) {
    throw new TypeError('pluginId must be a positive integer')
  }
  if (!AVATAR_UUID_PATTERN.test(uuid)) {
    throw new TypeError('avatar uuid must be a canonical UUID string')
  }
  if (!PLUGIN_ICON_EXTENSIONS.includes(extension)) {
    throw new TypeError(`unsupported icon extension: ${extension}`)
  }
  return `${PLUGIN_AVATAR_KEY_PREFIX}${id}/${uuid}.${extension}`
}

/** 为一个插件版本生成暂存包对象键。 */
export function buildStagingObjectKey(versionId: string | number): string {
  const value = String(versionId)
  if (!STAGING_ID_PATTERN.test(value)) {
    throw new TypeError('versionId contains unsupported characters')
  }
  return `${PLUGIN_STAGING_KEY_PREFIX}${value}${PLUGIN_STAGING_KEY_SUFFIX}`
}

/** 构造指针对象，字段集合恰好等于冻结清单，不允许多余键。 */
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

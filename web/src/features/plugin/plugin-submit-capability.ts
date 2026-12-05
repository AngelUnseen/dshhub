/**
 * 提交能力开关的前端唯一映射（tasks.md T04，design §7.2 判定表 + §10.1 硬约束）。
 *
 * 服务端 `GET /api/web/plugins/submit-capabilities` 下发 `reasonCode`，这里只做
 * `reasonCode → i18n key` 的翻译，**不做任何判断**：入口是否置灰完全由 `available` 决定，
 * 组件里不得出现 `if (space.kind === 'TEAM' && phase === 'P0')` 这类分期常量，
 * 否则 P1 打开团队空间时前端还要改一遍。
 *
 * 未知 `reasonCode` 降级为通用文案：新码上线时旧前端不能崩、不能抛错、不能白屏。
 */

/** 服务端可能下发的 reasonCode（与 `PluginSubmitCapabilityRules` 的常量一一对应）。 */
export const PLUGIN_SUBMIT_DISABLED_REASON_CODES = [
  'publishDisabled',
  'reviewNotReady',
  'spaceNotEnabled',
] as const

export type PluginSubmitDisabledReasonCode = (typeof PLUGIN_SUBMIT_DISABLED_REASON_CODES)[number]

/** 能力文案的统一前缀：`plugin.submit.capability.disabled.{reasonCode}`。 */
export const PLUGIN_SUBMIT_DISABLED_I18N_PREFIX = 'plugin.submit.capability.disabled.'

/** 未知 reasonCode 的降级键（四语言齐平，由 i18n 快照测试守住）。 */
export const PLUGIN_SUBMIT_DISABLED_FALLBACK_I18N_KEY = `${PLUGIN_SUBMIT_DISABLED_I18N_PREFIX}unknown`

/** 单个空间的可用性（design §7.2 契约）。 */
export interface PluginSubmitNamespaceCapability {
  namespace: string
  kind: 'PERSONAL' | 'TEAM'
  available: boolean
  reasonCode?: string | null
}

/** `GET /api/web/plugins/submit-capabilities` 的业务载荷（外层仍是统一 ApiResponse 信封）。 */
export interface PluginSubmitCapabilities {
  available: boolean
  reasonCode?: string | null
  namespaces: PluginSubmitNamespaceCapability[]
}

function isKnownReasonCode(value: unknown): value is PluginSubmitDisabledReasonCode {
  return typeof value === 'string'
    && (PLUGIN_SUBMIT_DISABLED_REASON_CODES as readonly string[]).includes(value)
}

/**
 * `reasonCode → i18n key`。未知/空值一律降到通用文案，不抛错。
 *
 * 注意：这里只产出 key，调用方用 `t(key)` 渲染；**不要**在这里比较或解析任何文案。
 */
export function pluginSubmitDisabledHintKey(reasonCode: unknown): string {
  if (isKnownReasonCode(reasonCode)) {
    return `${PLUGIN_SUBMIT_DISABLED_I18N_PREFIX}${reasonCode}`
  }
  return PLUGIN_SUBMIT_DISABLED_FALLBACK_I18N_KEY
}

/** 空间级别的文案键：优先用该空间自己的 reasonCode，缺失时回落到顶层。 */
export function pluginSubmitDisabledHintKeyForSpace(
  space: Pick<PluginSubmitNamespaceCapability, 'reasonCode'>,
  fallbackReasonCode?: string | null,
): string {
  return pluginSubmitDisabledHintKey(space.reasonCode ?? fallbackReasonCode)
}

/**
 * 技能发布失败原因识别（**遗留技能流程**，插件侧不要复制这里的写法）。
 *
 * ⚠️ 反面案例已被移除，勿恢复：本文件曾维护一张「版本已存在」的四语言字面量标记表
 * （`Version already exists` / `版本已存在` / `Версия уже существует` …）来反推错误类型。
 * 那是按**面向人的文案**分支：文案一改就失效，换一种未列出的语言就直接漏判，
 * design §16 S22 已把那张表列为反面案例，本变更（T04）已按门禁要求清掉。
 *
 * 现在的判定口径：只认服务端下发的**稳定消息码**（`ApiError.serverMessageKey`，
 * 由响应信封的 `errorCode` 回填）。文案怎么翻译、翻译成几种语言，判定结果都不变。
 *
 * 说明：本文件其余 `*_MARKERS` 常量属于既有技能发布链路（预检/前置校验提示），
 * 行为已冻结在回归保护表里，不在本变更范围内；它们同样不得被复制到 `features/plugin/**`。
 */

const PRECHECK_CONFIRM_MARKERS = [
  'Pre-publish warnings require confirmation before publishing',
  '预发布发现以下风险提醒，确认后仍可继续发布',
]

const PRECHECK_FAILURE_MARKERS = [
  'error.skill.publish.precheck.failed',
  'Pre-publish validation failed',
  '预发布校验失败',
  'looks like a secret or token',
]

const FRONTMATTER_FAILURE_MARKERS = [
  'Invalid SKILL.md frontmatter',
  '技能包校验失败：Invalid SKILL.md frontmatter',
]

/** 「版本已存在」的稳定消息码（服务端 `ApiResponse.errorCode` 的原值，永不随语言变化）。 */
export const SKILL_VERSION_EXISTS_MESSAGE_CODE = 'error.skill.version.exists'

function includesAnyMarker(message: string | undefined, markers: string[]): boolean {
  if (!message) {
    return false
  }

  return markers.some((marker) => message.includes(marker))
}

/**
 * 是否「版本已存在」。
 *
 * @param messageCode 稳定消息码，来自 `ApiError.serverMessageKey`（不是本地化文案）
 */
export function isVersionExistsMessage(messageCode?: string): boolean {
  return messageCode === SKILL_VERSION_EXISTS_MESSAGE_CODE
}

export function isPrecheckFailureMessage(message?: string): boolean {
  return includesAnyMarker(message, PRECHECK_FAILURE_MARKERS)
}

export function isPrecheckConfirmationMessage(message?: string): boolean {
  return includesAnyMarker(message, PRECHECK_CONFIRM_MARKERS)
}

export function isFrontmatterFailureMessage(message?: string): boolean {
  return includesAnyMarker(message, FRONTMATTER_FAILURE_MARKERS)
}

export function extractPrecheckWarnings(message?: string): string[] {
  if (!message) {
    return []
  }

  const normalized = message.replace(/\r/g, '').trim()
  if (!normalized) {
    return []
  }

  return normalized
    .split('\n')
    .map((line, index) => {
      const trimmed = line.trim()
      if (!trimmed) {
        return null
      }

      if (index === 0 && isPrecheckConfirmationMessage(trimmed)) {
        const firstWarning = trimmed.replace(/^.*?[：:]\s*/, '').trim()
        return firstWarning && !isPrecheckConfirmationMessage(firstWarning) ? firstWarning : null
      }

      return trimmed.replace(/^[-*•]\s*/, '')
    })
    .filter((line): line is string => Boolean(line))
}

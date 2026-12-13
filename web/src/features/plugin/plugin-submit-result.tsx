/**
 * 插件提交的结果面板：一次提交只呈现一个结论。
 *
 * 与技能页 `PublishResultPanel` **逐项同构**——同一套状态机（提交中 / 受理 / 版本冲突 / 未知 / 失败）、
 * 同一套键布局（`plugin.submit.result.*` ↔ `publish.result.*`）、同一处渲染顺序，
 * 名词按业务替换（技能↔插件、发布↔上架）。两页文案再分叉时，先改这里再改对侧。
 *
 * 三处刻意保留的插件差异：
 * 1. **坐标**：受理响应只回 `versionId / status / pollAfterMs / guidance`，没有 slug，
 *    所以坐标取提交前冻结的 {@link PluginSubmissionSnapshot}，用 `pluginSlugFromPackageName`
 *    （后端 `PluginSlugRules` 的前端镜像）归一成 slug 后再排版 `@ns/slug · version`。
 * 2. **状态表**：插件版本状态比技能多「服务端构建」两态（`BUILDING` / `BUILD_FAILED`）
 *    与「代发」两态（`PUBLISHING` / `PUBLISH_FAILED`），每态各有自己的文案。
 * 3. **版本冲突的下一步**：标题/按钮/状态机与技能一致；来源是 git 或 npm 时，
 *    描述在技能那句之后追加来源动作句（PRD §6.4 要求作者知道去仓库升版本还是去上游发），
 *    技能侧没有「来源分流」这层，故不对齐。
 */

import { useEffect, useRef } from 'react'
import { useTranslation } from 'react-i18next'
import { AlertCircle, CheckCircle2, Loader2 } from 'lucide-react'
import { ApiError } from '@/shared/lib/api-error'
import { packageBareName } from '@/features/publish/package-name'
import { Button } from '@/shared/ui/button'
import { cn } from '@/shared/lib/utils'
import { pluginBumpVersionHintKey } from './plugin-error-codes'
import { pluginSlugFromPackageName } from './plugin-slug'
import {
  describeSubmissionError,
  type PluginSubmissionAccepted,
  type PluginSubmissionErrorDescriptor,
} from './plugin-submission-service'

/** 受理时冻结的包坐标；响应里没有 slug 与 name，只能由提交前的 preview 值快照。 */
export interface PluginSubmissionSnapshot {
  namespace: string
  packageName: string
  version: string
}

export type PluginSubmitState =
  | { kind: 'submitting'; label: string; version?: string }
  | { kind: 'accepted'; result: PluginSubmissionAccepted; submitted: PluginSubmissionSnapshot; hadPublishedVersion?: boolean }
  | { kind: 'version-conflict'; version?: string; sourceType?: string | null }
  | { kind: 'unknown' }
  | { kind: 'error'; reason: 'forbidden' | 'invalid' | 'failed'; descriptor: PluginSubmissionErrorDescriptor }

export interface PluginSubmitResultProps {
  state: PluginSubmitState
  onReturnToForm: () => void
  onReplacePackage: () => void
  onViewMyPlugins: () => void
  onViewSubmission: (submitted: PluginSubmissionSnapshot) => void
}

/** 与后端插件版本状态对齐；表内每态都有独立标题与描述，其余落到 unrecognized。 */
const RESULT_STAGES = [
  'DRAFT',
  'BUILDING',
  'BUILD_FAILED',
  'SCANNING',
  'UPLOADED',
  'PENDING_REVIEW',
  'PUBLISHING',
  'PUBLISHED',
  'SCAN_FAILED',
  'PUBLISH_FAILED',
  'REJECTED',
  'YANKED',
] as const

export type PluginResultPhase = typeof RESULT_STAGES[number] | 'unrecognized'

/**
 * 已是结论、无法再推进的阶段：红态 + `role="alert"`。
 *
 * `BUILD_FAILED` 属于这一类：产物没生成，这次提交不会有任何东西上架，
 * 说成「已受理」会让作者以为再等等就好。它的下一步是本次版本里的「重试构建」。
 */
const FAILED_STAGES = new Set<string>(['BUILD_FAILED', 'SCAN_FAILED', 'PUBLISH_FAILED', 'REJECTED', 'YANKED'])

export function pluginResultPhase(status: string | undefined): PluginResultPhase {
  return RESULT_STAGES.find(value => value === status) ?? 'unrecognized'
}

/**
 * 把提交失败翻译成面板状态，判定口径与技能侧 `classifyPublishFailure` 一致：
 * 先认稳定 `errorCode`（版本冲突走专用态、提示码未确认不是失败），再按 HTTP 状态兜底。
 *
 * 返回 `null` 表示「不是失败」——调用方应继续走提示确认流程。
 */
export function classifyPluginSubmitFailure(
  error: unknown,
  context: { version?: string } = {},
): PluginSubmitState | null {
  const descriptor = describeSubmissionError(error)
  if (descriptor.errorCode === 'PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED') return null
  if (descriptor.guidance === 'BUMP_VERSION') {
    const sourceType = typeof descriptor.details.sourceType === 'string' ? descriptor.details.sourceType : null
    return { kind: 'version-conflict', version: context.version, sourceType }
  }
  if (!(error instanceof ApiError)) return { kind: 'unknown' }
  const status = error.status
  if (status === 0 || status === 408 || status >= 500 || (status >= 200 && status < 300)) return { kind: 'unknown' }
  if (status === 401 || status === 403) return { kind: 'error', reason: 'forbidden', descriptor }
  if (status === 400 || status === 413) return { kind: 'error', reason: 'invalid', descriptor }
  return { kind: 'error', reason: 'failed', descriptor }
}

export function PluginSubmitResult({
  state,
  onReturnToForm,
  onReplacePackage,
  onViewMyPlugins,
  onViewSubmission,
}: PluginSubmitResultProps) {
  const { t } = useTranslation()
  const heading = useRef<HTMLHeadingElement>(null)
  useEffect(() => { heading.current?.focus() }, [state.kind])

  const submitting = state.kind === 'submitting'
  const phase = state.kind === 'accepted' ? pluginResultPhase(state.result.status) : undefined
  const failedPhase = phase !== undefined && FAILED_STAGES.has(phase)
  const error = state.kind === 'error' || state.kind === 'version-conflict' || failedPhase
  // 键布局与技能侧一致：`accepted.<status>` / `version-conflict` / `unknown` / `error.<reason>`。
  const key = phase
    ? `accepted.${phase}`
    : state.kind === 'error' ? `error.${state.reason}` : state.kind === 'accepted' ? 'accepted.unrecognized' : state.kind

  const coordinate = state.kind === 'accepted'
    ? `@${state.submitted.namespace}/${pluginSlugFromPackageName(state.submitted.packageName) || packageBareName(state.submitted.packageName)} · ${state.submitted.version}`
    : ''

  const parameters = state.kind === 'accepted'
    ? { skill: coordinate, version: state.submitted.version }
    : state.kind === 'submitting'
      ? { skill: state.label, version: state.version ?? '' }
      : state.kind === 'version-conflict' ? { version: state.version ?? '' } : {}

  // git / npm 作者手上没有「换个包就行」这个动作：仓库要升版本、上游要先发。
  // zip 来源由技能同款那句覆盖，不追加，避免两句重复。
  const conflictAction = state.kind === 'version-conflict' && (state.sourceType === 'git' || state.sourceType === 'npm')
    ? t(pluginBumpVersionHintKey(state.sourceType))
    : null
  const description = state.kind === 'error'
    // 服务端原文只在两种情形上屏（没有稳定码，或该码的原因逐包不同）；其余一律用码表文案
    // ——两句话并排必然互相打架，而码表才是跟着语言切换的那一份。
    ? state.descriptor.upstreamMessage || t(state.descriptor.i18nKey)
    : state.kind === 'version-conflict' && conflictAction
      ? `${t('plugin.submit.result.version-conflict.description', parameters)} ${conflictAction}`
      : t(`plugin.submit.result.${key}.description`, parameters)

  return (
    <section
      aria-busy={submitting}
      aria-labelledby="plugin-result-heading"
      role={error ? 'alert' : 'status'}
      className={cn(
        'rounded-xl border p-5 sm:p-7',
        error
          ? 'border-destructive/25 bg-destructive/5'
          : phase === 'PUBLISHED'
            ? 'border-emerald-600/20 bg-emerald-600/5'
            : 'border-border bg-muted/30',
      )}
    >
      <div className="flex items-start gap-3">
        {submitting
          ? <Loader2 aria-hidden="true" className="mt-0.5 h-5 w-5 shrink-0 animate-spin motion-reduce:animate-none" />
          : error || state.kind === 'unknown'
            ? <AlertCircle aria-hidden="true" className="mt-0.5 h-5 w-5 shrink-0" />
            : <CheckCircle2 aria-hidden="true" className="mt-0.5 h-5 w-5 shrink-0" />}
        <div className="min-w-0 flex-1">
          <h2
            ref={heading}
            tabIndex={-1}
            id="plugin-result-heading"
            className="break-words text-lg font-semibold outline-none focus-visible:ring-2 focus-visible:ring-ring"
          >
            {t(`plugin.submit.result.${key}.title`, parameters)}
          </h2>
          <p className="mt-2 whitespace-pre-wrap break-words text-sm leading-6 text-muted-foreground">{description}</p>
          {state.kind === 'accepted' && (
            <p className="mt-2 text-xs text-muted-foreground">{t('plugin.submit.result.receiptHint')}</p>
          )}
          {state.kind === 'accepted' && (
            <p data-testid="plugin-result-coordinate" className="mt-2 break-all text-xs text-muted-foreground">{coordinate}</p>
          )}
          {state.kind === 'accepted' && state.hadPublishedVersion && phase !== 'PUBLISHED' && (
            <p className="mt-2 text-sm text-muted-foreground">{t('plugin.submit.result.previousPublished')}</p>
          )}
          <div className="mt-5 flex flex-wrap gap-3">
            {submitting ? (
              <Button type="button" disabled>{t('plugin.submit.result.submitting.button')}</Button>
            ) : state.kind === 'accepted' ? (
              <>
                <Button type="button" onClick={() => onViewSubmission(state.submitted)}>
                  {t('plugin.submit.result.viewVersion')}
                </Button>
                <Button type="button" variant="outline" onClick={onViewMyPlugins}>
                  {t('plugin.submit.result.myPlugins')}
                </Button>
              </>
            ) : state.kind === 'version-conflict' ? (
              <Button type="button" onClick={onReplacePackage}>{t('plugin.submit.result.replacePackage')}</Button>
            ) : (
              <>
                {state.kind === 'unknown' && (
                  <Button type="button" onClick={onViewMyPlugins}>{t('plugin.submit.result.checkMyPlugins')}</Button>
                )}
                <Button type="button" variant={state.kind === 'unknown' ? 'outline' : 'default'} onClick={onReturnToForm}>
                  {t('plugin.submit.result.returnToForm')}
                </Button>
              </>
            )}
          </div>
        </div>
      </div>
    </section>
  )
}

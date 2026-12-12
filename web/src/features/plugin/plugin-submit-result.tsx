/**
 * 插件提交的结果面板：一次提交只呈现一个结论。
 *
 * 与技能页 `PublishResultPanel` 同构——表单 `hidden + inert`，面板顶到同一位置，
 * 标题/色调/按钮组按状态相位决定：受理成功给「查看本次提交 + 返回我的插件」，失败给「重试 + 返回继续编辑」。
 *
 * 两处与技能侧对齐的具体原因：
 * 1. **坐标行**：受理响应只回 `versionId / status / pollAfterMs / guidance`，没有 slug 与 name，
 *    所以坐标取提交前冻结的 {@link PluginSubmissionSnapshot}，照技能侧排版 `@ns/name · version`。
 * 2. **相位而非原样枚举**：`SCAN_FAILED / REJECTED / PUBLISH_FAILED / YANKED` 是失败结论，
 *    转成 alert 红态；未知状态走 `unrecognized` 文案，不把英文枚举摊给用户（技能侧同义）。
 *
 * 「查看本次提交」不按状态设限：未上架的版本由作者本人可见
 * （`PluginQueryService#resolveVisiblePlugin` 对 owner 放行），与技能侧「查看本次版本」一致。
 */

import { useEffect, useRef } from 'react'
import { useTranslation } from 'react-i18next'
import { AlertCircle, CheckCircle2, Loader2 } from 'lucide-react'
import { packageBareName } from '@/features/publish/package-name'
import { Button } from '@/shared/ui/button'
import { cn } from '@/shared/lib/utils'
import type { PluginSubmissionAccepted, PluginSubmissionErrorDescriptor } from './plugin-submission-service'
import { pluginBumpVersionHintKey } from './plugin-error-codes'

/** 受理时冻结的包坐标；响应里没有，只能由提交前的 preview 值快照。 */
export interface PluginSubmissionSnapshot {
  namespace: string
  packageName: string
  version: string
}

export type PluginSubmitState =
  | { kind: 'submitting' }
  | { kind: 'accepted'; result: PluginSubmissionAccepted; submitted: PluginSubmissionSnapshot; hadPublishedVersion?: boolean }
  | { kind: 'error'; descriptor: PluginSubmissionErrorDescriptor }

export interface PluginSubmitResultProps {
  state: PluginSubmitState
  onReturnToForm: () => void
  onRetry: () => void
  onViewMyPlugins: () => void
  onViewSubmission: (submitted: PluginSubmissionSnapshot) => void
}

type PluginResultPhase = 'PUBLISHED' | 'FAILED' | 'IN_PROGRESS' | 'unrecognized'

/** 已是结论、无法再推进的阶段：红态 + `role="alert"`。 */
const FAILED_STAGES = new Set(['SCAN_FAILED', 'REJECTED', 'PUBLISH_FAILED', 'YANKED'])
/** 仍在推进、等待中的阶段：中性色 + 阶段名。 */
const IN_PROGRESS_STAGES = new Set(['DRAFT', 'UPLOADED', 'SCANNING', 'PENDING_REVIEW', 'PUBLISHING'])

export function pluginResultPhase(status: string | undefined): PluginResultPhase {
  if (!status) return 'unrecognized'
  if (status === 'PUBLISHED') return 'PUBLISHED'
  if (FAILED_STAGES.has(status)) return 'FAILED'
  if (IN_PROGRESS_STAGES.has(status)) return 'IN_PROGRESS'
  return 'unrecognized'
}

export function PluginSubmitResult({
  state,
  onReturnToForm,
  onRetry,
  onViewMyPlugins,
  onViewSubmission,
}: PluginSubmitResultProps) {
  const { t } = useTranslation()
  const heading = useRef<HTMLHeadingElement>(null)
  useEffect(() => { heading.current?.focus() }, [state.kind])

  const submitting = state.kind === 'submitting'
  const phase = state.kind === 'accepted' ? pluginResultPhase(state.result.status) : undefined
  const failed = phase === 'FAILED'
  const error = state.kind === 'error' || failed
  const stageLabel = state.kind === 'accepted' && (failed || phase === 'IN_PROGRESS')
    ? t(`plugin.submit.progress.stage.${state.result.status}`)
    : ''
  const retryable = state.kind === 'accepted' && state.result.guidance === 'RETRY'

  const title = error
    ? failed ? stageLabel : t('plugin.submit.result.error.title')
    : state.kind === 'accepted'
      ? phase === 'PUBLISHED'
        ? t('publish.result.accepted.PUBLISHED.title')
        : phase === 'IN_PROGRESS'
          ? t('plugin.submit.result.accepted.title')
          : t('publish.result.accepted.unrecognized.title')
      : t('plugin.submit.result.submitting.title')

  const description = error
    ? failed
      ? t('plugin.submit.result.accepted.failedDescription')
      // 没有稳定码时展示服务端原文，让作者看到真正的原因；
      // 判定仍然只看 errorCode，原文不参与分支。
      : state.kind === 'error'
        ? state.descriptor.known
          ? t(state.descriptor.i18nKey)
          : state.descriptor.upstreamMessage || t(state.descriptor.i18nKey)
        : t('plugin.submit.result.error.title')
    : state.kind === 'accepted'
      ? phase === 'PUBLISHED'
        ? t('publish.result.accepted.PUBLISHED.description')
        : phase === 'IN_PROGRESS'
          ? t('plugin.submit.result.accepted.description', { status: stageLabel })
          : t('publish.result.accepted.unrecognized.description')
      : t('plugin.submit.result.submitting.description')

  // 「该版本已存在」不能只停在一句话上：PRD §6.4 要求同时给出下一步动作，
  // 且动作按来源分流（git 升仓库版本 / npm 去上游发 / zip 改 package.json 的 version）。
  // 只认 `guidance`，不解析文案；来源缺失时回落到 zip 那句动作。
  const nextStep = state.kind === 'error' && state.descriptor.guidance === 'BUMP_VERSION'
    ? t(pluginBumpVersionHintKey(state.descriptor.details.sourceType))
    : null

  const coordinate = state.kind === 'accepted'
    ? `@${state.submitted.namespace}/${packageBareName(state.submitted.packageName)} · ${state.submitted.version}`
    : ''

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
          : error
            ? <AlertCircle aria-hidden="true" className="mt-0.5 h-5 w-5 shrink-0" />
            : <CheckCircle2 aria-hidden="true" className="mt-0.5 h-5 w-5 shrink-0" />}
        <div className="min-w-0 flex-1">
          <h2
            ref={heading}
            tabIndex={-1}
            id="plugin-result-heading"
            className="break-words text-lg font-semibold outline-none focus-visible:ring-2 focus-visible:ring-ring"
          >
            {title}
          </h2>
          <p className="mt-2 whitespace-pre-wrap break-words text-sm leading-6 text-muted-foreground">{description}</p>
          {state.kind === 'accepted' && state.hadPublishedVersion && phase !== 'PUBLISHED' && <p className="mt-2 text-sm text-muted-foreground">{t('publish.result.previousPublished')}</p>}
          {nextStep && (
            <p data-testid="plugin-result-next-step" className="mt-2 break-words text-sm leading-6 text-muted-foreground">
              {nextStep}
            </p>
          )}
          {state.kind === 'accepted' && (
            <p className="mt-2 text-xs text-muted-foreground">{t('plugin.submit.result.accepted.receiptHint')}</p>
          )}
          {coordinate && (
            <p data-testid="plugin-result-coordinate" className="mt-2 break-all text-xs text-muted-foreground">{coordinate}</p>
          )}
          {retryable && (
            <p className="mt-2 text-sm text-muted-foreground">{t('plugin.submit.result.accepted.retryHint')}</p>
          )}
          {state.kind === 'error' && state.descriptor.errorCode && (
            <p className="mt-2 break-all text-xs text-muted-foreground">{state.descriptor.errorCode}</p>
          )}
          <div className="mt-5 flex flex-wrap gap-3">
            {submitting ? (
              <Button type="button" disabled>{t('plugin.submit.result.actions.submitting')}</Button>
            ) : state.kind === 'accepted' ? (
              <>
                <Button type="button" onClick={() => onViewSubmission(state.submitted)}>
                  {t('plugin.submit.result.actions.viewSubmission')}
                </Button>
                <Button type="button" variant="outline" onClick={onViewMyPlugins}>
                  {t('plugin.submit.result.actions.myPlugins')}
                </Button>
              </>
            ) : (
              <>
                <Button type="button" onClick={onRetry}>{t('plugin.submit.result.actions.retry')}</Button>
                <Button type="button" variant="outline" onClick={onReturnToForm}>
                  {t('publish.result.returnToForm')}
                </Button>
              </>
            )}
          </div>
        </div>
      </div>
    </section>
  )
}

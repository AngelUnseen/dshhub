/**
 * 插件提交的结果面板：一次提交只呈现一个结论。
 *
 * 语义与技能页 `PublishResultPanel` 一致——表单 `hidden + inert`，面板顶到同一位置，
 * 受理成功给「去我的插件」，失败给「重试 / 返回修改」。差异只在能力边界：
 * publish 只回 `versionId / status / pollAfterMs / guidance`，没有 slug，
 * 所以**不做「查看版本」**，也不把 `versionId`、`pollAfterMs` 摊给用户看。
 */

import { useEffect, useRef } from 'react'
import { useTranslation } from 'react-i18next'
import { AlertCircle, CheckCircle2, Loader2 } from 'lucide-react'
import { Button } from '@/shared/ui/button'
import { cn } from '@/shared/lib/utils'
import type { PluginSubmissionAccepted, PluginSubmissionErrorDescriptor } from './plugin-submission-service'

export type PluginSubmitState =
  | { kind: 'submitting' }
  | { kind: 'accepted'; result: PluginSubmissionAccepted }
  | { kind: 'error'; descriptor: PluginSubmissionErrorDescriptor }

export interface PluginSubmitResultProps {
  state: PluginSubmitState
  onReturnToForm: () => void
  onRetry: () => void
  onViewMyPlugins: () => void
}

export function PluginSubmitResult({ state, onReturnToForm, onRetry, onViewMyPlugins }: PluginSubmitResultProps) {
  const { t } = useTranslation()
  const heading = useRef<HTMLHeadingElement>(null)
  useEffect(() => { heading.current?.focus() }, [state.kind])

  const submitting = state.kind === 'submitting'
  const error = state.kind === 'error'
  const stageLabel = state.kind === 'accepted'
    ? t(`plugin.submit.progress.stage.${state.result.status}`, { defaultValue: state.result.status })
    : ''
  const retryable = state.kind === 'accepted' && state.result.guidance === 'RETRY'

  return (
    <section
      aria-busy={submitting}
      aria-labelledby="plugin-result-heading"
      role={error ? 'alert' : 'status'}
      className={cn(
        'rounded-xl border p-5 sm:p-7',
        error
          ? 'border-destructive/25 bg-destructive/5'
          : state.kind === 'accepted' && state.result.status === 'PUBLISHED'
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
            {error
              ? t('plugin.submit.result.error.title')
              : state.kind === 'accepted'
                ? t('plugin.submit.result.accepted.title')
                : t('plugin.submit.result.submitting.title')}
          </h2>
          <p className="mt-2 whitespace-pre-wrap break-words text-sm leading-6 text-muted-foreground">
            {error
              ? t(state.descriptor.i18nKey)
              : state.kind === 'accepted'
                ? t('plugin.submit.result.accepted.description', { status: stageLabel })
                : t('plugin.submit.result.submitting.description')}
          </p>
          {state.kind === 'accepted' && (
            <p className="mt-2 text-xs text-muted-foreground">{t('plugin.submit.result.accepted.receiptHint')}</p>
          )}
          {retryable && (
            <p className="mt-2 text-sm text-muted-foreground">{t('plugin.submit.result.accepted.retryHint')}</p>
          )}
          {error && state.descriptor.errorCode && (
            <p className="mt-2 break-all text-xs text-muted-foreground">{state.descriptor.errorCode}</p>
          )}
          <div className="mt-5 flex flex-wrap gap-3">
            {submitting ? (
              <Button type="button" disabled>{t('plugin.submit.result.actions.submitting')}</Button>
            ) : state.kind === 'accepted' ? (
              <>
                <Button type="button" onClick={onViewMyPlugins}>{t('plugin.submit.result.actions.myPlugins')}</Button>
                <Button type="button" variant="outline" onClick={onReturnToForm}>
                  {t('plugin.submit.result.actions.returnToForm')}
                </Button>
              </>
            ) : (
              <>
                <Button type="button" onClick={onRetry}>{t('plugin.submit.result.actions.retry')}</Button>
                <Button type="button" variant="outline" onClick={onReturnToForm}>
                  {t('plugin.submit.result.actions.returnToForm')}
                </Button>
              </>
            )}
          </div>
        </div>
      </div>
    </section>
  )
}

/**
 * 两步提交的第二步：确认提交信息（design §10.2、§4.1、S25）。
 *
 * 本组件是纯展示组件：所有字段由页面传入，自己不保存任何表单副本、不发请求。
 * 只有 `onConfirm` 回调（页面接到「确认发布」时）允许调用 `submitPlugin`；
 * 「返回编辑」与右上关闭只回调 `onOpenChange(false)`，不会产生受理记录。
 */

import type { ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import type {
  PluginSubmissionVisibility,
} from './plugin-submission-service'

/** 确认弹窗展示的字段；`visibility` 与表单使用同一个 DTO 字段值。 */
export interface ConfirmSubmitSummary {
  displayName: string
  namespace: string
  packageName: string
  visibility: PluginSubmissionVisibility
  /** 服务端在受理时才解析版本；未解析时传 null，禁止伪造。 */
  version?: string | null
  /** 提交页没有简介输入；未解析时给出占位说明，不编造内容。 */
  summary?: string | null
}

export interface ConfirmSubmitDialogProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  summary: ConfirmSubmitSummary
  onConfirm: () => void | Promise<void>
}

function visibilityLabelKey(visibility: PluginSubmissionVisibility): string {
  switch (visibility) {
    case 'PUBLIC':
      return 'publish.visibilityOptions.public'
    case 'NAMESPACE_ONLY':
      return 'publish.visibilityOptions.namespaceOnly'
    case 'PRIVATE':
      return 'publish.visibilityOptions.private'
    default:
      return 'publish.visibilityOptions.public'
  }
}

interface SummaryRowProps {
  label: string
  value: ReactNode
  testId?: string
}

function SummaryRow({ label, value, testId }: SummaryRowProps) {
  return (
    <span data-testid={testId} className="grid grid-cols-[7rem_1fr] gap-3 border-b border-border/60 pb-3 text-left last:border-b-0 last:pb-0">
      <span className="text-xs leading-5 text-muted-foreground">{label}</span>
      <span className="min-w-0 break-words text-sm leading-5 text-foreground">{value}</span>
    </span>
  )
}

/** 与技能发布页同款五行确认弹窗；「确认发布」是唯一提交入口。 */
export function ConfirmSubmitDialog({
  open,
  onOpenChange,
  summary,
  onConfirm,
}: ConfirmSubmitDialogProps) {
  const { t } = useTranslation()
  const versionText = summary.version?.trim()
    ? summary.version.trim()
    : t('plugin.submit.confirm.versionPending')
  const packageText = summary.packageName.trim()
    ? `@${summary.namespace}/${summary.packageName.trim()}@${versionText}`
    : t('plugin.submit.confirm.packagePending')
  const summaryText = summary.summary?.trim()
    ? summary.summary.trim()
    : t('plugin.submit.confirm.summaryPending')
  const description = (
    <span className="block space-y-3">
      <SummaryRow label={t('plugin.submit.confirm.displayName')} value={summary.displayName.trim() || t('plugin.submit.confirm.namePending')} testId="plugin-confirm-display-name" />
      <SummaryRow label={t('plugin.submit.confirm.packageVersion')} value={packageText} testId="plugin-confirm-package-version" />
      <SummaryRow
        label={t('plugin.submit.confirm.visibility')}
        value={t(visibilityLabelKey(summary.visibility))}
        testId="plugin-confirm-visibility"
      />
      <SummaryRow label={t('plugin.submit.confirm.summary')} value={summaryText} testId="plugin-confirm-summary" />
      <SummaryRow label={t('plugin.submit.confirm.reviewNote')} value={t('publish.reviewNotice.description')} testId="plugin-confirm-review-note" />
    </span>
  )

  return (
    <ConfirmDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t('plugin.submit.confirm.title')}
      description={description}
      confirmText={t('plugin.submit.confirm.publish')}
      cancelText={t('plugin.submit.confirm.backToEdit')}
      onConfirm={onConfirm}
      closeOnConfirm
      confirmButtonTestId="plugin-confirm-publish"
      contentTestId="plugin-confirm-dialog"
    />
  )
}

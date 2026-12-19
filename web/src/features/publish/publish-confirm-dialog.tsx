/**
 * 发布前的确认弹窗（第二步）：技能发布页与插件提交页共用同一份实现。
 *
 * 版式照产品原型（PRD §6.3 v2.19 ⑨ / 插件 PRD 同条款）：单段居中纯文本、五行以空行分隔，
 * **不做**「标签-值」表格。两页原先各写一份——技能页内联在 `pages/skills/publish.tsx`，
 * 插件页是 `features/plugin/confirm-submit-dialog.tsx` 的五行表格——结构与空值行为都应当一致，
 * 所以收敛成这一个组件。
 *
 * 本组件是纯展示组件：所有字段由页面传入，自己不保存表单副本、不发请求。
 * 只有 `onConfirm`（页面接到「确认发布」时）允许调用提交接口；「返回编辑」与右上关闭
 * 只回调 `onOpenChange(false)`，不会产生受理记录。
 */

import { useTranslation } from 'react-i18next'
import type { Namespace } from '@/api/types'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { packageBareName } from './package-name'
import { visibilityOptionLabelKey } from './visibility-label'

/** 确认弹窗展示的字段；`visibility` 与表单使用同一个值，不做中间态。 */
export interface PublishConfirmSummary {
  displayName: string
  namespace: string
  packageName: string
  /** 服务端未解析出时传 null；这里只做展示，禁止伪造版本。 */
  version?: string | null
  shortDescription?: string | null
  visibility: string
  /** 决定 `NAMESPACE_ONLY` 显示「仅登录用户可见」还是「仅命名空间」。 */
  namespaceType?: Namespace['type']
}

export interface PublishConfirmDialogProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  summary: PublishConfirmSummary
  onConfirm: () => void | Promise<void>
  confirmAnalyticsId?: string
  cancelAnalyticsId?: string
  contentTestId?: string
  confirmButtonTestId?: string
}

export function PublishConfirmDialog({
  open,
  onOpenChange,
  summary,
  onConfirm,
  confirmAnalyticsId,
  cancelAnalyticsId,
  contentTestId,
  confirmButtonTestId,
}: PublishConfirmDialogProps) {
  const { t } = useTranslation()
  const packageName = summary.packageName.trim()
  const coordinate = packageName
    ? `@${summary.namespace}/${packageBareName(packageName)}@${summary.version?.trim() ?? ''}`
    : ''
  const description = (
    <span className="whitespace-pre-line">
      {[
        summary.displayName,
        coordinate,
        t('publish.confirmVisibilityLine', {
          value: t(visibilityOptionLabelKey(summary.visibility, summary.namespaceType)),
        }),
        summary.shortDescription ?? '',
        t('publish.reviewNotice.description'),
      ].join('\n\n')}
    </span>
  )

  return (
    <ConfirmDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t('publish.confirmDetails')}
      description={description}
      confirmText={t('publish.confirm')}
      cancelText={t('publish.backToEdit')}
      onConfirm={onConfirm}
      confirmAnalyticsId={confirmAnalyticsId}
      cancelAnalyticsId={cancelAnalyticsId}
      contentTestId={contentTestId}
      confirmButtonTestId={confirmButtonTestId}
    />
  )
}

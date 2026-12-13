import { useTranslation } from 'react-i18next'
import type { PluginVersionReview } from '@/api/types'
import { Card } from '@/shared/ui/card'

/**
 * 审核页的插件专属字段块。
 *
 * <p>与技能侧审核详情同构：<b>不内联扫描证据</b>。证据与裁决走版本的审计接口
 * （{@code /versions/{version}/security-audit}），管理区由共享的
 * {@code SecurityAuditSummary}（技能 / 插件同一张卡）渲染；
 * 这里只保留版本自身的事实，以及可见性变更单的扫描状态——那一支不显示状态就解释不了 409。
 */
export function PluginReviewFields({ details }: { details: PluginVersionReview }) {
  const { t } = useTranslation()
  const change = details.visibilityChange

  const rows: Array<[string, string | null | undefined]> = [
    [t('plugin.review.packageName'), details.packageName],
    [t('review.version'), details.version],
    [t('plugin.review.sha512'), details.tarballSha512],
  ]
  // 构建过的版本要能把「这份源码 → 那份产物」对上：源码指纹 + 构建器，与产物 sha512 并排。
  // 未构建的版本这三项都为 null，行不会出现，审核页保持原样。
  if (details.sourceFingerprint) {
    rows.push([t('plugin.review.sourceFingerprint'), details.sourceFingerprint])
  }
  if (details.buildPackageManager) {
    rows.push([t('plugin.review.buildPackageManager'), details.buildPackageManager])
  }
  if (details.builderImageDigest) {
    rows.push([t('plugin.review.builderImageDigest'), details.builderImageDigest])
  }
  if (change) {
    rows.push(
      [t('plugin.visibility.change.previous'), t(`skillVisibility.${change.previousVisibility}`)],
      [t('plugin.visibility.change.requested'), t(`skillVisibility.${change.requestedVisibility}`)],
      [t('plugin.review.scanStatus'), change.scanStatus],
    )
  }

  return (
    <Card className="p-4">
      <dl className="grid gap-4 sm:grid-cols-2">
        {rows.map(([label, value]) => (
          <div key={label} className="min-w-0">
            <dt className="text-sm text-muted-foreground">{label}</dt>
            {value !== null && value !== undefined && <dd className="break-all text-sm">{value || '—'}</dd>}
          </div>
        ))}
      </dl>
    </Card>
  )
}

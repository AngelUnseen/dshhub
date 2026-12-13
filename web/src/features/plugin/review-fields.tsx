import { useTranslation } from 'react-i18next'
import type { ReviewPluginDetail } from '@/api/types'
import { Card } from '@/shared/ui/card'

/**
 * 审核页的插件版本事实块（内容页签的末段）。
 *
 * <p>与技能页的末段同位：技能放的是合规声明，这里放「这一版是什么」——包名、版本、版本状态、
 * 构建链证据，以及可见性变更单的扫描状态。扫描证据本身仍只走审计接口，不在这里内联。
 *
 * <p>展示三段、概述来源与变更对照都在详情顶层，由共享骨架渲染；这一段只保留浏览器里读不到的行。
 */
export function PluginReviewFields({ details }: { details: ReviewPluginDetail }) {
  const { t } = useTranslation()
  const change = details.visibilityChange
  const build = details.build

  const rows: Array<[string, string | null | undefined]> = [
    [t('plugin.review.packageName'), details.plugin?.packageName],
    [t('review.version'), details.version],
    [t('reviewWorkbench.versionStatus'), details.versionStatus],
  ]
  // 构建过的版本要能把「这份源码 → 那份产物」对上：源码指纹 + 构建器。
  // 未构建的版本这三项都为 null，行不会出现。
  if (build?.sourceFingerprint) {
    rows.push([t('plugin.review.sourceFingerprint'), build.sourceFingerprint])
  }
  if (build?.packageManager) {
    rows.push([t('plugin.review.buildPackageManager'), build.packageManager])
  }
  if (build?.builderImageDigest) {
    rows.push([t('plugin.review.builderImageDigest'), build.builderImageDigest])
  }
  if (change) {
    rows.push(
      [t('plugin.visibility.change.previous'), t(`skillVisibility.${change.previousVisibility}`)],
      [t('plugin.visibility.change.requested'), t(`skillVisibility.${change.requestedVisibility}`)],
      [t('plugin.review.scanStatus'), change.scanStatus],
    )
  }

  return (
    <Card className="space-y-3 p-4">
      <dl className="grid gap-4 sm:grid-cols-2">
        {rows.map(([label, value]) => (
          <div key={label} className="min-w-0">
            <dt className="text-sm text-muted-foreground">{label}</dt>
            {value !== null && value !== undefined && <dd className="break-all text-sm">{value || '—'}</dd>}
          </div>
        ))}
      </dl>
      {/* 技能页在页首用一句 note 交代同一件事；插件把它收进版本事实里，页首骨架才能两页一致。 */}
      {details.versionStatus !== 'PUBLISHED' && <p className="text-xs leading-5 text-muted-foreground">{t('plugin.review.notListed')}</p>}
    </Card>
  )
}

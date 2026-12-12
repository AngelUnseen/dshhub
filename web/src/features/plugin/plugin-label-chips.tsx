import { useTranslation } from 'react-i18next'
import { Link } from '@tanstack/react-router'
import type { LabelItem } from '@/api/types'
import type { PluginMarketSearch } from './plugin-market-search'
import { cn } from '@/shared/lib/utils'

/**
 * 页头标签；与技能详情页同形——传了 {@code labelSearch} 就是可点击的筛选入口，
 * 不传则保持纯展示（管理页等不自带该路由的场景仍可复用）。
 *
 * <p>市场筛选区不再使用本文件的组件：插件市场已直接复用技能市场的 `MarketSearchControls`，
 * 这里只保留详情页 / 管理页的只读展示形态。
 */
export function PluginHeaderLabels({ labels, labelSearch }: {
  labels: LabelItem[]
  labelSearch?: (slug: string) => PluginMarketSearch
}) {
  const { t } = useTranslation()
  if (labels.length === 0) return null

  return (
    <ul className="flex flex-wrap gap-2" aria-label={t('plugin.labels.labelsSectionTitle')}>
      {labels.map(label => {
        const chipClassName = cn(
          'inline-flex max-w-full break-all rounded-full border px-2.5 py-1 text-xs font-medium transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-primary/70 focus-visible:ring-offset-2',
          label.type === 'PRIVILEGED'
            ? 'border-amber-500/40 bg-amber-100 text-amber-900 hover:bg-amber-200/80 dark:bg-amber-950/60 dark:text-amber-300 dark:hover:bg-amber-900/70'
            : 'border-border bg-secondary text-secondary-foreground hover:bg-secondary/80',
        )
        return (
          <li key={label.slug} className="max-w-full">
            {labelSearch ? (
              <Link data-analytics-id="skill.label.open" to="/plugins" search={labelSearch(label.slug)} className={chipClassName}>
                {label.displayName}
              </Link>
            ) : (
              <span className={chipClassName}>{label.displayName}</span>
            )}
          </li>
        )
      })}
    </ul>
  )
}

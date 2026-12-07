import { useTranslation } from 'react-i18next'
import { Link } from '@tanstack/react-router'
import type { LabelItem } from '@/api/types'
import { useVisibleLabels } from '@/shared/hooks/use-label-queries'
import { Button } from '@/shared/ui/button'
import { cn } from '@/shared/lib/utils'

export function PluginLabelChips({ selected, onSelect }: {
  selected?: string
  onSelect: (slug: string | undefined) => void
}) {
  const { t } = useTranslation()
  const labels = useVisibleLabels()

  return (
    <div className="flex flex-wrap items-center gap-2" role="group" aria-label={t('plugin.labels.filter')}>
      <Button type="button" size="sm" className="rounded-full" aria-pressed={!selected}
        variant={selected ? 'outline' : 'default'} onClick={() => onSelect(undefined)}>
        {t('plugin.labels.all')}
      </Button>
      {labels.data?.map(label => (
        <Button key={label.slug} type="button" size="sm" className="h-auto min-h-[var(--control-sm-height)] max-w-full whitespace-normal break-all rounded-full text-start"
          aria-pressed={selected === label.slug} variant={selected === label.slug ? 'default' : 'outline'}
          onClick={() => onSelect(label.slug)}>
          {label.displayName}
        </Button>
      ))}
      {labels.isLoading && <span role="status" className="text-sm text-muted-foreground">{t('plugin.labels.loadingAvailableLabels')}</span>}
      {labels.isError && <span role="status" className="text-sm text-muted-foreground">{t('plugin.labels.loadFailed')}</span>}
    </div>
  )
}

/**
 * 页头标签；与技能详情页同形——传了 {@code labelSearch} 就是可点击的筛选入口，
 * 不传则保持纯展示（管理页等不自带该路由的场景仍可复用）。
 */
export function PluginHeaderLabels({ labels, labelSearch }: {
  labels: LabelItem[]
  labelSearch?: (slug: string) => { label: string; page: number }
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
              <Link data-analytics-id="search.label.open" to="/plugins" search={labelSearch(label.slug)} className={chipClassName}>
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

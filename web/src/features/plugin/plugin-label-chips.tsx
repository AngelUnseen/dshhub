import { useTranslation } from 'react-i18next'
import type { LabelItem } from '@/api/types'
import { useVisibleLabels } from '@/shared/hooks/use-label-queries'
import { Button } from '@/shared/ui/button'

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

export function PluginHeaderLabels({ labels }: { labels: LabelItem[] }) {
  const { t } = useTranslation()
  if (labels.length === 0) return null

  return (
    <ul className="flex flex-wrap gap-2" aria-label={t('plugin.labels.labelsSectionTitle')}>
      {labels.map(label => (
        <li key={label.slug} className="max-w-full break-all rounded-full border border-border bg-secondary px-2.5 py-1 text-xs text-secondary-foreground">
          {label.displayName}
        </li>
      ))}
    </ul>
  )
}

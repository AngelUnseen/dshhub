import { useTranslation } from 'react-i18next'
import { SearchBar } from '@/features/search/search-bar'
import { PluginLabelChips } from './plugin-label-chips'

interface PluginMarketControlsProps {
  query: string
  onQueryChange: (value: string) => void
  onSearch: (value: string) => void
  selectedLabel?: string
  onLabelChange: (slug: string | undefined) => void
  isUpdating: boolean
}

/**
 * 插件市场筛选区：与技能市场的 `MarketSearchControls` 同一套形态（面板卡片 →
 * 搜索行 → 标签 chip 组）。插件没有收藏能力，因此这里不出现"仅看收藏"开关。
 *
 * <p>插件页没有可见页标题，可访问名称由面板内的 `sr-only` 标题承担，
 * 因此视觉上从索引源区块直接进入筛选。
 */
export function PluginMarketControls({
  query, onQueryChange, onSearch, selectedLabel, onLabelChange, isUpdating,
}: PluginMarketControlsProps) {
  const { t } = useTranslation()

  return (
    <section aria-label={t('plugin.pages.filterLabel')} className="rounded-lg border border-border bg-card p-4 sm:p-6">
      <h1 className="sr-only">{t('plugin.pages.market')}</h1>
      <SearchBar
        variant="market"
        analyticsId="plugin.query.submit"
        value={query}
        onChange={onQueryChange}
        onSearch={onSearch}
        placeholder={t('plugin.pages.searchPlaceholder')}
        isSearching={isUpdating}
      />

      <div className="mt-3.5 flex flex-col gap-3 border-t border-border pt-2.5 sm:flex-row sm:items-start sm:gap-5">
        <span className="pt-1.5 text-xs text-muted-foreground">{t('plugin.pages.labels')}</span>
        <PluginLabelChips selected={selectedLabel} onSelect={onLabelChange} />
      </div>
    </section>
  )
}

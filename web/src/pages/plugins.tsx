import { useQuery } from '@tanstack/react-query'
import { Link, useNavigate, useSearch } from '@tanstack/react-router'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { fetchJson } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { APP_SHELL_PAGE_CLASS_NAME } from '@/app/page-shell-style'
import { useAuth } from '@/features/auth/use-auth'
import { usePluginLabelMarket } from '@/features/plugin/plugin-label-queries'
import { PluginLabelChips } from '@/features/plugin/plugin-label-chips'
import { PluginSubmitButton } from '@/features/plugin/plugin-submit-button'
import { PluginCopyButton, pluginText } from '@/features/plugin/plugin-page-display'
import { useDebounce } from '@/shared/hooks/use-debounce'
import { Button, buttonVariants } from '@/shared/ui/button'
import { Input } from '@/shared/ui/input'
import { Card } from '@/shared/ui/card'

const PAGE_SIZE = 24
const FAVORITES_KEY = 'dshhub.plugin-favorites'

function readFavorites(): string[] {
  try {
    const stored: unknown = JSON.parse(localStorage.getItem(FAVORITES_KEY) ?? '[]')
    return Array.isArray(stored) ? stored.filter((value): value is string => typeof value === 'string') : []
  } catch {
    return []
  }
}

export function PluginsPage() {
  const { t, i18n } = useTranslation()
  const { user } = useAuth()
  const navigate = useNavigate({ from: '/plugins' })
  const { label } = useSearch({ from: '/plugins' })
  const [keywords, setKeywords] = useState('')
  const q = useDebounce(keywords.trim())
  const [sort, setSort] = useState('newest')
  const [favorites, setFavorites] = useState(readFavorites)
  const [favoritesOnly, setFavoritesOnly] = useState(false)
  const locale = i18n.resolvedLanguage ?? i18n.language

  const index = useQuery({
    queryKey: ['plugins', 'market-info'],
    queryFn: ({ signal }) => fetchJson<components['schemas']['PluginMarketInfoResponse']>('/api/v1/plugins/market', { signal }),
  })
  const market = usePluginLabelMarket({ label, q, sort, size: PAGE_SIZE, locale })
  const items = (market.data?.pages.flatMap(page => page.items ?? []) ?? []).filter(
    item => !favoritesOnly || favorites.includes(`${item.namespace}/${item.slug}`),
  )

  function toggleFavorite(key: string) {
    const next = favorites.includes(key) ? favorites.filter(item => item !== key) : [...favorites, key]
    setFavorites(next)
    try {
      localStorage.setItem(FAVORITES_KEY, JSON.stringify(next))
    } catch (error) {
      console.warn('Plugin favorites could not be saved', error)
    }
  }

  function clearFilters() {
    setKeywords('')
    setSort('newest')
    setFavoritesOnly(false)
    void navigate({ search: { label: undefined, page: 0 } })
  }

  return (
    <div className={APP_SHELL_PAGE_CLASS_NAME}>
      <header className="flex flex-wrap items-start justify-between gap-3">
        <h1 className="font-heading text-3xl font-semibold">{t('plugin.pages.market')}</h1>
        {user && (
          <div className="flex flex-wrap items-start gap-2">
            <Link className={buttonVariants({ variant: 'outline' })} to="/dashboard/plugins">{t('plugin.pages.mine')}</Link>
            <PluginSubmitButton />
          </div>
        )}
      </header>
      <section className="space-y-3" aria-labelledby="plugin-index-title">
        <h2 id="plugin-index-title" className="font-heading text-xl font-semibold">{t('plugin.pages.index')}</h2>
        {index.data?.indexUrl && (
          <div className="flex flex-wrap items-center gap-2">
            <code className="break-all font-mono text-sm">{index.data.indexUrl}</code>
            <PluginCopyButton value={index.data.indexUrl} />
          </div>
        )}
        <ol className="list-decimal space-y-1 pl-6 text-sm text-muted-foreground">
          <li>{t('plugin.pages.indexStep1')}</li>
          <li>{t('plugin.pages.indexStep2')}</li>
          <li>{t('plugin.pages.indexStep3')}</li>
        </ol>
        {index.isPending && <p role="status">{t('common.loading')}</p>}
        {index.isError && <div role="alert">
          {t('plugin.pages.indexFailed')}{' '}
          <Button variant="outline" size="sm" onClick={() => void index.refetch()}>{t('plugin.labels.retry')}</Button>
        </div>}
        {index.isSuccess && index.data.indexState?.pluginCount === 0 && <p>{t('plugin.pages.indexEmpty')}</p>}
      </section>

      <section className="space-y-4 border-t border-border pt-6" aria-labelledby="plugin-list-title">
        <h2 id="plugin-list-title" className="font-heading text-xl font-semibold">{t('plugin.pages.list')}</h2>
        <div className="flex flex-wrap items-center gap-3">
          <Input className="w-full sm:max-w-64" type="search" aria-label={t('plugin.pages.keyword')} value={keywords} onChange={event => setKeywords(event.target.value)} />
          <label className="flex items-center gap-2 text-sm">
            <input type="checkbox" checked={favoritesOnly} onChange={event => setFavoritesOnly(event.target.checked)} />
            {t('plugin.pages.favoritesOnly')}
          </label>
          <select aria-label={t('plugin.pages.sort')} className="rounded-md border border-border bg-background p-1 text-sm" value={sort} onChange={event => setSort(event.target.value)}>
            <option value="newest">{t('plugin.pages.latest')}</option>
            <option value="name">{t('plugin.pages.name')}</option>
            <option value="copyCount">{t('plugin.pages.popular')}</option>
          </select>
          <Button type="button" variant="ghost" onClick={clearFilters}>{t('plugin.pages.clear')}</Button>
        </div>
        <PluginLabelChips selected={label} onSelect={next => void navigate({ search: { label: next, page: 0 } })} />
        {market.data && <p role="status">{t('plugin.pages.results', { count: favoritesOnly ? items.length : market.data.pages[0].total ?? 0 })}</p>}
        {market.isPending && <p role="status">{t('common.loading')}</p>}
        {market.isError && <div role="alert">
          {t('plugin.labels.marketFailed')}{' '}
          <Button variant="outline" size="sm" onClick={() => void (market.isFetchNextPageError ? market.fetchNextPage() : market.refetch())}>{t('plugin.labels.retry')}</Button>
        </div>}
        {market.isSuccess && !items.length && <p>{q || label || favoritesOnly ? t('search.noResults') : t('plugin.pages.empty')}</p>}
        <ul className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
          {items.map(item => {
            if (!item.namespace || !item.slug) return null
            const key = `${item.namespace}/${item.slug}`
            return (
              <li key={key}>
                <Card className="h-full space-y-2 p-4">
                  <div className="flex items-start justify-between gap-2">
                    {item.iconUrl && <img className="size-8 rounded object-contain" src={item.iconUrl} alt="" loading="lazy" />}
                    <Link className="min-w-0 flex-1 break-all font-medium hover:underline" to="/plugins/$namespace/$slug" params={{ namespace: item.namespace, slug: item.slug }}>
                      {pluginText(item.title, locale) ?? item.packageName ?? item.slug}
                    </Link>
                    <Button size="sm" variant="ghost" aria-label={t('plugin.pages.favorite')} aria-pressed={favorites.includes(key)} onClick={() => toggleFavorite(key)}>
                      <span aria-hidden="true">{favorites.includes(key) ? '★' : '☆'}</span>
                    </Button>
                  </div>
                  <p className="break-all text-sm text-muted-foreground">{item.packageName}</p>
                  <p className="break-words text-sm">{pluginText(item.description, locale)}</p>
                  <p className="text-sm text-muted-foreground">{item.latestVersion} · {t('plugin.pages.copies', { count: item.promptCopyCount ?? 0 })}</p>
                </Card>
              </li>
            )
          })}
        </ul>
        {market.hasNextPage && !market.isFetchNextPageError && (
          <Button variant="outline" disabled={market.isFetchingNextPage} onClick={() => void market.fetchNextPage()}>{t('plugin.pages.more')}</Button>
        )}
      </section>
    </div>
  )
}

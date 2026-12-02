import { useState } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { ApiError, fetchJson, getCsrfHeaders } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { Button } from '@/shared/ui/button'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'
import { pluginLabelQueryKeys } from './plugin-label-queries'

type Visibility = components['schemas']['VisibilityRequest']['visibility']
const scopes = ['PUBLIC', 'NAMESPACE_ONLY', 'PRIVATE'] as const
const scopeKeys = { PUBLIC: 'public', NAMESPACE_ONLY: 'namespaceOnly', PRIVATE: 'private' } as const

export function isPluginVisibility(value: unknown): value is Visibility {
  return scopes.some(scope => scope === value)
}

export function PluginVisibilityControl({ namespace, slug, visibility, name }: {
  namespace: string; slug: string; visibility: Visibility; name: string
}) {
  const { t } = useTranslation()
  const client = useQueryClient()
  const [confirmation, setConfirmation] = useState<Visibility | null>(null)
  const [requested, setRequested] = useState<Visibility>(visibility)
  const mutation = useMutation({
    mutationFn: (value: Visibility) => fetchJson(
      '/api/v1/plugins/' + encodeURIComponent(namespace) + '/' + encodeURIComponent(slug) + '/visibility',
      { method: 'PATCH', headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ visibility: value }) },
    ),
    onSuccess: async () => {
      await Promise.all([
        client.invalidateQueries({ queryKey: pluginLabelQueryKeys.namespace(namespace) }),
        client.invalidateQueries({ queryKey: pluginLabelQueryKeys.list }),
        client.invalidateQueries({ queryKey: ['plugins', 'owned'] }),
        client.invalidateQueries({ queryKey: pluginLabelQueryKeys.detail(namespace, slug) }),
      ])
    },
  })
  const selected = scopes.indexOf(requested) >= scopes.indexOf(visibility) ? requested : visibility
  return (
    <form className="flex flex-wrap items-center gap-2" onSubmit={event => {
      event.preventDefault()
      if (selected !== visibility && !mutation.isPending) setConfirmation(selected)
    }}>
      <Select value={selected} disabled={mutation.isPending}
        onValueChange={value => { if (isPluginVisibility(value)) setRequested(value); mutation.reset() }}>
        <SelectTrigger className="w-auto min-w-32" aria-label={t('plugin.visibility.change.title') + ' · ' + name}
          title={t('plugin.visibility.change.widenDisabled')}><SelectValue /></SelectTrigger>
        <SelectContent>
          {scopes.map(value => <SelectItem key={value} value={value}
            disabled={scopes.indexOf(value) < scopes.indexOf(visibility)}>
            {t('publish.visibilityOptions.' + scopeKeys[value])}
          </SelectItem>)}
        </SelectContent>
      </Select>
      <Button type="submit" size="sm" variant="outline" disabled={selected === visibility || mutation.isPending}>
        {t('plugin.visibility.change.title')}
      </Button>
      <ConfirmDialog open={confirmation !== null} onOpenChange={open => { if (!open) setConfirmation(null) }}
        title={t('plugin.visibility.change.title')}
        description={t('plugin.visibility.change.confirm', { scope: t('publish.visibilityOptions.' + scopeKeys[confirmation ?? selected]) })}
        onConfirm={async () => {
          if (confirmation !== null) await mutation.mutateAsync(confirmation).catch(() => undefined)
        }} />
      {mutation.isError && <p role="alert">{t(mutation.error instanceof ApiError
        && mutation.error.errorCode === 'PLUGIN_CONFLICT_VISIBILITY_WIDEN_PENDING'
        ? 'plugin.error.visibilityWidenPending' : 'plugin.visibility.change.error')}</p>}
    </form>
  )
}

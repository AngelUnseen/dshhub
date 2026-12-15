import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { fetchJson, getCsrfHeaders, WEB_API_PREFIX } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { useAuth } from '@/features/auth/use-auth'
import { pluginLabelQueryKeys } from './plugin-label-queries'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/shared/ui/dialog'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'
import { toast } from '@/shared/lib/toast'

const scopes = ['PUBLIC', 'NAMESPACE_ONLY', 'PRIVATE'] as const
type Visibility = typeof scopes[number]

export function PluginVisibilityDialog({ namespace, slug, visibility, disabled = false, open: controlledOpen, onOpenChange, onCloseAutoFocus, hideTrigger = false }: {
  namespace: string; slug: string; visibility: string; disabled?: boolean; open?: boolean; onOpenChange?: (open: boolean) => void; onCloseAutoFocus?: (event: Event) => void; hideTrigger?: boolean
}) {
  const { t } = useTranslation()
  const { user } = useAuth()
  const path = WEB_API_PREFIX + '/plugins/' + encodeURIComponent(namespace) + '/' + encodeURIComponent(slug) + '/visibility'
  type Result = components['schemas']['VisibilityResponse']
  const queryClient = useQueryClient()
  const [internalOpen, setInternalOpen] = useState(false)
  const open = controlledOpen ?? internalOpen
  const setOpen = onOpenChange ?? setInternalOpen
  const [target, setTarget] = useState<Visibility>(() => scopes.find(scope => scope === visibility) ?? 'PUBLIC')
  const [error, setError] = useState('')
  const state = useQuery({
    queryKey: ['plugins', namespace, slug, 'visibility', user?.userId],
    queryFn: () => fetchJson<Result>(path),
    enabled: open,
  })
  const currentVisibility = state.data?.visibility ?? visibility
  const pendingVisibility = state.data?.requestedVisibility
  const mutation = useMutation({
    mutationFn: () => fetchJson<Result>(path, { method: 'PATCH', headers: getCsrfHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify({ visibility: target }) }),
    onSuccess: async (result) => {
      toast.success(t(result.reviewTaskId ? 'skillVisibility.submitted' : 'skillVisibility.saved'))
      setOpen(false)
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: pluginLabelQueryKeys.list }),
        queryClient.invalidateQueries({ queryKey: pluginLabelQueryKeys.namespace(namespace) }),
        queryClient.invalidateQueries({ queryKey: pluginLabelQueryKeys.detail(namespace, slug) }),
        queryClient.invalidateQueries({ queryKey: ['plugins', 'owned'] }),
        queryClient.invalidateQueries({ queryKey: ['plugins', namespace, slug, 'visibility'] }),
        queryClient.invalidateQueries({ queryKey: ['reviews'] }),
      ])
    },
    onError: (cause) => setError(cause instanceof Error ? cause.message : t('skillVisibility.failed')),
  })
  const withdrawal = useMutation({
    mutationFn: async () => {
      const reviewTaskId = state.data?.reviewTaskId
      if (!reviewTaskId) throw new Error(t('skillVisibility.failed'))
      await fetchJson<void>(WEB_API_PREFIX + '/reviews/' + reviewTaskId + '/withdraw', { method: 'POST', headers: getCsrfHeaders() })
    },
    onSuccess: async () => {
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: ['plugins'] }),
        queryClient.invalidateQueries({ queryKey: pluginLabelQueryKeys.detail(namespace, slug) }),
        queryClient.invalidateQueries({ queryKey: ['reviews'] }),
      ])
      setOpen(false)
    },
    onError: (cause) => setError(cause instanceof Error ? cause.message : t('skillVisibility.failed')),
  })
  const busy = mutation.isPending || withdrawal.isPending
  const expanding = scopes.indexOf(target) < scopes.indexOf(scopes.find(scope => scope === currentVisibility) ?? 'PUBLIC')
  return <>
    {!hideTrigger && <Button data-analytics-id="plugin.visibility.open" size="sm" variant="outline" disabled={disabled} onClick={(event) => {
      event.stopPropagation()
      setTarget(scopes.find(scope => scope === visibility) ?? 'PUBLIC')
      setError('')
      setOpen(true)
    }}>{t('skillVisibility.title')}</Button>}
    <Dialog open={open} onOpenChange={(value) => { if (!busy) setOpen(value) }}>
      <DialogContent onCloseAutoFocus={onCloseAutoFocus} closeAnalyticsId="plugin.visibility.cancel" onClick={(event) => event.stopPropagation()}>
        <DialogHeader>
          <DialogTitle>{t('skillVisibility.title')}</DialogTitle>
          <DialogDescription>{t('plugin.visibility.change.description')}</DialogDescription>
        </DialogHeader>
        <p className="text-sm text-muted-foreground">{t('skillVisibility.current', { visibility: t(`skillVisibility.${currentVisibility}`) })}</p>
        {pendingVisibility && <p role="status" className="text-sm">{t('skillVisibility.pending', { visibility: t(`skillVisibility.${pendingVisibility}`) })}</p>}
        {state.isError && <p role="alert" className="text-sm text-destructive">{t('skillVisibility.failed')}</p>}
        <Select value={target} onValueChange={(value) => {
          const scope = scopes.find(item => item === value)
          if (scope) setTarget(scope)
        }} disabled={busy || Boolean(pendingVisibility)}>
          <SelectTrigger data-analytics-id="plugin.visibility.interact" aria-label={t('skillVisibility.title')}><SelectValue /></SelectTrigger>
          <SelectContent>{scopes.map(scope => <SelectItem data-analytics-id={scope === 'PUBLIC' ? 'plugin.visibility.public' : scope === 'NAMESPACE_ONLY' ? 'plugin.visibility.namespace' : 'plugin.visibility.private'} key={scope} value={scope}>{t(`skillVisibility.${scope}`)}</SelectItem>)}</SelectContent>
        </Select>
        <p className="text-sm text-muted-foreground">{t(expanding ? 'skillVisibility.expanding' : 'skillVisibility.narrowing')}</p>
        {error && <p role="alert" className="text-sm text-destructive">{error}</p>}
        <DialogFooter>
          {pendingVisibility && <Button variant="outline" disabled={busy} onClick={() => withdrawal.mutate()}>{t('plugin.visibility.change.withdraw')}</Button>}
          <Button data-analytics-id="plugin.visibility.cancel" variant="outline" disabled={busy} onClick={() => setOpen(false)}>{t('dialog.cancel')}</Button>
          <Button data-analytics-id="plugin.visibility.save" disabled={busy || state.isLoading || state.isError || Boolean(pendingVisibility) || target === currentVisibility} onClick={() => mutation.mutate()}>{t(expanding ? 'skillVisibility.submit' : 'profile.save')}</Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </>
}

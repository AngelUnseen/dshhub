import { useState } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { ApiError, fetchJson, getCsrfHeaders, WEB_API_PREFIX } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { getPluginVersionsQueryKey } from '@/shared/hooks/query-keys'
import { Button } from '@/shared/ui/button'
import { resolvePluginError } from './plugin-error-codes'
import { pluginLabelQueryKeys } from './plugin-label-queries'

type Action = 'HIDE' | 'RESTORE' | 'YANK' | 'ARCHIVE' | 'UNARCHIVE'
const prefix = 'plugin.governance.'

function useAction(namespace: string, slug: string, onSuccess?: () => void) {
  const client = useQueryClient()
  const path = [namespace, slug].map(encodeURIComponent).join('/')
  return useMutation({
    mutationFn: ({ action, version }: { action: Action; version?: string }) => {
      const url = action === 'YANK' ? `${WEB_API_PREFIX}/plugins/${path}/versions/${encodeURIComponent(version ?? '')}/yank`
        : action === 'ARCHIVE' || action === 'UNARCHIVE' ? `${WEB_API_PREFIX}/plugins/${path}/${action.toLowerCase()}`
          : `/api/v1/admin/plugins/${path}/${action === 'HIDE' ? 'hide' : 'unhide'}`
      return fetchJson<components['schemas']['PluginLifecycleMutationResponse']>(url, {
        method: 'POST',
        headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
        ...(action === 'UNARCHIVE' ? {} : { body: JSON.stringify({ reason: '' } satisfies components['schemas']['AdminPluginActionRequest']) }),
      })
    },
    onSuccess: async () => {
      await Promise.all([
        client.invalidateQueries({ queryKey: ['plugins', 'owned'] }),
        client.invalidateQueries({ queryKey: pluginLabelQueryKeys.namespace(namespace) }),
        client.invalidateQueries({ queryKey: pluginLabelQueryKeys.list }),
        client.invalidateQueries({ queryKey: pluginLabelQueryKeys.detail(namespace, slug) }),
        // 版本历史现在由 GET /versions 单独提供（不再内联在详情里），撤版后必须一起失效。
        client.invalidateQueries({ queryKey: getPluginVersionsQueryKey(namespace, slug) }),
      ])
      onSuccess?.()
    },
  })
}

function errorKey(error: unknown) {
  return error instanceof ApiError
    ? error.errorCode === 'plugin.error.noInstallableVersions' ? prefix + 'noInstallableVersions'
      : resolvePluginError(error.errorCode).i18nKey
    : prefix + 'error'
}

export function PluginGovernanceControl({ namespace, slug, name, status, hidden, canManage, canGovern }: {
  namespace: string; slug: string; name: string; status: string | undefined; hidden?: boolean
  canManage: boolean; canGovern: boolean
}) {
  const { t } = useTranslation()
  const [action, setAction] = useState<Action | null>(null)
  const mutation = useAction(namespace, slug)
  const actions: Action[] = []
  if (canGovern && status !== 'ARCHIVED') actions.push(hidden ? 'RESTORE' : 'HIDE')
  if (canManage) actions.push(status === 'ARCHIVED' ? 'UNARCHIVE' : 'ARCHIVE')
  return <div className="flex flex-wrap gap-2">
    {actions.map(value => <Button key={value} size="sm" variant="outline"
      onClick={() => { mutation.reset(); setAction(value) }}>{t(prefix + value)}</Button>)}
    <ConfirmDialog open={action !== null} onOpenChange={open => { if (!open) setAction(null) }}
      title={action ? t(prefix + action) : ''}
      description={<>{name}{mutation.isError && <p role="alert" className="text-destructive">{t(errorKey(mutation.error))}</p>}</>}
      confirmText={action ? t(prefix + action) : undefined}
      variant={action === 'ARCHIVE' || action === 'HIDE' ? 'destructive' : 'default'}
      closeOnConfirm={false}
      onConfirm={async () => { if (action) try { await mutation.mutateAsync({ action }); setAction(null) } catch { /* Error is shown in the dialog. */ } }} />
  </div>
}

export function PluginVersionYankButton({ namespace, slug, version, onSuccess }: {
  namespace: string; slug: string; version: string; onSuccess: () => void
}) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const mutation = useAction(namespace, slug, onSuccess)
  return <>
    <Button size="sm" variant="destructive" onClick={() => { mutation.reset(); setOpen(true) }}>{t(prefix + 'YANK')}</Button>
    <ConfirmDialog open={open} onOpenChange={setOpen} title={t(prefix + 'YANK')}
      description={<>{version}{mutation.isError && <p role="alert" className="text-destructive">{t(errorKey(mutation.error))}</p>}</>}
      confirmText={t(prefix + 'YANK')} variant="destructive" closeOnConfirm={false}
      onConfirm={async () => { try { await mutation.mutateAsync({ action: 'YANK', version }); setOpen(false) } catch { /* Error is shown in the dialog. */ } }} />
  </>
}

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

function useAction(namespace: string, slug: string, pluginId: number | undefined, onSuccess?: () => void) {
  const client = useQueryClient()
  const path = [namespace, slug].map(encodeURIComponent).join('/')
  return useMutation({
    mutationFn: ({ action, version }: { action: Action; version?: string }) => {
      // 平台治理端点按插件 ID 寻址（与技能侧 /admin/skills/{skillId}/hide 同构）；其余动作仍按空间 + slug。
      const url = action === 'YANK' ? `${WEB_API_PREFIX}/plugins/${path}/versions/${encodeURIComponent(version ?? '')}/yank`
        : action === 'ARCHIVE' || action === 'UNARCHIVE' ? `${WEB_API_PREFIX}/plugins/${path}/${action.toLowerCase()}`
          : `/api/v1/admin/plugins/${pluginId}/${action === 'HIDE' ? 'hide' : 'unhide'}`
      return fetchJson<components['schemas']['LifecycleMutationResponse']>(url, {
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

/** 单个生命周期动作按钮：确认弹窗、失败原因与成功回调都在这一处，调用方只管给出动作。 */
function PluginActionButton({ namespace, slug, pluginId, name, action }: {
  namespace: string; slug: string; pluginId?: number; name: string; action: Action
}) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const mutation = useAction(namespace, slug, pluginId)
  return <>
    <Button size="sm" variant="outline" onClick={() => { mutation.reset(); setOpen(true) }}>{t(prefix + action)}</Button>
    <ConfirmDialog open={open} onOpenChange={setOpen}
      title={t(prefix + action)}
      description={<>{name}{mutation.isError && <p role="alert" className="text-destructive">{t(errorKey(mutation.error))}</p>}</>}
      confirmText={t(prefix + action)}
      variant={action === 'ARCHIVE' || action === 'HIDE' ? 'destructive' : 'default'}
      closeOnConfirm={false}
      onConfirm={async () => { try { await mutation.mutateAsync({ action }); setOpen(false) } catch { /* Error is shown in the dialog. */ } }} />
  </>
}

/**
 * 生命周期：归档 / 取消归档，归作者与空间管理员（{@code canManageLifecycle}）。
 * 与平台治理分开成两张卡——归档是「内容下架」，下架 / 恢复上架是「平台裁决」。
 */
export function PluginLifecycleControl({ namespace, slug, name, status, canManage }: {
  namespace: string; slug: string; name: string; status: string | undefined; canManage: boolean
}) {
  if (!canManage) return null
  return <PluginActionButton namespace={namespace} slug={slug} name={name}
    action={status === 'ARCHIVED' ? 'UNARCHIVE' : 'ARCHIVE'} />
}

/** 平台治理：下架 / 恢复上架，只归超管；已归档插件没有下架维度（服务端同样拒绝）。 */
export function PluginGovernanceControl({ pluginId, namespace, slug, name, status, hidden, canGovern }: {
  pluginId: number; namespace: string; slug: string; name: string; status: string | undefined; hidden?: boolean
  canGovern: boolean
}) {
  if (!canGovern || status === 'ARCHIVED') return null
  return <PluginActionButton pluginId={pluginId} namespace={namespace} slug={slug} name={name}
    action={hidden ? 'RESTORE' : 'HIDE'} />
}

export function PluginVersionYankButton({ namespace, slug, version, onSuccess }: {
  namespace: string; slug: string; version: string; onSuccess: () => void
}) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const mutation = useAction(namespace, slug, undefined, onSuccess)
  return <>
    <Button size="sm" variant="destructive" onClick={() => { mutation.reset(); setOpen(true) }}>{t(prefix + 'YANK')}</Button>
    <ConfirmDialog open={open} onOpenChange={setOpen} title={t(prefix + 'YANK')}
      description={<>{version}{mutation.isError && <p role="alert" className="text-destructive">{t(errorKey(mutation.error))}</p>}</>}
      confirmText={t(prefix + 'YANK')} variant="destructive" closeOnConfirm={false}
      onConfirm={async () => { try { await mutation.mutateAsync({ action: 'YANK', version }); setOpen(false) } catch { /* Error is shown in the dialog. */ } }} />
  </>
}

import { useState } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { ApiError, fetchJson, getCsrfHeaders, WEB_API_PREFIX } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { getPluginVersionsQueryKey } from '@/shared/hooks/query-keys'
import { Button } from '@/shared/ui/button'
import { DropdownMenuItem } from '@/shared/ui/dropdown-menu'
import { Archive, EyeOff, RotateCcw } from 'lucide-react'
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
 * 菜单形态的生命周期 / 治理动作，「我的插件」行内「更多」菜单用。
 *
 * <p>与 {@link PluginLifecycleControl} / {@link PluginGovernanceControl} 共用同一个 {@code useAction}：
 * 动作、端点、确认弹窗、错误文案都只有一份，列表只是换了触发形态（按钮 → 菜单项），
 * 与技能侧行内菜单同形。展示门槛也逐条照抄：归档只在有已上架版本时出现，
 * 隐藏 / 恢复只归平台超管，已归档插件没有下架维度。
 */
export function PluginManageMenuItems({ namespace, slug, pluginId, name, status, hidden = false,
  canManage, canGovern, hasPublishedVersion }: {
  namespace: string; slug: string; pluginId?: number; name: string; status: string | undefined; hidden?: boolean
  canManage: boolean; canGovern: boolean; hasPublishedVersion: boolean
}) {
  return <>
    {canManage && (status === 'ARCHIVED'
      ? <PluginActionMenuItem namespace={namespace} slug={slug} name={name} action="UNARCHIVE"
          icon={<RotateCcw aria-hidden="true" className="mr-2 h-4 w-4" />} />
      : hasPublishedVersion
        ? <PluginActionMenuItem namespace={namespace} slug={slug} name={name} action="ARCHIVE"
            icon={<Archive aria-hidden="true" className="mr-2 h-4 w-4" />} />
        : null)}
    {canGovern && status !== 'ARCHIVED' && (
      <PluginActionMenuItem namespace={namespace} slug={slug} pluginId={pluginId} name={name}
        action={hidden ? 'RESTORE' : 'HIDE'}
        icon={hidden ? <RotateCcw aria-hidden="true" className="mr-2 h-4 w-4" />
          : <EyeOff aria-hidden="true" className="mr-2 h-4 w-4" />} />
    )}
  </>
}

/**
 * 单个菜单项：点开后仍需一次确认，与技能侧危险动作的交互一致。
 *
 * <p>埋点 id 必须写成字面量（{@code analytics-manifest.mjs} 拒绝动态值），
 * 因此这里按动作给出条件三元，而不是调用方传前缀拼字符串。
 */
function PluginActionMenuItem({ namespace, slug, pluginId, name, action, icon }: {
  namespace: string; slug: string; pluginId?: number; name: string; action: Action; icon: React.ReactNode
}) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const mutation = useAction(namespace, slug, pluginId)
  return <>
    <DropdownMenuItem
      data-analytics-id={action === 'ARCHIVE' ? 'plugin.owned.archive.request'
        : action === 'UNARCHIVE' ? 'plugin.owned.unarchive.request'
          : action === 'HIDE' ? 'plugin.owned.hide.request'
            : 'plugin.owned.restore.request'}
      className="text-destructive"
      onSelect={() => { mutation.reset(); setOpen(true) }}>{icon}{t(prefix + action)}</DropdownMenuItem>
    <ConfirmDialog open={open} onOpenChange={setOpen}
      confirmAnalyticsId={action === 'ARCHIVE' ? 'plugin.owned.archive.confirm'
        : action === 'UNARCHIVE' ? 'plugin.owned.unarchive.confirm'
          : action === 'HIDE' ? 'plugin.owned.hide.confirm'
            : 'plugin.owned.restore.confirm'}
      cancelAnalyticsId={action === 'ARCHIVE' ? 'plugin.owned.archive.cancel'
        : action === 'UNARCHIVE' ? 'plugin.owned.unarchive.cancel'
          : action === 'HIDE' ? 'plugin.owned.hide.cancel'
            : 'plugin.owned.restore.cancel'}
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
 *
 * <p>展示门槛与技能侧逐条对齐（{@code skill-detail.tsx} 与 {@code my-skills.tsx} 同一套）：
 * 已归档 → 恢复；未归档 → **有已发布版本才给归档**。没有可下架的公开版本时归档没有语义，
 * 技能侧在这种情况下不渲染按钮，插件侧不能例外——服务端两侧都只断言 canManageLifecycle，
 * 所以这条门槛是纯展示口径，不改变接口契约。
 */
export function PluginLifecycleControl({ namespace, slug, name, status, canManage, hasPublishedVersion }: {
  namespace: string; slug: string; name: string; status: string | undefined; canManage: boolean
  hasPublishedVersion: boolean
}) {
  if (!canManage) return null
  if (status === 'ARCHIVED') {
    return <PluginActionButton namespace={namespace} slug={slug} name={name} action="UNARCHIVE" />
  }
  if (!hasPublishedVersion) return null
  return <PluginActionButton namespace={namespace} slug={slug} name={name} action="ARCHIVE" />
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

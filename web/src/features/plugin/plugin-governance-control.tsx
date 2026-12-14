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

export interface PluginGovernanceAction {
  action: Action
  namespace: string
  slug: string
  pluginId?: number
  version?: string
  /** 撤版走平台治理端点时需要版本 ID（与技能侧 `/admin/.../versions/{id}/yank` 同形）。 */
  versionId?: number
  asAdmin?: boolean
}

/**
 * 生命周期 / 治理动作的唯一实现：端点、失效键、错误文案都只此一份。
 *
 * <p>显式的 {@code namespace}/{@code slug} 随变量传入，是因为「我的插件」把确认弹窗提到了
 * 页面级——弹窗打开时才知道作用于哪一行，绑定在组件上的 mutation 无法覆盖这种情况。
 */
export function usePluginGovernanceAction() {
  const client = useQueryClient()
  return useMutation({
    mutationFn: ({ action, namespace, slug, pluginId, version, versionId, asAdmin }: PluginGovernanceAction) => {
      const path = [namespace, slug].map(encodeURIComponent).join('/')
      // 平台治理端点按插件 ID 寻址（与技能侧 /admin/skills/{skillId}/hide 同构）；其余动作仍按空间 + slug。
      // 撤版有两套权限面：作者 / 空间管理员走内容侧，平台管理员走按版本 ID 寻址的 admin 端点——
      // 与技能页「治理卡里的撤版」同一分工，不能拿内容侧端点冒充平台裁决。
      const url = action === 'YANK'
        ? asAdmin && versionId
          ? `/api/v1/admin/plugins/versions/${versionId}/yank`
          : `${WEB_API_PREFIX}/plugins/${path}/versions/${encodeURIComponent(version ?? '')}/yank`
        : action === 'ARCHIVE' || action === 'UNARCHIVE' ? `${WEB_API_PREFIX}/plugins/${path}/${action.toLowerCase()}`
          : `/api/v1/admin/plugins/${pluginId}/${action === 'HIDE' ? 'hide' : 'unhide'}`
      return fetchJson<components['schemas']['LifecycleMutationResponse']>(url, {
        method: 'POST',
        headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
        ...(action === 'UNARCHIVE' ? {} : { body: JSON.stringify({ reason: '' } satisfies components['schemas']['AdminPluginActionRequest']) }),
      })
    },
    onSuccess: async (_data, { namespace, slug }) => {
      await Promise.all([
        client.invalidateQueries({ queryKey: ['plugins', 'owned'] }),
        client.invalidateQueries({ queryKey: pluginLabelQueryKeys.namespace(namespace) }),
        client.invalidateQueries({ queryKey: pluginLabelQueryKeys.list }),
        client.invalidateQueries({ queryKey: pluginLabelQueryKeys.detail(namespace, slug) }),
        // 版本历史现在由 GET /versions 单独提供（不再内联在详情里），撤版后必须一起失效。
        client.invalidateQueries({ queryKey: getPluginVersionsQueryKey(namespace, slug) }),
      ])
    },
  })
}

function errorKey(error: unknown) {
  return error instanceof ApiError
    ? error.errorCode === 'plugin.error.noInstallableVersions' ? prefix + 'noInstallableVersions'
      : resolvePluginError(error.errorCode).i18nKey
    : prefix + 'error'
}

/**
 * 单个生命周期动作按钮：确认弹窗、失败原因与成功回调都在这一处，调用方只管给出动作。
 *
 * <p>尺寸取默认值，不写 {@code size="sm"}：技能详情页侧栏的归档 / 下架 / 撤版按钮
 * （{@code skill-detail.tsx}）都是默认尺寸，两页同一张卡必须同高。卡片内还并排着
 * 默认尺寸的「彻底删除」，混用 sm 会让同一张卡里的按钮高低不齐。
 */
function PluginActionButton({ namespace, slug, pluginId, name, action }: {
  namespace: string; slug: string; pluginId?: number; name: string; action: Action
}) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const mutation = usePluginGovernanceAction()
  return <>
    <Button variant="outline" disabled={mutation.isPending} onClick={() => { mutation.reset(); setOpen(true) }}>
      {mutation.isPending ? t('detail.processing') : t(prefix + action)}
    </Button>
    <ConfirmDialog open={open} onOpenChange={setOpen}
      title={t(prefix + action)}
      description={<>{name}{mutation.isError && <p role="alert" className="text-destructive">{t(errorKey(mutation.error))}</p>}</>}
      confirmText={t(prefix + action)}
      variant={action === 'ARCHIVE' || action === 'HIDE' ? 'destructive' : 'default'}
      closeOnConfirm={false}
      onConfirm={async () => {
        try { await mutation.mutateAsync({ action, namespace, slug, pluginId }); setOpen(false) } catch { /* Error is shown in the dialog. */ }
      }} />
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

export function PluginVersionYankButton({ namespace, slug, version, versionId, asAdmin, onSuccess }: {
  namespace: string; slug: string; version: string; versionId?: number; asAdmin?: boolean; onSuccess: () => void
}) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const mutation = usePluginGovernanceAction()
  return <>
    {/* 与技能页治理卡里的撤版按钮同尺寸：同为默认高度，不降成 sm。 */}
    <Button variant="destructive" disabled={mutation.isPending} onClick={() => { mutation.reset(); setOpen(true) }}>
      {mutation.isPending ? t('detail.processing') : t('detail.yankVersion')}
    </Button>
    <ConfirmDialog open={open} onOpenChange={setOpen} title={t('detail.yankVersion')}
      description={<>{version}{mutation.isError && <p role="alert" className="text-destructive">{t(errorKey(mutation.error))}</p>}</>}
      confirmText={t('detail.yankVersion')} variant="destructive" closeOnConfirm={false}
      onConfirm={async () => {
        try {
          await mutation.mutateAsync({ action: 'YANK', namespace, slug, version, versionId, asAdmin }, { onSuccess })
          setOpen(false)
        } catch { /* Error is shown in the dialog. */ }
      }} />
  </>
}

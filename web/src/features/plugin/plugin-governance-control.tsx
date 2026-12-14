import { useState } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { ApiError, fetchJson, getCsrfHeaders, WEB_API_PREFIX } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { getPluginVersionsQueryKey } from '@/shared/hooks/query-keys'
import { toast } from '@/shared/lib/toast'
import { Button } from '@/shared/ui/button'
import { resolvePluginError } from './plugin-error-codes'
import { pluginLabelQueryKeys } from './plugin-label-queries'

type Action = 'HIDE' | 'RESTORE' | 'YANK' | 'ARCHIVE' | 'UNARCHIVE'
const prefix = 'plugin.governance.'

/**
 * 确认弹窗的文案表：标题是「确认 + 动作」，说明交代这一步之后会发生什么，
 * 不拿按钮名当标题、也不再把插件名当成整段说明。
 *
 * <p>归档 / 恢复复用「我的插件」与技能详情页那套 key——三处入口同一动作，用户看到的确认内容必须一致；
 * 隐藏 / 恢复显示是插件独有动作，用 {@code plugin.governance.*} 自己的 key。
 * 只有归档 / 恢复有结果提示（与技能页对齐）；隐藏、撤版原本就不弹 toast，这里不新增反馈面。
 */
const confirmCopy: Partial<Record<Action, {
  title: string; description: string; successTitle?: string; successDescription?: string
}>> = {
  ARCHIVE: {
    title: 'plugin.owned.archiveConfirmTitle',
    description: 'plugin.owned.archiveConfirmDescription',
    successTitle: 'plugin.owned.archiveSuccessTitle',
    successDescription: 'plugin.owned.archiveSuccessDescription',
  },
  UNARCHIVE: {
    title: 'plugin.owned.unarchiveConfirmTitle',
    description: 'plugin.owned.unarchiveConfirmDescription',
    successTitle: 'plugin.owned.unarchiveSuccessTitle',
    successDescription: 'plugin.owned.unarchiveSuccessDescription',
  },
  HIDE: {
    title: prefix + 'hideConfirmTitle',
    description: prefix + 'hideConfirmDescription',
  },
  RESTORE: {
    title: prefix + 'restoreConfirmTitle',
    description: prefix + 'restoreConfirmDescription',
  },
}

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
    onSuccess: (_data, { namespace, slug }) => {
      // 路由参数可能带 `@` 前缀（旧链接 /plugins/@global/x），而缓存键一律用去前缀的 namespace：
      // 直接拿入参拼键会静默漏失效，详情卡片就停在撤版前的「当前公开版本」。与 usePluginVersions /
      // usePluginLabelDetail 的 key 生成保持同一条规则。
      const keyNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
      // 失效只发出、不 await：调用方（插件详情页）的 onSuccess 要立刻刷新详情，
      // 不能被「我的插件」列表这类无关重取排到后面。
      void client.invalidateQueries({ queryKey: ['plugins', 'owned'] })
      void client.invalidateQueries({ queryKey: pluginLabelQueryKeys.namespace(keyNamespace) })
      void client.invalidateQueries({ queryKey: pluginLabelQueryKeys.list })
      void client.invalidateQueries({ queryKey: pluginLabelQueryKeys.detail(keyNamespace, slug) })
      // 版本历史现在由 GET /versions 单独提供（不再内联在详情里），撤版后必须一起失效。
      void client.invalidateQueries({ queryKey: getPluginVersionsQueryKey(keyNamespace, slug) })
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
 *
 * <p>归档 / 恢复的确认弹窗与技能页同形：标题是「确认归档 X」、说明交代影响、确认按钮是主色。
 * 归档可撤销，不是删除，不能借 destructive 的红按钮暗示不可逆；只有平台下架（HIDE）才是红色。
 */
function PluginActionButton({ namespace, slug, pluginId, name, action }: {
  namespace: string; slug: string; pluginId?: number; name: string; action: Action
}) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const mutation = usePluginGovernanceAction()
  const copy = confirmCopy[action]
  return <>
    <Button variant="outline" disabled={mutation.isPending} onClick={() => { mutation.reset(); setOpen(true) }}>
      {mutation.isPending ? t('detail.processing') : t(prefix + action)}
    </Button>
    <ConfirmDialog open={open} onOpenChange={setOpen}
      title={t(copy?.title ?? prefix + action)}
      description={<>{copy ? t(copy.description, { plugin: name }) : name}{mutation.isError && <p role="alert" className="text-destructive">{t(errorKey(mutation.error))}</p>}</>}
      confirmText={t(prefix + action)}
      variant={action === 'HIDE' ? 'destructive' : 'default'}
      closeOnConfirm={false}
      onConfirm={async () => {
        try {
          await mutation.mutateAsync({ action, namespace, slug, pluginId })
          if (copy?.successTitle && copy.successDescription) {
            toast.success(t(copy.successTitle), t(copy.successDescription, { plugin: name }))
          }
          setOpen(false)
        } catch { /* Error is shown in the dialog. */ }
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

/**
 * 撤版：与技能详情页同一个确认弹窗（{@code detail.yankVersionConfirm*} 文案，两页共用一份）。
 *
 * <p>{@code disabled} 由调用方按版本状态给：撤版只对 {@code PUBLISHED} 成立，撤过的那一版
 * 必须置灰——否则按钮可点、点了必然 409，等于把「不能做」画成「能做」。
 */
export function PluginVersionYankButton({ namespace, slug, version, versionId, asAdmin, disabled, onSuccess }: {
  namespace: string; slug: string; version: string; versionId?: number; asAdmin?: boolean; disabled?: boolean
  onSuccess: () => void
}) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const mutation = usePluginGovernanceAction()
  return <>
    {/* 与技能页治理卡里的撤版按钮同尺寸：同为默认高度，不降成 sm。 */}
    <Button variant="destructive" disabled={disabled || mutation.isPending} onClick={() => { mutation.reset(); setOpen(true) }}>
      {mutation.isPending ? t('detail.processing') : t('detail.yankVersion')}
    </Button>
    {/* 撤版不可恢复，说明必须说清后果：只丢一个版本号进弹窗，用户无法判断这一步意味着什么。 */}
    <ConfirmDialog open={open} onOpenChange={setOpen} title={t('detail.yankVersionConfirmTitle')}
      description={<>{t('detail.yankVersionConfirmDescription', { version })}{mutation.isError && <p role="alert" className="text-destructive">{t(errorKey(mutation.error))}</p>}</>}
      confirmText={t('detail.yankVersion')} variant="destructive" closeOnConfirm={false}
      onConfirm={async () => {
        try {
          await mutation.mutateAsync({ action: 'YANK', namespace, slug, version, versionId, asAdmin }, { onSuccess })
          setOpen(false)
        } catch { /* Error is shown in the dialog. */ }
      }} />
  </>
}

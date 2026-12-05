import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { ApiError, fetchJson, getCsrfHeaders, WEB_API_PREFIX } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { useAuth } from '@/features/auth/use-auth'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/shared/ui/dialog'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'
import { Textarea } from '@/shared/ui/textarea'
import { resolvePluginError } from './plugin-error-codes'
import { pluginLabelQueryKeys } from './plugin-label-queries'

type Version = components['schemas']['PluginGovernableVersion']
type MutationResponse = components['schemas']['PluginLifecycleMutationResponse']
// 隐藏 / 恢复是平台治理动作；撤版 / 归档 / 取消归档是空间管理员与所有者的动作。
type Action = 'HIDE' | 'RESTORE' | 'YANK' | 'ARCHIVE' | 'UNARCHIVE'

const prefix = 'plugin.governance.'

export function PluginGovernanceControl({ namespace, slug, name, status, hidden: isHidden, canManage, canManageVersions, canGovern }: {
  namespace: string
  slug: string
  name: string
  status: string | undefined
  hidden?: boolean
  /** 所有者 / 空间管理员：归档。 */
  canManage: boolean
  /** 所有者 / 空间管理员：撤下版本（单向）。 */
  canManageVersions: boolean
  /** 平台管理员：隐藏 / 恢复上架。 */
  canGovern: boolean
}) {
  const { t } = useTranslation()
  const { user } = useAuth()
  const client = useQueryClient()
  const [open, setOpen] = useState(false)
  const [reason, setReason] = useState('')
  const [action, setAction] = useState<Action | ''>('')
  const [versionNumber, setVersionNumber] = useState('')
  const [feedback, setFeedback] = useState<string>()
  // 空间内的生命周期动作用 web 前缀，与技能侧 `${WEB_API_PREFIX}/skills/...` 一致；
  // 隐藏 / 恢复是平台动作，平台入口只有 /api/v1（与 /api/v1/admin/skills 同构）。
  const adminPath = '/api/v1/admin/plugins/' + [namespace, slug].map(encodeURIComponent).join('/')
  const ownerPath = WEB_API_PREFIX + '/plugins/' + [namespace, slug].map(encodeURIComponent).join('/')
  const versionKey = ['plugins', 'governance', namespace, slug, user?.userId] as const
  const isVersionAction = action === 'YANK'
  const isGovernanceAction = action === 'HIDE' || action === 'RESTORE'
  const archived = status === 'ARCHIVED'
  const commands: Action[] = []
  if (canGovern && !archived && !isHidden) commands.push('HIDE')
  if (canGovern && !archived && isHidden) commands.push('RESTORE')
  if (canManageVersions && !archived) commands.push('YANK')
  if (canManage && !archived) commands.push('ARCHIVE')
  if (canManage && archived) commands.push('UNARCHIVE')
  const versions = useQuery({
    queryKey: versionKey,
    queryFn: ({ signal }) => fetchJson<Version[]>(ownerPath + '/governance/versions', { signal }),
    enabled: open && isVersionAction,
  })
  const eligible = versions.data?.filter(version => version.version && version.status === 'PUBLISHED') ?? []
  const mutation = useMutation({
    mutationFn: () => {
      if (isVersionAction) {
        return fetchJson<MutationResponse>(ownerPath + '/versions/' + encodeURIComponent(versionNumber) + '/yank', {
          method: 'POST',
          body: JSON.stringify({ reason: reason.trim() } satisfies components['schemas']['AdminPluginActionRequest']),
          headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
        })
      }
      if (isGovernanceAction) {
        // 隐藏 / 恢复走平台入口，与技能侧 /api/v1/admin/skills/{id}/hide|unhide 同构。
        return fetchJson<MutationResponse>(adminPath + (action === 'HIDE' ? '/hide' : '/unhide'), {
          method: 'POST',
          body: JSON.stringify({ reason: reason.trim() } satisfies components['schemas']['AdminPluginActionRequest']),
          headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
        })
      }
      if (action === 'ARCHIVE') {
        return fetchJson<MutationResponse>(ownerPath + '/archive', {
          method: 'POST',
          body: JSON.stringify({ reason: reason.trim() } satisfies components['schemas']['AdminPluginActionRequest']),
          headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
        })
      }
      // 取消归档不需要填原因，与技能侧 /unarchive 一致。
      return fetchJson<MutationResponse>(ownerPath + '/unarchive', {
        method: 'POST',
        headers: getCsrfHeaders(),
      })
    },
    onSuccess: async () => {
      setFeedback(prefix + 'indexPending')
      setOpen(false)
      await Promise.all([
        client.invalidateQueries({ queryKey: versionKey }),
        client.invalidateQueries({ queryKey: ['plugins', 'owned'] }),
        client.invalidateQueries({ queryKey: pluginLabelQueryKeys.namespace(namespace) }),
        client.invalidateQueries({ queryKey: pluginLabelQueryKeys.list }),
        client.invalidateQueries({ queryKey: pluginLabelQueryKeys.detail(namespace, slug) }),
      ])
    },
  })
  const error = mutation.error instanceof ApiError
    ? mutation.error.errorCode === 'plugin.error.noInstallableVersions'
      ? prefix + 'noInstallableVersions'
      : resolvePluginError(mutation.error.errorCode).i18nKey
    : ''
  if (!commands.length && !feedback) return null

  return (
    <div className="space-y-2">
      {!!commands.length && <Button size="sm" variant="outline" onClick={() => {
        mutation.reset()
        setAction('')
        setVersionNumber('')
        setReason('')
        setOpen(true)
      }}>{t(prefix + 'manage')}</Button>}
      {feedback && <p role="status" className="text-sm text-muted-foreground">{t(feedback)}</p>}
      <Dialog open={open} onOpenChange={next => { if (!mutation.isPending) setOpen(next) }}>
        <DialogContent hideClose={mutation.isPending}>
          <DialogHeader>
            <DialogTitle>{t(prefix + 'manage')}</DialogTitle>
            <DialogDescription className="break-all">{name}</DialogDescription>
          </DialogHeader>
          <form className="space-y-4" onSubmit={event => {
            event.preventDefault()
            mutation.mutate()
          }}>
            <Select value={action} onValueChange={value => {
              const command = commands.find(candidate => candidate === value)
              if (command) setAction(command)
              mutation.reset()
              setVersionNumber('')
              setReason('')
            }} disabled={mutation.isPending}>
              <SelectTrigger aria-label={t(prefix + 'manage')}><SelectValue placeholder={t(prefix + 'chooseAction')} /></SelectTrigger>
              <SelectContent>{commands.map(command => <SelectItem key={command} value={command}>{t(prefix + command)}</SelectItem>)}</SelectContent>
            </Select>
            {isVersionAction && <>
              {versions.isPending && <p role="status">{t('common.loading')}</p>}
              {versions.isError && <p role="alert">{t(prefix + 'error')}</p>}
              {versions.isSuccess && !eligible.length && <p role="status">{t(prefix + 'noMatchingVersions')}</p>}
              {!!eligible.length && <Select value={versionNumber} onValueChange={setVersionNumber} disabled={mutation.isPending}>
                <SelectTrigger aria-label={t(prefix + 'chooseVersion')}><SelectValue placeholder={t(prefix + 'chooseVersion')} /></SelectTrigger>
                <SelectContent>{eligible.map(({ version }) => version && <SelectItem key={version} value={version}>{version}</SelectItem>)}</SelectContent>
              </Select>}
            </>}
            {!!action && action !== 'UNARCHIVE' && <label className="block space-y-2 text-sm font-medium">
              <span>{t(prefix + 'reason')}</span>
              <Textarea value={reason} onChange={event => setReason(event.target.value)} maxLength={1000}
                disabled={mutation.isPending} />
            </label>}
            {mutation.isError && <p role="alert" className="text-sm text-destructive">{t(error || prefix + 'error')}</p>}
            <DialogFooter>
              <Button type="button" variant="outline" disabled={mutation.isPending} onClick={() => setOpen(false)}>
                {t('dialog.cancel')}
              </Button>
              <Button type="submit" disabled={!action || mutation.isPending || (isVersionAction && !versionNumber)}>
                {mutation.isPending ? t('dialog.processing') : t('dialog.confirm')}
              </Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>
    </div>
  )
}

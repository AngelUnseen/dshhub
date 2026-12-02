import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { ApiError, fetchJson, getCsrfHeaders } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { useAuth } from '@/features/auth/use-auth'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/shared/ui/dialog'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'
import { Textarea } from '@/shared/ui/textarea'
import { resolvePluginError } from './plugin-error-codes'
import { pluginLabelQueryKeys } from './plugin-label-queries'

type Version = components['schemas']['PluginGovernableVersion']
type VersionReason = components['schemas']['PluginVersionYankRequest']['reasonCode']
type PluginGovernanceResult = components['schemas']['PluginGovernanceResult']
type Action = 'HIDE' | 'RESTORE' | 'YANK' | 'UNYANK' | 'REMOVE' | 'RELEASE' | 'BLOCK' | 'UNBLOCK' | 'RESCAN'

const versionReasons = ['QUALITY', 'SECURITY', 'MAINTENANCE', 'OTHER'] satisfies VersionReason[]
const prefix = 'plugin.governance.'

export function PluginGovernanceControl({ namespace, slug, name, status, canManage, canManageVersions, superAdmin }: {
  namespace: string
  slug: string
  name: string
  status: string | undefined
  canManage: boolean
  canManageVersions: boolean
  superAdmin: boolean
}) {
  const { t } = useTranslation()
  const { user } = useAuth()
  const client = useQueryClient()
  const [open, setOpen] = useState(false)
  const [reason, setReason] = useState('')
  const [reasonCode, setReasonCode] = useState<VersionReason>('QUALITY')
  const [action, setAction] = useState<Action | ''>('')
  const [versionNumber, setVersionNumber] = useState('')
  const [feedback, setFeedback] = useState<string>()
  const path = '/api/v1/plugins/' + [namespace, slug].map(encodeURIComponent).join('/')
  const versionKey = ['plugins', 'governance', namespace, slug, user?.userId] as const
  const isYankAction = action === 'YANK' || action === 'UNYANK'
  const isVersionAction = isYankAction || action === 'RESCAN'
  const needsReason = action === 'REMOVE' || action === 'RELEASE' || action === 'BLOCK' || action === 'UNBLOCK'
  const active = status !== undefined && status !== 'REMOVED' && status !== 'BLOCKED'
  const commands: Action[] = []
  if (canManage && (status === 'LISTED' || status === 'PENDING')) commands.push('HIDE')
  if (canManage && status === 'HIDDEN') commands.push('RESTORE')
  if (canManageVersions && active) commands.push('YANK', 'UNYANK')
  if (canManage && active && status !== 'DRAFT') commands.push('RESCAN')
  if (canManage && status && status !== 'REMOVED') commands.push('REMOVE')
  if (superAdmin && active) commands.push('BLOCK')
  if (superAdmin && status === 'BLOCKED') commands.push('UNBLOCK')
  if (superAdmin && status === 'REMOVED') commands.push('RELEASE', 'UNBLOCK')
  const versions = useQuery({
    queryKey: versionKey,
    queryFn: ({ signal }) => fetchJson<Version[]>(path + '/governance/versions', { signal }),
    enabled: open && isVersionAction,
  })
  const eligible = versions.data?.filter(version => version.version
    && (action === 'RESCAN' || version.status === (action === 'YANK' ? 'LISTED' : 'YANKED'))) ?? []
  const mutation = useMutation({
    mutationFn: async () => {
      if (action === 'RESCAN') {
        await fetchJson<components['schemas']['ApiResponseVoid']['data']>(path + '/versions/' + encodeURIComponent(versionNumber) + '/rescan', {
          method: 'POST', headers: getCsrfHeaders(),
        })
        return undefined
      }
      let endpoint = '/lifecycle'
      let body: object = { action } satisfies { action: Action | '' }
      if (isVersionAction) {
        endpoint = '/versions/' + encodeURIComponent(versionNumber) + '/yank'
        body = { action, reasonCode } satisfies components['schemas']['PluginVersionYankRequest']
      } else if (action === 'REMOVE' || action === 'RELEASE') {
        endpoint = action === 'REMOVE' ? '/delete' : '/release-name'
        body = { reason: reason.trim() } satisfies components['schemas']['PluginGovernanceReasonRequest']
      } else if (action === 'BLOCK' || action === 'UNBLOCK') {
        endpoint = '/blacklist'
        body = { action, reason: reason.trim() } satisfies components['schemas']['PluginBlacklistRequest']
      } else if (action === 'HIDE' || action === 'RESTORE') {
        body = { action } satisfies components['schemas']['PluginLifecycleRequest']
      }
      return fetchJson<PluginGovernanceResult | components['schemas']['PluginNameReleaseResult']>(path + endpoint, {
        method: 'POST', body: JSON.stringify(body), headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      })
    },
    onSuccess: async (result) => {
      setFeedback(action === 'RESCAN' ? 'plugin.scanGovernance.queued' : action === 'YANK' && result && 'noInstallableVersions' in result && result.noInstallableVersions
        ? prefix + 'noInstallableVersions' : prefix + 'indexPending')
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
    ? mutation.error.status === 429 ? 'plugin.scanGovernance.rateLimit'
      : mutation.error.errorCode === 'plugin.error.noInstallableVersions'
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
        setReasonCode('QUALITY')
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
              <SelectContent>{commands.map(command => <SelectItem key={command} value={command}>{t(command === 'RESCAN' ? 'plugin.scanGovernance.rescan' : prefix + command)}</SelectItem>)}</SelectContent>
            </Select>
            {isVersionAction && <>
              {versions.isPending && <p role="status">{t('common.loading')}</p>}
              {versions.isError && <p role="alert">{t(prefix + 'error')}</p>}
              {versions.isSuccess && !eligible.length && <p role="status">{t(prefix + 'noMatchingVersions')}</p>}
              {!!eligible.length && <Select value={versionNumber} onValueChange={setVersionNumber} disabled={mutation.isPending}>
                <SelectTrigger aria-label={t(prefix + 'chooseVersion')}><SelectValue placeholder={t(prefix + 'chooseVersion')} /></SelectTrigger>
                <SelectContent>{eligible.map(({ version }) => version && <SelectItem key={version} value={version}>{version}</SelectItem>)}</SelectContent>
              </Select>}
              {isYankAction && <Select value={reasonCode} onValueChange={value => {
                const code = versionReasons.find(candidate => candidate === value)
                if (code) setReasonCode(code)
              }} disabled={mutation.isPending}>
                <SelectTrigger aria-label={t(prefix + 'reason')}><SelectValue /></SelectTrigger>
                <SelectContent>{versionReasons.map(code => <SelectItem value={code} key={code}>{t(prefix + code)}</SelectItem>)}</SelectContent>
              </Select>}
            </>}
            {needsReason && <label className="block space-y-2 text-sm font-medium">
              <span>{t(prefix + 'reason')}</span>
              <Textarea value={reason} onChange={event => setReason(event.target.value)} required
                minLength={4} maxLength={1000} disabled={mutation.isPending} />
            </label>}
            {mutation.isError && <p role="alert" className="text-sm text-destructive">{t(error || prefix + 'error')}</p>}
            <DialogFooter>
              <Button type="button" variant="outline" disabled={mutation.isPending} onClick={() => setOpen(false)}>
                {t('dialog.cancel')}
              </Button>
              <Button type="submit" disabled={!action || mutation.isPending || (isVersionAction && !versionNumber)
                || (needsReason && reason.trim().length < 4)}>
                {mutation.isPending ? t('dialog.processing') : t('dialog.confirm')}
              </Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>
    </div>
  )
}

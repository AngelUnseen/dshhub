import { useState } from 'react'
import { useMutation } from '@tanstack/react-query'
import { useLocation, useNavigate } from '@tanstack/react-router'
import { Flag } from 'lucide-react'
import { useTranslation } from 'react-i18next'
import { fetchJson } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle, DialogTrigger } from '@/shared/ui/dialog'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'
import { Textarea } from '@/shared/ui/textarea'

type ReportRequest = components['schemas']['PluginReportSubmitRequest']

const reasons = ['misleading', 'malicious', 'license', 'spam', 'other'] as const satisfies readonly ReportRequest['reasonCode'][]

export function PluginReportDialog({ namespace, slug, authenticated }: {
  namespace: string
  slug: string
  authenticated: boolean
}) {
  const { t } = useTranslation()
  const navigate = useNavigate()
  const location = useLocation()
  const [open, setOpen] = useState(false)
  const [reason, setReason] = useState<ReportRequest['reasonCode'] | ''>('')
  const [details, setDetails] = useState('')
  const isValid = Boolean(reason) && (reason !== 'other' || Boolean(details.trim()))
  const submit = useMutation({
    mutationFn: (request: ReportRequest) => fetchJson<components['schemas']['PluginReportSubmitResponse']>(
      `/api/v1/plugins/${encodeURIComponent(namespace)}/${encodeURIComponent(slug)}/report`,
      { method: 'POST', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(request) },
    ),
  })

  function changeOpen(next: boolean) {
    if (submit.isPending) return
    setOpen(next)
    if (!next) {
      setReason('')
      setDetails('')
      submit.reset()
    }
  }

  if (!authenticated) {
    return (
      <Button size="sm" variant="ghost" onClick={() => void navigate({
        to: '/login', search: { returnTo: `${location.pathname}${location.searchStr}${location.hash}` },
      })}>
        <Flag aria-hidden="true" /> {t('plugin.report.open')}
      </Button>
    )
  }
  return (
    <Dialog open={open} onOpenChange={changeOpen}>
      <DialogTrigger asChild>
        <Button size="sm" variant="ghost"><Flag aria-hidden="true" /> {t('plugin.report.open')}</Button>
      </DialogTrigger>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>{t('plugin.report.title')}</DialogTitle>
          <DialogDescription>{t('plugin.report.description')}</DialogDescription>
        </DialogHeader>
        {submit.isSuccess ? (
          <p role="status">{t('plugin.report.received')}</p>
        ) : (
          <form className="space-y-4" onSubmit={event => {
            event.preventDefault()
            if (reason && isValid && !submit.isPending) {
              submit.mutate({ reasonCode: reason, details: details.trim() || undefined })
            }
          }}>
            <Select value={reason} onValueChange={value => setReason(reasons.find(code => code === value) ?? '')}
              disabled={submit.isPending}>
              <SelectTrigger aria-label={t('plugin.report.reason')}>
                <SelectValue placeholder={t('plugin.report.reason')} />
              </SelectTrigger>
              <SelectContent>
                {reasons.map(code => <SelectItem key={code} value={code}>{t(`plugin.report.reasons.${code}`)}</SelectItem>)}
              </SelectContent>
            </Select>
            <Textarea aria-label={t('plugin.report.details')} placeholder={t('plugin.report.details')}
              maxLength={2000} required={reason === 'other'} disabled={submit.isPending}
              value={details} onChange={event => setDetails(event.target.value)} />
            {submit.isError && <p role="alert">{t('plugin.report.submitFailed')}</p>}
            <DialogFooter>
              <Button type="submit" disabled={!isValid || submit.isPending}>
                {t('skillDetail.submitReport')}
              </Button>
            </DialogFooter>
          </form>
        )}
      </DialogContent>
    </Dialog>
  )
}

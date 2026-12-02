import { useState } from 'react'
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { buildApiUrl, fetchJson, getCsrfHeaders } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { useAuth } from '@/features/auth/use-auth'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/shared/ui/dialog'
import { Textarea } from '@/shared/ui/textarea'

type ScanSummary = components['schemas']['ScanGovernanceSummary']

const path = '/api/v1/plugins'
const prefix = 'plugin.scanGovernance.'
const upstream = 'https://github.com/liuwenji007/dsh-trust-check/issues/new'

function ScanFinding({ summary }: { summary: ScanSummary }) {
  const { t } = useTranslation()
  if (summary.verdict !== 'red' || summary.reportId == null) return null
  const reportUrl = buildApiUrl(path + '/scan-reports/' + summary.reportId)
  const issue = new URL(upstream)
  issue.searchParams.set('body', t(prefix + 'issueBody', { version: summary.toolVersion ?? '—' }))
  return (
    <div className="space-y-1 text-sm">
      <p className="font-medium break-all">{summary.packageName}@{summary.version}</p>
      <p>{t(prefix + (summary.waived ? 'waived' : summary.waiverRevoked ? 'revoked' : 'red'))}</p>
      {summary.waived && summary.waiverReason && <p className="whitespace-pre-wrap break-words">{summary.waiverReason}</p>}
      <p className="text-muted-foreground">{t(prefix + 'scanner', { version: summary.toolVersion ?? '—' })}</p>
      <div className="flex flex-wrap gap-3">
        <a href={reportUrl} target="_blank" rel="noreferrer" className="underline">{t(prefix + 'evidence')}</a>
        <a href={issue.toString()} target="_blank" rel="noreferrer" className="underline">{t(prefix + 'falsePositive')}</a>
      </div>
    </div>
  )
}

export function PluginSubmissionScan({ submissionId, poll = false }: { submissionId?: number | null; poll?: boolean }) {
  const { user } = useAuth()
  const summary = useQuery({
    queryKey: ['plugin-scan-governance', user?.userId, submissionId],
    queryFn: ({ signal }) => fetchJson<ScanSummary>(path + '/submissions/' + submissionId + '/scan-governance', { signal }),
    enabled: submissionId != null,
    refetchInterval: poll ? 5000 : false,
  })
  return summary.data ? <ScanFinding summary={summary.data} /> : null
}

export function PluginScanGovernanceList({ platformAdmin }: { platformAdmin: boolean }) {
  const { t } = useTranslation()
  const { user } = useAuth()
  const client = useQueryClient()
  const [selected, setSelected] = useState<ScanSummary>()
  const [reason, setReason] = useState('')
  const queryKey = ['plugin-scan-governance', user?.userId, 'list', platformAdmin] as const
  const reports = useInfiniteQuery({
    queryKey,
    initialPageParam: null as number | null,
    queryFn: ({ pageParam, signal }) => fetchJson<ScanSummary[]>(
      path + (platformAdmin ? '/scan-governance' : '/submissions/scan-governance')
        + (pageParam == null ? '' : '?' + new URLSearchParams({ beforeReportId: String(pageParam) })),
      { signal },
    ),
    getNextPageParam: page => page.length === 50 ? page.at(-1)?.reportId ?? undefined : undefined,
    enabled: user != null,
  })
  const waiver = useMutation({
    mutationFn: (item: ScanSummary) => fetchJson<components['schemas']['WaiverResult']>(path + '/scan-reports/' + item.reportId + '/waiver', {
      method: 'POST',
      headers: getCsrfHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ waived: !item.waived, reason: reason.trim() } satisfies components['schemas']['WaiverRequest']),
    }),
    onSuccess: async () => {
      setSelected(undefined)
      await Promise.all([
        client.invalidateQueries({ queryKey: ['plugin-scan-governance'] }),
        client.invalidateQueries({ queryKey: ['plugins'] }),
      ])
    },
  })
  const rows = reports.data?.pages.flat() ?? []
  if (!rows.length && !reports.isError) return null
  return (
    <section className="space-y-3" aria-labelledby="plugin-scan-governance-title">
      <h2 id="plugin-scan-governance-title" className="text-lg font-semibold">{t(prefix + 'title')}</h2>
      {reports.isError && <p role="alert">{t(prefix + 'failed')}</p>}
      <ul className="divide-y divide-border">
        {rows.map(item => (
          <li className="flex flex-wrap items-start justify-between gap-3 py-3" key={item.reportId}>
            <ScanFinding summary={item} />
            {platformAdmin && item.reportId != null && !item.waiverRevoked && <Button variant="outline" size="sm" onClick={() => {
              waiver.reset()
              setReason('')
              setSelected(item)
            }}>{t(prefix + (item.waived ? 'revoke' : 'grant'))}</Button>}
          </li>
        ))}
      </ul>
      {reports.hasNextPage && (
        <Button variant="outline" disabled={reports.isFetchingNextPage} onClick={() => void reports.fetchNextPage()}>
          {t('plugin.pages.more')}
        </Button>
      )}
      <Dialog open={selected != null} onOpenChange={open => { if (!open && !waiver.isPending) setSelected(undefined) }}>
        <DialogContent hideClose={waiver.isPending}>
          <DialogHeader>
            <DialogTitle>{t(prefix + (selected?.waived ? 'revoke' : 'grant'))}</DialogTitle>
            <DialogDescription className="break-all">{selected?.packageName}@{selected?.version}</DialogDescription>
          </DialogHeader>
          <form className="space-y-3" onSubmit={event => {
            event.preventDefault()
            if (selected && reason.trim().length >= 4) waiver.mutate(selected)
          }}>
            <label className="block space-y-2">
              <span>{t(prefix + 'reason')}</span>
              <Textarea value={reason} onChange={event => setReason(event.target.value)}
                required minLength={4} maxLength={1000} disabled={waiver.isPending} />
            </label>
            {waiver.isError && <p role="alert" className="text-destructive">{t(prefix + 'failed')}</p>}
            <DialogFooter>
              <Button type="button" variant="outline" disabled={waiver.isPending} onClick={() => setSelected(undefined)}>
                {t('dialog.cancel')}
              </Button>
              <Button type="submit" disabled={reason.trim().length < 4 || waiver.isPending}>{t('dialog.confirm')}</Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>
    </section>
  )
}

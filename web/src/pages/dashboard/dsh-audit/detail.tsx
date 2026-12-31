import { AttachmentProvider, UnlinkedFiles } from './attachments'
import { useMemo, useState } from 'react'
import { Link, useParams } from '@tanstack/react-router'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { ArrowLeft, Copy } from 'lucide-react'
import { useAuth } from '@/features/auth/use-auth'
import { useCopyToClipboard } from '@/shared/lib/clipboard'
import { Button } from '@/shared/ui/button'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui/tabs'
import { base, reparse, useAuditKey, useAuditRead, type Schema } from './api'
import { ownerName, date, DownloadLink, duration, Feedback, num, State, timestamp, useLabels } from './common'
import { ChatView } from './conversation'
import { buildSnapshot } from './trajectory-snapshot-builder'
import { TrajectoryView } from './trajectory'

type Detail = Schema['DshSessionDetailResponse']

function Header({ item, path }: { item: Detail; path: string }) {
  const t = useLabels()
  const [copied, copy] = useCopyToClipboard()
  const [copyError, setCopyError] = useState(false)
  const parsed = item.parseStatus === 'PARSED'
  const values = {
    id: item.sessionId,
    owner: ownerName(item),
    version: item.dshApplicationVersion,
    tokens: parsed && item.totalTokens != null ? num(item.totalTokens) + ' ' + t('unit') : '—',
    duration: parsed ? duration(item.durationMs, t) : '—',
    interval: item.firstTurnStartAt
      ? date(item.firstTurnStartAt) +
        (parsed && item.lastTurnEndAt ? ' → ' + timestamp(item.lastTurnEndAt, item.firstTurnStartAt) : '')
      : '—',
    received: timestamp(item.sessionReceivedAt),
  }
  return (
    <>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex min-w-0 flex-wrap items-center gap-2">
          <h1 className="break-all text-xl font-semibold sm:text-2xl" title={!item.title ? t('fallback') : undefined}>
            {item.displayTitle || item.sessionId}
          </h1>
          <State status={item.parseStatus} />
          {!item.title && <span className="text-xs text-muted-foreground">{t('fallback')}</span>}
        </div>
        <div className="flex flex-wrap gap-2">
          <Button
            variant="outline"
            disabled={!item.sessionId}
            onClick={async () => {
              setCopyError(false)
              try {
                await copy(item.sessionId ?? '')
              } catch {
                setCopyError(true)
              }
            }}
          >
            <Copy size={14} />
            {t(copied ? 'copied' : 'copy')}
          </Button>
          {item.archiveAvailable ? <DownloadLink path={path} /> : <Button disabled>{t('unavailable')}</Button>}
        </div>
      </div>
      {copyError && <div role="alert">{t('copyError')}</div>}
      <dl className="grid grid-cols-2 gap-px overflow-hidden rounded-xl border bg-border/60 text-[13px] min-[901px]:grid-cols-4">
        {Object.entries(values).map(([key, value]) => (
          <div key={key} className={key === 'interval' ? 'col-span-2 min-h-[62px] min-w-0 bg-card px-4 py-3' : 'min-h-[62px] min-w-0 bg-card px-4 py-3'}>
            <dt className="mb-0.5 text-xs text-muted-foreground">{t(key)}</dt>
            <dd className={key === 'id' ? 'break-all font-mono text-xs' : 'break-words font-medium [overflow-wrap:anywhere]'}>
              {value || '—'}
            </dd>
          </div>
        ))}
      </dl>
    </>
  )
}

function Session({ path }: { path: string }) {
  const t = useLabels()
  const { hasRole } = useAuth(false)
  const key = useAuditKey()
  const client = useQueryClient()
  const query = useAuditRead<Detail>(path)
  const item = query.data
  const parsed = item?.parseStatus === 'PARSED'
  const stream = useAuditRead<Schema['DshEventStreamResponse']>(path + '/event-stream', parsed)
  const snapshot = useMemo(() => stream.data?.events && buildSnapshot(stream.data.events), [stream.data])
  const mutation = useMutation({
    mutationFn: () => reparse(path),
    onSuccess: () => client.invalidateQueries({ queryKey: key }),
  })
  if (query.isError || !item) return <Feedback error={query.error} retry={() => query.refetch()} />
  const blocked =
    item.parseStatus === 'FAILED' ? (
      <div className="space-y-4 rounded-xl border p-6 text-center">
        <p role="alert" className="break-all text-destructive">
          {item.parseError || t('FAILED')}
        </p>
        {hasRole('SUPER_ADMIN') && item.archiveAvailable && (
          <Button disabled={mutation.isPending} onClick={() => mutation.mutate()}>
            {t(mutation.isPending ? 'reading' : 'reparse')}
          </Button>
        )}
        {mutation.isError && <p role="alert">{t('error')}</p>}
      </div>
    ) : (
      <div role="status" className="space-x-3 py-6 text-center">
        {t('PENDING')}
        <Button variant="outline" disabled={query.isFetching} onClick={() => query.refetch()}>
          {t('retry')}
        </Button>
      </div>
    )
  const pending = parsed ? <Feedback parsing error={stream.error} retry={() => stream.refetch()} /> : blocked
  return (
    <>
      <Header item={item} path={path} />
      <AttachmentProvider path={path} stream={stream.data} turns={snapshot?.turns}>
        <Tabs defaultValue="conversation">
          <TabsList className="w-full justify-start gap-7 overflow-x-auto [&>button[aria-selected=true]]:border-info [&>button[aria-selected=true]]:text-info">
            {['conversation', 'trajectory'].map((tab) => (
              <TabsTrigger key={tab} value={tab}>
                {t(tab)}
              </TabsTrigger>
            ))}
          </TabsList>
          <TabsContent value="conversation">{snapshot ? <><ChatView snapshot={snapshot} /><UnlinkedFiles /></> : pending}</TabsContent>
          <TabsContent value="trajectory">{snapshot ? <TrajectoryView turns={snapshot.turns} /> : pending}</TabsContent>
        </Tabs>
      </AttachmentProvider>
    </>
  )
}

export function DshAuditDetail() {
  const { id } = useParams({ from: '/dashboard/dsh-audit/$id' })
  const t = useLabels()
  return (
    <div className="min-w-0 space-y-4">
      <Link
        to="/dashboard/dsh-audit"
        className="inline-flex items-center gap-1 text-sm text-muted-foreground hover:text-foreground"
      >
        <ArrowLeft size={14} />
        {t('back')}
      </Link>
      {/^[1-9]\d*$/.test(id) ? <Session key={id} path={base + '/' + id} /> : <div role="alert">{t('missing')}</div>}
    </div>
  )
}

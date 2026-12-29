import { useMemo, useState } from 'react'
import { Link, useParams } from '@tanstack/react-router'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { ArrowLeft, Copy } from 'lucide-react'
import { useAuth } from '@/features/auth/use-auth'
import { useCopyToClipboard } from '@/shared/lib/clipboard'
import { Button } from '@/shared/ui/button'
import { Table, TableBody, TableCell, TableRow } from '@/shared/ui/table'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui/tabs'
import { base, reparse, useAuditKey, useAuditRead, type Attachments, type Schema } from './api'
import { Columns, date, DownloadLink, duration, Feedback, num, Pages, State, timestamp, useLabels } from './common'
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
    owner: item.userName ? item.userName + ' (' + item.userId + ')' : item.userId,
    version: item.dshApplicationVersion,
    interval: item.firstTurnStartAt
      ? date(item.firstTurnStartAt) +
        (parsed && item.lastTurnEndAt ? ' → ' + timestamp(item.lastTurnEndAt, item.firstTurnStartAt) : '')
      : '—',
    duration: parsed ? duration(item.durationMs) : '—',
    received: timestamp(item.sessionReceivedAt),
    tokens: parsed && item.totalTokens != null ? num(item.totalTokens) + ' ' + t('unit') : '—',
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
          <div key={key} className="min-h-[62px] min-w-0 bg-card px-4 py-3 last:col-span-2">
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

function Files({
  data,
  path,
  page,
  change,
}: {
  data: Attachments
  path: string
  page: number
  change: (n: number) => void
}) {
  const t = useLabels()
  return (
    <div className="space-y-3">
      {data.attachmentsMissing && (
        <p role="status" className="rounded-lg bg-warning/10 p-3 text-sm text-warning">
          {t('missingFiles')}
        </p>
      )}
      <div className="overflow-hidden rounded-xl border">
        <Table className="min-w-[720px]">
          <Columns names={['file', 'kind', 'mime', 'size', 'sha', 'actions']} />
          <TableBody>
            {data.items?.map((file) => (
              <TableRow key={file.entryPath}>
                <TableCell className="max-w-64 truncate" title={file.entryPath}>
                  {file.fileName}
                  <div className="truncate font-mono text-xs text-muted-foreground">{file.entryPath}</div>
                </TableCell>
                <TableCell>{t(file.kind === 'MEDIA' ? 'media' : 'document')}</TableCell>
                <TableCell className="font-mono text-xs">{file.mediaType || '—'}</TableCell>
                <TableCell className="whitespace-nowrap">
                  {file.sizeBytes < 1024 ? file.sizeBytes + ' B' : +(file.sizeBytes / 1024).toFixed(1) + ' KB'}
                </TableCell>
                <TableCell title={file.sha256} className="font-mono text-xs">
                  {file.sha256 ? file.sha256.slice(0, 12) + '…' : '—'}
                </TableCell>
                <TableCell className="text-right">
                  <DownloadLink path={path} entry={file.entryPath} />
                </TableCell>
              </TableRow>
            ))}
            {!data.items?.length && (
              <TableRow>
                <TableCell className="h-24 text-center text-muted-foreground" colSpan={6}>
                  {t('empty')}
                </TableCell>
              </TableRow>
            )}
          </TableBody>
        </Table>
      </div>
      <Pages page={page} total={data.total} change={change} />
    </div>
  )
}

function Session({ path }: { path: string }) {
  const t = useLabels()
  const { hasRole } = useAuth(false)
  const key = useAuditKey()
  const client = useQueryClient()
  const query = useAuditRead<Detail>(path)
  const item = query.data
  const [page, change] = useState(0)
  const parsed = item?.parseStatus === 'PARSED'
  const files = useAuditRead<Attachments>(path + '/attachments?page=' + page + '&size=20', parsed)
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
      <Tabs defaultValue="conversation">
        <TabsList className="w-full justify-start gap-7 overflow-x-auto [&>button[aria-selected=true]]:border-info [&>button[aria-selected=true]]:text-info">
          {['conversation', 'trajectory', 'attachments'].map((tab) => (
            <TabsTrigger key={tab} value={tab}>
              {t(tab)}
              {tab === 'attachments' && files.data?.total != null && (
                <small className="ml-1">{files.data.total}</small>
              )}
            </TabsTrigger>
          ))}
        </TabsList>
        <TabsContent value="conversation">{snapshot ? <ChatView snapshot={snapshot} /> : pending}</TabsContent>
        <TabsContent value="trajectory">{snapshot ? <TrajectoryView turns={snapshot.turns} /> : pending}</TabsContent>
        <TabsContent value="attachments">
          {!parsed ? (
            blocked
          ) : files.data ? (
            <Files path={path} data={files.data} page={page} change={change} />
          ) : (
            <Feedback parsing error={files.error} retry={() => files.refetch()} />
          )}
        </TabsContent>
      </Tabs>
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

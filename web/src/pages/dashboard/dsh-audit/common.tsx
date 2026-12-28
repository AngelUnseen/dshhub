import { useTranslation } from 'react-i18next'
import { Check, X, Download } from 'lucide-react'
import { ApiError, buildApiUrl } from '@/api/client'
import { Button, buttonVariants } from '@/shared/ui/button'
import { TableHead, TableHeader, TableRow } from '@/shared/ui/table'
import { Pagination } from '@/shared/components/pagination'
import { toLocalDateTimeInputValue } from '@/shared/lib/date-time'
import { cn } from '@/shared/lib/utils'
import type { Usage } from './api'

export function useLabels() {
  return useTranslation(undefined, { keyPrefix: 'dshAudit' }).t
}
export function date(value?: string) {
  return value ? toLocalDateTimeInputValue(value).replace('T', ' ') : '—'
}

export function timestamp(value?: string, start?: string) {
  if (!value) return '—'
  const local = date(value)
  const sameDay = start && date(start).slice(0, 10) === local.slice(0, 10)
  return (sameDay ? local.slice(11) : local) + ':' + String(new Date(value).getSeconds()).padStart(2, '0')
}
export function duration(ms?: number) {
  if (!ms || ms < 0) return '—'
  if (ms < 1000) return ms + ' ms'
  return (ms >= 60000 ? Math.floor(ms / 60000) + ' min ' : '') + +((ms % 60000) / 1000).toFixed(2) + ' s'
}
export function num(value?: number) {
  return value?.toLocaleString() ?? '—'
}

export function State({ status }: { status?: string }) {
  const t = useLabels()
  const ok = status === 'PARSED'
  const failed = status === 'FAILED'
  return (
    <span
      className={cn(
        'inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-md px-2 py-1 text-xs',
        ok
          ? 'bg-success/10 text-success'
          : failed
            ? 'bg-destructive/10 text-destructive'
            : 'bg-muted text-muted-foreground',
      )}
    >
      {ok ? <Check size={13} /> : failed && <X size={13} />}
      {t(ok ? 'PARSED' : failed ? 'FAILED' : 'PENDING')}
    </span>
  )
}

export function Feedback({ error, retry, parsing }: { error?: unknown; retry: () => void; parsing?: boolean }) {
  const t = useLabels()
  const code = error instanceof ApiError ? error.status : 0
  if (!error)
    return (
      <div role="status" className="space-y-3 py-6 text-center text-sm text-muted-foreground">
        {t(parsing ? 'reading' : 'loading')}
        {[1, 2, 3].map((n) => (
          <div key={n} className="h-12 animate-shimmer rounded-lg bg-muted" />
        ))}
      </div>
    )
  return (
    <div role="alert" className="space-x-3 py-6 text-center text-sm">
      <span>{t(code === 403 ? 'forbidden' : code === 404 ? 'missing' : code === 429 ? 'limited' : 'error')}</span>
      {code !== 403 && (
        <Button variant="outline" size="sm" onClick={retry}>
          {t('retry')}
        </Button>
      )}
    </div>
  )
}

export function Columns({ names }: { names: string[] }) {
  const t = useLabels()
  return (
    <TableHeader className="bg-muted">
      <TableRow>
        {names.map((name) => (
          <TableHead key={name} className="h-10 whitespace-nowrap px-3 py-0 text-xs last:text-right">
            {t(name)}
          </TableHead>
        ))}
      </TableRow>
    </TableHeader>
  )
}

export function Pages({ page, total = 0, change }: { page: number; total?: number; change: (n: number) => void }) {
  const t = useLabels()
  if (!total) return null
  return (
    <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground">
      {t('range', { start: page * 20 + 1, end: Math.min(total, (page + 1) * 20), total })}
      <Pagination compact page={page} totalPages={Math.ceil(total / 20)} onPageChange={change} />
    </div>
  )
}

export function DownloadLink({ path, entry }: { path: string; entry?: string }) {
  const t = useLabels()
  const url = path + (entry ? '/attachments/download?' + new URLSearchParams({ entryPath: entry }) : '/archive')
  return (
    <a download href={buildApiUrl(url)} className={buttonVariants(entry ? { variant: 'outline', size: 'sm' } : {})}>
      <Download size={14} />
      {t(entry ? 'download' : 'archive')}
    </a>
  )
}

export function Metrics({ values }: { values: Record<string, string | number | undefined> }) {
  const t = useLabels()
  return (
    <dl className="grid grid-cols-2 gap-2 rounded-lg bg-muted/50 p-3 text-xs sm:grid-cols-3">
      {Object.entries(values).map(([key, value]) => (
        <div key={key}>
          <dt className="text-muted-foreground">{t(key)}</dt>
          <dd className="break-words font-medium tabular-nums">{value ?? t('unrecorded')}</dd>
        </div>
      ))}
    </dl>
  )
}

export function Tokens({ usage }: { usage?: Usage }) {
  const t = useLabels()
  if (!usage?.totalTokens) return <span>{t('unrecorded')}</span>
  return (
    <Metrics
      values={{
        input: num(usage.uncachedInputTokens),
        cacheRead: num(usage.cacheReadTokens),
        cacheWrite: num(usage.cacheWriteTokens),
        output: num(usage.outputTokens),
        reasoning: num(usage.reasoningTokens),
        tokens: num(usage.totalTokens),
      }}
    />
  )
}

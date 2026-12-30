import { useTranslation } from 'react-i18next'
import { Check, X, Download } from 'lucide-react'
import { ApiError, buildApiUrl } from '@/api/client'
import { Button, buttonVariants } from '@/shared/ui/button'
import { TableHead, TableHeader, TableRow } from '@/shared/ui/table'
import { toLocalDateTimeInputValue } from '@/shared/lib/date-time'
import { cn } from '@/shared/lib/utils'
import type { Usage } from './api'

export function ownerName({ userName, userId }: { userName?: string; userId?: string }) {
  const name = userName?.trim()
  return name && name !== userId ? name : '—'
}

export function useLabels() {
  return useTranslation(undefined, { keyPrefix: 'dshAudit' }).t
}
export function date(value?: string) {
  return value ? toLocalDateTimeInputValue(value).replace('T', ' ') : '—'
}
/** 日期与时刻各自不折行，窄屏下只允许在两者之间的空格处换行。 */
export function DateTime({ value }: { value?: string }) {
  const text = date(value)
  const [day, time] = text.split(' ')
  if (!time) return <>{text}</>
  return (
    <>
      <span className="inline-block whitespace-nowrap">{day}</span>{' '}
      <span className="inline-block whitespace-nowrap">{time}</span>
    </>
  )
}

export function timestamp(value?: string, start?: string) {
  if (!value) return '—'
  const local = date(value)
  const sameDay = start && date(start).slice(0, 10) === local.slice(0, 10)
  return (sameDay ? local.slice(11) : local) + ':' + String(new Date(value).getSeconds()).padStart(2, '0')
}
export function duration(ms: number | undefined, t: ReturnType<typeof useLabels>) {
  if (ms == null || !Number.isFinite(ms) || ms < 0) return '—'
  const unit = (key: 'milliseconds' | 'seconds' | 'minutes' | 'hours' | 'days' | 'months', value: string | number) =>
    t(key, { value })
  if (ms < 1000) return unit('milliseconds', Math.round(ms).toLocaleString())
  if (ms < 60_000) return unit('seconds', +(ms / 1000).toFixed(ms < 10_000 ? 2 : 1))
  const totalSeconds = Math.round(ms / 1000)
  if (totalSeconds < 3600) {
    const minutes = Math.floor(totalSeconds / 60)
    const seconds = totalSeconds % 60
    return seconds ? `${unit('minutes', minutes)} ${unit('seconds', seconds)}` : unit('minutes', minutes)
  }
  const totalMinutes = Math.round(totalSeconds / 60)
  if (totalMinutes < 1440) {
    const hours = Math.floor(totalMinutes / 60)
    const minutes = totalMinutes % 60
    return minutes ? `${unit('hours', hours)} ${unit('minutes', minutes)}` : unit('hours', hours)
  }
  const totalHours = Math.round(totalSeconds / 3600)
  if (totalHours < 720) {
    const days = Math.floor(totalHours / 24)
    const hours = totalHours % 24
    return hours ? `${unit('days', days)} ${unit('hours', hours)}` : unit('days', days)
  }
  const totalDays = Math.round(totalHours / 24)
  const months = Math.floor(totalDays / 30)
  const days = totalDays % 30
  return days ? `${unit('months', months)} ${unit('days', days)}` : unit('months', months)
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
          <TableHead key={name} className="h-10 whitespace-nowrap px-2 py-0 text-xs last:text-right xl:px-3">
            {t(name)}
          </TableHead>
        ))}
      </TableRow>
    </TableHeader>
  )
}

export function Pages({ page, total = 0, change }: { page: number; total?: number; change: (n: number) => void }) {
  const t = useLabels()
  const { t: label } = useTranslation()
  const count = Math.ceil(total / 20)
  if (!total) return null
  return (
    <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground">
      {t('range', { start: page * 20 + 1, end: Math.min(total, (page + 1) * 20), total })}
      <nav aria-label={label('pagination.label')} className="flex flex-wrap items-center gap-1.5">
        <span aria-live="polite">{label('pagination.pageIndicator', { page: page + 1, total: count })}</span>
        <Button size="sm" variant="outline" disabled={!page} onClick={() => change(page - 1)}>{label('pagination.prev')}</Button>
        <Button size="sm" variant="outline" disabled={page + 1 >= count} onClick={() => change(page + 1)}>{label('pagination.next')}</Button>
      </nav>
    </div>
  )
}

export function DownloadLink({ path, entry }: { path: string; entry?: string }) {
  const t = useLabels()
  const url = path + (entry ? '/attachments/download?' + new URLSearchParams({ entryPath: entry }) : '/archive')
  return (
    <a download href={buildApiUrl(url)} className={buttonVariants(entry ? { variant: 'outline', size: 'xs' } : {})}>
      <Download size={14} />
      {t(entry ? 'download' : 'archive')}
    </a>
  )
}

export function Metrics({ values }: { values: Record<string, string | number | undefined> }) {
  const t = useLabels()
  return (
    <dl className="space-y-1 text-xs">
      {Object.entries(values).map(([key, value]) => (
        <div key={key} className="flex items-baseline justify-between gap-3 leading-5">
          <dt className="text-muted-foreground">{t(key)}</dt>
          <dd className="min-w-0 break-words text-right font-medium tabular-nums text-foreground">{value ?? t('unrecorded')}</dd>
        </div>
      ))}
    </dl>
  )
}

export function Tokens({ usage }: { usage?: Usage }) {
  const t = useLabels()
  if (usage?.totalTokens == null) return <span>{t('unrecorded')}</span>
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

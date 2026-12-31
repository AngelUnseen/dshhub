import { useState, type ReactNode } from 'react'
import * as Popover from '@radix-ui/react-popover'
import { useInfiniteQuery } from '@tanstack/react-query'
import { ChevronDown, RotateCcw, Search } from 'lucide-react'
import { fetchUserOptions } from '@/api/user-options'
import { useDebounce } from '@/shared/hooks/use-debounce'
import { getPortalContainer } from '@/shared/lib/portal-container'
import { Button } from '@/shared/ui/button'
import { Input } from '@/shared/ui/input'
import { Select, SelectTrigger, SelectValue, SelectContent, SelectItem } from '@/shared/ui/select'
import { readOptions, useAuditKey, type Filter } from './api'
import { ownerName, Feedback, useLabels } from './common'

type Range = { preset: string; start?: string; end?: string }
const all = { preset: 'anyTime' }

export function bounds({ preset, start, end }: Range, now = new Date()): Filter {
  if (preset === 'anyTime') return {}
  if (preset === 'custom')
    return {
      sessionStartFrom: start ? new Date(start).toISOString() : undefined,
      sessionStartTo: end ? new Date(end).toISOString() : undefined,
    }
  const from = new Date(now)
  if (preset === 'today') from.setHours(0, 0, 0, 0)
  else from.setTime(now.getTime() - (preset === 'hour' ? 1 : preset === 'day' ? 24 : 168) * 3600000)
  return { sessionStartFrom: from.toISOString(), sessionStartTo: now.toISOString() }
}

function Picker({ label, children }: { label: string; children: ReactNode }) {
  return (
    <Popover.Root>
      <Popover.Trigger asChild>
        <Button type="button" variant="outline" className="min-w-32 max-w-full justify-between">
          <span className="truncate">{label}</span>
          <ChevronDown size={14} />
        </Button>
      </Popover.Trigger>
      <Popover.Portal container={getPortalContainer()}>
        <Popover.Content
          align="start"
          collisionPadding={12}
          sideOffset={5}
          aria-label={label}
          className="z-50 grid max-h-[var(--radix-popover-content-available-height)] w-72 max-w-[90vw] gap-2 overflow-auto rounded-lg border bg-popover p-3 text-sm text-popover-foreground shadow-md"
        >
          {children}
        </Popover.Content>
      </Popover.Portal>
    </Popover.Root>
  )
}

function Dates({ current, set }: { current: Range; set: (range: Range) => void }) {
  const t = useLabels()
  const [start, setStart] = useState(current.start ?? '')
  const [end, setEnd] = useState(current.end ?? '')
  const invalid = !!(start && end && start > end)
  return (
    <>
      {['anyTime', 'hour', 'today', 'day', 'week'].map((preset) => (
        <Popover.Close asChild key={preset}>
          <Button
            variant={current.preset === preset ? 'secondary' : 'ghost'}
            className="justify-start"
            onClick={() => set({ preset })}
          >
            {t(preset)}
          </Button>
        </Popover.Close>
      ))}
      <div className="border-t pt-2 text-xs text-muted-foreground">{t('customRange')}</div>
      <label>
        {t('start')}
        <Input
          type="datetime-local"
          value={start}
          aria-invalid={invalid}
          onChange={(e) => setStart(e.target.value)}
        />
      </label>
      <label>
        {t('end')}
        <Input type="datetime-local" value={end} aria-invalid={invalid} onChange={(e) => setEnd(e.target.value)} />
      </label>
      {invalid && (
        <span role="alert" className="text-destructive">
          {t('invalid')}
        </span>
      )}
      <div className="flex justify-between border-t pt-2">
        <Popover.Close asChild>
          <Button size="sm" variant="ghost" onClick={() => set(all)}>{t('clearDates')}</Button>
        </Popover.Close>
        <Popover.Close asChild>
          <Button size="sm" disabled={invalid} onClick={() => set(start || end ? { preset: 'custom', start, end } : all)}>
            {t('apply')}
          </Button>
        </Popover.Close>
      </div>
    </>
  )
}

function UserAvatar({ url, name }: { url?: string; name: string }) {
  const [failed, setFailed] = useState(false)
  return (
    <span aria-hidden="true" className="flex size-6 shrink-0 items-center justify-center overflow-hidden rounded-full bg-muted text-xs font-semibold">
      {url && !failed ? (
        <img src={url} alt="" className="size-full object-cover" onError={() => setFailed(true)} />
      ) : Array.from(name)[0]}
    </span>
  )
}

function Users({ ids, set }: { ids: string[]; set: (ids: string[]) => void }) {
  const t = useLabels()
  const [search, setSearch] = useState('')
  const q = useDebounce(search.trim())
  const pending = q !== search.trim()
  const query = useInfiniteQuery({
    ...readOptions,
    queryKey: [...useAuditKey(), 'user-options', q],
    initialPageParam: 0,
    queryFn: ({ pageParam, signal }) => fetchUserOptions({ q, page: pageParam }, signal),
    getNextPageParam: (last, pages) => (last.hasNext ? pages.length : undefined),
  })
  const matches = pending ? [] : query.data?.pages.flatMap((page) => page.items ?? []) ?? []
  return (
    <>
      <Input
        placeholder={t('findUser')}
        aria-label={t('findUser')}
        value={search}
        onChange={(e) => setSearch(e.target.value)}
      />
      <div className="max-h-60 overflow-auto">
        {matches.map((user) => {
          const id = user.userId
          if (!id) return null
          const name = ownerName(user)
          return (
            <label key={id} className="flex cursor-pointer items-center gap-2 rounded p-2 hover:bg-muted">
              <input
                type="checkbox"
                checked={ids.includes(id)}
                onChange={(e) => set(e.target.checked ? [...ids, id] : ids.filter((x) => x !== id))}
              />
              <UserAvatar key={user.avatarUrl} url={user.avatarUrl} name={name} />
              <span className="min-w-0 break-all">{name}</span>
            </label>
          )
        })}
        {!pending && query.isSuccess && !matches.length && t('empty')}
      </div>
      {pending || query.isPending || query.isError ? (
        <Feedback error={pending ? null : query.error} retry={() => query.refetch()} />
      ) : (
        query.hasNextPage && (
          <Button variant="outline" disabled={query.isFetching} onClick={() => query.fetchNextPage()}>
            {t('moreUsers')}
          </Button>
        )
      )}
      <Button variant="ghost" onClick={() => set([])}>
        {t('anyUser')}
      </Button>
    </>
  )
}

export function Filters({ apply, id }: { id: string; apply: (filter: Filter) => void }) {
  const t = useLabels()
  const [q, setQ] = useState('')
  const [ids, setIds] = useState<string[]>([])
  const [status, setStatus] = useState('')
  const [range, setRange] = useState<Range>(all)
  return (
    <form
      id={id}
      className="flex flex-wrap items-center gap-2"
      onSubmit={(e) => {
        e.preventDefault()
        apply({ q: q.trim(), userId: ids, parseStatus: status, ...bounds(range) })
      }}
      onReset={() => {
        setQ('')
        setIds([])
        setStatus('')
        setRange(all)
        apply({})
      }}
    >
      <div className="relative min-w-44 basis-full sm:flex-1">
        <Search className="absolute left-3 top-1/2 -translate-y-1/2 text-muted-foreground" size={14} />
        <Input
          className="pl-9"
          aria-label={t('search')}
          placeholder={t('search')}
          value={q}
          onChange={(e) => setQ(e.target.value)}
        />
      </div>
      <Picker label={ids.length ? t('chosen', { n: ids.length }) : t('anyUser')}>
        <Users ids={ids} set={setIds} />
      </Picker>
      <Select
        value={status || 'anyStatus'}
        onValueChange={(value) => setStatus(value === 'anyStatus' ? '' : value)}
      >
        <SelectTrigger className="w-auto min-w-[108px]" aria-label={t('status')}>
          <SelectValue />
        </SelectTrigger>
        <SelectContent>
          {['anyStatus', 'PARSED', 'FAILED', 'PENDING'].map((x) => (
            <SelectItem key={x} value={x}>
              {t(x)}
            </SelectItem>
          ))}
        </SelectContent>
      </Select>
      <Picker
        label={
          range.preset === 'custom'
            ? [range.start || '…', range.end || '…'].join(' → ').replaceAll('T', ' ')
            : t(range.preset)
        }
      >
        <Dates current={range} set={setRange} />
      </Picker>
      <div className="ml-auto flex gap-2 xl:pl-8">
        <Button type="submit">
          <Search size={14} />
          {t('query')}
        </Button>
        <Button type="reset" variant="outline">
          <RotateCcw size={14} />
          {t('reset')}
        </Button>
      </div>
    </form>
  )
}

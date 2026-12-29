import { useState } from 'react'
import { Clock, Search, Minus, Plus } from 'lucide-react'
import { Input } from '@/shared/ui/input'
import { Button } from '@/shared/ui/button'
import { cn } from '@/shared/lib/utils'
import { useTurns, type Entry, type Schema } from './api'
import { duration, Feedback, useLabels } from './common'
import { Inspector } from './inspector'
import { Timeline, tint, type Selection } from './timeline'

export function excerpt(text = '') {
  const clean = text
    .slice(0, 2048)
    .replace(/!?(?:\[([^\]]*)\])\([^)]*\)/g, '$1')
    .replace(/[*`#~]/g, '')
    .replace(/\s+/g, ' ')
    .trim()
  return clean.length > 512 || text.length > 2048 ? clean.slice(0, 512) + '…' : clean
}

export function Trajectory({ path }: { path: string }) {
  const t = useLabels()
  const query = useTurns<Schema['DshTrajectoryResponse']>(path + '/trajectory')
  const [timed, setTimed] = useState(false)
  const [range, setRange] = useState<Selection>(null)
  const [collapsed, setCollapsed] = useState<number[]>([])
  const [folded, setFolded] = useState<string[]>([])
  const [search, setSearch] = useState('')
  const [request, setRequest] = useState(false)
  const [selected, setSelected] = useState<string>()
  const [width, setWidth] = useState(38)
  if (!query.data) return <Feedback parsing error={query.error} retry={() => query.refetch()} />
  const turns = query.data.pages.flatMap((page) => page.turns ?? [])
  const rows = turns.flatMap((turn) => turn.records ?? [])
  const indices = new Map(rows.map((row, index) => [row.id, index]))
  const canTime = rows.some((row) => !!row.durationMs)
  const needle = search.trim().toLowerCase()
  const groups = new Map<Entry, Entry>()
  for (const turn of turns) {
    let owner: Entry | undefined
    for (const row of turn.records ?? []) {
      if (row.type !== 'tool') owner = row.type === 'assistant' ? row : undefined
      else if (owner && (row.step == null || owner.step == null || row.step === owner.step)) groups.set(row, owner)
    }
  }

  const selectedRow = rows.find((row) => row.id === selected)
  const parent = selectedRow && groups.get(selectedRow)
  const matches = rows.filter((row) => !needle || [
    row.label, row.preview, row.tool?.name, row.argumentsPreview, row.resultPreview, JSON.stringify(row.messageSource),
  ].join(' ').toLowerCase().includes(needle))
  const visible = new Set(matches)
  const owners = new Set<Entry>()
  for (const [tool, owner] of groups) {
    if (visible.has(tool) && visible.has(owner)) owners.add(owner)
  }
  function locate(row: Entry) {
    setRequest(false)
    setSearch('')
    setSelected(row.id)
    setCollapsed([])
    setFolded([])
    requestAnimationFrame(() => document.getElementById('entry-' + row.id)?.scrollIntoView?.({ block: 'center' }))
  }
  return (
    <div
      onKeyDown={(e) => {
        if (e.key === 'Escape') {
          if (range) setRange(null)
          else setSelected(undefined)
        }
      }}
    >
      <div className="flex flex-wrap items-center gap-1 px-1.5 py-1 text-muted-foreground">
        <Button
          size="xs"
          variant={timed ? 'secondary' : 'ghost'}
          disabled={!canTime}
          title={!canTime ? t('unrecorded') : undefined}
          aria-pressed={timed}
          onClick={() => setTimed(!timed)}
        >
          <Clock size={12} />{t('length')}
        </Button>
        <Button
          size="xs"
          variant="ghost"
          aria-pressed={!!collapsed.length}
          onClick={() => setCollapsed(collapsed.length ? [] : turns.map((_, i) => i))}
        >
          {collapsed.length ? <Plus size={12} /> : <Minus size={12} />}
          {t(collapsed.length ? 'expand' : 'collapse')}
        </Button>
        <Button size="xs" variant="ghost" disabled={!owners.size} aria-pressed={!!folded.length}
          onClick={() => setFolded(folded.length ? [] : Array.from(owners).flatMap(row => row.id ? [row.id] : []))}>
          {folded.length ? <Plus size={12} /> : <Minus size={12} />}
          {t(folded.length ? 'showTools' : 'hideTools')}
        </Button>
        <label className="relative ml-auto w-48 max-w-full">
          <Search size={13} className="absolute left-2 top-1/2 -translate-y-1/2" />
          <Input type="search" className="h-7 bg-muted/40 pl-7 text-xs" value={search}
            placeholder={t('searchRows')} aria-label={t('searchRows')}
            onChange={(e) => { setSearch(e.target.value); setCollapsed([]); setFolded([]); setSelected(undefined) }} />
        </label>
        {range && (
          <Button variant="outline" size="xs" onClick={() => setRange(null)}>
            {t('clear')}
          </Button>
        )}
      </div>
      <Timeline rows={rows} timed={timed} select={locate} range={range} setRange={setRange} />
      <div
        className={cn('grid min-w-0', selected && 'min-[1281px]:grid-cols-[minmax(0,1fr)_6px_var(--inspector)]')}
        style={{ '--inspector': width + '%' } as React.CSSProperties}
      >
        <div className={cn('h-[68vh] min-w-0 overflow-auto text-[13px]', selected && 'max-[1280px]:h-[32vh]')}>
          {!matches.length && <p className="p-6 text-center">{t('empty')}</p>}
          {turns.map((turn, i) => {
            const records = turn.records?.filter(row => visible.has(row)) ?? []
            if (!records.length) return null
            const first = records.find((row) => row.type !== 'system') ?? records[0]
            if (collapsed.includes(i))
              return (
                <button
                  key={i}
                  className="block h-[30px] w-full truncate bg-muted/50 px-2 text-left"
                  onClick={() => setCollapsed(collapsed.filter((n) => n !== i))}
                >
                  ▸ {t('turn', { n: turn.turn ?? i + 1 })} · {excerpt(first?.preview)}
                </button>
              )
            return (
              <div key={i} className="border-b">
                {records.map((row) => {
                  const index = indices.get(row.id) ?? 0
                  const tool = row.type === 'tool'
                  const owner = groups.get(row)
                  if (owner?.id && folded.includes(owner.id)) return null
                  const isFolded = !!row.id && folded.includes(row.id)
                  return (
                    <div key={row.id} className="relative">
                      {row.type === 'assistant' && (
                        <button aria-label={row.requestNumber != null ? t('requestNo', { n: row.requestNumber }) : t('request')}
                          className="absolute left-0 top-0 z-10 flex h-[30px] w-7 items-center justify-center text-muted-foreground hover:text-info"
                          onClick={() => { setSelected(row.id); setRequest(true) }}>
                          <span className="h-[5px] w-[5px] rounded-full bg-current" />
                        </button>
                      )}
                      <button
                        id={'entry-' + row.id}
                        aria-pressed={row.id === selected}
                        onDoubleClick={() => {
                          if (row === first) setCollapsed([...collapsed, i])
                          else if (row.id && owners.has(row)) setFolded(isFolded ? folded.filter(id => id !== row.id) : [...folded, row.id])
                        }}
                        onClick={() => {
                          if (isFolded) setFolded(folded.filter(id => id !== row.id))
                          setRequest(false)
                          setSelected(row.id)
                        }}
                        className={cn(
                          'flex h-[30px] w-full items-center gap-2 px-1 text-left hover:bg-muted focus-visible:outline-offset-[-2px]',
                          row.id === selected && 'bg-info/10 shadow-[inset_2px_0_0_currentColor] shadow-info',
                          range && (index < range[0] || index > range[1]) && 'opacity-40',
                        )}
                      >
                        <span className="w-8 shrink-0 self-start truncate text-[10px] text-muted-foreground">
                          {row === first ? t('turn', { n: turn.turn ?? i + 1 }) : ''}
                        </span>
                        <span className={cn('shrink-0 rounded px-1.5 text-[10px] font-semibold leading-[19px]', tint(row.type))}>{row.type && t(row.type)}</span>
                        {tool ? (
                          <>
                            <span className="flex-1 truncate font-mono">
                              <b>{row.tool?.name}</b> {excerpt(row.argumentsPreview)}
                            </span>
                            <span
                              className={cn(
                                'flex-1 truncate font-mono',
                                row.status === 'failed' && 'text-destructive',
                              )}
                            >
                              → {excerpt(row.resultPreview) || t('unrecorded')}
                            </span>
                          </>
                        ) : (
                          <span className="flex-1 truncate">{isFolded && '▸ '}{row.type === 'system' ? row.label : excerpt(row.preview) || row.label}</span>
                        )}
                        {timed && <span>{duration(row.durationMs)}</span>}
                      </button>
                    </div>
                  )
                })}
              </div>
            )
          })}
          {query.hasNextPage && (
            <Button variant="outline" disabled={query.isFetching} onClick={() => query.fetchNextPage()}>
              {t(query.isFetchNextPageError ? 'retry' : 'more')}
            </Button>
          )}
        </div>
        {selected && (
          <div
            role="separator"
            aria-label={t('inspector')}
            aria-orientation="vertical"
            tabIndex={0}
            aria-valuemin={30}
            aria-valuemax={70}
            aria-valuenow={width}
            className="hidden cursor-col-resize touch-none hover:bg-info/30 min-[1281px]:block"
            onDoubleClick={() => setWidth(38)}
            onPointerDown={(e) => e.currentTarget.setPointerCapture(e.pointerId)}
            onPointerMove={(e) => {
              if (!e.currentTarget.hasPointerCapture(e.pointerId)) return
              const rect = e.currentTarget.parentElement?.getBoundingClientRect()
              if (rect)
                setWidth(Math.min(70, Math.max(30, Math.round(((rect.right - e.clientX) * 100) / rect.width))))
            }}
            onKeyDown={(e) => {
              if (e.key === 'ArrowLeft') setWidth(Math.min(70, width + 2))
              if (e.key === 'ArrowRight') setWidth(Math.max(30, width - 2))
            }}
          />
        )}
        {selected && (
          <Inspector
            path={path}
            key={selected + (request ? ':request' : ':record')}
            request={request}
            setRequest={setRequest}
            parent={parent ? () => locate(parent) : undefined}
            id={selected}
            close={() => setSelected(undefined)}
            jump={(id) => {
              const row = rows.find((r) => r.tool?.callId === id && r.turn === selectedRow?.turn)
              if (row) locate(row)
            }}
          />
        )}
      </div>
    </div>
  )
}

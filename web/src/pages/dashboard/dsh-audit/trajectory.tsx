import { useState } from 'react'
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
  const [hideTools, setHideTools] = useState(false)
  const [selected, setSelected] = useState<string>()
  const [width, setWidth] = useState(40)
  if (!query.data) return <Feedback parsing error={query.error} retry={() => query.refetch()} />
  const turns = query.data.pages.flatMap((page) => page.turns ?? [])
  const rows = turns.flatMap((turn) => turn.records ?? [])
  const indices = new Map(rows.map((row, index) => [row.id, index]))
  const canTime = rows.some((row) => !!row.durationMs)
  function locate(row: Entry) {
    setSelected(row.id)
    setCollapsed([])
    setHideTools(false)
    requestAnimationFrame(() => document.getElementById('entry-' + row.id)?.scrollIntoView({ block: 'center' }))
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
      <div className="flex flex-wrap items-center gap-1 py-1">
        <Button
          size="xs"
          variant={timed ? 'secondary' : 'ghost'}
          disabled={!canTime}
          aria-pressed={timed}
          onClick={() => setTimed(!timed)}
        >
          {t('timing')}
          {!canTime && ' · ' + t('unrecorded')}
        </Button>
        <Button
          size="xs"
          variant="ghost"
          aria-pressed={!!collapsed.length}
          onClick={() => setCollapsed(collapsed.length ? [] : turns.map((_, i) => i))}
        >
          {t(collapsed.length ? 'expand' : 'collapse')}
        </Button>
        <Button size="xs" variant="ghost" aria-pressed={hideTools} onClick={() => setHideTools(!hideTools)}>
          {t(hideTools ? 'showTools' : 'hideTools')}
        </Button>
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
        <div className="max-h-[70vh] min-w-0 overflow-auto text-xs">
          {!rows.length && <p className="p-6 text-center">{t('empty')}</p>}
          {turns.map((turn, i) => {
            const records = turn.records ?? []
            const first = records.find((row) => row.type !== 'system') ?? records[0]
            if (collapsed.includes(i))
              return (
                <button
                  key={i}
                  className="block h-[30px] w-full truncate bg-muted/50 px-2 text-left"
                  onClick={() => setCollapsed(collapsed.filter((n) => n !== i))}
                >
                  ▸ {t('turn', { n: i + 1 })} · {excerpt(first?.preview)}
                </button>
              )
            return (
              <div key={i} className="border-b">
                {records.map((row) => {
                  const index = indices.get(row.id) ?? 0
                  const tool = row.type === 'tool'
                  if (tool && hideTools) return null
                  return (
                    <button
                      id={'entry-' + row.id}
                      key={row.id}
                      aria-pressed={row.id === selected}
                      onDoubleClick={() => setCollapsed([...collapsed, i])}
                      onClick={() => setSelected(row.id)}
                      className={cn(
                        'flex h-[30px] w-full items-center gap-2 px-1 text-left hover:bg-muted focus-visible:outline-offset-[-2px]',
                        row.id === selected && 'bg-info/10',
                        range && (index < range[0] || index > range[1]) && 'opacity-40',
                      )}
                    >
                      <span className="w-7 shrink-0 text-center text-muted-foreground">
                        {row === first ? i + 1 : '·'}
                      </span>
                      <span className={cn('shrink-0 rounded px-1', tint(row.type))}>{row.type && t(row.type)}</span>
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
                        <span className="flex-1 truncate">{excerpt(row.preview) || row.label}</span>
                      )}
                      {timed && <span>{duration(row.durationMs)}</span>}
                    </button>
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
            onDoubleClick={() => setWidth(40)}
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
            key={selected}
            id={selected}
            close={() => setSelected(undefined)}
            jump={(id) => {
              const row = rows.find((r) => r.tool?.callId === id)
              if (row) locate(row)
            }}
          />
        )}
      </div>
    </div>
  )
}

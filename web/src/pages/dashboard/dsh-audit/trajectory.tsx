import { trajectoryRows } from './trajectory-rows'
import { searchIndex, searchRows } from './trajectory-search'
import { useCallback, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { cn } from '@/shared/lib/utils'
import type { Entry, ChatTurn, Usage } from './api'
import { useLabels } from './common'
import { Inspector } from './inspector'
import { TrajectoryTimeline, type Selection } from './timeline'
import { TrajectoryToolbar } from './trajectory-toolbar'
import { TrajectoryTable } from './trajectory-table'

export function TrajectoryView({ turns: sourceTurns }: { turns: ChatTurn[] }) {
  const t = useLabels()
  const [actualTime, setActualTime] = useState(false)
  const scrollRef = useRef<HTMLDivElement>(null)
  const [timed, setTimed] = useState(false)
  const [range, setRange] = useState<Selection>(null)
  const [collapsed, setCollapsed] = useState<number[]>([])
  const [folded, setFolded] = useState<string[]>([])
  const [search, setSearch] = useState('')
  const [request, setRequest] = useState(false)
  const [selected, setSelected] = useState<string>()
  const [tabHistory, setTabHistory] = useState<string[]>(['overview'])
  const rememberTab = useCallback((tab: string) => setTabHistory(current =>
    current.at(-1) === tab ? current : [...current.filter(item => item !== tab), tab]), [])
  const [width, setWidth] = useState(38)
  // DSH Trajectory renders neither chat-only process rows (slash commands, model retries)
  // nor unregistered session events; keep both out of the trajectory table and timeline.
  const turns = useMemo(() => sourceTurns
    .map(turn => ({ ...turn, records: turn.records.filter(row => !row.chatOnly && row.type !== 'unknown') }))
    .filter(turn => turn.records.length), [sourceTurns])
  const rows = useMemo(() => turns.flatMap(turn => turn.records), [turns])
  const byId = useMemo(() => new Map(rows.map(row => [row.id, row])), [rows])
  const indices = useMemo(() => new Map(rows.map((row, i) => [row.id, i])), [rows])
  // DSH TrajectoryView accumulates usage per request to show session-cumulative totals.
  const cumulativeUsage = useMemo(() => {
    const total: Usage = {}
    const byRequest = new Map<string, Usage>()
    for (const row of rows) {
      if (row.type !== 'assistant' || row.requestOnly || !row.usage) continue
      for (const key of ['uncachedInputTokens', 'cacheReadTokens', 'cacheWriteTokens', 'outputTokens', 'reasoningTokens', 'totalTokens'] as const) {
        const value = row.usage[key]
        if (value != null) total[key] = (total[key] ?? 0) + value
      }
      if (row.requestId) byRequest.set(row.requestId, { ...total })
    }
    return byRequest
  }, [rows])
  const selectedRow = selected ? byId.get(selected) : undefined
  const canTime = rows.some(row => !!row.durationMs)
  const index = useMemo(() => searchIndex(rows), [rows])
  const visible = useMemo(() => searchRows(index, search), [index, search])
  const { table, parents, owners } = useMemo(
    () => trajectoryRows(turns, rows, byId, indices, visible, collapsed, folded, range),
    [turns, rows, byId, indices, visible, collapsed, folded, range],
  )
  const pendingScroll = useRef<string | undefined>(undefined)
  useLayoutEffect(() => {
    const el = scrollRef.current
    if (!pendingScroll.current || !el) return
    const index = table.findIndex(row => row.record.id === pendingScroll.current)
    if (index >= 0) el.scrollTop = Math.max(0, index * 30 - el.clientHeight / 2)
    pendingScroll.current = undefined
  }, [table])
  function locate(row: Entry) {
    const ancestors = new Set<string>()
    let id = row.parentId
    while (id && !ancestors.has(id)) {
      ancestors.add(id)
      id = byId.get(id)?.parentId
    }
    pendingScroll.current = row.id
    setRequest(false)
    setSearch('')
    setSelected(row.id)
    setCollapsed(current => current.filter(turn => turn !== row.turn))
    setFolded(current => current.filter(key => !ancestors.has(key)))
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
      <TrajectoryToolbar {...{ timed, setTimed, canTime, actualTime, setActualTime, collapsed, setCollapsed,
        folded, setFolded, turns, owners, parents, search, setSelected, range, setRange }}
        setSearch={value => { setSearch(value); if (scrollRef.current) scrollRef.current.scrollTop = 0 }} />
      <TrajectoryTimeline rows={rows} matches={search.trim() ? visible : null}
        timed={timed} actualTime={actualTime} select={locate} range={range} setRange={setRange} />
      <div
        className={cn('grid min-w-0', selected && 'min-[1281px]:grid-cols-[minmax(0,1fr)_6px_var(--inspector)]')}
        style={{ '--inspector': width + '%' } as React.CSSProperties}
      >
        <TrajectoryTable rows={table} scrollRef={scrollRef} actions={{
          selected,
          select: (row, asRequest = false) => { setSelected(row.id); setRequest(asRequest) },
          toggleTurn: n => setCollapsed(collapsed.includes(n) ? collapsed.filter(v => v !== n) : [...collapsed, n]),
          toggleCalls: id => setFolded(folded.includes(id) ? folded.filter(v => v !== id) : [...folded, id]),
        }} />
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
        {selectedRow && (() => {
          const chain: { label: string; go: () => void }[] = []
          const seen = new Set<string>()
          let id: string | undefined = selectedRow.parentId
          while (id && !seen.has(id)) {
            seen.add(id)
            const row = byId.get(id)
            if (!row) break
            chain.push({ label: row.type === 'subtool' ? t('tool') : t('assistantMessage'), go: () => locate(row) })
            id = row.parentId
          }
          return (
          <Inspector
            record={selectedRow}
            key={selected + (request ? ':request' : ':record')}
            request={request}
            setRequest={setRequest}
            ancestors={chain.reverse()}
            cumulativeUsage={selectedRow.requestId ? cumulativeUsage.get(selectedRow.requestId) : undefined}
            tabHistory={tabHistory}
            onTabUsed={rememberTab}
            onSelectRequest={(row, timing) => {
              const requestRow = row.requestId ? byId.get(row.requestId) : undefined
              if (timing) setTabHistory(current => [...current.filter(item => item !== 'timing'), 'timing'])
              setSelected(requestRow?.id ?? row.id)
              setRequest(true)
            }}
            close={() => setSelected(undefined)}
            jump={(id) => {
              const row = byId.get(id)
              if (row) locate(row)
            }}
          />
          ); })()}
      </div>
    </div>
  )
}

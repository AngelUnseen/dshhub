import { useMemo, useRef, useState } from 'react'
import { cn } from '@/shared/lib/utils'
import type { Entry, ChatTurn } from './api'
import { useLabels } from './common'
import { Inspector } from './inspector'
import { TrajectoryTimeline, type Selection } from './timeline'
import { TrajectoryToolbar } from './trajectory-toolbar'
import { TrajectoryTable } from './trajectory-table'

export function TrajectoryView({ turns }: { turns: ChatTurn[] }) {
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
  const [width, setWidth] = useState(38)
  const rows = useMemo(() => turns.flatMap(turn => turn.records), [turns])
  const byId = useMemo(() => new Map(rows.map(row => [row.id, row])), [rows])
  const indices = useMemo(() => new Map(rows.map((row, i) => [row.id, i])), [rows])
  const selectedRow = selected ? byId.get(selected) : undefined
  const parent = selectedRow?.parentId ? byId.get(selectedRow.parentId) : undefined
  const canTime = rows.some(row => !!row.durationMs)
  const needle = search.trim().toLowerCase()
  const visible = useMemo(() => new Set(rows.filter(row => !needle || [
    row.label, row.preview, row.reasoning, row.tool?.name, row.argumentsPreview, row.result, JSON.stringify(row.messageSource),
  ].join(' ').toLowerCase().includes(needle)).map(row => row.id)), [rows, needle])
  const groups = new Set(rows.flatMap(row => row.parentId && visible.has(row.id) && visible.has(row.parentId) ? [row.parentId] : []))
  const owners = [...groups].filter(id => byId.get(id)?.type === 'assistant')
  const parents = [...groups].filter(id => byId.get(id)?.type !== 'assistant')
  const hidden = new Set(folded)
  const table = turns.flatMap(turn => {
    const closed = collapsed.includes(turn.turn)
    const records = turn.records.filter(row => {
      if (row.parentId && hidden.has(row.parentId)) {
        hidden.add(row.id)
        return false
      }
      return visible.has(row.id)
    })
    const summary = records.find(row => row.type === 'user') ?? records[0]
    return (closed && summary ? [summary] : records).map((record, i) => {
      const index = indices.get(record.id) ?? 0
      return { record, first: i === 0, collapsed: closed, folded: folded.includes(record.id), hasCalls: groups.has(record.id),
        dim: !!range && (index < range[0] || index > range[1]) }
    })
  })
  function locate(row: Entry) {
    setRequest(false)
    setSearch('')
    setSelected(row.id)
    setCollapsed([])
    setFolded([])
    requestAnimationFrame(() => {
      const el = scrollRef.current
      if (el) el.scrollTop = Math.max(0, (indices.get(row.id) ?? 0) * 30 - el.clientHeight / 2)
    })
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
      <TrajectoryTimeline rows={rows} timed={timed} actualTime={actualTime} select={locate} range={range} setRange={setRange} />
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
        {selectedRow && (
          <Inspector
            record={selectedRow}
            key={selected + (request ? ':request' : ':record')}
            request={request}
            setRequest={setRequest}
            parent={parent ? () => locate(parent) : undefined}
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

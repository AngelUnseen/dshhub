import { projectTrajectoryRows, groupKey, type TableRecord, type SummaryKind } from './trajectory-rows'
import { searchIndex, searchRows } from './trajectory-search'
import { useCallback, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { cn } from '@/shared/lib/utils'
import type { ChatTurn, Entry, Usage } from './api'
import { useLabels } from './common'
import { Inspector } from './inspector'
import { TrajectoryTimeline } from './timeline.tsx'
import { trajectoryTimelineFocusIndexes, type Selection, type TimelineMode } from './timeline.ts'
import { TrajectoryToolbar } from './trajectory-toolbar'
import { TrajectoryTable, type RequestInfo } from './trajectory-table'

const DEFAULT_WIDTH = 'clamp(320px, 38%, 440px)'
const DETAILS_MIN_WIDTH = 320
const DETAILS_MAX_WIDTH = 720
const TABLE_MIN_WIDTH = 280
const DETAILS_RESIZE_STEP = 16

export function TrajectoryView({ turns: sourceTurns }: { turns: ChatTurn[] }) {
  const t = useLabels()
  const [actualDuration, setActualDuration] = useState(false)
  const [actualTime, setActualTime] = useState(false)
  const scrollRef = useRef<HTMLDivElement>(null)
  const [range, setRange] = useState<Selection>(null)
  const [collapsedTurns, setCollapsedTurns] = useState<number[]>([])
  const [collapsedAssistants, setCollapsedAssistants] = useState<string[]>([])
  const [collapsedTools, setCollapsedTools] = useState<string[]>([])
  const [search, setSearch] = useState('')
  const [request, setRequest] = useState(false)
  const [selected, setSelected] = useState<string>()
  const [tabHistory, setTabHistory] = useState<string[]>(['overview'])
  const rememberTab = useCallback((tab: string) => setTabHistory(current =>
    current.at(-1) === tab ? current : [...current.filter(item => item !== tab), tab]), [])
  const [width, setWidth] = useState<number | null>(null)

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

  const mode: TimelineMode = actualDuration
    ? actualTime ? 'actual' : 'duration'
    : actualTime ? 'time' : 'sequence'
  const index = useMemo(() => searchIndex(rows), [rows])
  const matches = useMemo(() => searchRows(index, search), [index, search])
  const timelineMatches = useMemo(() => matches && new Set([...matches].map(id => indices.get(id)).filter((i): i is number => i != null)), [matches, indices])
  const focusIndexes = useMemo(() => {
    if (!range) return new Set<string>()
    return new Set([...trajectoryTimelineFocusIndexes(rows, range, mode)]
      .map(i => rows[i]?.id).filter((id): id is string => id != null))
  }, [rows, range, mode])

  const { records: table, virtualRows, allRecords, collapsible } = useMemo(() => projectTrajectoryRows(turns, rows, matches, {
    turns: new Set(collapsedTurns),
    assistants: new Set(collapsedAssistants),
    tools: new Set(collapsedTools),
  }, t), [turns, rows, matches, collapsedTurns, collapsedAssistants, collapsedTools, t])

  const requestInfos = useMemo(() => {
    const map = new Map<string, RequestInfo>()
    for (const row of rows) {
      if (!row.requestOnly && row.type !== 'assistant' || row.requestNumber == null) continue
      const key = groupKey(row.turn, row.step, row.groupId)
      if (map.has(key)) continue
      const result = row.requestResultId ? byId.get(row.requestResultId) : undefined
      map.set(key, {
        number: row.requestNumber,
        status: row.status,
        purpose: result?.type === 'compacted' ? 'compaction' : undefined,
        rowId: row.id,
      })
    }
    return map
  }, [rows, byId])

  const selectedRow = selected ? byId.get(selected) : undefined
  const selectedKey = selectedRow ? groupKey(selectedRow.turn, selectedRow.step, selectedRow.groupId) : undefined
  const requestTarget = selectedRow?.requestOnly ? selectedRow
    : selectedKey ? byId.get(requestInfos.get(selectedKey)?.rowId ?? '') : undefined
  const selectedPurpose = selectedKey ? requestInfos.get(selectedKey)?.purpose : undefined
  const selectedRequestNumber = selectedKey ? requestInfos.get(selectedKey)?.number : selectedRow?.requestNumber

  const pendingScroll = useRef<string | undefined>(undefined)
  useLayoutEffect(() => {
    const el = scrollRef.current
    if (!pendingScroll.current || !el) return
    const position = table.findIndex(row => row.record.id === pendingScroll.current && !row.summaryKind)
    if (position >= 0) {
      const target = el.querySelector<HTMLElement>(`tr[data-record-index="${pendingScroll.current}"]`)
      if (target?.scrollIntoView) target.scrollIntoView({ behavior: 'smooth', block: 'center' })
      else el.scrollTop = Math.max(0, position * 30 - el.clientHeight / 2)
    }
    pendingScroll.current = undefined
  }, [table])

  const ancestorsOf = useCallback((row: Entry) => {
    const ids: string[] = []
    const seen = new Set<string>()
    let id = row.parentId
    while (id && !seen.has(id)) {
      seen.add(id)
      ids.push(id)
      id = byId.get(id)?.parentId
    }
    return ids
  }, [byId])

  const locate = useCallback((row: Entry) => {
    const ancestors = new Set(ancestorsOf(row))
    pendingScroll.current = row.id
    setRequest(false)
    setSearch('')
    setSelected(row.id)
    setCollapsedTurns(current => current.filter(turn => turn !== row.turn))
    setCollapsedAssistants(current => current.filter(id => !ancestors.has(id)))
    setCollapsedTools(current => current.filter(id => !ancestors.has(id)))
  }, [ancestorsOf])

  function selectRequest(row: Entry, timing = false) {
    const key = groupKey(row.turn, row.step, row.groupId)
    const requestRow = byId.get(requestInfos.get(key)?.rowId ?? '') ?? row
    if (timing) setTabHistory(current => [...current.filter(item => item !== 'timing'), 'timing'])
    setSelected(requestRow.id)
    setRequest(true)
  }

  function expandSummary(record: TableRecord, kind: SummaryKind) {
    if (kind === 'turn') {
      if (record.record.turn != null) setCollapsedTurns(current => current.filter(v => v !== record.record.turn))
    } else if (kind === 'assistant') {
      setCollapsedAssistants(current => current.filter(v => v !== record.record.id))
    } else {
      setCollapsedTools(current => current.filter(v => v !== record.record.id))
    }
  }

  const hierarchy = useMemo(() => {
    if (!selectedRow) return []
    const chain: { label: string; go: () => void }[] = []
    for (const id of ancestorsOf(selectedRow).reverse()) {
      const row = byId.get(id)
      if (!row) continue
      chain.push({ label: row.type === 'tool' ? t('toolCall') : t('assistantMessage'), go: () => locate(row) })
    }
    return chain
  }, [selectedRow, ancestorsOf, byId, t, locate])

  const toggleAll = (ids: number[] | string[], current: number[] | string[], set: (v: never[]) => void) => {
    const all = ids.length > 0 && ids.every(id => current.includes(id as never))
    set((all ? current.filter(id => !ids.includes(id as never)) : [...new Set([...current, ...ids])]) as never[])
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
      <TrajectoryToolbar {...{
        actualDuration, setActualDuration, actualTime, setActualTime,
        collapsible, collapsedTurns, collapsedAssistants, collapsedTools,
        onToggleAllTurns: () => toggleAll(collapsible.turns, collapsedTurns, setCollapsedTurns),
        onToggleAllAssistants: () => toggleAll(collapsible.assistants, collapsedAssistants, setCollapsedAssistants),
        onToggleAllTools: () => toggleAll(collapsible.tools, collapsedTools, setCollapsedTools),
        search, setSearch, range, setRange,
      }} />
      <TrajectoryTimeline rows={rows} matches={timelineMatches} mode={mode}
        selectedIndex={selected ? indices.get(selected) ?? null : null}
        range={range} onRangeChange={setRange}
        onRecordSelect={index => { const row = rows[index]; if (row) locate(row) }}
        onRecordFocus={index => { const row = rows[index]; if (row) pendingScroll.current = row.id }} />
      <div
        className={cn('grid min-w-0', selected && 'min-[1281px]:grid-cols-[minmax(0,1fr)_6px_var(--inspector)]')}
        style={{ '--inspector': width == null ? DEFAULT_WIDTH : width + 'px' } as React.CSSProperties}
      >
        <TrajectoryTable
          records={table} virtualRows={virtualRows} allRecords={allRecords}
          requestInfos={requestInfos} collapsedTurns={new Set(collapsedTurns)}
          focusIndexes={focusIndexes} matches={matches ?? null} scrollRef={scrollRef}
          actions={{
            selected,
            selectedRequest: request ? selected : undefined,
            select: (row, asRequest = false) => { setSelected(row.id); setRequest(asRequest) },
            selectRequest: row => selectRequest(row),
            expandSummary,
            toggleTurn: turn => setCollapsedTurns(current => current.includes(turn) ? current.filter(v => v !== turn) : [...current, turn]),
            toggleAssistant: id => setCollapsedAssistants(current => current.includes(id) ? current.filter(v => v !== id) : [...current, id]),
            toggleTool: id => setCollapsedTools(current => current.includes(id) ? current.filter(v => v !== id) : [...current, id]),
          }}
        />
        {selected && (
          <div
            role="separator"
            aria-label={t('inspector')}
            aria-orientation="vertical"
            tabIndex={0}
            aria-valuemin={DETAILS_MIN_WIDTH}
            aria-valuemax={DETAILS_MAX_WIDTH}
            aria-valuenow={width ?? 380}
            className="hidden cursor-col-resize touch-none hover:bg-info/30 min-[1281px]:block"
            onDoubleClick={() => setWidth(null)}
            onPointerDown={(e) => e.currentTarget.setPointerCapture(e.pointerId)}
            onPointerMove={(e) => {
              if (!e.currentTarget.hasPointerCapture(e.pointerId)) return
              const rect = e.currentTarget.parentElement?.getBoundingClientRect()
              if (!rect) return
              const max = Math.min(DETAILS_MAX_WIDTH, rect.width - TABLE_MIN_WIDTH)
              const px = Math.min(max, Math.max(DETAILS_MIN_WIDTH, rect.right - e.clientX))
              setWidth(Math.round(px / DETAILS_RESIZE_STEP) * DETAILS_RESIZE_STEP)
            }}
            onKeyDown={(e) => {
              const base = width ?? 380
              if (e.key === 'ArrowLeft') setWidth(Math.min(DETAILS_MAX_WIDTH, base + DETAILS_RESIZE_STEP))
              if (e.key === 'ArrowRight') setWidth(Math.max(DETAILS_MIN_WIDTH, base - DETAILS_RESIZE_STEP))
            }}
          />
        )}
        {selectedRow && (
          <Inspector
            record={request && requestTarget ? requestTarget : selectedRow}
            key={selected + (request ? ':request' : ':record')}
            request={request}
            setRequest={setRequest}
            hierarchy={hierarchy}
            cumulativeUsage={selectedRow.requestId ? cumulativeUsage.get(selectedRow.requestId) : undefined}
            tabHistory={tabHistory}
            onTabUsed={rememberTab}
            requestTarget={requestTarget}
            requestResult={requestTarget?.requestResultId ? byId.get(requestTarget.requestResultId) : undefined}
            requestNumber={selectedRequestNumber}
            purpose={selectedPurpose}
            onSelectRequest={(row, timing) => selectRequest(row, timing)}
            close={() => setSelected(undefined)}
            jump={(id) => { const row = byId.get(id); if (row) locate(row) }}
          />
        )}
      </div>
    </div>
  )
}

import type { Entry } from './api'

export type TimelineMode = 'sequence' | 'duration' | 'time' | 'actual'
export type Selection = { start: number; end: number } | null

export interface TimelineSpan {
  start: number
  end: number
  index: number
  isError: boolean
  kind: string
  label: string
  lane: number
}

export interface TimelineTurnBoundary {
  turn: number
  time: number
}

export interface TimelineModel {
  start: number
  end: number
  spans: TimelineSpan[]
  turnBoundaries: TimelineTurnBoundary[]
}

export interface TimelineRecordDetail {
  durationMs?: number
  startedAt?: number
  ttftMs?: number
  decodingMs?: number
}

export function tint(type?: string) {
  switch (type) {
    case 'assistant':
      return 'bg-purple-500/15 text-purple-700 dark:text-purple-300'
    case 'subtool':
    case 'tool':
      return 'bg-warning/10 text-warning'
    case 'user':
      return 'bg-info/10 text-info'
    case 'context':
      return 'bg-success/10 text-success'
    default:
      return 'bg-muted text-muted-foreground'
  }
}

export function laneFor(kind?: string) {
  if (kind === 'tool' || kind === 'subtool') return 2
  if (kind === 'assistant' || kind === 'compacted') return 1
  return 0
}

function finite(value: number | undefined | null): value is number {
  return value != null && Number.isFinite(value)
}

export function timelineRecordDetail(row: Entry): TimelineRecordDetail {
  const durationMs = finite(row.durationMs) ? Math.max(0, row.durationMs) : undefined
  const started = row.startedAt ? Date.parse(row.startedAt) : NaN
  const startedAt = Number.isFinite(started) ? started : undefined
  const ttftMs = finite(row.ttftMs) && finite(row.decodeMs) ? row.ttftMs : undefined
  const decodingMs = finite(row.decodeMs) && finite(row.ttftMs) ? row.decodeMs : undefined
  return {
    ...(durationMs === undefined ? {} : { durationMs }),
    ...(startedAt === undefined ? {} : { startedAt }),
    ...(ttftMs === undefined || decodingMs === undefined ? {} : { ttftMs, decodingMs }),
  }
}

export function formatTimelineOffset(ms: number, t: (key: string, params?: Record<string, string | number>) => string) {
  return t('milliseconds', { value: String(Math.round(ms)).replace(/\B(?=(\d{3})+(?!\d))/g, ',') })
}

function cellRange(row: Entry): { start: number; end: number } | null {
  const started = row.startedAt ? Date.parse(row.startedAt) : NaN
  if (!Number.isFinite(started)) return null
  const durationMs = finite(row.durationMs) ? Math.max(0, row.durationMs) : 0
  return { start: started, end: started + durationMs }
}

/** Four-mode projection matching DSH deriveTrajectoryTimeline. */
export function deriveTrajectoryTimeline(rows: Entry[], mode: TimelineMode = 'sequence'): TimelineModel | null {
  const visible = rows.filter(row => !row.requestOnly)
  if (mode === 'sequence') {
    const spans: TimelineSpan[] = visible.map((row, index) => ({
      start: index,
      end: index + 1,
      index,
      isError: row.status === 'failed' || row.status === 'interrupted',
      kind: row.type,
      label: row.label || row.preview || row.tool?.name || '',
      lane: laneFor(row.type),
    }))
    if (!spans.length) return null
    const turnBoundaries: TimelineTurnBoundary[] = []
    let lastTurn: number | undefined
    for (const span of spans) {
      const turn = visible[span.index]?.turn
      if (turn != null && turn !== lastTurn) {
        turnBoundaries.push({ turn, time: span.start })
        lastTurn = turn
      }
    }
    return { start: 0, end: spans.length, spans, turnBoundaries }
  }
  return deriveTimedTimeline(visible, mode === 'duration' || mode === 'actual', mode === 'duration')
}

function deriveTimedTimeline(rows: Entry[], actualDuration: boolean, compressIdle: boolean): TimelineModel | null {
  const rawSpans = rows.flatMap((row, index) => {
    const range = cellRange(row)
    return range === null ? [] : [{
      ...range,
      index,
      isError: row.status === 'failed' || row.status === 'interrupted',
      kind: row.type,
      label: row.label || row.preview || row.tool?.name || '',
      lane: laneFor(row.type),
    }]
  })
  if (!rawSpans.length) return null
  const removedIdleBySpan = new Map<TimelineSpan, number>()
  let removedIdle = 0
  let coveredUntil: number | null = null
  for (const span of [...rawSpans].sort((a, b) => a.start - b.start || a.end - b.end)) {
    if (compressIdle && coveredUntil !== null && span.start > coveredUntil) {
      removedIdle += span.start - coveredUntil
    }
    removedIdleBySpan.set(span, removedIdle)
    coveredUntil = coveredUntil === null ? span.end : Math.max(coveredUntil, span.end)
  }
  const spans = rawSpans.map(span => {
    const offset = removedIdleBySpan.get(span) ?? 0
    return {
      ...span,
      start: span.start - offset,
      end: (actualDuration ? span.end : span.start) - offset,
    }
  })
  const turnBoundaries: TimelineTurnBoundary[] = []
  let lastTurn: number | undefined
  for (const span of spans) {
    const turn = rows[span.index]?.turn
    if (turn != null && turn !== lastTurn) {
      turnBoundaries.push({ turn, time: span.start })
      lastTurn = turn
    }
  }
  return {
    start: Math.min(...spans.map(span => span.start)),
    end: Math.max(...spans.map(span => span.end)),
    spans,
    turnBoundaries,
  }
}

export function trajectoryTimelineFocusIndexes(rows: Entry[], range: Selection, mode: TimelineMode): Set<number> {
  const model = deriveTrajectoryTimeline(rows, mode)
  if (!model || !range) return new Set()
  return new Set(model.spans
    .filter(span => span.start <= range.end && span.end >= range.start)
    .map(span => span.index))
}

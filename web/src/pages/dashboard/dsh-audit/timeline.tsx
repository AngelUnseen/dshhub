import { useMemo, useRef, useState } from 'react'
import { cn } from '@/shared/lib/utils'
import type { Entry } from './api'
import { useLabels } from './common'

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

export type Selection = [number, number] | null

export function timelineSpans(rows: Entry[], timed: boolean, actualTime: boolean) {
  const spans = rows.map((row, index) => {
    const start = Date.parse(row.startedAt ?? '')
    const lane = row.type === 'assistant' ? 1 : row.type === 'tool' || row.type === 'subtool' ? 2 : 0
    return { start, duration: row.durationMs ?? 0, lane, left: index, right: index + 1 }
  })
  const ordered = spans.filter(s => Number.isFinite(s.start)).sort((a, b) => a.start - b.start)
  if ((!timed && !actualTime) || !ordered.length) return { spans, total: Math.max(1, rows.length) }
  let covered = ordered[0].start
  let offset = covered
  let total = 1
  for (const span of ordered) {
    if (!actualTime && span.start > covered) offset += span.start - covered
    covered = Math.max(covered, span.start + span.duration)
    span.left = span.start - offset
    span.right = span.left + (timed ? Math.max(1, span.duration) : 1)
    total = Math.max(total, span.right)
  }
  let last = 0
  for (const span of spans) {
    if (Number.isFinite(span.start)) last = span.left
    else { span.left = last; span.right = last + 1 }
  }
  return { spans, total }
}

export function TrajectoryTimeline({
  rows,
  matches,
  timed,
  actualTime,
  select,
  range,
  setRange,
}: {
  rows: Entry[]
  matches: ReadonlySet<string> | null
  timed: boolean
  actualTime: boolean
  select: (row: Entry) => void
  range: Selection
  setRange: (r: Selection) => void
}) {
  const t = useLabels()
  const [zoom, setZoom] = useState(1)
  const drag = useRef<{ x: number; left: number; pan: boolean; start: number } | null>(null)
  // Duration and wall time are independent: preserve overlaps in wall-clock
  // mode, otherwise pack records together in event sequence.
  const { spans, total } = useMemo(() => timelineSpans(rows, timed, actualTime), [rows, timed, actualTime])
  function index(el: HTMLDivElement, x: number) {
    const fraction = (x - el.getBoundingClientRect().left + el.scrollLeft) / el.scrollWidth
    const at = fraction * total
    let closest = 0
    let distance = Infinity
    spans.forEach(({ left, right }, i) => {
      const diff = Math.max(left - at, at - right, 0)
      if (diff < distance) { closest = i; distance = diff }
    })
    return closest
  }
  return (
    <div className="flex border-y bg-muted/30 text-xs">
      <div className="pr-1 text-right text-muted-foreground">
        {['input', 'model', 'tool'].map((label) => (
          <div className="h-4" key={label}>
            {t(label)}
          </div>
        ))}
      </div>
      <div
        className="min-w-0 flex-1 select-none overflow-x-auto"
        onContextMenu={(e) => e.preventDefault()}
        onWheel={(e) => setZoom((z) => Math.min(32, Math.max(1, z * (e.deltaY < 0 ? 1.25 : 0.8))))}
        onDoubleClick={() => {
          setZoom(1)
          setRange(null)
        }}
        onPointerDown={(e) => {
          if (!rows.length || e.pointerType !== 'mouse') return
          const el = e.currentTarget
          drag.current = { x: e.clientX, left: el.scrollLeft, pan: e.button === 2, start: index(el, e.clientX) }
        }}
        onPointerMove={(e) => {
          const d = drag.current
          if (!d || !e.buttons || Math.abs(e.clientX - d.x) < 4) return
          e.currentTarget.setPointerCapture(e.pointerId)
          if (d.pan) e.currentTarget.scrollLeft = d.left + d.x - e.clientX
          else {
            const end = index(e.currentTarget, e.clientX)
            setRange([Math.min(d.start, end), Math.max(d.start, end)])
          }
        }}
        onPointerCancel={() => {
          drag.current = null
        }}
        onPointerUp={() => {
          drag.current = null
        }}
      >
        <div className="relative h-12" style={{ width: zoom * 100 + '%' }}>
          {rows.map((r, i) => {
            const { left, right, lane } = spans[i]
            const matched = matches?.has(r.id)
            const label = [r.label, r.startedAt, r.preview?.slice(0, 120) || r.argumentsPreview?.slice(0, 120)].join(' · ')
            return (
              <button
                key={r.id}
                data-search-match={matched}
                aria-label={label}
                title={label}
                onClick={() => select(r)}
                className={cn(
                  'absolute h-2.5 border-r border-background hover:brightness-75',
                  r.status === 'failed'
                    ? 'bg-destructive'
                    : lane === 1
                      ? 'bg-purple-500'
                      : lane === 2
                        ? 'bg-warning'
                        : r.type === 'user'
                          ? 'bg-info'
                          : 'bg-muted-foreground',
                  matched && 'z-10 ring-1 ring-inset ring-foreground',
                  (matched === false || (range && (i < range[0] || i > range[1]))) && 'opacity-25',
                )}
                style={{ top: 3 + 16 * lane, left: left / total * 100 + '%', width: (right - left) / total * 100 + '%', minWidth: 2 }}
              />
            )
          })}
        </div>
      </div>
    </div>
  )
}

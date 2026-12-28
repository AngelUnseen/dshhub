import { useRef, useState } from 'react'
import { cn } from '@/shared/lib/utils'
import type { Entry } from './api'
import { useLabels } from './common'

export function tint(type?: string) {
  switch (type) {
    case 'assistant':
      return 'bg-purple-500/15 text-purple-700 dark:text-purple-300'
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

export function Timeline({
  rows,
  timed,
  select,
  range,
  setRange,
}: {
  rows: Entry[]
  timed: boolean
  select: (row: Entry) => void
  range: Selection
  setRange: (r: Selection) => void
}) {
  const t = useLabels()
  const [zoom, setZoom] = useState(1)
  const drag = useRef<{ x: number; left: number; pan: boolean; start: number } | null>(null)
  const weights = rows.map((r) => (timed && r.durationMs ? Math.max(1, Math.log2(1 + r.durationMs)) : 1))
  const total = weights.reduce((a, b) => a + b, 0)
  let cursor = 0
  const spans = rows.map((r, i) => {
    const left = cursor
    cursor += weights[i] / total
    const lane = r.type === 'assistant' ? 1 : r.type === 'tool' ? 2 : 0
    return { left, right: cursor, lane }
  })
  function index(el: HTMLDivElement, x: number) {
    const fraction = (x - el.getBoundingClientRect().left + el.scrollLeft) / el.scrollWidth
    const i = spans.findIndex((s) => s.right > fraction)
    return i < 0 ? rows.length - 1 : i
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
          if (e.pointerType !== 'mouse') return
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
            const label = [r.label, r.startedAt, r.preview || r.argumentsPreview].join(' · ')
            return (
              <button
                key={r.id}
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
                  range && (i < range[0] || i > range[1]) && 'opacity-25',
                )}
                style={{ top: 3 + 16 * lane, left: left * 100 + '%', width: (right - left) * 100 + '%' }}
              />
            )
          })}
        </div>
      </div>
    </div>
  )
}

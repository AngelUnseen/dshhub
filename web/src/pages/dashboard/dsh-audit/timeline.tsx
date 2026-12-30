import { useCallback, useEffect, useMemo, useRef, useState, type PointerEvent as ReactPointerEvent } from 'react'
import { cn } from '@/shared/lib/utils'
import type { Entry } from './api'
import { useLabels } from './common'
import {
  deriveTrajectoryTimeline, formatTimelineOffset, timelineRecordDetail,
  type Selection, type TimelineMode, type TimelineSpan,
} from './timeline'

export { tint } from './timeline'
export type { Selection, TimelineMode } from './timeline'

const MIN_DRAG_PX = 3
const MIN_ZOOM_SPANS = 4
const MIN_TIMED_ZOOM_SPANS = 20
const EDGE_PAN_ZONE = 0.08
const EDGE_PAN_STEP = 0.025
const MAX_EDGE_PAN_PX = 32
const TOOLTIP_DELAY_MS = 500

function clamp(value: number, min: number, max: number) {
  return Math.min(max, Math.max(min, value))
}

function orderedRange(a: number, b: number) {
  return a <= b ? { start: a, end: b } : { start: b, end: a }
}

function centeredRange(center: number, width: number, min: number, max: number) {
  const size = Math.min(max - min, Math.max(0, width))
  const start = clamp(center - size / 2, min, max - size)
  return { start, end: start + size }
}

function formatRecordedTime(ms: number) {
  return new Date(ms).toLocaleTimeString(undefined, {
    hour: '2-digit', minute: '2-digit', second: '2-digit', fractionalSecondDigits: 3,
  })
}

function tooltipText(index: number, rows: Entry[], mode: TimelineMode, t: ReturnType<typeof useLabels>) {
  const row = rows[index]
  if (!row) return ''
  const detail = timelineRecordDetail(row)
  const heading = t(row.type === 'assistant' ? 'assistant' : row.type === 'unknown' ? 'unknownEvent' : row.type)
  const duration = detail.durationMs === undefined ? null : t('totalDuration') + ' ' + formatTimelineOffset(detail.durationMs, t)
  const range = detail.startedAt === undefined ? null
    : detail.durationMs === undefined
      ? t('startedAt') + ' ' + formatRecordedTime(detail.startedAt)
      : `${formatRecordedTime(detail.startedAt)} → ${formatRecordedTime(detail.startedAt + detail.durationMs)}`
  const ttft = detail.ttftMs !== undefined && detail.decodingMs !== undefined
    ? t('ttft') + ' ' + formatTimelineOffset(detail.ttftMs, t) + ' · ' + t('decode') + ' ' + formatTimelineOffset(detail.decodingMs, t)
    : null
  return [heading, range, duration, ttft].filter(Boolean).join('\n') || (mode === 'sequence' ? heading : '')
}

interface Hover {
  fraction: number
  recordIndex: number | null
  clientX: number
  clientY: number
}

export function TrajectoryTimeline({
  rows,
  matches,
  mode,
  selectedIndex = null,
  range,
  onRangeChange,
  onRecordSelect,
  onRecordFocus,
  hasEarlierRecords = false,
  onLoadEarlier,
}: {
  rows: Entry[]
  matches: ReadonlySet<number> | null
  mode: TimelineMode
  selectedIndex?: number | null
  range: Selection
  onRangeChange: (r: Selection) => void
  onRecordSelect?: (index: number) => void
  onRecordFocus?: (index: number) => void
  hasEarlierRecords?: boolean
  onLoadEarlier?: () => Promise<boolean> | void
}) {
  const t = useLabels()
  const rootRef = useRef<HTMLElement>(null)
  const trackRef = useRef<HTMLDivElement>(null)
  const dragRef = useRef<{ pointerId: number; anchorTime: number; anchorClientX: number; recordIndex: number | null } | null>(null)
  const panRef = useRef<{ pointerId: number; anchorClientX: number; anchorStart: number; moved: boolean; pannable: boolean } | null>(null)
  const [draft, setDraft] = useState<Selection>(null)
  const [hover, setHover] = useState<Hover | null>(null)
  const [tooltip, setTooltip] = useState<{ text: string; x: number; y: number } | null>(null)
  const [loadingEarlier, setLoadingEarlier] = useState(false)
  const [panning, setPanning] = useState(false)
  const [viewport, setViewport] = useState<{ start: number; end: number } | null>(null)

  const model = useMemo(() => deriveTrajectoryTimeline(rows, mode), [rows, mode])
  const detailByIndex = useMemo(() => new Map(rows.map((row, index) => [index, timelineRecordDetail(row)])), [rows])

  useEffect(() => {
    if (model && range && (range.end < model.start || range.start > model.end)) onRangeChange(null)
  }, [model, onRangeChange, range])
  useEffect(() => {
    if (!model) return
    setViewport(current => current && (current.end < model.start || current.start > model.end) ? null : current)
  }, [model])
  useEffect(() => {
    if (!model || selectedIndex == null) return
    const selected = model.spans.find(span => span.index === selectedIndex)
    if (!selected) return
    setViewport((current) => {
      if (!current) return current
      if (selected.end > current.start && selected.start < current.end) return current
      const duration = Math.max(1, current.end - current.start)
      const desired = selected.end <= current.start ? selected.start : selected.end - duration
      const start = clamp(desired, model.start, Math.max(model.start, model.end - duration))
      return start === current.start ? current : { start, end: start + duration }
    })
  }, [model, selectedIndex])

  const fullDuration = Math.max(1, (model?.end ?? 0) - (model?.start ?? 0))
  const viewportDuration = Math.min(fullDuration, Math.max(1, (viewport?.end ?? 0) - (viewport?.start ?? 0)))
  const viewportStart = !model || !viewport ? model?.start ?? 0
    : clamp(viewport.start, model.start, model.end - viewportDuration)
  const domainStart = viewport ? viewportStart : model?.start ?? 0
  const domainDuration = viewport ? viewportDuration : fullDuration

  useEffect(() => {
    const root = rootRef.current
    if (!root) return
    const onWheel = (event: WheelEvent) => {
      event.preventDefault()
      const track = trackRef.current
      if (!track || !model) return
      const rect = track.getBoundingClientRect()
      const anchorFraction = clamp((event.clientX - rect.left) / Math.max(1, rect.width), 0, 1)
      const minSpan = Math.min(mode === 'sequence' ? MIN_ZOOM_SPANS : MIN_TIMED_ZOOM_SPANS, fullDuration)
      const nextDuration = clamp(domainDuration * Math.exp(event.deltaY * 0.0015), minSpan, fullDuration)
      if (nextDuration >= fullDuration * 0.999) {
        setViewport(null)
        return
      }
      const anchorTime = domainStart + anchorFraction * domainDuration
      const nextStart = clamp(anchorTime - anchorFraction * nextDuration, model.start, model.end - nextDuration)
      setViewport({ start: nextStart, end: nextStart + nextDuration })
    }
    root.addEventListener('wheel', onWheel, { passive: false })
    return () => root.removeEventListener('wheel', onWheel)
  }, [domainDuration, domainStart, fullDuration, mode, model])

  const nearestIndex = useCallback((fraction: number) => {
    if (!model) return 0
    const at = domainStart + fraction * domainDuration
    let best = model.spans[0]
    let distance = Infinity
    for (const span of model.spans) {
      const diff = Math.max(span.start - at, at - span.end, 0)
      if (diff < distance) { best = span; distance = diff }
    }
    return best?.index ?? 0
  }, [model, domainStart, domainDuration])

  useEffect(() => {
    if (!hover || hover.recordIndex !== null || draft) {
      setTooltip(null)
      return
    }
    const timer = setTimeout(() => {
      setTooltip({ text: tooltipText(nearestIndex(hover.fraction), rows, mode, t), x: hover.clientX, y: hover.clientY })
    }, TOOLTIP_DELAY_MS)
    return () => clearTimeout(timer)
  }, [hover, draft, rows, mode, t, nearestIndex])

  const domainStyle = model ? {
    '--tl-left': `${-(domainStart - model.start) / domainDuration * 100}%`,
    '--tl-width': `${fullDuration / domainDuration * 100}%`,
  } as React.CSSProperties : undefined

  function fractionAt(event: ReactPointerEvent<HTMLDivElement>) {
    const rect = event.currentTarget.getBoundingClientRect()
    return clamp((event.clientX - rect.left) / Math.max(1, rect.width), 0, 1)
  }

  function recordIndexAt(event: ReactPointerEvent<HTMLDivElement>) {
    const target = event.target instanceof HTMLElement ? event.target : null
    const value = target?.closest<HTMLElement>('[data-timeline-record-index]')?.dataset.timelineRecordIndex
    const index = Number(value)
    return value === undefined || !Number.isFinite(index) ? null : index
  }

  function onPointerDown(event: ReactPointerEvent<HTMLDivElement>) {
    if (event.button === 2) {
      panRef.current = {
        pointerId: event.pointerId, anchorClientX: event.clientX, anchorStart: domainStart,
        moved: false, pannable: viewport !== null,
      }
      setPanning(true)
      event.currentTarget.setPointerCapture(event.pointerId)
      return
    }
    if (event.button !== 0 || !model) return
    const fraction = fractionAt(event)
    const anchorTime = domainStart + fraction * domainDuration
    const recordIndex = recordIndexAt(event)
    setHover({ fraction, recordIndex, clientX: event.clientX, clientY: event.clientY })
    dragRef.current = { pointerId: event.pointerId, anchorTime, anchorClientX: event.clientX, recordIndex }
    event.currentTarget.setPointerCapture(event.pointerId)
    setDraft({ start: anchorTime, end: anchorTime })
  }

  function onPointerMove(event: ReactPointerEvent<HTMLDivElement>) {
    const rect = event.currentTarget.getBoundingClientRect()
    const fraction = fractionAt(event)
    const recordIndex = recordIndexAt(event)
    setHover({ fraction, recordIndex, clientX: event.clientX, clientY: event.clientY })
    const pan = panRef.current
    if (pan && pan.pointerId === event.pointerId) {
      if (Math.abs(event.clientX - pan.anchorClientX) >= MIN_DRAG_PX) pan.moved = true
      if (!pan.pannable || !model) return
      const delta = (event.clientX - pan.anchorClientX) / Math.max(1, rect.width)
      const nextStart = clamp(pan.anchorStart - delta * domainDuration, model.start, model.end - domainDuration)
      setViewport({ start: nextStart, end: nextStart + domainDuration })
      return
    }
    const drag = dragRef.current
    if (!drag || drag.pointerId !== event.pointerId || !model) return
    let nextDomainStart = domainStart
    if (viewport) {
      const localX = event.clientX - rect.left
      const edgeWidth = Math.min(MAX_EDGE_PAN_PX, Math.max(1, rect.width * EDGE_PAN_ZONE))
      const direction = localX < edgeWidth ? -1 : localX > rect.width - edgeWidth ? 1 : 0
      if (direction !== 0) {
        const distance = direction < 0 ? edgeWidth - localX : localX - (rect.width - edgeWidth)
        const strength = clamp(distance / edgeWidth, 0, 1)
        const desired = domainStart + direction * domainDuration * EDGE_PAN_STEP * Math.max(0.2, strength)
        nextDomainStart = clamp(desired, model.start, model.end - domainDuration)
        if (nextDomainStart !== domainStart) setViewport({ start: nextDomainStart, end: nextDomainStart + domainDuration })
      }
    }
    setDraft(orderedRange(drag.anchorTime, nextDomainStart + fraction * domainDuration))
  }

  function onPointerEnd(event: ReactPointerEvent<HTMLDivElement>) {
    const pan = panRef.current
    if (pan && pan.pointerId === event.pointerId) {
      const moved = pan.moved || Math.abs(event.clientX - pan.anchorClientX) >= MIN_DRAG_PX
      panRef.current = null
      setPanning(false)
      if (!moved) onRangeChange(null)
      return
    }
    const drag = dragRef.current
    if (!drag || drag.pointerId !== event.pointerId || !model) return
    const pointFraction = fractionAt(event)
    const selected = orderedRange(drag.anchorTime, domainStart + pointFraction * domainDuration)
    const click = Math.abs(event.clientX - drag.anchorClientX) < MIN_DRAG_PX
    dragRef.current = null
    setDraft(null)
    const clicked = click && drag.recordIndex !== null
      ? model.spans.find(span => span.index === drag.recordIndex)
      : undefined
    if (clicked) {
      onRangeChange(null)
      onRecordSelect?.(clicked.index)
      return
    }
    const minimum = Math.min(domainDuration, fullDuration / Math.max(1, model.spans.length))
    const committed = selected.end - selected.start < minimum
      ? centeredRange(click ? selected.start : (selected.start + selected.end) / 2, minimum, model.start, model.end)
      : selected
    onRangeChange(committed)
    if (click) onRecordFocus?.(nearestIndex(pointFraction))
  }

  const loadEarlier = () => {
    if (!onLoadEarlier || loadingEarlier) return
    setLoadingEarlier(true)
    void Promise.resolve(onLoadEarlier()).finally(() => setLoadingEarlier(false))
  }
  const showsEarlierBoundary = hasEarlierRecords && model !== null && domainStart === model.start
  const visibleRange = draft ?? range
  const rangeFraction = (r: Selection) => !model || !r ? null : {
    start: (clamp(r.start, model.start, model.end) - domainStart) / domainDuration,
    end: (clamp(r.end, model.start, model.end) - domainStart) / domainDuration,
  }
  const visibleFraction = rangeFraction(visibleRange)

  return (
    <section ref={rootRef} aria-label={t('trajectory')} className="flex border-y bg-muted/30 text-xs">
      <div className="shrink-0 pr-1 text-right text-muted-foreground" aria-hidden="true">
        {['input', 'model', 'tool'].map(label => <div className="h-4" key={label}>{t(label)}</div>)}
      </div>
      <div
        ref={trackRef}
        tabIndex={0}
        aria-label={t('trajectory')}
        className="relative h-12 min-w-0 flex-1 select-none overflow-hidden"
        data-panning={panning || undefined}
        onKeyDown={(e) => { if (e.key === 'Escape' && range) onRangeChange(null) }}
        onPointerDown={onPointerDown}
        onPointerMove={onPointerMove}
        onPointerUp={onPointerEnd}
        onPointerCancel={() => { dragRef.current = null; panRef.current = null; setDraft(null); setHover(null); setPanning(false) }}
        onPointerLeave={() => { if (!dragRef.current && !panRef.current) setHover(null) }}
        onDoubleClick={(e) => { e.preventDefault(); onRangeChange(null) }}
        onContextMenu={e => e.preventDefault()}
      >
        {showsEarlierBoundary && (
          <button type="button" data-earlier-history disabled={loadingEarlier || !onLoadEarlier}
            aria-label={t('loadEarlier')} title={t('loadEarlier')}
            className="absolute left-0 top-0 z-30 h-full w-5 border-r bg-muted text-center text-muted-foreground hover:text-foreground"
            onPointerDown={e => e.stopPropagation()} onPointerMove={e => e.stopPropagation()}
            onClick={loadEarlier}>
            …
          </button>
        )}
        {!model && <span className="absolute left-2 top-4 text-muted-foreground">{t('timingNotRecorded')}</span>}
        {hover && hover.recordIndex === null && !draft && (
          <span aria-hidden="true" className="pointer-events-none absolute inset-y-0 w-px bg-foreground/40"
            style={{ left: hover.fraction * 100 + '%' }} />
        )}
        {visibleFraction && (
          <>
            <div aria-hidden="true" className="pointer-events-none absolute inset-y-0 bg-info/20"
              style={{ left: visibleFraction.start * 100 + '%', width: (visibleFraction.end - visibleFraction.start) * 100 + '%' }} />
            <div aria-hidden="true" className="pointer-events-none absolute inset-y-0 border-x border-info"
              style={{ left: visibleFraction.start * 100 + '%', width: (visibleFraction.end - visibleFraction.start) * 100 + '%' }} />
          </>
        )}
        {model && (
          <>
            <div className="pointer-events-none absolute inset-y-0" style={domainStyle} aria-hidden="true">
              {model.turnBoundaries.filter(b => b.time > model.start && b.time >= domainStart && b.time <= domainStart + domainDuration)
                .map(boundary => (
                  <span key={boundary.turn} className="absolute inset-y-0 border-l border-dashed border-muted-foreground/40"
                    style={{ left: (boundary.time - model.start) / fullDuration * 100 + '%' }} />
                ))}
            </div>
            <div className="absolute inset-y-0" style={domainStyle}>
              {model.spans
                .filter(span => span.index === selectedIndex || (span.end >= domainStart && span.start <= domainStart + domainDuration))
                .map((span: TimelineSpan) => {
                  const detail = detailByIndex.get(span.index)
                  const ttft = detail?.ttftMs
                  const decoding = detail?.decodingMs
                  const ttftFraction = ttft != null && decoding != null && ttft + decoding > 0
                    ? ttft / (ttft + decoding) : null
                  const left = (span.start - model.start) / fullDuration * 100
                  const width = Math.max(0.15, (span.end - span.start) / fullDuration * 100)
                  const matched = matches?.has(span.index) ?? null
                  const selected = visibleRange != null && span.start <= visibleRange.end && span.end >= visibleRange.start
                  return (
                    <span
                      key={span.index}
                      data-timeline-record-index={span.index}
                      data-selected={selected || undefined}
                      data-search-match={matched === null ? undefined : matched ? 'true' : 'false'}
                      data-assistant-timing={ttftFraction == null ? undefined : 'true'}
                      aria-hidden="true"
                      className={cn(
                        'absolute h-2.5 border-r border-background',
                        span.isError ? 'bg-destructive'
                          : span.lane === 1 ? 'bg-purple-500'
                            : span.lane === 2 ? 'bg-warning'
                              : span.kind === 'user' ? 'bg-info' : 'bg-muted-foreground',
                        hover?.recordIndex === span.index && 'brightness-75',
                        span.index === selectedIndex && 'ring-1 ring-foreground',
                        (matched === false || (range && !selected)) && 'opacity-25',
                        visibleRange && !selected && 'opacity-25',
                      )}
                      style={{ top: 3 + 16 * span.lane, left: left + '%', width: width + '%', minWidth: 2 }}
                    >
                      {ttftFraction != null && (
                        <span className="absolute inset-y-0 left-0 bg-foreground/35"
                          style={{ width: ttftFraction * 100 + '%' }} />
                      )}
                    </span>
                  )
                })}
            </div>
          </>
        )}
        {tooltip && (
          <div role="tooltip" className="pointer-events-none fixed z-50 whitespace-pre-wrap rounded-md border bg-popover px-2 py-1 text-[11px] leading-4 text-popover-foreground shadow-md"
            style={{ left: Math.min(tooltip.x + 8, window.innerWidth - 240), top: tooltip.y + 16 }}>
            {tooltip.text}
          </div>
        )}
      </div>
    </section>
  )
}

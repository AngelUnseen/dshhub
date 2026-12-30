import { useEffect, useMemo, useRef } from 'react'
import { useVirtualizer } from '@tanstack/react-virtual'
import {
  ChevronRight, Cpu, HelpCircle, Info, Minimize2, Settings, Sparkles, User, Wrench,
} from 'lucide-react'
import { cn } from '@/shared/lib/utils'
import { useLabels } from './common'
import type { Entry } from './api'
import { tint } from './timeline.ts'
import { groupKey, sectionLabel, SYSTEM_CHANGE_KEY, type SummaryKind, type TableRecord, type VirtualRow } from './trajectory-rows'

export function excerpt(text = '') {
  const clean = text.slice(0, 2048)
    .replace(/!?(?:\[([^\]]*)\])\([^)]*\)/g, '$1')
    .replace(/[*`#~]/g, '').replace(/\s+/g, ' ').trim()
  return clean.length > 512 || text.length > 2048 ? clean.slice(0, 512) + '…' : clean
}

export interface RequestInfo {
  number: number
  status?: string
  purpose?: string
  rowId: string
}

type Actions = {
  selected?: string
  selectedRequest?: string
  select: (record: Entry, asRequest?: boolean) => void
  selectRequest: (row: Entry) => void
  expandSummary: (record: TableRecord, kind: SummaryKind) => void
  toggleTurn: (turn: number) => void
  toggleAssistant: (id: string) => void
  toggleTool: (id: string) => void
}

const ROW_HEIGHT = 30
const VIRTUALIZATION_THRESHOLD = 100
const OVERSCAN = 12

function KindIcon({ type }: { type: string }) {
  switch (type) {
    case 'system': return <Settings size={12} />
    case 'user': return <User size={12} />
    case 'context': return <Info size={12} />
    case 'compacted': return <Minimize2 size={12} />
    case 'assistant': return <Sparkles size={12} />
    case 'tool':
    case 'subtool': return <Wrench size={12} />
    case 'command': return <Cpu size={12} />
    default: return <HelpCircle size={12} />
  }
}

function kindLabel(type: string, t: ReturnType<typeof useLabels>) {
  if (type === 'unknown') return t('unknownEvent')
  if (type === 'command') return t('command')
  return t(type)
}

function displayText(record: Entry, t: ReturnType<typeof useLabels>) {
  if (record.changeKind) return t(SYSTEM_CHANGE_KEY[record.changeKind])
  const summary = excerpt(record.preview || record.reasoning || record.result || record.failure)
    || record.label || record.calls?.map(call => call.name).join(', ')
  if (summary) return summary
  if (!record.attachments?.length) return t('noContent')
  return record.attachments.map((file, index) => {
    const image = file.mediaType?.startsWith('image/') || /\.(png|jpe?g|gif|webp)$/i.test(file.entryPath ?? '')
    return file.name || (image ? t('trajectoryImage', { index: index + 1 }) : t('attachments'))
  }).join(', ')
}

export function TrajectoryTable({
  records, virtualRows, allRecords, requestInfos, collapsedTurns, focusIndexes,
  matches, hasOlderRecords, olderBusy, onLoadOlder, actions, scrollRef,
}: {
  records: TableRecord[]
  virtualRows: VirtualRow[]
  allRecords: TableRecord[]
  requestInfos: Map<string, RequestInfo>
  collapsedTurns: ReadonlySet<number>
  focusIndexes: ReadonlySet<string>
  matches: ReadonlySet<string> | null
  hasOlderRecords?: boolean
  olderBusy?: boolean
  onLoadOlder?: () => void
  actions: Actions
  scrollRef: React.RefObject<HTMLDivElement | null>
}) {
  const t = useLabels()
  const paneRef = scrollRef
  const virtualizationEnabled = !!hasOlderRecords || records.length > VIRTUALIZATION_THRESHOLD

  const requestBoundaries = useMemo(() => {
    const map = new Map<string, string>()
    for (const record of records) {
      const key = groupKey(record.record.turn, record.record.step, record.record.groupId)
      if (!requestInfos.has(key) || map.has(key)) continue
      if (record.record.type === 'user' || record.record.type === 'context' || record.record.type === 'system') continue
      map.set(key, record.record.id)
    }
    return map
  }, [records, requestInfos])

  const boundaryOffsets = useMemo(() => {
    const offsets = new Map<string, number>()
    for (const row of virtualRows) {
      row.entries.forEach(({ record }, index) => offsets.set(record.key, index * 8))
    }
    return offsets
  }, [virtualRows])

  const virtualizer = useVirtualizer({
    count: virtualizationEnabled ? virtualRows.length : 0,
    enabled: virtualizationEnabled,
    getScrollElement: () => paneRef.current,
    estimateSize: i => virtualRows[i]?.height ?? ROW_HEIGHT,
    getItemKey: i => virtualRows[i]?.key ?? i,
    overscan: OVERSCAN,
    scrollMargin: hasOlderRecords ? ROW_HEIGHT : 0,
    initialRect: { width: 0, height: 600 },
  })
  const virtualItems = virtualizationEnabled ? virtualizer.getVirtualItems() : []
  const virtualTop = Math.max(0, (virtualItems[0]?.start ?? 0) - (hasOlderRecords ? ROW_HEIGHT : 0))
  const virtualBottom = virtualItems.length === 0 ? 0
    : Math.max(0, virtualizer.getTotalSize() + (hasOlderRecords ? ROW_HEIGHT : 0) - (virtualItems.at(-1)?.end ?? 0))
  const rendered = virtualizationEnabled
    ? virtualItems.flatMap(item => (virtualRows[item.index]?.entries ?? []).map(entry => ({
      record: entry.record,
      position: entry.logicalIndex,
      terminal: entry.record.requestOnly
        && virtualRows[item.index]?.entries.at(-1)?.record.requestOnly === true
        && entry.record === virtualRows[item.index]?.entries.at(-1)?.record,
    })))
    : records.map((record, position) => ({
      record,
      position,
      terminal: record.requestOnly && position === records.length - 1,
    }))

  // Follow the tail when new records append while the pane is near the bottom.
  const followTail = useRef(true)
  useEffect(() => {
    if (virtualizationEnabled && followTail.current && virtualRows.length) {
      virtualizer.scrollToIndex(virtualRows.length - 1, { align: 'end' })
    }
  }, [virtualRows.length, virtualizationEnabled, virtualizer])

  return (
    <div
      ref={paneRef}
      onScroll={e => {
        followTail.current = e.currentTarget.scrollHeight - e.currentTarget.scrollTop - e.currentTarget.clientHeight < 24
      }}
      className={cn('min-w-0 overflow-auto text-[13px] [container-type:inline-size]',
        actions.selected ? 'h-[42vh] min-[1281px]:h-[68vh]' : 'h-[68vh]')}
    >
      {!records.length && <p className="p-6 text-center">{t('empty')}</p>}
      <table className="w-full border-collapse table-fixed">
        <colgroup>
          <col className="w-[122px]" />
          <col />
        </colgroup>
        <tbody>
          {hasOlderRecords && (
            <tr className="h-[30px]">
              <td colSpan={2} className="border-b text-center">
                <button type="button" disabled={olderBusy || !onLoadOlder} onClick={onLoadOlder}
                  aria-label={t('loadEarlier')} className="text-xs text-info hover:underline">
                  {olderBusy ? t('loadEarlier') : t('loadEarlier')}
                </button>
              </td>
            </tr>
          )}
          {virtualTop > 0 && <tr aria-hidden="true" style={{ height: virtualTop }}><td colSpan={2} /></tr>}
          {rendered.map(({ record, position, terminal }) => {
            const entry = record.record
            const summaryKind = record.summaryKind
            const isSummary = summaryKind !== undefined
            const key = groupKey(entry.turn, entry.step, entry.groupId)
            const info = !isSummary && requestBoundaries.get(key) === entry.id ? requestInfos.get(key) : undefined
            const requestSelected = info != null && info.rowId === actions.selectedRequest
            const requestError = info?.status === 'failed' || info?.status === 'interrupted'
            const divideTurn = record.turnStart && position > 0
            const section = sectionLabel(entry.turn, t)
            const focused = !isSummary && !record.requestOnly && focusIndexes.has(entry.id)
            return (
              <tr
                key={record.key}
                data-record-index={!isSummary && !record.requestOnly ? entry.id : undefined}
                data-kind={entry.type}
                data-turn-start={record.turnStart || undefined}
                data-collapsed-summary={summaryKind}
                data-timeline-focus={isSummary || matches === null ? undefined : focused ? 'inside' : 'outside'}
                aria-selected={!isSummary && !record.requestOnly && entry.id === actions.selected}
                className={cn(
                  'group',
                  divideTurn && '[&>td]:relative [&>td]:before:pointer-events-none [&>td]:before:absolute [&>td]:before:inset-x-0 [&>td]:before:top-0 [&>td]:before:z-[1] [&>td]:before:h-0.5 [&>td]:before:-translate-y-1/2 [&>td]:before:bg-border [&>td]:before:content-[""]',
                  summaryKind ? 'h-[20px]' : record.requestOnly ? (terminal ? 'h-[9px]' : 'h-0') : 'h-[30px]',
                  !isSummary && !record.requestOnly && 'hover:bg-muted/60',
                  entry.id === actions.selected && 'bg-info/10',
                  matches !== null && !isSummary && !record.requestOnly && !matches.has(entry.id) && 'opacity-40',
                )}
                onClick={() => {
                  if (record.requestOnly) return
                  if (isSummary) actions.expandSummary(record, summaryKind)
                  else actions.select(entry)
                }}
                onDoubleClick={() => {
                  if (isSummary || record.requestOnly) return
                  if (entry.turn != null && collapsedTurns.has(entry.turn)) {
                    actions.toggleTurn(entry.turn)
                    return
                  }
                  const assistantCalls = entry.type === 'assistant'
                    && allRecords.slice(position + 1).some(candidate =>
                      candidate.record.type === 'tool' || candidate.record.type === 'subtool')
                  if (assistantCalls) {
                    actions.toggleAssistant(entry.id)
                    return
                  }
                  if (record.turnStart && entry.turn != null) actions.toggleTurn(entry.turn)
                }}
              >
                <td className="relative align-middle">
                  {info && (
                    <button type="button"
                      aria-label={t('requestNo', { n: info.number })}
                      aria-pressed={requestSelected}
                      style={{ marginLeft: boundaryOffsets.get(record.key) ?? 0 }}
                      className="group/request absolute -top-2 left-3 z-10 flex h-4 w-4 cursor-pointer items-center justify-center rounded-full [@container(max-width:620px)]:left-1.5"
                      onClick={(e) => { e.stopPropagation(); actions.selectRequest(entry) }}>
                      <span className={cn('h-[5px] w-[5px] rounded-full transition-colors',
                        requestSelected ? 'bg-info/20 ring-[1.5px] ring-info' : 'bg-muted-foreground/60 ring-2 ring-background',
                        requestError ? 'bg-destructive' : !requestSelected && 'group-hover/request:bg-info group-focus-visible/request:bg-info')} />
                      <span aria-hidden="true" data-label={t('requestNo', { n: info.number })}
                        className="pointer-events-none absolute left-[17px] whitespace-nowrap rounded-sm border bg-background px-1 font-mono text-[9px] leading-3 text-muted-foreground opacity-0 shadow-sm after:content-[attr(data-label)] group-hover/request:opacity-100 group-focus-visible/request:opacity-100" />
                    </button>
                  )}
                  {!isSummary && !record.requestOnly && entry.turn != null && record.turnStart && (
                    <span className={cn('absolute left-0 top-0 z-[3] select-none whitespace-nowrap rounded-br-sm px-[5px] py-px font-mono text-[8px] leading-[10px] tabular-nums',
                      entry.id === actions.selected ? 'bg-info/10 text-info' : 'bg-muted text-muted-foreground')}>
                      <span className="[@container(max-width:620px)]:hidden">{section}</span>
                      <span className="hidden [@container(max-width:620px)]:inline">#{entry.turn}</span>
                    </span>
                  )}
                  {!isSummary && !record.requestOnly && (
                    <span className="absolute inset-y-0 left-0 w-[3px]"
                      style={{ background: entry.id === actions.selected ? 'var(--color-info)' : undefined }} />
                  )}
                  {!isSummary && !record.requestOnly && (
                    <span className="absolute right-1 top-1/2 flex -translate-y-1/2 items-center gap-1">
                      <span className={cn('inline-flex items-center rounded px-1 text-[10px] font-semibold leading-[18px]', tint(entry.type))}>
                        <span aria-hidden="true" className="hidden [@container(max-width:620px)]:inline-flex"><KindIcon type={entry.type} /></span>
                        <span className="[@container(max-width:620px)]:sr-only">{kindLabel(entry.type, t)}</span>
                      </span>
                    </span>
                  )}
                </td>
                <td className="min-w-0 align-middle">
                  {record.requestOnly ? null : isSummary ? (
                    <span className="flex items-center gap-1 truncate text-muted-foreground" title={record.summary}>
                      <ChevronRight size={12} />… {record.summary}
                    </span>
                  ) : (
                    <span className="flex min-w-0 items-center gap-2">
                      <span className={cn('min-w-0 flex-1 truncate',
                        entry.type === 'tool' || entry.type === 'subtool' ? 'font-mono text-xs font-normal leading-[18px] text-muted-foreground' : undefined,
                        entry.status === 'failed' && 'text-destructive')}
                        title={displayText(entry, t)}>
                        {entry.late && <span className="text-muted-foreground">{t('lateEvent')} · </span>}
                        {(entry.type === 'tool' || entry.type === 'subtool') && entry.tool?.name && (
                          <span className="mr-[7px] font-normal text-foreground">{entry.tool.name}</span>
                        )}
                        {(entry.type === 'tool' || entry.type === 'subtool')
                          ? (entry.argumentsPreview || (!entry.tool?.name && displayText(entry, t)))
                          : displayText(entry, t)}
                      </span>
                      {(entry.type === 'tool' || entry.type === 'subtool') && entry.resultPreview && (
                        <span className={cn('max-w-[30%] shrink-0 truncate font-mono text-muted-foreground',
                          entry.status === 'failed' && 'text-destructive')}
                          title={entry.resultPreview}>
                          → {entry.resultPreview}
                        </span>
                      )}
                      {['failed', 'max-tokens', 'interrupted'].includes(entry.status ?? '') && (
                        <span className="shrink-0 text-xs text-destructive">
                          {t(entry.status === 'max-tokens' ? 'tokenLimit' : entry.status === 'failed' ? 'failed' : 'interrupted')}
                        </span>
                      )}
                    </span>
                  )}
                </td>
              </tr>
            )
          })}
          {virtualBottom > 0 && <tr aria-hidden="true" style={{ height: virtualBottom }}><td colSpan={2} /></tr>}
        </tbody>
      </table>
    </div>
  )
}

import { useEffect, useMemo, useRef } from 'react'
import { useVirtualizer } from '@tanstack/react-virtual'
import {
  ChevronRight, Cpu, HelpCircle, Info, Minimize2, Settings, Sparkles, User, Wrench,
} from 'lucide-react'
import { cn } from '@/shared/lib/utils'
import { Tooltip } from '@/shared/ui/tooltip'
import { useLabels } from './common'
import type { Entry } from './api'
import { tint } from './timeline'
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
  return excerpt(record.preview || record.reasoning || record.result || record.failure)
    || record.label || record.calls?.map(call => call.name).join(', ') || t('noContent')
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
      className={cn('min-w-0 overflow-auto text-[13px]',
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
            const requestSelected = info?.rowId === actions.selectedRequest
            const statusColor = info?.status === 'failed' || info?.status === 'interrupted'
              ? 'bg-destructive' : info?.status === 'pending' ? 'bg-warning' : 'bg-info'
            const section = sectionLabel(entry.turn, t)
            const focused = !isSummary && !record.requestOnly && focusIndexes.has(entry.id)
            return (
              <tr
                key={record.key}
                data-record-index={!isSummary && !record.requestOnly ? entry.id : undefined}
                data-kind={entry.type}
                data-collapsed-summary={summaryKind}
                data-timeline-focus={isSummary || matches === null ? undefined : focused ? 'inside' : 'outside'}
                aria-selected={!isSummary && !record.requestOnly && entry.id === actions.selected}
                className={cn(
                  'group',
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
                      title={t('requestNo', { n: info.number })}
                      aria-pressed={requestSelected}
                      className={cn('absolute left-0 top-1/2 z-10 flex h-5 w-5 -translate-y-1/2 items-center justify-center',
                        requestSelected && 'ring-1 ring-info rounded-full')}
                      onClick={(e) => { e.stopPropagation(); actions.selectRequest(entry) }}>
                      <span className={cn('h-[7px] w-[7px] rounded-full', statusColor)} />
                    </button>
                  )}
                  {!isSummary && !record.requestOnly && entry.turn != null && record.turnStart && (
                    <span className={cn('absolute left-5 top-1/2 -translate-y-1/2 text-[10px]',
                      entry.id === actions.selected ? 'text-info' : 'text-muted-foreground')}
                      title={section}>
                      <span className="hidden sm:inline">{section}</span>
                      <span className="sm:hidden">#{entry.turn}</span>
                    </span>
                  )}
                  {!isSummary && !record.requestOnly && (
                    <span className="absolute inset-y-0 left-0 w-[3px]"
                      style={{ background: entry.id === actions.selected ? 'var(--color-info)' : undefined }} />
                  )}
                  {!isSummary && !record.requestOnly && (
                    <span className="absolute right-1 top-1/2 flex -translate-y-1/2 items-center gap-1">
                      <Tooltip content={kindLabel(entry.type, t)}>
                        <span className={cn('inline-flex items-center gap-0.5 rounded px-1 text-[10px] font-semibold leading-[18px]', tint(entry.type))}>
                          <KindIcon type={entry.type} />
                          <span className="hidden lg:inline">{kindLabel(entry.type, t)}</span>
                        </span>
                      </Tooltip>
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
                        entry.type === 'tool' || entry.type === 'subtool' ? 'font-mono' : undefined,
                        entry.status === 'failed' && 'text-destructive')}
                        title={displayText(entry, t)}>
                        {entry.late && <span className="text-muted-foreground">{t('lateEvent')} · </span>}
                        {(entry.type === 'tool' || entry.type === 'subtool') && entry.tool?.name && (
                          <b className="mr-1.5">{entry.tool.name}</b>
                        )}
                        {(entry.type === 'tool' || entry.type === 'subtool')
                          ? (entry.argumentsPreview || displayText(entry, t))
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

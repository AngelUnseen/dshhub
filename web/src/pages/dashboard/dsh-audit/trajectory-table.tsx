import { useState } from 'react'
import { ChevronDown, ChevronRight } from 'lucide-react'
import { cn } from '@/shared/lib/utils'
import { duration, useLabels } from './common'
import type { Entry } from './api'
import { tint } from './timeline'

export function excerpt(text = '') {
  const clean = text.slice(0, 2048)
    .replace(/!?(?:\[([^\]]*)\])\([^)]*\)/g, '$1')
    .replace(/[*`#~]/g, '').replace(/\s+/g, ' ').trim()
  return clean.length > 512 || text.length > 2048 ? clean.slice(0, 512) + '…' : clean
}

type Row = {
  record: Entry
  first: boolean
  dim: boolean
  collapsed: boolean
  hasCalls: boolean
  folded: boolean
}
type Actions = {
  selected?: string
  select: (record: Entry, request?: boolean) => void
  toggleTurn: (turn: number) => void
  toggleCalls: (id: string) => void
}

function TrajectoryCell({ record }: { record: Entry }) {
  const t = useLabels()
  const tool = record.type === 'tool' || record.type === 'subtool'
  const args = record.argumentsPreview
  return (
    <>
      <span className={cn('shrink-0 rounded px-1.5 text-[10px] font-semibold leading-[19px]', tint(record.type))}>
        {t(record.type === 'unknown' ? 'unknownEvent' : record.type)}
      </span>
      {tool ? (
        <>
          <span className="w-[36%] truncate font-mono">
            <b>{record.tool?.name}</b> {args?.slice(0, 512)}
          </span>
          <span className={cn('min-w-0 flex-1 truncate font-mono', record.status === 'failed' && 'text-destructive')}>
            → {record.resultPreview || t(record.status === 'pending' ? 'waiting' : 'unrecorded')}
          </span>
        </>
      ) : (
        <span className="min-w-0 flex-1 truncate">
          {record.late && <span>{t('lateEvent')} · </span>}
          {record.requestOnly && <span>{t('requestNo', { n: record.requestNumber })} · </span>}
          {record.type === 'command' && <b className="mr-2 font-mono">{record.label}</b>}
          {excerpt(record.preview || record.reasoning || record.result || record.failure) || record.label || record.calls?.map(c => c.name).join(', ')}
        </span>
      )}
    </>
  )
}

function TrajectoryTurnHeader({ turn, collapsed, toggle }: { turn: number; collapsed: boolean; toggle: () => void }) {
  const t = useLabels()
  const Icon = collapsed ? ChevronRight : ChevronDown
  return (
    <button className="flex h-full w-14 shrink-0 items-center gap-0.5 truncate text-[10px] text-muted-foreground hover:text-foreground"
      aria-expanded={!collapsed} onClick={toggle}>
      <Icon size={12} />{turn >= 0 ? t('turn', { n: turn }) : t('context')}
    </button>
  )
}

function TrajectoryTurn({ row, actions }: { row: Row; actions: Actions }) {
  const t = useLabels()
  const { record, first, folded, collapsed } = row
  const turn = record.turn ?? 0
  const Toggle = folded ? ChevronRight : ChevronDown
  return (
    <div className={cn('flex h-[30px] min-w-0 items-center hover:bg-muted/60', first && 'border-t',
      row.dim && 'opacity-40', record.id === actions.selected && 'bg-info/10 shadow-[inset_2px_0_0_currentColor] shadow-info')}>
      {first ? <TrajectoryTurnHeader turn={turn} collapsed={collapsed} toggle={() => actions.toggleTurn(turn)} />
        : <span className="w-14 shrink-0" />}
      {record.type === 'assistant' ? (
        <button aria-label={t('requestNo', { n: record.requestNumber })}
          title={t('requestNo', { n: record.requestNumber })}
          className="flex h-full w-5 shrink-0 items-center justify-center text-muted-foreground hover:text-info"
          onClick={() => actions.select(record, true)}>
          <span className="h-[5px] w-[5px] rounded-full bg-current" />
        </button>
      ) : <span className="w-5 shrink-0" />}
      {row.hasCalls && !collapsed && (
        <button className="flex h-full w-5 shrink-0 items-center" aria-expanded={!folded}
          aria-label={t(folded ? 'showTools' : 'hideTools')} onClick={() => actions.toggleCalls(record.id)}>
          <Toggle size={12} />
        </button>
      )}
      <button id={'entry-' + record.id} aria-pressed={record.id === actions.selected}
        onClick={() => collapsed ? actions.toggleTurn(turn) : actions.select(record)}
        onDoubleClick={() => row.hasCalls ? actions.toggleCalls(record.id) : first && actions.toggleTurn(turn)}
        className={cn('flex h-full min-w-0 flex-1 items-center gap-2 px-1 text-left focus-visible:outline-offset-[-2px]',
          record.type === 'subtool' && 'pl-10', record.type === 'tool' && 'pl-5')}>
        <TrajectoryCell record={record} />
        {['failed', 'max-tokens', 'interrupted'].includes(record.status ?? '') && (
          <span className="max-w-[35%] shrink-0 truncate text-xs text-destructive">{t(record.status === 'max-tokens' ? 'tokenLimit' : record.status ?? 'failed')}</span>
        )}
        {record.usage && <span className="hidden shrink-0 gap-3 text-xs tabular-nums text-muted-foreground xl:inline-flex">
          <span title={t('input')}>{(record.usage.totalTokens ?? 0) - (record.usage.outputTokens ?? 0)}</span>
          <span title={t('output')}>{record.usage.outputTokens}</span>
          <span title={t('reasoning')}>{record.usage.reasoningTokens}</span>
        </span>}
        {record.durationMs != null && <span className="shrink-0 text-xs tabular-nums">{duration(record.durationMs)}</span>}
      </button>
    </div>
  )
}

export function TrajectoryTable({ rows, actions, scrollRef }: {
  rows: Row[]
  actions: Actions
  scrollRef: React.RefObject<HTMLDivElement | null>
}) {
  const t = useLabels()
  const [top, setTop] = useState(0)
  const start = Math.max(0, Math.min(Math.floor(top / 30) - 12, rows.length - 80))
  const count = Math.max(80, Math.ceil(window.innerHeight / 30) + 24)
  return (
    <div ref={scrollRef} onScroll={e => setTop(e.currentTarget.scrollTop)}
      className={cn('h-[68vh] min-w-0 overflow-auto text-[13px]', actions.selected && 'max-[1280px]:h-[32vh]')}>
      {!rows.length && <p className="p-6 text-center">{t('empty')}</p>}
      <div style={{ height: rows.length * 30, paddingTop: start * 30 }}>
        {rows.slice(start, start + count).map(row => <TrajectoryTurn key={row.record.id} row={row} actions={actions} />)}
      </div>
    </div>
  )
}

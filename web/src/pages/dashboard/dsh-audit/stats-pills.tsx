import type { ReactNode } from 'react'
import * as Popover from '@radix-ui/react-popover'
import { Database, Gauge, type LucideIcon } from 'lucide-react'
import { getPortalContainer } from '@/shared/lib/portal-container'
import { Button } from '@/shared/ui/button'
import type { ChatTurn } from './api'
import { duration, Metrics, num, Tokens, useLabels } from './common'
import type { SessionSnapshot } from './trajectory-snapshot-builder'

function StatPill({ icon: Icon, title, label, children }: {
  icon: LucideIcon
  title: string
  label: string
  children: ReactNode
}) {
  return (
    <Popover.Root>
      <Popover.Trigger asChild>
        <Button variant="ghost" size="xs" className="max-w-full gap-1.5 text-muted-foreground" title={title}>
          <Icon size={14} /><span className="truncate">{label}</span>
        </Button>
      </Popover.Trigger>
      <Popover.Portal container={getPortalContainer()}>
        <Popover.Content side="top" sideOffset={6} collisionPadding={12} aria-label={title}
          className="z-50 max-h-[var(--radix-popover-content-available-height)] w-72 max-w-[90vw] space-y-1 overflow-auto rounded-xl border bg-popover p-4 text-popover-foreground shadow-md">
          <h3 className="mb-2 flex items-center gap-2 border-b pb-2 text-sm font-medium"><Icon size={14} />{title}</h3>
          {children}
        </Popover.Content>
      </Popover.Portal>
    </Popover.Root>
  )
}

export function StatsPills({ stats: s, usage: u }: SessionSnapshot) {
  const t = useLabels()
  const input = (u?.uncachedInputTokens ?? 0) + (u?.cacheReadTokens ?? 0) + (u?.cacheWriteTokens ?? 0)
  const rate = input && u?.cacheReadTokens != null ? ((100 * u.cacheReadTokens) / input).toFixed(1) + '%' : null
  const speed = s?.decodeMs && s.decodeTokens ? ((1000 * s.decodeTokens) / s.decodeMs).toFixed(1) + ' tok/s' : null
  const latency = s?.ttftSteps && s.ttftMs ? duration(Math.round(s.ttftMs / s.ttftSteps)) : '—'
  const scale = t('scale', { turns: num(s?.turns), steps: num(s?.steps) })
  return (
    <div className="flex flex-wrap justify-center gap-1 py-4 text-xs tabular-nums text-muted-foreground">
      {!!s?.steps && (s.llmMs || s.toolMs || s.ttftSteps || speed ? (
        <StatPill icon={Gauge} title={t('stats')} label={speed ? scale + ' · ' + speed : scale}>
          <Metrics values={{
            llm: duration(s.llmMs), tool: duration(s.toolMs), ttft: latency,
            speed: speed ?? '—', decode: duration(s.decodeMs), decodeTokens: num(s.decodeTokens),
          }} />
        </StatPill>
      ) : <span className="flex items-center gap-1.5 px-2 leading-6"><Gauge size={14} />{scale}</span>)}
      {!!u?.totalTokens && (
        <StatPill icon={Database} title={t('tokens')}
          label={num(u.totalTokens) + ' tok' + (rate ? ' · ' + t('hit') + ' ' + rate : '')}>
          <Tokens usage={u} />
          {rate && <Metrics values={{ hit: rate }} />}
        </StatPill>
      )}
    </div>
  )
}

export function TurnUsagePanel({ turn }: { turn: ChatTurn }) {
  const t = useLabels()
  const total = turn.usage?.totalTokens
  if (total == null) return null
  const routes = turn.routes?.map(r => [r.provider, r.model].filter(Boolean).join('/')).join(' · ')
  return (
    <StatPill icon={Database} title={t('tokens')} label={t('tokens') + ' ' + num(total) + ' tok'}>
      {routes && <Metrics values={{ model: routes }} />}
      <Tokens usage={turn.usage} />
      <Metrics values={{ hit: turn.cacheHitPercent == null ? '—' : turn.cacheHitPercent + '%' }} />
    </StatPill>
  )
}

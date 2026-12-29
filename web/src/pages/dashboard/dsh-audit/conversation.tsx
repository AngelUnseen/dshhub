import { useState } from 'react'
import {
  ChevronDown,
  ChevronRight,
  Clock,
  Database,
  Gauge,
  GitBranch,
  Globe,
  Inbox,
  Layers,
  Package,
  Play,
  ScrollText,
  Send,
  Target,
  Users,
  Wrench,
  type LucideIcon,
} from 'lucide-react'
import Markdown from 'react-markdown'
import { Button } from '@/shared/ui/button'
import { cn } from '@/shared/lib/utils'
import { useConversation, type ChatTurn, type Schema } from './api'
import { date, duration, Feedback, Metrics, num, Tokens, useLabels } from './common'

const TRIGGER_ICONS: Record<string, LucideIcon> = {
  continue: Play,
  retry: Play,
  request: Layers,
  context: Layers,
  goal: Target,
  agent: Send,
  team: Send,
  subagent: Users,
  'subagent-settled': Users,
  github: GitBranch,
  webhook: Globe,
  schedule: Clock,
  job: Clock,
  'tool-jobs': Clock,
  plugin: Package,
  'cordis-host-runner': Package,
}

function TriggerCard({ turn }: { turn: ChatTurn }) {
  const t = useLabels()
  const [open, setOpen] = useState(false)
  const trigger = turn.trigger
  const text = trigger?.text || turn.userMessage?.text || ''
  const Icon = TRIGGER_ICONS[trigger?.kind ?? 'request'] ?? Inbox
  return (
    <section className="rounded-xl border bg-card transition-colors hover:bg-muted/40">
      <button
        type="button"
        aria-expanded={open}
        onClick={() => setOpen(!open)}
        className="flex w-full items-center gap-2.5 px-3.5 py-2.5 text-left text-[13px] text-muted-foreground hover:text-foreground"
      >
        <Icon size={14} className="shrink-0" />
        <span className="min-w-0 flex-1 [overflow-wrap:anywhere]">{trigger?.label || t('context')}</span>
        <time className="flex-none text-[11.5px] tabular-nums">{date(trigger?.time || turn.startedAt)}</time>
        <ChevronDown size={13} className={cn('shrink-0 transition-transform', open && 'rotate-180')} />
      </button>
      {open && (
        <div className="px-3.5 pb-3 pl-[38px]">
          <p className="mb-2 text-xs text-foreground/80">{t('notify')}</p>
          <div className="max-h-60 overflow-auto whitespace-pre-wrap text-xs leading-relaxed [overflow-wrap:anywhere]">
            {text || t('notifyEmpty')}
          </div>
        </div>
      )}
    </section>
  )
}

function processTitle(items: NonNullable<ChatTurn['process']>['items']) {
  const list = items ?? []
  const ranked = [...list].sort((a, b) => (b.count || 1) - (a.count || 1))
  const labels: string[] = []
  for (const item of ranked) {
    const label = String(item.label ?? '').trim()
    if (label && !labels.includes(label) && labels.length < 3) labels.push(label)
  }
  if (!labels.length) return '已完成分析'
  if (labels.length === 1) return labels[0]
  const lowerFirst = (value: string) => value.charAt(0).toLowerCase() + value.slice(1)
  if (labels.length === 2) {
    const [a, b] = labels
    const shared = a.startsWith('已') && b.startsWith('已')
    return a + '并' + lowerFirst(shared ? b.slice(1) : b)
  }
  return [labels[0], lowerFirst(labels[1]), lowerFirst(labels[2])].join('，') +
    (ranked.length > 3 || list.length > 3 ? '等' : '')
}

function Summary({ stats: s, usage: u }: Schema['DshConversationResponse']) {
  const t = useLabels()
  const input = (u?.uncachedInputTokens ?? 0) + (u?.cacheReadTokens ?? 0) + (u?.cacheWriteTokens ?? 0)
  const rate = input && u?.cacheReadTokens != null ? ((100 * u.cacheReadTokens) / input).toFixed(1) + '%' : '—'
  const speed = s?.decodeMs && s.decodeTokens ? ((1000 * s.decodeTokens) / s.decodeMs).toFixed(1) + ' tok/s' : '—'
  const latency = s?.ttftSteps && s.ttftMs ? duration(Math.round(s.ttftMs / s.ttftSteps)) : '—'
  const [open, setOpen] = useState(false)
  const scale = t('scale', { turns: num(s?.turns), steps: num(s?.steps) })
  return (
    <div className="py-4 text-xs text-muted-foreground">
      <div className="flex flex-wrap items-center justify-center gap-x-5 gap-y-2 tabular-nums [&>span]:inline-flex [&>span]:items-center [&>span]:gap-1.5">
        <span><Gauge size={13} />{scale} · {speed}</span>
        <span><Database size={13} />{u?.totalTokens != null ? num(u.totalTokens) + ' tok' : '—'} · {t('hit')} {rate}</span>
        <span><Clock size={13} />{t('ttft')} {latency}</span>
        <Button size="xs" variant="ghost" aria-expanded={open} onClick={() => setOpen(!open)}>
          <ScrollText size={13} />{t('stats')}<ChevronDown size={12} className={open ? 'rotate-180' : ''} />
        </Button>
      </div>
      {open && (
        <div className="mt-4 grid gap-3 sm:grid-cols-2">
          <section className="min-w-0 rounded-xl border bg-card px-4 py-3 shadow-sm">
            <h3 className="mb-2 flex items-center gap-1.5 border-b pb-2 font-medium text-foreground">
              <Database size={14} />{t('tokens')}<span className="ml-auto">{num(u?.totalTokens)} tok</span>
            </h3>
            <Metrics values={{
              hit: rate,
              input: num(u?.uncachedInputTokens),
              cacheRead: num(u?.cacheReadTokens),
              cacheWrite: num(u?.cacheWriteTokens),
              output: num(u?.outputTokens),
              reasoning: num(u?.reasoningTokens),
            }} />
          </section>
          <section className="min-w-0 rounded-xl border bg-card px-4 py-3 shadow-sm">
            <h3 className="mb-2 flex items-center gap-1.5 border-b pb-2 font-medium text-foreground">
              <Gauge size={14} />{t('stats')}<span className="ml-auto">{scale}</span>
            </h3>
            <Metrics values={{
              llm: duration(s?.llmMs),
              tool: duration(s?.toolMs),
              ttft: latency,
              speed,
              decode: duration(s?.decodeMs),
              decodeTokens: num(s?.decodeTokens),
            }} />
          </section>
        </div>
      )}
    </div>
  )
}

function Message({ part }: { part: Schema['DshConversationContent'] }) {
  const t = useLabels()
  if (part.kind === 'text')
    return (
      <div className="space-y-2 leading-7 [&_code]:rounded [&_code]:bg-muted [&_code]:px-1 [&_li]:ml-5 [&_ol]:list-decimal [&_pre]:overflow-auto [&_pre]:bg-muted [&_pre]:p-3 [&_ul]:list-disc">
        <Markdown skipHtml disallowedElements={['img', 'a']} unwrapDisallowed>
          {part.text}
        </Markdown>
      </div>
    )
  if (part.kind === 'reasoning')
    return (
      <details>
        <summary className="cursor-pointer">{t('reasoning')}</summary>
        <blockquote className="whitespace-pre-wrap border-l-2 pl-3">{part.text}</blockquote>
      </details>
    )
  if (part.kind !== 'tool-call') return null
  return (
    <details>
      <summary className="cursor-pointer rounded-lg border px-3 py-2 font-mono text-xs">
        {part.name} · {duration(part.durationMs)}
      </summary>
      <pre className="max-h-72 overflow-auto whitespace-pre-wrap rounded bg-muted p-3">
        {part.arguments}
        {'\n'}
        {part.resultPreview || part.error || t('unrecorded')}
      </pre>
    </details>
  )
}

function Round({ turn }: { turn: ChatTurn }) {
  const t = useLabels()
  const messages = turn.assistantMessages ?? []
  const stopped = turn.endReason === 'aborted' || turn.endReason === 'interrupted'
  const failed = turn.endReason === 'error'
  const fixed = stopped || failed
  const final = fixed ? undefined : messages.at(-1)?.content?.filter((part) => part.kind === 'text')
  const process = messages.flatMap(
    (m, index) => m.content?.filter((part) => fixed || index < messages.length - 1 || part.kind !== 'text') ?? [],
  )
  const user = turn.userMessage
  const trigger = turn.trigger
  const human = trigger ? trigger.kind === 'user' : Boolean(user)
  const [open, setOpen] = useState(fixed)
  const items = turn.process?.items ?? []
  const canFold = !fixed && (messages.length > (final?.length ? 1 : 0) || messages.some((m) => m.content?.some((part) => part.kind === 'reasoning')) || items.length > 0)
  const folded = !canFold || open
  const summary = stopped ? t('stopped') : failed ? t('processFailed') : `${t('completed')} ${duration(turn.process?.durationMs || turn.durationMs)}`
  return (
    <article id={'turn-' + turn.turn} className="scroll-mt-20 space-y-5 pb-10 text-[15px] [overflow-wrap:anywhere]">
      {human ? (
        <div className="ml-auto max-w-[85%] sm:max-w-[70%]">
          <div className="ml-auto w-fit whitespace-pre-wrap rounded-xl bg-info/10 px-3.5 py-2.5">
            {user?.text || trigger?.text}
            {user?.attachments?.map((a, i) => (
              <div key={i} className="text-xs">
                {a.name}
              </div>
            ))}
          </div>
          <p className="mt-1 text-right text-xs text-muted-foreground">{date(user?.time || trigger?.time || turn.startedAt)}</p>
        </div>
      ) : (
        <TriggerCard turn={turn} />
      )}
      <details
        open={folded}
        onToggle={(event) => { if (canFold) setOpen(event.currentTarget.open) }}
        className="space-y-3 text-sm text-muted-foreground"
      >
        <summary
          onClick={(event) => { if (!canFold) event.preventDefault() }}
          aria-disabled={!canFold}
          className={cn(
            'flex min-h-[33px] w-full items-center gap-1 border-b border-border pb-2 text-sm text-muted-foreground',
            canFold && 'cursor-pointer',
          )}
        >
          {summary}
          {canFold && <ChevronDown size={14} className={cn('ml-1 shrink-0 transition-transform', folded && 'rotate-180')} />}
        </summary>
        {(!!items.length || !!process.length) && <div className="space-y-3 sm:pl-5">
          {!!items.length && (
            <details className="group">
              <summary className="flex cursor-pointer items-center gap-1.5 text-xs text-muted-foreground hover:text-foreground">
                <ChevronRight size={13} className="shrink-0 transition-transform group-open:rotate-90" />
                <span className="min-w-0 truncate">{processTitle(items)}</span>
              </summary>
              <div className="divide-y divide-dashed border-y py-1">
                {items.map((item, i) => (
                  <div key={i} className={cn('flex items-center gap-2 py-1.5 text-xs', item.status === 'FAILED' && 'text-destructive')}>
                    <Wrench size={12} className="shrink-0" />
                    <span className="min-w-0">{item.label} {item.count != null && '×' + item.count}</span>
                    <span className="truncate font-mono" title={item.target}>{item.target}</span>
                    {item.status === 'FAILED' && <span>{t('failed')}</span>}
                    <span className="ml-auto whitespace-nowrap">{duration(item.durationMs)}</span>
                  </div>
                ))}
              </div>
            </details>
          )}
          {process.map((part, i) => (
            <Message key={i} part={part} />
          ))}
        </div>}
        {!process.length && !items.length && t('unrecorded')}
      </details>
      {final?.map((part, i) => (
        <Message key={i} part={part} />
      ))}
      <details className="space-y-2 border-t pt-2 text-xs text-muted-foreground">
        <summary className="flex cursor-pointer flex-wrap items-center gap-2">
          <Database size={13} />{t('tokens')} {turn.usage?.totalTokens != null ? num(turn.usage.totalTokens) + ' tok' : '—'}
          <span className="ml-auto">
            {t('output')} {num(turn.usage?.outputTokens)} · {t('hit')}{' '}
            {turn.cacheHitPercent == null ? '—' : turn.cacheHitPercent + '%'}
          </span>
        </summary>
        <div className="rounded-xl border p-4 shadow-sm"><Tokens usage={turn.usage} /></div>
        {turn.routes?.map((route) => [route.provider, route.model].join('/')).join(' · ')}
      </details>
    </article>
  )
}

export function Conversation({ path }: { path: string }) {
  const t = useLabels()
  const query = useConversation(path)
  const [tip, setTip] = useState<{ text: string; top: number; right: number } | null>(null)
  function showPreview(button: HTMLElement, text: string) {
    const rect = button.getBoundingClientRect()
    setTip({ text, top: Math.max(8, Math.min(rect.top, window.innerHeight - 180)), right: window.innerWidth - rect.left + 6 })
  }
  if (!query.data) return <Feedback parsing error={query.error} retry={() => query.refetch()} />
  const turns = query.data.pages.flatMap((page) => page.turns ?? [])
  return (
    <div className="relative min-w-0 pr-6 min-[1100px]:pr-0">
      <div className="mx-auto min-w-0 max-w-[748px]">
        <Summary {...query.data.pages[0]} />
        {!turns.length && <p className="text-center">{t('empty')}</p>}
        {turns.map((turn) => (
          <Round key={turn.turn} turn={turn} />
        ))}
        {query.hasNextPage && (
          <Button variant="outline" disabled={query.isFetching} onClick={() => query.fetchNextPage()}>
            {t(query.isFetchNextPageError ? 'retry' : 'more')}
          </Button>
        )}
      </div>
      <div className="absolute inset-y-0 right-0 w-6">
        <nav aria-label={t('navigate')} className="sticky top-24 max-h-[70vh] overflow-auto py-2">
          {turns.map((turn, i) => {
            const answer = turn.assistantMessages?.at(-1)?.content?.find((part) => part.kind === 'text')
            const trigger = turn.trigger
            const preview = [
              trigger && trigger.kind !== 'user' ? trigger.label || '' : (turn.userMessage?.text || (trigger?.kind === 'user' ? trigger.text : '')),
              answer?.kind === 'text' ? answer.text : undefined,
            ]
              .map((s) => s?.replace(/\s+/g, ' ').slice(0, 120))
              .join('\n')
            return (
              <button
                key={turn.turn}
                aria-label={t('turn', { n: turn.turn ?? i + 1 })}
                onMouseEnter={(e) => showPreview(e.currentTarget, preview)}
                onMouseLeave={() => setTip(null)}
                onFocus={(e) => showPreview(e.currentTarget, preview)}
                onBlur={() => setTip(null)}
                onKeyDown={(e) => { if (e.key === 'Escape') setTip(null) }}
                className="group block w-full py-1.5"
                onClick={() => { setTip(null); document.getElementById('turn-' + turn.turn)?.scrollIntoView() }}
              >
                <span className="ml-auto block h-px w-3 bg-muted-foreground/50 group-hover:w-6 group-hover:bg-foreground" />
              </button>
            )
          })}
        </nav>
        {tip && (
          <div role="tooltip" className="pointer-events-none fixed z-50 max-h-40 w-72 max-w-[65vw] overflow-hidden rounded-lg border bg-popover p-3 text-xs text-popover-foreground shadow-md [overflow-wrap:anywhere]"
            style={{ top: tip.top, right: tip.right }}>
            <p className="line-clamp-2 font-medium">{tip.text.split('\n')[0]}</p>
            <p className="mt-2 line-clamp-4 text-muted-foreground">{tip.text.split('\n').slice(1).join(' ')}</p>
          </div>
        )}
      </div>
    </div>
  )
}

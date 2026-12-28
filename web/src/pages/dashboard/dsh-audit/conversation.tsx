import Markdown from 'react-markdown'
import { Button } from '@/shared/ui/button'
import { cn } from '@/shared/lib/utils'
import { useConversation, type ChatTurn, type Schema } from './api'
import { date, duration, Feedback, Metrics, num, Tokens, useLabels } from './common'

function Summary({ stats: s, usage: u }: Schema['DshConversationResponse']) {
  const t = useLabels()
  const input = (u?.uncachedInputTokens ?? 0) + (u?.cacheReadTokens ?? 0) + (u?.cacheWriteTokens ?? 0)
  const rate = input && u?.cacheReadTokens != null ? ((100 * u.cacheReadTokens) / input).toFixed(1) + '%' : '—'
  const speed = s?.decodeMs && s.decodeTokens ? ((1000 * s.decodeTokens) / s.decodeMs).toFixed(1) + ' tok/s' : '—'
  const latency = s?.ttftSteps && s.ttftMs ? duration(Math.round(s.ttftMs / s.ttftSteps)) : '—'
  return (
    <details className="space-y-2 py-4 text-xs text-muted-foreground">
      <summary className="flex cursor-pointer flex-wrap justify-center gap-x-4 gap-y-2">
        <span>
          {t('scale', { turns: num(s?.turns), steps: num(s?.steps) })} · {speed}
        </span>
        <span>
          {u?.totalTokens ? num(u.totalTokens) + ' tok' : '—'} · {t('hit')} {rate}
        </span>
        <span>
          {t('ttft')} {latency}
        </span>
        <span>{t('stats')} ⌄</span>
      </summary>
      <Metrics
        values={{
          llm: duration(s?.llmMs),
          tool: duration(s?.toolMs),
          decode: duration(s?.decodeMs),
          ttft: duration(s?.ttftMs),
          ttftSteps: s?.ttftSteps,
          decodeTokens: s?.decodeTokens,
        }}
      />
      <Tokens usage={u} />
    </details>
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
      <summary className="cursor-pointer font-mono">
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
  const failed =
    /fail|interrupt|abort|cancel|error/i.test(turn.endReason ?? '') ||
    messages.some((m) => m.status === 'interrupted')
  const final = messages.at(-1)?.content?.filter((part) => part.kind === 'text')
  const process = messages.flatMap(
    (m, index) => m.content?.filter((part) => index < messages.length - 1 || part.kind !== 'text') ?? [],
  )
  const user = turn.userMessage
  return (
    <article id={'turn-' + turn.turn} className="scroll-mt-20 space-y-4 pb-10 text-sm [overflow-wrap:anywhere]">
      {user ? (
        <div className="ml-auto max-w-[85%] sm:max-w-[70%]">
          <div className="ml-auto w-fit whitespace-pre-wrap rounded-xl bg-info/10 px-4 py-3">
            {user.text}
            {user.attachments?.map((a, i) => (
              <div key={i} className="text-xs">
                {a.name}
              </div>
            ))}
          </div>
          <p className="mt-1 text-right text-xs text-muted-foreground">{date(user.time || turn.startedAt)}</p>
        </div>
      ) : (
        <div className="rounded-lg border p-3">
          {turn.trigger?.label || t('context')} {turn.trigger?.text}
        </div>
      )}
      <details open={failed} className="space-y-2 text-sm text-muted-foreground">
        <summary className={cn('cursor-pointer', failed && 'text-destructive')}>
          {t(failed ? 'interrupted' : 'completed')} · {duration(turn.process?.durationMs || turn.durationMs)}
        </summary>
        {turn.process?.items?.map((item, i) => (
          <div key={i} className={cn('text-xs', item.status === 'FAILED' && 'text-destructive')}>
            {item.label} {item.target} × {item.count} · {duration(item.durationMs)}
          </div>
        ))}
        {process.map((part, i) => (
          <Message key={i} part={part} />
        ))}
        {!process.length && !turn.process?.items?.length && t('unrecorded')}
      </details>
      {final?.map((part, i) => (
        <Message key={i} part={part} />
      ))}
      <details className="space-y-2 text-xs text-muted-foreground">
        <summary className="cursor-pointer">
          {t('tokens')} {turn.usage?.totalTokens ? num(turn.usage.totalTokens) + ' tok' : '—'}
          <span className="float-right">
            {t('output')} {num(turn.usage?.outputTokens)} · {t('hit')}{' '}
            {turn.cacheHitPercent == null ? '—' : turn.cacheHitPercent + '%'}
          </span>
        </summary>
        <Tokens usage={turn.usage} />
        {turn.routes?.map((route) => [route.provider, route.model].join('/')).join(' · ')}
      </details>
    </article>
  )
}

export function Conversation({ path }: { path: string }) {
  const t = useLabels()
  const query = useConversation(path)
  if (!query.data) return <Feedback parsing error={query.error} retry={() => query.refetch()} />
  const turns = query.data.pages.flatMap((page) => page.turns ?? [])
  return (
    <div className="flex min-w-0 items-start gap-2">
      <div className="mx-auto min-w-0 max-w-[748px] flex-1">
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
      <nav aria-label={t('navigate')} className="sticky top-24 max-h-[70vh] overflow-auto">
        {turns.map((turn, i) => {
          const answer = turn.assistantMessages?.at(-1)?.content?.find((part) => part.kind === 'text')
          const preview = [
            turn.userMessage?.text || turn.trigger?.label,
            answer?.kind === 'text' ? answer.text : undefined,
          ]
            .map((s) => s?.slice(0, 120))
            .join('\n')
          return (
            <button
              key={turn.turn}
              aria-label={t('turn', { n: i + 1 })}
              title={preview}
              className="group block w-7 py-1"
              onClick={() => document.getElementById('turn-' + turn.turn)?.scrollIntoView()}
            >
              <span className="ml-auto block h-px w-3 bg-muted-foreground/50 group-hover:w-6 group-hover:bg-foreground" />
            </button>
          )
        })}
      </nav>
    </div>
  )
}

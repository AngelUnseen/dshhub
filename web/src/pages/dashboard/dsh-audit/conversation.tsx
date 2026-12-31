import { useEffect, useMemo, useRef, useState } from 'react'
import { cn } from '@/shared/lib/utils'
import { ChatFlow } from './chat-flow'
import { conversationFlow } from './conversation-flow'
import { useLabels } from './common'
import { StatsPills } from './stats-pills'
import type { SessionSnapshot } from './trajectory-snapshot-builder'

export function ChatView({ snapshot }: { snapshot: SessionSnapshot }) {
  const t = useLabels()
  const turns = useMemo(() => snapshot.turns.map(turn => ({ turn, rows: conversationFlow(turn) }))
    .filter(item => item.rows.length || item.turn.endReason), [snapshot])
  const column = useRef<HTMLDivElement>(null)
  const rail = useRef<HTMLElement>(null)
  const [active, setActive] = useState(0)
  const jump = useRef<{ index: number; top: number } | null>(null)
  function navigate(index: number) {
    const target = column.current?.querySelectorAll('article')[index]
    if (!target) return
    setTip(null)
    target.scrollIntoView({ behavior: 'instant' })
    // Near the bottom several buttons may land at the same scroll position.
    // Keep the chosen mark until the content actually moves.
    jump.current = { index, top: target.getBoundingClientRect().top }
    setActive(index)
  }
  useEffect(() => {
    const content = column.current
    if (!content) return
    const articles = content.querySelectorAll('article')
    let frame = 0
    function update() {
      frame = 0
      if (!articles.length) return
      const selected = jump.current
      if (selected && articles[selected.index]?.getBoundingClientRect().top === selected.top) return
      jump.current = null
      // Use the same reading line as scrollIntoView, even when several
      // short turns fit between the header and the middle of the viewport.
      const anchor = parseFloat(getComputedStyle(articles[0]).scrollMarginTop) || 0
      let low = 0
      let high = articles.length
      while (low < high) {
        const mid = Math.floor((low + high) / 2)
        if (articles[mid].getBoundingClientRect().top > anchor + 1) high = mid
        else low = mid + 1
      }
      const last = articles[articles.length - 1].getBoundingClientRect()
      const atEnd = last.bottom <= window.innerHeight + 1 && articles[0].getBoundingClientRect().top < 0
      setActive(atEnd ? articles.length - 1 : Math.max(0, low - 1))
    }
    function schedule() {
      if (!frame) frame = requestAnimationFrame(update)
    }
    update()
    const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(schedule)
    observer?.observe(content)
    window.addEventListener('scroll', schedule, true)
    window.addEventListener('resize', schedule)
    return () => {
      observer?.disconnect()
      cancelAnimationFrame(frame)
      window.removeEventListener('scroll', schedule, true)
      window.removeEventListener('resize', schedule)
    }
  }, [turns])
  useEffect(() => {
    const nav = rail.current
    if (nav && nav.scrollHeight > nav.clientHeight && !nav.matches(':hover, :focus-within')) {
      nav.scrollTop = active * 10 + 11 - nav.clientHeight / 2
    }
  }, [active, turns])
  const [tip, setTip] = useState<{ text: string; top: number; right: number } | null>(null)
  function showPreview(button: HTMLElement, text: string) {
    const rect = button.getBoundingClientRect()
    setTip({ text, top: Math.max(8, Math.min(rect.top, window.innerHeight - 180)), right: window.innerWidth - rect.left + 6 })
  }
  return (
    <div className="relative min-w-0 [container-type:inline-size]">
      <div ref={column} className="mx-auto min-w-0 max-w-[748px]">
        <StatsPills {...snapshot} />
        {!turns.length && <p className="text-center">{t('empty')}</p>}
        {turns.map(({ turn, rows }) => (
          <ChatFlow key={turn.records[0]?.id ?? turn.turn} turn={turn} rows={rows} />
        ))}
      </div>
      <div className="absolute inset-y-0 right-3 w-7 [@container(max-width:900px)]:hidden">
        <nav ref={rail} aria-label={t('navigate')} className="sticky top-1/2 max-h-[min(420px,50vh)] -translate-y-1/2 overflow-auto py-1.5 [scrollbar-width:none]">
          {turns.map(({ turn, rows }, i) => {
            const answer = rows.at(-1)
            const trigger = turn.records.find(row => ['user', 'context', 'command'].includes(row.type))
            const preview = [
              trigger?.preview || trigger?.label,
              answer?.kind === 'reply' ? answer.text : undefined,
            ]
              .map((s) => s?.replace(/\s+/g, ' ').slice(0, 120))
              .join('\n')
            return (
              <button
                key={turn.records[0]?.id ?? turn.turn}
                aria-label={turn.turn < 0 ? trigger?.label || t('context') : t('turn', { n: turn.turn })}
                onMouseEnter={(e) => showPreview(e.currentTarget, preview)}
                onMouseLeave={() => setTip(null)}
                onFocus={(e) => showPreview(e.currentTarget, preview)}
                onBlur={() => setTip(null)}
                onKeyDown={(e) => { if (e.key === 'Escape') setTip(null) }}
                aria-current={i === active ? 'location' : undefined}
                className="group block h-2.5 w-full rounded focus-visible:ring-inset"
                onClick={() => navigate(i)}
              >
                <span className={cn('ml-auto block h-0.5 w-3 rounded-full bg-muted-foreground/40 group-hover:w-5 group-hover:bg-foreground group-focus-visible:bg-primary', i === active && 'w-5 bg-foreground')} />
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

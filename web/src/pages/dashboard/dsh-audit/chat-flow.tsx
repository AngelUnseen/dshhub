import { Attachment } from './attachments'
import { contentOf, display } from './conversation-timeline'
import { memo, useState } from 'react'
import remarkGfm from 'remark-gfm'
import Markdown from 'react-markdown'
import {
  Brain, ChevronDown, ChevronRight, Clock, FileText, GitBranch, Globe, Layers, Package,
  Pencil, Play, Search, Send, Target, Terminal, Users, Wrench, type LucideIcon,
} from 'lucide-react'
import { cn } from '@/shared/lib/utils'
import { Check, Copy } from 'lucide-react'
import { useTranslation } from 'react-i18next'
import { useCopyToClipboard } from '@/shared/lib/clipboard'
import { Button } from '@/shared/ui/button'
import type { ChatTurn, Entry } from './api'
import { date, duration, useLabels } from './common'
import type { FlowRow, Part } from './conversation-flow'
import { TurnUsagePanel } from './stats-pills'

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

function TurnTriggerNodeView({ entry }: { entry: Entry }) {
  const t = useLabels()
  const [open, setOpen] = useState(false)
  const text = entry.preview || ''
  const kind = String(entry.messageSource?.kind ?? 'context')
  const Icon = Object.prototype.hasOwnProperty.call(TRIGGER_ICONS, kind) ? TRIGGER_ICONS[kind] : TRIGGER_ICONS.context
  return (
    <section className="rounded-xl border bg-card transition-colors hover:bg-muted/40">
      <button
        type="button"
        aria-expanded={open}
        onClick={() => setOpen(!open)}
        className="flex w-full items-center gap-2.5 px-3.5 py-2.5 text-left text-[13px] text-muted-foreground hover:text-foreground"
      >
        <Icon size={14} className="shrink-0" />
        <span className="min-w-0 flex-1 [overflow-wrap:anywhere]">{entry.label || t('context')}</span>
        <time className="flex-none text-[11.5px] tabular-nums">{date(entry.startedAt)}</time>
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

function processTitle(list: string[]) {
  const labels = [...new Set(list)].slice(0, 3)
  if (!labels.some(label => /[\u4e00-\u9fff]/.test(label))) return labels.join(' · ')
  if (labels.length === 1) return labels[0]
  const lowerFirst = (value: string) => value.charAt(0).toLowerCase() + value.slice(1)
  if (labels.length === 2) {
    const [a, b] = labels
    const shared = a.startsWith('已') && b.startsWith('已')
    return a + '并' + lowerFirst(shared ? b.slice(1) : b)
  }
  return [labels[0], lowerFirst(labels[1]), lowerFirst(labels[2])].join('，') +
    (list.length > 3 ? '等' : '')
}

function AssistantMarkdown({ text }: { text: string }) {
  return (
    <div className="min-w-0 space-y-2 leading-6 text-foreground [&_blockquote]:border-l-2 [&_blockquote]:pl-3 [&_code]:rounded [&_code]:bg-muted [&_code]:px-1 [&_code]:text-[13px] [&_h1]:text-xl [&_h2]:text-lg [&_h3]:text-base [&_li]:ml-5 [&_ol]:list-decimal [&_pre]:overflow-auto [&_pre]:rounded-lg [&_pre]:bg-muted [&_pre]:p-3 [&_table]:block [&_table]:overflow-auto [&_td]:border [&_td]:px-2 [&_th]:border [&_th]:px-2 [&_ul]:list-disc">
      <Markdown remarkPlugins={[remarkGfm]} skipHtml disallowedElements={['img', 'a', 'input']} unwrapDisallowed>
        {text}
      </Markdown>
    </div>
  )
}

const activityIcons: Record<string, LucideIcon> = {
  thinking: Brain, read: FileText, readImage: FileText, search: Search, edit: Pencil, write: Pencil,
  commands: Terminal, code: Terminal, webSearch: Globe, webFetch: Globe, subagents: Users,
}

function ProcessActivity({ part }: { part: Part }) {
  const [expanded, setExpanded] = useState(false)
  const t = useLabels()
  const tool = part.kind === 'tool-call' ? part : undefined
  const failed = tool?.status === 'FAILED' || !!tool?.error
  const preview = part.kind === 'reasoning' ? part.text?.trim().split('\n', 1)[0] : tool?.arguments
  return (
    <details className="group/part" onToggle={e => setExpanded(e.currentTarget.open)}>
      <summary className="flex cursor-pointer items-center gap-1.5 py-0.5 hover:text-foreground">
        <ChevronRight size={14} className="shrink-0 group-open/part:rotate-90" />
        <span className="shrink-0">{tool ? tool.name || t('tool') : t('reasoning')}</span>
        <span className="min-w-0 flex-1 truncate text-xs">{preview}</span>
        {tool?.status === 'interrupted' && <span>{t('interrupted')}</span>}
        {failed && <span className="text-destructive">{t('failed')}</span>}
        {tool?.durationMs != null && <span className="whitespace-nowrap text-xs">{duration(tool.durationMs)}</span>}
      </summary>
      {expanded && tool?.attachments?.map((file, i) => <Attachment key={i} file={file} />)}
      {tool ? (
        <pre className="ml-5 whitespace-pre-wrap rounded-lg bg-muted p-3 text-xs leading-5 text-foreground [overflow-wrap:anywhere]">
          {[tool.arguments, tool.resultPreview, tool.error].filter(Boolean).join('\n') || t('unrecorded')}
        </pre>
      ) : (
        <blockquote className="ml-2 whitespace-pre-wrap border-l-2 pl-3">{part.kind === 'reasoning' && part.text}</blockquote>
      )}
    </details>
  )
}

function ChatGroupSeat({ row }: { row: Extract<FlowRow, { kind: 'group' }> }) {
  const t = useLabels()
  const ranked = [...row.items].sort((a, b) => (b.count ?? 1) - (a.count ?? 1))
  const Icon = activityIcons[ranked[0]?.kind ?? ''] ?? Wrench
  const labels = ranked.map(item => t('activities.' + item.kind))
  return (
    <details className="group/run min-w-0 text-muted-foreground">
      <summary className="flex cursor-pointer items-center gap-1.5 leading-6 hover:text-foreground">
        <Icon className="shrink-0" size={16} />
        <span className="truncate">{processTitle(labels)}</span>
        <ChevronDown size={14} className="shrink-0 group-open/run:rotate-180" />
      </summary>
      <div className="mt-1 max-h-[min(400px,50vh)] space-y-1 overflow-auto pb-2 pl-5 text-[13px] leading-5">
        {row.parts.map((part, i) => <ProcessActivity key={i} part={part} />)}
      </div>
    </details>
  )
}

function GenericCommandCard({ entry }: { entry: Entry }) {
  const t = useLabels()
  return (
    <details className="rounded-lg border px-3 py-2 text-[13px]">
      <summary className="cursor-pointer truncate font-mono">
        {entry.label || t(entry.type)} {entry.type === 'command' && entry.preview}
        {entry.status === 'pending' && <span className="ml-2">{t('waiting')}</span>}
        {entry.status === 'failed' && <span className="ml-2 text-destructive">{t('failed')}</span>}
      </summary>
      <pre className="mt-2 whitespace-pre-wrap">{[entry.result, entry.summary].filter(Boolean).join('\n') || entry.preview || t('unrecorded')}</pre>
    </details>
  )
}

function CommandNodeView({ entry }: { entry: Entry }) {
  const t = useLabels()
  if (entry.label !== '/compact' && entry.type !== 'compacted') return <GenericCommandCard entry={entry} />
  return (
    <details className="border-y py-1.5 text-[13px] text-muted-foreground">
      <summary className="cursor-pointer">{entry.label} {t('compacted')} · {duration(entry.durationMs)}</summary>
      <div className="mt-2 text-foreground">
        <AssistantMarkdown text={entry.summary || entry.result || entry.preview || t('unrecorded')} />
      </div>
    </details>
  )
}

function MessageCopy({ text, assistant = false }: { text: string; assistant?: boolean }) {
  const { t } = useTranslation()
  const [copied, copy] = useCopyToClipboard()
  const label = t(copied ? 'copyButton.copied' : 'copyButton.copy')
  const Icon = copied ? Check : Copy
  return (
    <Button type="button" variant="ghost" size="icon" aria-label={label}
      className="group/copy relative h-7 w-7 rounded-md p-0 text-muted-foreground hover:text-foreground"
      onClick={() => void copy(text).catch(error => console.error('Failed to copy message', error))}>
      <Icon aria-hidden size={assistant ? 17 : 15} />
      <span aria-hidden className="pointer-events-none absolute top-full z-10 mt-1 hidden whitespace-nowrap rounded-md bg-foreground px-2 py-1 text-xs text-background group-hover/copy:block group-focus-visible/copy:block">
        {label}
      </span>
    </Button>
  )
}

function ChatNodeSeat({ entry }: { entry: Entry }) {
  const t = useLabels()
  if (entry.type === 'context') return <TurnTriggerNodeView entry={entry} />
  if (entry.type !== 'user') return <CommandNodeView entry={entry} />
  const message = contentOf({ content: entry.blocks }).text
  return (
    <div className="group/message ml-auto flex max-w-[min(525px,82%)] flex-col items-end gap-1.5">
      {entry.steering && <span className="text-xs text-muted-foreground">{t('steering')}</span>}
      {entry.blocks?.map((block, i) => {
        const { attachments, text } = contentOf({ content: [block] })
        const file = attachments[0]
        return file ? (
          <Attachment key={i} file={file} />
        ) : (
          <div key={i} className="max-w-full whitespace-pre-wrap rounded-2xl bg-info/10 px-4 py-2.5 leading-[22px]">
            {text || display(block)}
          </div>
        )
      })}
      <div className="flex h-7 items-center gap-5 transition-opacity duration-100 [@media(hover:hover)]:opacity-0 group-hover/message:opacity-100 group-focus-within/message:opacity-100 group-last-of-type/turn:opacity-100">
        <time className="text-[13px] text-muted-foreground">{date(entry.startedAt)}</time>
        {message && <MessageCopy text={message} />}
      </div>
    </div>
  )
}

function TurnProcessNodeView({ turn, open, canFold, toggle }: {
  turn: ChatTurn; open: boolean; canFold: boolean; toggle: () => void
}) {
  const t = useLabels()
  if (!turn.endReason) return null
  const stopped = turn.endReason === 'aborted' || turn.endReason === 'interrupted'
  const summary = turn.endReason === 'max-tokens' ? t('tokenLimit') : stopped ? t('stopped') : turn.endReason === 'error' ? t('processFailed')
    : `${t('completed')} ${duration(turn.durationMs)}`
  return (
    <button type="button" disabled={!canFold} aria-expanded={canFold ? open : undefined} onClick={toggle}
      className="my-4 flex h-[33px] w-full items-center gap-1 border-b-[0.5px] pb-2 text-muted-foreground enabled:hover:text-foreground">
      {summary}
      {canFold && <ChevronDown size={14} className={cn(open && 'rotate-180')} />}
    </button>
  )
}

function AssistantNodeView({ row }: { row: Extract<FlowRow, { kind: 'reply' }> }) {
  return (
    <div>
      {row.attachments?.map((file, j) => <Attachment key={j} file={file} />)}
      <AssistantMarkdown text={row.text} />
    </div>
  )
}

function TurnTailNodeView({ turn }: { turn: ChatTurn }) {
  const closing = turn.records.filter(row => row.type === 'assistant' && !row.requestOnly).at(-1)
  const text = closing ? contentOf({ content: closing.blocks }).text : ''
  return (
    <>
      {turn.failure && <p className="mt-2 whitespace-pre-wrap text-destructive">{turn.failure}</p>}
      {(text || turn.usage) && <div className="mt-1 flex min-h-7 items-center gap-2 transition-opacity duration-100 [@media(hover:hover)]:opacity-0 group-hover/turn:opacity-100 group-focus-within/turn:opacity-100 group-last-of-type/turn:opacity-100">
        {text && <MessageCopy text={text} assistant />}
        {turn.usage && <TurnUsagePanel turn={turn} />}
        {text && closing?.startedAt && <time className="text-xs text-muted-foreground">{date(closing.startedAt)}</time>}
      </div>}
    </>
  )
}

export const ChatFlow = memo(function ChatFlow({ turn, rows }: { turn: ChatTurn; rows: FlowRow[] }) {
  const t = useLabels()
  const stopped = turn.endReason === 'aborted' || turn.endReason === 'interrupted'
  const failed = turn.endReason === 'error'
  const [expanded, setExpanded] = useState(false)
  const split = rows.findIndex(row => row.kind !== 'node')
  const start = split < 0 ? rows.length : split
  const interleaved = rows.slice(start).some(row => row.kind === 'node' && row.entry.type === 'user')
  const canFold = !!turn.endReason && !stopped && !failed && !interleaved && rows.some(row => row.kind === 'group')
  const open = !canFold || expanded

  return (
    <article id={'turn-' + turn.turn} className="group/turn scroll-mt-20 pb-10 text-sm [overflow-wrap:anywhere]">
      <div className="space-y-3">
        {rows.slice(0, start).map(row => row.kind === 'node' && <ChatNodeSeat key={row.entry.id} entry={row.entry} />)}
      </div>
      <TurnProcessNodeView turn={turn} open={open} canFold={canFold} toggle={() => setExpanded(!expanded)} />
      <div className="space-y-3">
        {rows.slice(start).map((row, i) => row.kind === 'node' ? <ChatNodeSeat key={row.entry.id} entry={row.entry} /> : row.kind === 'reply'
          ? <AssistantNodeView key={i} row={row} />
          : open && <ChatGroupSeat key={i} row={row} />)}
        {!rows.length && <p className="text-muted-foreground">{t('unrecorded')}</p>}
      </div>
      <TurnTailNodeView turn={turn} />
    </article>
  )
})

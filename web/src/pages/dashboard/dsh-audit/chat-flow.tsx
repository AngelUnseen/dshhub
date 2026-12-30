import { contentOf, display } from './conversation-timeline'
import { memo, useState } from 'react'
import remarkGfm from 'remark-gfm'
import Markdown from 'react-markdown'
import {
  Brain, ChevronDown, ChevronRight, Clock, FileText, GitBranch, Globe, Inbox, Layers, Package,
  Pencil, Play, Search, Send, Target, Terminal, Users, Wrench, type LucideIcon,
} from 'lucide-react'
import { cn } from '@/shared/lib/utils'
import { CopyButton } from '@/shared/components/copy-button'
import type { ChatTurn, Entry, Schema } from './api'
import { date, duration, useLabels } from './common'
import type { FlowRow } from './conversation-flow'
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
  const Icon = Object.prototype.hasOwnProperty.call(TRIGGER_ICONS, kind) ? TRIGGER_ICONS[kind] : Inbox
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

function ProcessActivity({ part }: { part: Schema['DshConversationContent'] }) {
  const t = useLabels()
  const tool = part.kind === 'tool-call' ? part : undefined
  const failed = tool?.status === 'FAILED' || !!tool?.error
  const preview = part.kind === 'reasoning' ? part.text?.trim().split('\n', 1)[0] : tool?.arguments
  return (
    <details className="group/part">
      <summary className="flex cursor-pointer items-center gap-1.5 py-0.5 hover:text-foreground">
        <ChevronRight size={14} className="shrink-0 group-open/part:rotate-90" />
        <span className="shrink-0">{tool ? tool.name || t('tool') : t('reasoning')}</span>
        <span className="min-w-0 flex-1 truncate text-xs">{preview}</span>
        {tool?.status === 'interrupted' && <span>{t('interrupted')}</span>}
        {failed && <span className="text-destructive">{t('failed')}</span>}
        {tool?.durationMs != null && <span className="whitespace-nowrap text-xs">{duration(tool.durationMs)}</span>}
      </summary>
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

function ChatNodeSeat({ entry }: { entry: Entry }) {
  const t = useLabels()
  if (entry.type === 'context') return <TurnTriggerNodeView entry={entry} />
  if (entry.type !== 'user') return <CommandNodeView entry={entry} />
  const message = contentOf({ content: entry.blocks }).text
  return (
    <div className="ml-auto flex max-w-[min(525px,82%)] flex-col items-end gap-1.5">
      {entry.steering && <span className="text-xs text-muted-foreground">{t('steering')}</span>}
      {entry.blocks?.map((block, i) => {
        const { attachments, text } = contentOf({ content: [block] })
        const file = attachments[0]
        return file ? (
          <div key={i} className="flex max-w-full items-center gap-2 rounded-xl border px-3 py-2 text-xs">
            <FileText size={16} className="shrink-0" /><span className="truncate">{file.name || file.mediaType || t('unrecorded')}</span>
          </div>
        ) : (
          <div key={i} className="max-w-full whitespace-pre-wrap rounded-2xl bg-info/10 px-4 py-2.5 leading-[22px]">
            {text || display(block)}
          </div>
        )
      })}
      <div className="flex items-center gap-2">
        <time className="text-xs text-muted-foreground">{date(entry.startedAt)}</time>
        {message && <CopyButton text={message} className="h-6 px-2 text-xs" />}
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
      {row.attachments?.map((file, j) => <div key={j} className="text-xs">{file.name || file.mediaType}</div>)}
      <AssistantMarkdown text={row.text} />
      {row.text && <CopyButton text={row.text} className="mt-1 h-6 px-2 text-xs" />}
    </div>
  )
}

function TurnTailNodeView({ turn }: { turn: ChatTurn }) {
  return (
    <>
      {turn.failure && <p className="mt-2 whitespace-pre-wrap text-destructive">{turn.failure}</p>}
      {turn.usage && <div className="mt-1 flex min-h-7 items-center gap-2">
        <TurnUsagePanel turn={turn} />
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
    <article id={'turn-' + turn.turn} className="scroll-mt-20 pb-10 text-sm [overflow-wrap:anywhere]">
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

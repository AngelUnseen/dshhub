import { Attachment } from './attachments'
import { contentOf, display, list, object, str } from './conversation-timeline'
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
import type { ContextPart, FlowRow, Part } from './conversation-flow'
import { TurnUsagePanel } from './stats-pills'

type TriggerIcon = 'continue' | 'request' | 'goal' | 'agent' | 'team' | 'subagent' | 'github' | 'webhook' | 'schedule' | 'job' | 'plugin'

const TRIGGER_ICONS: Record<TriggerIcon, LucideIcon> = {
  continue: Play,
  request: Layers,
  goal: Target,
  agent: Send,
  team: Users,
  subagent: Users,
  github: GitBranch,
  webhook: Globe,
  schedule: Clock,
  job: Clock,
  plugin: Package,
}

function subagentTitle(stopReason: unknown): string {
  if (typeof stopReason !== 'string' || stopReason === '') return 'triggerSubagent'
  switch (stopReason) {
    case 'completed': return 'triggerSubagentCompleted'
    case 'aborted': return 'triggerSubagentAborted'
    case 'error': return 'triggerSubagentError'
    case 'max-tokens': return 'triggerSubagentMaxTokens'
    case 'refusal': return 'triggerSubagentRefusal'
    default: return 'triggerSubagentUnknown'
  }
}

function triggerDetails(entry: Entry): { title: string; icon: TriggerIcon; compact?: boolean } {
  const source = object(entry.messageSource)
  const kind = str(source.kind) ?? ''
  if (kind === 'retry' && !entry.preview && !entry.blocks?.length) {
    return { title: 'triggerContinue', icon: 'continue', compact: true }
  }
  switch (kind) {
    case 'goal': return { title: 'triggerGoal', icon: 'goal' }
    case 'agent-message': return { title: 'triggerAgent', icon: 'agent' }
    case 'team-message': return { title: 'triggerTeam', icon: 'team' }
    case 'subagent-settled': return { title: subagentTitle(source.stopReason), icon: 'subagent' }
    case 'webhook':
      return str(source.provider) === 'github'
        ? { title: 'triggerGithub', icon: 'github' }
        : { title: 'triggerWebhook', icon: 'webhook' }
    case 'schedule': return { title: 'triggerSchedule', icon: 'schedule' }
    case 'tool-jobs': return { title: 'triggerJob', icon: 'job' }
    case 'cordis-host-runner': return { title: 'triggerPlugin', icon: 'plugin' }
    default: return { title: 'triggerRequest', icon: 'request' }
  }
}

function TurnTriggerNodeView({ entry }: { entry: Entry }) {
  const t = useLabels()
  const [open, setOpen] = useState(false)
  const details = triggerDetails(entry)
  const Icon = TRIGGER_ICONS[details.icon]
  const text = entry.preview || ''
  if (details.compact) {
    return (
      <div className="flex items-center gap-1.5 py-1 text-[13px] text-muted-foreground">
        <Icon size={14} className="shrink-0" />
        <span>{t(details.title)}</span>
      </div>
    )
  }
  return (
    <section className="rounded-xl border bg-card transition-colors hover:bg-muted/40">
      <button
        type="button"
        aria-expanded={open}
        onClick={() => setOpen(!open)}
        className="flex w-full items-center gap-2.5 px-3.5 py-2.5 text-left text-[13px] text-muted-foreground hover:text-foreground"
      >
        <Icon size={14} className="shrink-0" />
        <span className="min-w-0 flex-1 [overflow-wrap:anywhere]">{t(details.title)}</span>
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

function processTitle(items: { kind?: string; count?: number }[], t: ReturnType<typeof useLabels>) {
  // DSH step-process.ts: top three ranked categories, joined with localized grammar.
  const ranked = [...items].sort((a, b) => (b.count ?? 1) - (a.count ?? 1))
  const labels = ranked.slice(0, 3).map(item => t('activities.' + (item.kind ?? 'tools')))
  const first = labels[0]
  if (first === undefined) return t('activities.thinking')
  const continuation = (label: string) => label.charAt(0).toLowerCase() + label.slice(1)
  const second = labels[1]
  if (second === undefined) return first
  if (labels.length === 2) {
    const prefix = t('processSharedPrefix')
    const shared = prefix !== '' && first.startsWith(prefix) && second.startsWith(prefix)
    return t('processJoinTwo', {
      first,
      second: continuation(shared ? second.slice(prefix.length) : second),
    })
  }
  const title = [first, ...labels.slice(1).map(continuation)].join(t('processComma'))
  return ranked.length > 3 ? t('processMore', { title }) : title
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
  commands: Terminal, code: Terminal, webSearch: Globe, webFetch: Globe, context: Layers, subagents: Users,
}

function recordOf(value: unknown): Record<string, unknown> | null {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
    ? value as Record<string, unknown> : null
}

function contextInfo(part: ContextPart) {
  const source = object(part.source)
  const kind = str(source.kind) ?? ''
  const joined = (values: unknown, field: string) => {
    const names = list(values).map(item => str(object(item)[field]))
      .filter((value): value is string => !!value)
    return [...new Set(names)].join(', ') || kind
  }
  let label: string | undefined
  if (kind === 'session-reference') label = joined(source.references, 'label')
  else if (kind === 'agent-instructions') label = joined(source.changes, 'path')
  else if (kind === 'skill-invocation') label = str(source.name) ?? kind
  else label = kind || undefined
  // DSH contextBody: only the notice form carries a collapsed one-line summary.
  const summary = str(source.form) === 'notice' ? str(source.summary) || undefined : undefined
  return {
    title: kind === 'session-reference' ? 'contextRecall' : 'contextInjection',
    label,
    summary,
  }
}

function ModelText({ text }: { text?: string }) {
  if (!text) return null
  return (
    <pre className="mt-1 whitespace-pre-wrap rounded-lg bg-muted p-3 text-xs leading-5 text-foreground [overflow-wrap:anywhere]">
      {text}
    </pre>
  )
}

function SourceFields({ source, formRendered }: { source: Record<string, unknown>; formRendered: boolean }) {
  const hidden = formRendered ? ['kind', 'form'] : ['kind']
  const rows = Object.entries(source).filter(([key]) => !hidden.includes(key))
  if (!rows.length) return null
  return (
    <dl className="mt-2 space-y-0.5 text-xs">
      {rows.map(([key, value]) => (
        <div key={key} className="flex gap-2">
          <dt className="shrink-0 text-muted-foreground">{key}</dt>
          <dd className="min-w-0 whitespace-pre-wrap [overflow-wrap:anywhere]">
            {typeof value === 'string' ? value
              : typeof value === 'number' || typeof value === 'boolean' ? String(value) : JSON.stringify(value)}
          </dd>
        </div>
      ))}
    </dl>
  )
}

type InstructionAction = 'set' | 'replace' | 'remove'

function instructionChanges(source: Record<string, unknown>): { action: InstructionAction; path: string }[] | null {
  if (!Array.isArray(source.changes)) return null
  const changes: { action: InstructionAction; path: string }[] = []
  const seen = new Set<string>()
  for (const item of source.changes) {
    const change = recordOf(item)
    if (!change) return null
    const path = change.path
    const action = change.action
    if (typeof path !== 'string' || path === '') return null
    if (action !== 'set' && action !== 'replace' && action !== 'remove') return null
    if (seen.has(path)) continue
    seen.add(path)
    changes.push({ action, path })
  }
  return changes.length ? changes : null
}

function catalogEntries(source: Record<string, unknown>): { name: string; description: string }[] | null {
  if (!Array.isArray(source.entries)) return null
  const entries: { name: string; description: string }[] = []
  for (const item of source.entries) {
    const entry = recordOf(item)
    if (!entry) return null
    const { name, description } = entry
    if (typeof name !== 'string' || name === '' || typeof description !== 'string') return null
    entries.push({ name, description })
  }
  return entries
}

function snapshotSections(source: Record<string, unknown>): { name: string; text: string }[] | null {
  if (!Array.isArray(source.sections)) return null
  const sections: { name: string; text: string }[] = []
  for (const item of source.sections) {
    const section = recordOf(item)
    if (!section) return null
    if (typeof section.name !== 'string' || section.name === '' || typeof section.text !== 'string') return null
    sections.push({ name: section.name, text: section.text })
  }
  return sections.length ? sections : null
}

function recalledSessions(source: Record<string, unknown>) {
  if (!Array.isArray(source.references)) return null
  const sessions: { label: string; retained: number; omitted: number; truncated: boolean }[] = []
  for (const item of source.references) {
    const reference = recordOf(item)
    if (!reference) return null
    const { label, retainedMessages, omittedMessages, truncated } = reference
    if (typeof label !== 'string' || label === ''
      || typeof retainedMessages !== 'number' || typeof omittedMessages !== 'number'
      || typeof truncated !== 'boolean') return null
    sessions.push({ label, retained: retainedMessages, omitted: omittedMessages, truncated })
  }
  return sessions.length ? sessions : null
}

const MAX_CATALOG_ENTRIES = 200

/** Expanded context body following DSH ContextBody's producer-declared forms. */
function ContextFormBody({ part }: { part: ContextPart }) {
  const t = useLabels()
  const source = object(part.source)
  const form = str(source.form)
  if (form === 'instructions') {
    const changes = instructionChanges(source)
    if (changes) {
      const baseline = source.baseline === true
      return (
        <>
          <ul className="mt-1 space-y-0.5 text-xs">
            {changes.map(change => (
              <li key={change.path} className="flex items-baseline gap-2">
                <span className="min-w-0 break-all font-mono">{change.path}</span>
                <span className="shrink-0 text-muted-foreground">
                  {t(change.action === 'remove' ? 'contextInstructionsRemoved'
                    : baseline ? 'contextInstructionsLoaded'
                      : change.action === 'set' ? 'contextInstructionsAdded' : 'contextInstructionsUpdated')}
                </span>
              </li>
            ))}
          </ul>
          <ModelText text={part.text} />
        </>
      )
    }
  }
  if (form === 'catalog') {
    const entries = catalogEntries(source)
    if (entries) {
      const shown = entries.slice(0, MAX_CATALOG_ENTRIES)
      return (
        <div className="mt-1">
          {source.update === true && <p className="text-xs text-muted-foreground">{t('contextCatalogReplaced')}</p>}
          <ul className="space-y-0.5 text-xs">
            {shown.map((entry, index) => (
              <li key={index} className="flex items-baseline gap-2">
                <code className="shrink-0 rounded bg-muted px-1">{entry.name}</code>
                <span className="min-w-0 text-muted-foreground [overflow-wrap:anywhere]">{entry.description}</span>
              </li>
            ))}
          </ul>
          {shown.length < entries.length && (
            <p className="text-xs text-muted-foreground">
              {t('contextCatalogMore', { count: entries.length - shown.length })}
            </p>
          )}
        </div>
      )
    }
  }
  if (form === 'snapshot') {
    const sections = snapshotSections(source)
    if (sections) {
      return (
        <div className="mt-1">
          <p className="text-xs text-muted-foreground">{t('contextSnapshotSupersedes')}</p>
          <dl className="mt-1 space-y-1 text-xs">
            {sections.map((section, index) => (
              <div key={index}>
                <dt className="font-medium text-foreground">{section.name}</dt>
                <dd className="whitespace-pre-wrap [overflow-wrap:anywhere]">{section.text}</dd>
              </div>
            ))}
          </dl>
        </div>
      )
    }
  }
  if (form === 'relay') {
    const sender = str(source.senderSessionId)
    if (sender) {
      return (
        <>
          <p className="mt-1 text-xs text-muted-foreground">{t('contextRelayFrom', { session: sender })}</p>
          <ModelText text={part.text} />
        </>
      )
    }
  }
  if (form === 'recall') {
    const sessions = recalledSessions(source)
    if (sessions) {
      return (
        <>
          <ul className="mt-1 space-y-0.5 text-xs">
            {sessions.map((session, index) => (
              <li key={index} className="flex flex-wrap items-baseline gap-2">
                <span className="min-w-0 break-all">{session.label}</span>
                <span className="text-muted-foreground">
                  {t('contextRecallCounts', { retained: session.retained, omitted: session.omitted })}
                </span>
                {session.truncated && <span className="text-muted-foreground">{t('contextRecallTruncated')}</span>}
              </li>
            ))}
          </ul>
          <ModelText text={part.text} />
        </>
      )
    }
  }
  // notice and unrecognized/malformed forms: model-facing text; a notice
  // only skips source fields when it actually carried a summary, since a
  // malformed notice falls back to the opaque body in DSH.
  const notice = form === 'notice' && !!str(source.summary)
  return (
    <>
      <ModelText text={part.text} />
      {!notice && <SourceFields source={source} formRendered={false} />}
    </>
  )
}

function ContextRow({ part }: { part: ContextPart }) {
  const t = useLabels()
  const { title, label, summary } = contextInfo(part)
  return (
    <details className="group/part">
      <summary className="flex cursor-pointer items-center gap-1.5 py-0.5 hover:text-foreground">
        <ChevronRight size={14} className="shrink-0 group-open/part:rotate-90" />
        <Layers size={14} className="shrink-0" />
        <span className="shrink-0">{t(title)}</span>
        {label && (
          <>
            <span className="shrink-0 text-xs text-muted-foreground/60" aria-hidden>·</span>
            <span className="shrink-0 text-xs">{label}</span>
          </>
        )}
        {summary && (
          <>
            <span className="shrink-0 text-xs text-muted-foreground/60" aria-hidden>·</span>
            <span className="min-w-0 flex-1 truncate text-xs">{summary}</span>
          </>
        )}
      </summary>
      <div className="ml-5">
        <ContextFormBody part={part} />
      </div>
    </details>
  )
}

function ProcessActivity({ part }: { part: Part }) {
  const [expanded, setExpanded] = useState(false)
  const t = useLabels()
  if (part.kind === 'context') return <ContextRow part={part} />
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
        {tool?.durationMs != null && <span className="whitespace-nowrap text-xs">{duration(tool.durationMs, t)}</span>}
      </summary>
      {expanded && tool?.attachments?.map((file, i) => <Attachment key={i} file={file} compactImage />)}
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
  const Icon = activityIcons[ranked[0]?.kind ?? 'thinking'] ?? Wrench
  return (
    <details className="group/run min-w-0 text-muted-foreground">
      <summary className="flex cursor-pointer items-center gap-1.5 leading-6 hover:text-foreground">
        <Icon className="shrink-0" size={16} />
        <span className="truncate">{processTitle(row.items, t)}</span>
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
      <summary className="cursor-pointer">{entry.label} {t('compacted')} · {duration(entry.durationMs, t)}</summary>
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
          <Attachment key={i} file={file} compactImage />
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
    : `${t('completed')} ${duration(turn.durationMs, t)}`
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
      {row.attachments?.map((file, j) => <Attachment key={j} file={file} compactImage />)}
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
  const interleaved = rows.slice(start).some(row => row.kind === 'node'
    && (row.entry.type === 'user' || row.entry.type === 'context'))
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

import Markdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import { Attachment } from './attachments'
import { object, str, number, type Data } from './conversation-timeline'
import { useEffect, useState, type ReactNode } from 'react'
import { ChevronRight, X } from 'lucide-react'
import { Button } from '@/shared/ui/button'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui/tabs'
import type { Entry, Usage } from './api'
import { CopyButton } from '@/shared/components/copy-button'
import { tint } from './timeline'
import { cn } from '@/shared/lib/utils'
import { num, useLabels } from './common'

export function recordedPatch(value: unknown) {
  const patch = str(object(value).patch) ?? str(object(value).diff) ?? str(value)
  if (!patch || /\[truncated\]|…\s*$/i.test(patch)) return
  const unified = /^--- .+\r?\n\+\+\+ .+[\s\S]*^@@ .+ @@/m.test(patch)
  const apply = /^\*\*\* Begin Patch[\s\S]*^\*\*\* (Update|Add|Delete) File: .+[\s\S]*^\*\*\* End Patch/m.test(patch)
  if ((unified || apply) && /^[+-](?![-+]{2})/m.test(patch)) return patch
}

const wrappingKey = 'dsh.trajectory.jsonStringWrapping'

function readWrapping() {
  try {
    return localStorage.getItem(wrappingKey) === 'true'
  } catch {
    return false
  }
}

function useWrapping() {
  const [wrapped, setWrapped] = useState(readWrapping)
  function toggleWrapping() {
    setWrapped(!wrapped)
    try {
      localStorage.setItem(wrappingKey, String(!wrapped))
    } catch {
      // Keep the current panel usable when browser storage is blocked.
    }
  }
  return [wrapped, toggleWrapping] as const
}

function Payload({ value, program = false, patchable = false }: { value: unknown; program?: boolean; patchable?: boolean }) {
  const t = useLabels()
  const [wrapped, toggleWrapping] = useWrapping()
  const [raw, setRaw] = useState(false)
  const patch = patchable ? recordedPatch(value) : undefined
  const source = patch ?? (program ? str(object(value).code) : undefined)
  const text = !raw && source != null ? source : typeof value === 'string' && !raw ? value : JSON.stringify(value, null, 2)
  return (
    <div className="group relative">
      <Button variant="ghost" size="xs" aria-pressed={wrapped} onClick={toggleWrapping}>
        {t('wrapLines')}
      </Button>
      {source != null && <Button variant="ghost" size="xs" aria-pressed={raw} onClick={() => setRaw(!raw)}>
        {raw ? t(patch ? 'patchView' : 'sourceCode') : 'JSON'}
      </Button>}
      {value != null && <CopyButton className="absolute right-1 top-1 h-6 px-2 text-xs opacity-0 group-hover:opacity-100 focus-visible:opacity-100"
        text={text} />}
      <pre className={cn('max-h-72 overflow-auto text-xs leading-5', wrapped && 'whitespace-pre-wrap break-all')}>
        {patch && !raw ? patch.split('\n').map((line, i) => (
          <span key={i} className={cn('block min-h-5', /^(--- |\+\+\+ |@@|\*\*\*)/.test(line) ? 'font-semibold text-info'
            : line.startsWith('+') ? 'bg-success/10 text-success' : line.startsWith('-') && 'bg-destructive/10 text-destructive')}>{line}</span>
        )) : value === undefined ? t('unrecorded') : text === '' || value === null ? t('cleared') : text}
      </pre>
    </div>
  )
}

function Fields({ values }: { values: Record<string, ReactNode> }) {
  const t = useLabels()
  return (
    <dl className="text-[13px] leading-[22px]">
      {Object.entries(values).map(([key, value]) => value === undefined ? null : (
        <div key={key} className="grid grid-cols-[94px_minmax(0,1fr)]">
          <dt className="truncate text-muted-foreground" title={t(key)}>{t(key)}</dt>
          <dd className={cn('truncate tabular-nums', key === 'lastError' || key === 'lastAttemptError' ? 'text-destructive' : undefined)}
            title={typeof value === 'string' ? value : undefined}>
            {value}
          </dd>
        </div>
      ))}
    </dl>
  )
}

function MarkdownText({ text }: { text: string }) {
  return (
    <div className="min-w-0 space-y-2 leading-6 text-foreground [&_blockquote]:border-l-2 [&_blockquote]:pl-3 [&_code]:rounded [&_code]:bg-muted [&_code]:px-1 [&_code]:text-[13px] [&_h1]:text-xl [&_h2]:text-lg [&_h3]:text-base [&_li]:ml-5 [&_ol]:list-decimal [&_pre]:overflow-auto [&_pre]:rounded-lg [&_pre]:bg-muted [&_pre]:p-3 [&_table]:block [&_table]:overflow-auto [&_td]:border [&_td]:px-2 [&_th]:border [&_th]:px-2 [&_ul]:list-disc">
      <Markdown remarkPlugins={[remarkGfm]} skipHtml disallowedElements={['img', 'a', 'input']} unwrapDisallowed>
        {text}
      </Markdown>
    </div>
  )
}

function formatDurationMillis(ms: number | undefined, t: ReturnType<typeof useLabels>) {
  if (ms == null || !Number.isFinite(ms)) return '—'
  return t('milliseconds', { value: String(Math.round(ms)).replace(/\B(?=(\d{3})+(?!\d))/g, ',') })
}

function formatDurationMs(ms: number | undefined, t: ReturnType<typeof useLabels>) {
  if (ms == null || !Number.isFinite(ms)) return t('timingNotRecorded')
  if (ms < 1_000) return formatDurationMillis(ms, t)
  return t('seconds', { value: (ms / 1_000).toFixed(ms < 10_000 ? 2 : 1) })
}

function formatStartedAt(time?: string) {
  if (!time) return null
  const date = new Date(time)
  if (!Number.isFinite(date.getTime())) return null
  const two = (value: number) => String(value).padStart(2, '0')
  const three = (value: number) => String(value).padStart(3, '0')
  return `${date.getFullYear()}-${two(date.getMonth() + 1)}-${two(date.getDate())} ${two(date.getHours())}:${two(date.getMinutes())}:${two(date.getSeconds())}.${three(date.getMilliseconds())}`
}

function StartedAtValue({ time }: { time?: string }) {
  const t = useLabels()
  const [unix, setUnix] = useState(false)
  const local = formatStartedAt(time)
  if (!local) return <>{t('timingNotAvailable')}</>
  return (
    <button type="button" className="truncate text-info hover:underline"
      title={t(unix ? 'showLocalTime' : 'showUnixTimestamp')}
      onClick={() => setUnix(!unix)}>
      {unix ? (Date.parse(time!) / 1_000).toFixed(3) : local}
    </button>
  )
}

function messageSourceLabel(source: Data | undefined, t: ReturnType<typeof useLabels>) {
  if (!source || typeof source !== 'object' || Array.isArray(source)) return t('sourceUnknown')
  const kind = source.kind
  if (kind === 'user') return t('sourceUser')
  if (kind === 'goal') {
    const round = number(source.round)
    return typeof round === 'number' && round > 0 ? t('sourceGoalRound', { round }) : t('sourceGoal')
  }
  if (typeof kind !== 'string' || kind === '') return t('sourceUnknown')
  return kind[0].toUpperCase() + kind.slice(1)
}

function usageValues(usage?: Usage) {
  if (!usage) return {}
  return {
    input: usage.uncachedInputTokens,
    cacheRead: usage.cacheReadTokens,
    cacheWrite: usage.cacheWriteTokens,
    output: usage.outputTokens,
    reasoning: usage.reasoningTokens,
  }
}

function UsageRows({ usage }: { usage?: Usage }) {
  const t = useLabels()
  const values = usageValues(usage)
  if (!usage || Object.values(values).every(v => v == null)) {
    return <p className="text-muted-foreground">{t('usageNotReported')}</p>
  }
  const totalInput = values.input != null || values.cacheRead != null || values.cacheWrite != null
    ? (values.input ?? 0) + (values.cacheRead ?? 0) + (values.cacheWrite ?? 0) : undefined
  const otherOutput = values.output != null && values.reasoning != null ? values.output - values.reasoning : undefined
  return (
    <Fields values={{
      inputTotal: totalInput != null ? num(totalInput) + ' tok' : undefined,
      cacheRead: values.cacheRead != null ? num(values.cacheRead) + ' tok' : undefined,
      cacheWrite: values.cacheWrite != null ? num(values.cacheWrite) + ' tok' : undefined,
      inputOther: values.input != null ? num(values.input) + ' tok' : undefined,
      output: values.output != null ? num(values.output) + ' tok' : undefined,
      reasoningTokens: values.reasoning != null ? num(values.reasoning) + ' tok' : undefined,
      content: otherOutput != null ? num(otherOutput) + ' tok' : undefined,
    }} />
  )
}

function RequestUsagePanel({ usage, cumulative }: { usage?: Usage; cumulative?: Usage }) {
  const t = useLabels()
  return (
    <div className="space-y-4">
      <section>
        <h3 className="font-medium">{t('thisRequest')}</h3>
        <UsageRows usage={usage} />
      </section>
      <section>
        <h3 className="font-medium">{t('sessionCumulative')}</h3>
        <UsageRows usage={cumulative ?? usage} />
      </section>
    </div>
  )
}

function AssistantTimingPanel({ r }: { r: Entry }) {
  const t = useLabels()
  const total = r.durationMs
  const ttft = r.ttftMs
  const generation = r.decodeMs ?? (total != null && ttft != null ? Math.max(0, total - ttft) : undefined)
  const throughput = generation != null && generation > 0 && r.usage?.outputTokens != null
    ? t('tokensPerSecond', { value: ((1000 * r.usage.outputTokens) / generation).toFixed(1) })
    : undefined
  return (
    <Fields values={{
      startedAt: <StartedAtValue time={r.startedAt} />,
      totalDuration: total == null ? (r.startedAt ? t('statusPending') : t('timingNotRecorded')) : formatDurationMs(total, t),
      ttft: ttft == null ? t('firstTokenUnavailable') : formatDurationMs(ttft, t),
      generation: generation == null ? t('firstTokenUnavailable') : formatDurationMs(generation, t),
      throughput: throughput ?? t(ttft == null ? 'firstTokenUnavailable'
        : r.usage?.outputTokens == null ? 'usageUnavailable' : 'durationTooShort'),
    }} />
  )
}

function RecordTiming({ r }: { r: Entry }) {
  const t = useLabels()
  return (
    <Fields values={{
      startedAt: <StartedAtValue time={r.startedAt} />,
      elapsed: formatDurationMillis(r.durationMs, t),
      timingSource: r.durationMs == null ? t('timingNotAvailable') : t('sessionTimestamps'),
    }} />
  )
}

function RequestTiming({ r }: { r: Entry }) {
  return r.type === 'assistant' && !r.requestOnly ? <AssistantTimingPanel r={r} /> : <RecordTiming r={r} />
}

function ToolCatalog({ tools }: { tools?: Data[] }) {
  const t = useLabels()
  if (!tools?.length) return <p className="text-muted-foreground">{t('toolsMissing')}</p>
  return (
    <div className="space-y-2">
      {tools.map((tool, i) => {
        const spec = object(tool.function).name ? object(tool.function) : tool
        const name = str(spec.name) ?? t('tool')
        const description = str(spec.description) ?? ''
        return (
          <details key={i} className="rounded border px-2.5 py-1.5">
            <summary className="cursor-pointer text-[13px]">
              <span className="font-medium">{name}</span>
              {description && <span className="ml-2 text-muted-foreground">{description}</span>}
            </summary>
            {description && <p className="mt-1 text-xs text-muted-foreground">{description}</p>}
            <Payload value={spec.parameters} />
          </details>
        )
      })}
    </div>
  )
}

interface DiffLine { kind: 'meta' | 'context' | 'added' | 'removed'; text: string }

function unifiedDiff(before: string, after: string): DiffLine[] {
  const a = before.split('\n')
  const b = after.split('\n')
  const n = a.length
  const m = b.length
  // LCS table for a bounded unified diff with 3 lines of context.
  const dp: number[][] = Array.from({ length: n + 1 }, () => new Array(m + 1).fill(0))
  for (let i = n - 1; i >= 0; i--) {
    for (let j = m - 1; j >= 0; j--) {
      dp[i][j] = a[i] === b[j] ? dp[i + 1][j + 1] + 1 : Math.max(dp[i + 1][j], dp[i][j + 1])
    }
  }
  const ops: DiffLine[] = []
  let i = 0
  let j = 0
  while (i < n && j < m) {
    if (a[i] === b[j]) { ops.push({ kind: 'context', text: a[i] }); i++; j++ }
    else if (dp[i + 1][j] >= dp[i][j + 1]) { ops.push({ kind: 'removed', text: a[i] }); i++ }
    else { ops.push({ kind: 'added', text: b[j] }); j++ }
  }
  while (i < n) { ops.push({ kind: 'removed', text: a[i] }); i++ }
  while (j < m) { ops.push({ kind: 'added', text: b[j] }); j++ }
  const changes = ops.flatMap((op, index) => op.kind === 'context'
    ? [] : [{ ...op, index }])
  if (!changes.length) return []
  const keep = new Set<number>()
  for (const change of changes) {
    for (let k = Math.max(0, change.index - 3); k <= Math.min(ops.length - 1, change.index + 3); k++) keep.add(k)
  }
  const hunks: number[][] = []
  for (const index of [...keep].sort((x, y) => x - y)) {
    const last = hunks.at(-1)
    if (!last || index > last.at(-1)! + 1) hunks.push([index])
    else last.push(index)
  }
  const lines: DiffLine[] = []
  for (const [hunkIndex, hunk] of hunks.entries()) {
    if (hunkIndex) lines.push({ kind: 'meta', text: '' })
    const oldStart = 1 + ops.slice(0, hunk[0]).filter(o => o.kind !== 'added').length
    const newStart = 1 + ops.slice(0, hunk[0]).filter(o => o.kind !== 'removed').length
    const oldLines = hunk.filter(i => ops[i].kind !== 'added').length
    const newLines = hunk.filter(i => ops[i].kind !== 'removed').length
    lines.push({ kind: 'meta', text: `@@ -${oldStart},${oldLines} +${newStart},${newLines} @@` })
    for (const i of hunk) {
      const op = ops[i]
      lines.push(op.kind === 'removed' ? { ...op, text: '-' + op.text }
        : op.kind === 'added' ? { ...op, text: '+' + op.text } : op)
    }
  }
  return lines
}

function DiffSection({ title, before, after }: { title: string; before: string; after: string }) {
  const lines = unifiedDiff(before, after)
  if (!lines.length) return null
  return (
    <section>
      <h3 className="font-medium">{title}</h3>
      <pre className="max-h-72 overflow-auto text-xs leading-5">
        {lines.map((line, i) => (
          <span key={i} className={cn('block min-h-5', line.kind === 'meta' ? 'font-semibold text-info'
            : line.kind === 'added' ? 'bg-success/10 text-success'
              : line.kind === 'removed' ? 'bg-destructive/10 text-destructive' : undefined)}>{line.text || ' '}</span>
        ))}
      </pre>
    </section>
  )
}

function SystemPromptDiff({ prompt, previousPrompt, tools, previousTools }: {
  prompt: string
  previousPrompt: string
  tools?: Data[]
  previousTools?: Data[]
}) {
  const t = useLabels()
  const toolsBefore = JSON.stringify(previousTools ?? [], null, 2)
  const toolsAfter = JSON.stringify(tools ?? [], null, 2)
  return (
    <div className="space-y-3">
      {prompt !== previousPrompt && <DiffSection title={t('systemPrompt')} before={previousPrompt} after={prompt} />}
      {toolsBefore !== toolsAfter && <DiffSection title={t('tools')} before={toolsBefore} after={toolsAfter} />}
    </div>
  )
}

function programOf(r: Entry) {
  if (r.tool?.name !== 'run_code') return undefined
  const args = object(r.args)
  const code = str(args.code)
  if (code == null) return undefined
  return {
    language: str(args.language),
    description: str(args.description),
    source: code,
    rawInput: JSON.stringify(r.args, null, 2),
  }
}

function ProgramInput({ program, onOpen }: { program: NonNullable<ReturnType<typeof programOf>>; onOpen?: () => void }) {
  const t = useLabels()
  const [wrapped, toggleWrapping] = useWrapping()
  const [showJson, setShowJson] = useState(false)
  const text = showJson ? program.rawInput : program.source
  const body = (
    <pre className={cn('max-h-72 overflow-auto text-xs leading-5', wrapped && 'whitespace-pre-wrap break-all')}>{text}</pre>
  )
  return (
    <section>
      <h3 className="flex h-6 items-center gap-1 font-medium text-muted-foreground">
        {onOpen
          ? <button type="button" className="flex items-center gap-1 hover:text-foreground" onClick={onOpen}>
            {t('sourceCode')}<ChevronRight size={12} />
          </button>
          : <span>{t('sourceCode')}</span>}
        {!showJson && program.language && <span className="ml-2 text-[11px] text-muted-foreground">{program.language}</span>}
        <Button className="ml-auto" variant="ghost" size="xs" aria-pressed={wrapped} onClick={toggleWrapping}>{t('wrapLines')}</Button>
        {onOpen === undefined && <Button variant="ghost" size="xs" aria-pressed={showJson} onClick={() => setShowJson(!showJson)}>JSON</Button>}
        <CopyButton className="h-6 px-2 text-xs" text={text} />
      </h3>
      {body}
    </section>
  )
}

function ProgramOutput({ r, onOpen }: { r: Entry; onOpen?: () => void }) {
  const t = useLabels()
  const output = r.result
  const body = output == null || output === ''
    ? <p className="text-muted-foreground">{t(r.status === 'pending' ? 'running' : 'noOutput')}</p>
    : <Payload value={output} />
  return (
    <section>
      {onOpen !== undefined && <button type="button" className="flex h-6 items-center gap-1 font-medium text-muted-foreground hover:text-foreground" onClick={onOpen}>
        {t('codeOutput')}<ChevronRight size={12} />
      </button>}
      {onOpen === undefined && <h3 className="font-medium">{t('codeOutput')}</h3>}
      {body}
    </section>
  )
}

function RecordSchema({ schema }: { schema?: unknown }) {
  const t = useLabels()
  if (schema == null) return <p className="text-muted-foreground">{t('noSchema')}</p>
  const root = object(schema)
  const spec = object(root.function).name ? object(root.function) : root
  const name = str(spec.name)
  const description = str(spec.description)
  const parameters = spec.parameters
  if (name && parameters && typeof parameters === 'object') {
    return (
      <div>
        <h3 className="font-medium">{name}</h3>
        {description && <p className="text-muted-foreground">{description}</p>}
        <h4 className="mt-2 font-medium">{t('parameters')}</h4>
        <Payload value={parameters} />
      </div>
    )
  }
  return <Payload value={schema} />
}

type DetailTab = 'system-prompt' | 'tools' | 'overview' | 'rendered' | 'raw' | 'source'
  | 'input' | 'output' | 'schema' | 'options' | 'usage' | 'timing' | 'diff'
interface DetailTabItem { id: DetailTab; labelKey: string }

function detailTabs(r: Entry, isRunCode: boolean): DetailTabItem[] {
  if (r.type === 'system') {
    const base: DetailTabItem[] = [{ id: 'system-prompt', labelKey: 'systemPrompt' }, { id: 'tools', labelKey: 'tools' }]
    return r.previousPrompt == null ? base : [{ id: 'diff', labelKey: 'diff' }, ...base]
  }
  if (r.type === 'compacted') {
    return [{ id: 'overview', labelKey: 'overview' }, { id: 'raw', labelKey: 'rawOutput' }]
  }
  if (r.type === 'user' || r.type === 'context' || r.type === 'assistant') {
    return [
      { id: 'overview', labelKey: 'overview' },
      { id: 'rendered', labelKey: 'preview' },
      { id: 'raw', labelKey: 'raw' },
      ...(r.messageSource == null ? [] : [{ id: 'source', labelKey: 'source' } as const]),
    ]
  }
  return [
    { id: 'overview', labelKey: 'overview' },
    ...(r.args !== undefined ? [{ id: 'input', labelKey: isRunCode ? 'sourceCode' : 'args' } as const] : []),
    ...(r.result != null || isRunCode ? [{ id: 'output', labelKey: 'result' } as const] : []),
    { id: 'schema', labelKey: 'schema' },
    { id: 'timing', labelKey: 'timing' },
  ]
}

export function Inspector({
  record: r, close, jump, ancestors = [], request, setRequest,
  cumulativeUsage, onSelectRequest, tabHistory = [], onTabUsed,
}: {
  record: Entry
  close: () => void
  jump: (callId: string) => void
  ancestors?: { label: string; go: () => void }[]
  request: boolean
  setRequest: (show: boolean) => void
  cumulativeUsage?: Usage
  onSelectRequest?: (row: Entry, timing?: boolean) => void
  tabHistory?: readonly string[]
  onTabUsed?: (tab: DetailTab) => void
}) {
  const t = useLabels()
  const kind = r.type
  const isAssistant = kind === 'assistant'
  const isTool = kind === 'tool' || kind === 'subtool'
  const isMarkdown = kind === 'user' || kind === 'context' || isAssistant
  const program = programOf(r)
  const isRunCode = program !== undefined
  const source = r.messageSource
  const requestLabel = r.requestNumber != null ? t('requestNo', { n: r.requestNumber }) : t('request')
  const position = [
    r.turn != null && t('turn', { n: r.turn }),
    !request && (isAssistant ? t('message') : r.step != null && t('stepNo', { n: r.step })),
  ].filter(Boolean).join(' · ')
  const link = (label: string, action: () => void) => (
    <button type="button" className="max-w-full truncate align-top text-info hover:underline" onClick={action}>{label}</button>
  )

  const frames = r.requestFrames ?? r.frames
  const config = r.config?.current
  const retries = frames.filter(frame => frame.type === 'llm/retry')
  const delays = retries.map(frame => number(object(frame.data).delayMs))
  const lastRetry = retries.at(-1) ? object(retries.at(-1)!.data) : undefined
  const retryFailure = lastRetry
    ? str(object(lastRetry.failure).message) ?? str(lastRetry.failure) ?? str(lastRetry.message)
    : undefined
  const options = r.options === undefined ? config?.config : r.options
  const usage = r.usage
  const status = r.status
  const stateLabel = !status ? t('unrecorded') : status === 'max-tokens' ? t('tokenLimit') : status === 'interrupted' ? t('interrupted')
    : status === 'failed' ? t('failed') : status === 'completed' ? t('done') : t('waiting')

  const requestTabs: DetailTabItem[] = [
    { id: 'overview', labelKey: 'overview' },
    ...(options !== undefined ? [{ id: 'options', labelKey: 'options' } as const] : []),
    { id: 'usage', labelKey: 'usage' },
    { id: 'timing', labelKey: 'timing' },
  ]
  const tabs = request ? requestTabs : detailTabs(r, isRunCode)
  const recent = [...tabHistory].reverse().find((tab): tab is DetailTab => tabs.some(item => item.id === tab))
  const [tab, setTab] = useState<DetailTab>(recent ?? tabs[0]?.id ?? 'overview')
  useEffect(() => { onTabUsed?.(tab) }, [tab, onTabUsed])

  const section = (labelKey: string, id: DetailTab, node: ReactNode) => (
    <section key={id}>
      <button type="button" className="flex h-6 items-center gap-1 font-medium text-muted-foreground hover:text-foreground"
        onClick={() => setTab(id)}>
        {t(labelKey)}<ChevronRight size={12} />
      </button>
      <div className="max-h-52 overflow-auto">{node}</div>
    </section>
  )

  const markdownContent = (rendered: boolean) => (
    <div className="space-y-2">
      {r.reasoning && rendered && (
        <details className="border-l-2 pl-2 text-muted-foreground">
          <summary className="cursor-pointer">{t('reasoning')}</summary>
          <Payload value={r.reasoning} />
        </details>
      )}
      {r.reasoning && !rendered && <pre className="whitespace-pre-wrap text-xs leading-5">{r.reasoning}</pre>}
      {r.preview || r.result ? rendered
        ? <MarkdownText text={r.preview || r.result || ''} />
        : <pre className="whitespace-pre-wrap text-xs leading-5">{r.preview || r.result}</pre>
        : <Payload value={undefined} />}
      {r.attachments?.length ? r.attachments.map((file, i) => <Attachment key={i} file={file} metadata />) : null}
      {r.calls?.map((call, i) => (
        <div key={i}>{call.recordId ? link(call.name || call.callId || t('tool'), () => call.recordId && jump(call.recordId)) : call.name}</div>
      ))}
      {r.tools?.length && rendered ? <Payload value={r.tools} /> : null}
    </div>
  )
  const rendered = markdownContent(true)
  const raw = markdownContent(false)
  const args = <><Payload value={r.args} program={isRunCode} patchable />{r.attachments?.length ? r.attachments.map((file, i) => <Attachment key={i} file={file} metadata />) : null}</>
  const result = <><Payload value={r.result} patchable />{r.attachments?.length ? r.attachments.map((file, i) => <Attachment key={i} file={file} metadata />) : null}</>

  const errorText = r.failure || (request && retryFailure) ? r.failure || retryFailure : undefined
  const requestFields = {
    status: stateLabel,
    provider: str(config?.provider ?? r.model?.provider ?? object(config?.config).provider),
    model: str(config?.model ?? object(config?.config).model ?? object(config?.options).model) ?? r.model?.model,
    toolCalls: r.requestToolCalls ?? 0,
    subtoolCalls: r.requestSubtoolCalls || undefined,
    ...(errorText ? { [status !== 'failed' && retries.length > 0 ? 'lastAttemptError' : 'lastError']: errorText } : {}),
    retry: retries.length ? retries.length : undefined,
    retryDelay: delays.length && delays.every(d => d != null)
      ? formatDurationMs(delays.reduce<number>((a, b) => a + (b ?? 0), 0), t) : undefined,
    result: r.requestResultId ? link(isAssistant ? t('assistantMessage') : t('compacted'), () => jump(r.requestResultId!))
      : request && !r.requestOnly ? link(t('assistantMessage'), () => setRequest(false)) : undefined,
  }
  const recordFields = {
    ...(isAssistant && r.requestId && onSelectRequest
      ? { source: link(requestLabel, () => onSelectRequest(r)) }
      : source != null && { source: link(messageSourceLabel(source, t), () => setTab('source')) }),
    ...(isTool && ancestors.length && {
      hierarchy: ancestors.map((item, i) => <span key={i} className="mr-2 inline-block">{link(item.label, item.go)}</span>),
    }),
    status: stateLabel,
    ...(isAssistant ? {
      tokens: usage?.outputTokens == null ? '—' : num(usage.outputTokens) + ' tok',
      reasoningTokens: usage?.reasoningTokens != null ? num(usage.reasoningTokens) + ' tok' : undefined,
      content: usage?.outputTokens != null && usage.reasoningTokens != null
        ? num(usage.outputTokens - usage.reasoningTokens) + ' tok' : undefined,
    } : {}),
    ...((kind === 'user' || kind === 'context') && { elapsed: formatDurationMillis(r.durationMs, t) }),
  }

  const overviewSections: ReactNode[] = []
  if (request) {
    if (options !== undefined) overviewSections.push(section('options', 'options', <Payload value={options} />))
    overviewSections.push(section('usage', 'usage', <UsageRows usage={usage} />))
    overviewSections.push(section('timing', 'timing', <RequestTiming r={r} />))
  } else if (!isMarkdown && kind !== 'system' && kind !== 'compacted') {
    if (program) overviewSections.push(<ProgramInput key="program-input" program={program} onOpen={() => setTab('input')} />)
    else if (r.args !== undefined) overviewSections.push(section('args', 'input', <Payload value={r.args} program={isRunCode} patchable />))
    if (r.result != null || isRunCode) overviewSections.push(<ProgramOutput key="program-output" r={r} onOpen={() => setTab('output')} />)
    overviewSections.push(section('schema', 'schema', <RecordSchema schema={r.schema} />))
    if (isTool) overviewSections.push(section('timing', 'timing', <RecordTiming r={r} />))
  } else if (isMarkdown) {
    overviewSections.push(section('preview', 'rendered', rendered))
    if (isAssistant && r.requestId && onSelectRequest) {
      overviewSections.push(
        <section key="request-timing">
          <button type="button" className="flex h-6 items-center gap-1 font-medium text-muted-foreground hover:text-foreground"
            onClick={() => onSelectRequest(r, true)}>{t('requestTiming')}<ChevronRight size={12} /></button>
          <div className="max-h-52 overflow-auto"><RecordTiming r={r} /></div>
        </section>,
      )
    }
  }

  const panels: Record<DetailTab, ReactNode> = {
    overview: (
      <>
        {program?.description && <p className="text-muted-foreground">{program.description}</p>}
        <Fields values={request ? requestFields : kind === 'compacted' ? {
          status: stateLabel,
          elapsed: formatDurationMillis(r.durationMs, t),
          tokens: '—',
        } : recordFields} />
        {kind === 'compacted' && r.preview ? <div><MarkdownText text={r.preview} /></div> : null}
        {overviewSections}
      </>
    ),
    rendered,
    raw,
    source: source != null ? <Payload value={source} /> : <p className="text-muted-foreground">{t('sourceNotRecorded')}</p>,
    input: program ? <ProgramInput program={program} /> : args,
    output: isTool ? (
      <div className="space-y-3">
        <section>
          <h3 className="font-medium">{t('rawResult')}</h3>
          <Payload value={r.result} />
        </section>
        <section>
          <h3 className="font-medium">{t('renderedResult')}</h3>
          {result}
        </section>
      </div>
    ) : <Payload value={r.result} patchable />,
    schema: <RecordSchema schema={r.schema} />,
    options: <Payload value={options} />,
    usage: <RequestUsagePanel usage={usage} cumulative={cumulativeUsage} />,
    timing: request ? <RequestTiming r={r} /> : isAssistant ? <AssistantTimingPanel r={r} /> : <RecordTiming r={r} />,
    'system-prompt': r.preview ? <MarkdownText text={r.preview} /> : <p className="text-muted-foreground">{t('systemPromptMissing')}</p>,
    tools: <ToolCatalog tools={r.tools} />,
    diff: <SystemPromptDiff prompt={r.preview ?? ''} previousPrompt={r.previousPrompt ?? ''} tools={r.tools} previousTools={r.previousTools} />,
  }
  return (
    <aside className="flex h-[48vh] min-w-0 flex-col border-t text-[13px] min-[1281px]:h-[68vh] min-[1281px]:border-l min-[1281px]:border-t-0">
      <div className="flex items-center gap-2 px-3 py-1">
        {request ? <span className="font-mono text-xs">● {requestLabel}</span> :
          <span className={cn('rounded px-1.5 text-[10px] font-semibold leading-[19px]', tint(kind))}>{t(kind)}</span>}
        <span className="truncate font-mono text-[11px] text-muted-foreground">
          {request ? r.turn != null && t('turn', { n: r.turn }) : kind === 'system' ? r.preview : position}
        </span>
        <Button className="ml-auto" variant="ghost" size="icon" aria-label={t('close')} onClick={close}><X size={15} /></Button>
      </div>
      <Tabs className="flex min-h-0 flex-1 flex-col" value={tabs.some(item => item.id === tab) ? tab : tabs[0]?.id}
        onValueChange={value => setTab(value as DetailTab)}>
        <TabsList className="flex w-full shrink-0 gap-0 overflow-x-auto px-2 [&>button[aria-selected=true]]:border-info [&>button[aria-selected=true]]:text-info">
          {tabs.map((item) => (
            <TabsTrigger className="h-[34px] shrink-0 px-2 py-0 text-[13px] font-normal" value={item.id} key={item.id}>
              {t(item.labelKey)}
            </TabsTrigger>
          ))}
        </TabsList>
        {tabs.map((item) => (
          <TabsContent className='overflow-auto px-3.5 py-3' key={item.id} value={item.id}>
            {panels[item.id]}
          </TabsContent>
        ))}
      </Tabs>
    </aside>
  )
}

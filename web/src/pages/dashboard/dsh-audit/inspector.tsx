import Markdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import { structuredPatch } from 'diff'
import { Attachment } from './attachments'
import { object, str, number, type Data } from './conversation-timeline'
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { ChevronRight, FileCode2, Wrench, X } from 'lucide-react'
import { Button } from '@/shared/ui/button'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui/tabs'
import type { Entry, Usage } from './api'
import { CopyButton } from '@/shared/components/copy-button'
import { tint } from './timeline.ts'
import { cn } from '@/shared/lib/utils'
import { num, useLabels } from './common'
import { SYSTEM_CHANGE_KEY } from './trajectory-rows'
import { JsonTree, type JsonTreeLabels, type JsonTreeProps } from './json-tree'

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
  const toggleWrapping = useCallback(() => {
    setWrapped(current => {
      const next = !current
      try {
        localStorage.setItem(wrappingKey, String(next))
      } catch {
        // Keep the current panel usable when browser storage is blocked.
      }
      return next
    })
  }, [])
  return [wrapped, toggleWrapping] as const
}

function jsonTreeLabels(t: ReturnType<typeof useLabels>): JsonTreeLabels {
  return {
    copyValue: t('copyValue'),
    copyJson: t('copyJson'),
    copyPath: t('copyPath'),
    copyPrettyJson: t('copyPrettyJson'),
    copyCompactJson: t('copyCompactJson'),
    copied: t('copied'),
    copyFailed: t('copyFailed'),
    collapseNode: t('collapse'),
    expandNode: t('expand'),
    copyButtonTitle: action => t('copyOptionsHint', { action }),
  }
}

function useJsonTreeWrapping() {
  const t = useLabels()
  const [wrapped, toggleWrapping] = useWrapping()
  const stringWrapping: JsonTreeProps['stringWrapping'] = {
    label: t('wrapLines'),
    getDefault: () => wrapped,
    setDefault: (next) => { if (next !== wrapped) toggleWrapping() },
  }
  return { labels: jsonTreeLabels(t), stringWrapping }
}

function Payload({ value, program = false, patchable = false, preview = false, jsonLabel = 'payloadJson' }: { value: unknown; program?: boolean; patchable?: boolean; preview?: boolean; jsonLabel?: string }) {
  const t = useLabels()
  const [wrapped, toggleWrapping] = useWrapping()
  const tree = useJsonTreeWrapping()
  const [raw, setRaw] = useState(false)
  const patch = patchable ? recordedPatch(value) : undefined
  const source = patch ?? (program ? str(object(value).code) : undefined)
  const parsed = parseSafe.parse(value)
  const text = !raw && source != null ? source : typeof value === 'string' && !raw ? value : JSON.stringify(value, null, 2)
  return (
    <div className="min-w-0 space-y-1">
      {source != null && <div className="flex items-center gap-1">
        <Button variant="ghost" size="xs" aria-pressed={wrapped} onClick={toggleWrapping}>
          {t('wrapLines')}
        </Button>
        <Button variant="ghost" size="xs" aria-pressed={raw} onClick={() => setRaw(!raw)}>
          {raw ? t(patch ? 'patchView' : 'sourceCode') : 'JSON'}
        </Button>
        {value != null && <CopyButton className="ml-auto h-6 px-2 text-xs" text={text} />}
      </div>}
      {source != null && !raw ? (
        <pre className={cn('text-xs leading-5', wrapped && 'whitespace-pre-wrap break-all')}>
          {patch ? patch.split('\n').map((line, i) => (
            <span key={i} className={cn('block min-h-5', /^(--- |\+\+\+ |@@|\*\*\*)/.test(line) ? 'font-semibold text-info'
              : line.startsWith('+') ? 'bg-success/10 text-success' : line.startsWith('-') && 'bg-destructive/10 text-destructive')}>{line}</span>
          )) : source}
        </pre>
      ) : value === undefined ? <p className="text-muted-foreground">{t('unrecorded')}</p>
        : value === null || value === '' ? <p className="text-muted-foreground">{t('cleared')}</p>
          : typeof value === 'string' && (parsed == null || typeof parsed !== 'object')
            ? <pre className="whitespace-pre-wrap break-words text-xs leading-5">{value}</pre>
            : <JsonTree
                data={parsed as object | unknown[]}
                label={t(jsonLabel)}
                labels={tree.labels}
                stringWrapping={tree.stringWrapping}
                collapsedStringLines={preview ? 3 : 12} />}
    </div>
  )
}

const parseSafe = {
  parse(value: unknown) {
    if (typeof value === 'string') {
      try {
        return JSON.parse(value)
      } catch {
        return value
      }
    }
    return value
  },
}

function Fields({ values, indented = [] }: { values: Record<string, ReactNode>; indented?: readonly string[] }) {
  const t = useLabels()
  return (
    <dl className="text-[13px] leading-[22px]">
      {Object.entries(values).map(([key, value]) => value === undefined || value === null ? null : (
        <div key={key} className="grid grid-cols-[94px_minmax(0,1fr)]">
          <dt className={cn('truncate text-muted-foreground', indented.includes(key) && 'pl-3')} title={t(key)}>{t(key)}</dt>
          <dd className={cn('truncate tabular-nums', key === 'lastError' || key === 'lastAttemptError' ? 'text-destructive' : undefined)}
            title={typeof value === 'string' ? value : undefined}>
            {value}
          </dd>
        </div>
      ))}
    </dl>
  )
}

function MarkdownText({ text, variant = 'body' }: { text: string; variant?: 'body' | 'compact' }) {
  return (
    <div className={variant === 'compact'
      ? "min-w-0 text-[13px] leading-5 text-muted-foreground [overflow-wrap:anywhere] [&_blockquote]:my-1 [&_blockquote]:border-l-2 [&_blockquote]:pl-2 [&_code]:rounded [&_code]:bg-muted/60 [&_code]:px-1 [&_code]:font-mono [&_code]:text-[1em] [&_h1]:my-1 [&_h1]:text-[1em] [&_h1]:font-semibold [&_h2]:my-1 [&_h2]:text-[1em] [&_h2]:font-semibold [&_h3]:my-1 [&_h3]:text-[1em] [&_h3]:font-semibold [&_li]:ml-4 [&_ol]:my-1 [&_ol]:list-decimal [&_p]:my-1 [&_pre]:my-1 [&_pre]:overflow-auto [&_pre]:rounded [&_pre]:bg-muted [&_pre]:p-2 [&_table]:block [&_table]:overflow-auto [&_td]:border [&_td]:px-2 [&_th]:border [&_th]:px-2 [&_ul]:my-1 [&_ul]:list-disc"
      : "min-w-0 space-y-2 leading-6 text-foreground [&_blockquote]:border-l-2 [&_blockquote]:pl-3 [&_code]:rounded [&_code]:bg-muted [&_code]:px-1 [&_code]:text-[13px] [&_h1]:text-xl [&_h2]:text-lg [&_h3]:text-base [&_li]:ml-5 [&_ol]:list-decimal [&_pre]:overflow-auto [&_pre]:rounded-lg [&_pre]:bg-muted [&_pre]:p-3 [&_table]:block [&_table]:overflow-auto [&_td]:border [&_td]:px-2 [&_th]:border [&_th]:px-2 [&_ul]:list-disc"}>
      <Markdown remarkPlugins={[remarkGfm]} disallowedElements={['img', 'a', 'input']} unwrapDisallowed>
        {text}
      </Markdown>
    </div>
  )
}

function ThinkingBlock({ text, previewOnly = false }: { text: string; previewOnly?: boolean }) {
  const t = useLabels()
  const [expanded, setExpanded] = useState(false)
  return (
    <div className={cn('ml-3 mr-3.5 mt-1.5 border-l-2 border-border pl-1.5 text-muted-foreground', previewOnly && 'mb-2')}>
      <button type="button" aria-expanded={expanded} onClick={() => setExpanded(!expanded)}
        className="flex h-[18px] w-max items-center gap-0.5 text-xs font-semibold text-muted-foreground hover:text-foreground/80">
        {t('reasoning')}
        <ChevronRight size={12} className={cn('shrink-0 transition-transform duration-100', expanded && 'rotate-90')} />
      </button>
      {expanded && <div className="py-0.5"><MarkdownText text={text} variant="compact" /></div>}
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
    <button type="button" className="truncate text-inherit hover:text-foreground"
      title={t(unix ? 'showLocalTime' : 'showUnixTimestamp')}
      onClick={() => setUnix(!unix)}>
      {unix ? (Date.parse(time!) / 1_000).toFixed(3) : local}
    </button>
  )
}

/** DSH contextProducer role + label mapping for message sources. */
function messageSourceLabel(source: Data | undefined, t: ReturnType<typeof useLabels>) {
  if (!source || typeof source !== 'object' || Array.isArray(source)) return t('sourceUnknown')
  const kind = source.kind
  if (kind === 'user') return t('sourceUser')
  if (kind === 'goal') {
    const round = number(source.round)
    return typeof round === 'number' && round > 0 ? t('sourceGoalRound', { round }) : t('sourceGoal')
  }
  if (kind === 'session-reference') {
    const names = Array.isArray(source.references)
      ? source.references.map(item => str(object(item).label)).filter(Boolean)
      : []
    return names.length ? `${t('sourceRecall')} · ${names.join(', ')}` : t('sourceRecall')
  }
  if (kind === 'agent-instructions') {
    const paths = Array.isArray(source.changes)
      ? source.changes.map(item => str(object(item).path)).filter(Boolean)
      : []
    return paths.length ? `${t('sourceInject')} · ${paths.join(', ')}` : t('sourceInject')
  }
  if (kind === 'skill-invocation') {
    const name = str(source.name)
    return name ? `${t('sourceInject')} · ${name}` : t('sourceInject')
  }
  if (typeof kind !== 'string' || kind === '') return t('sourceUnknown')
  return `${t('sourceInject')} · ${kind[0].toUpperCase() + kind.slice(1)}`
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
    <Fields indented={['cacheRead', 'cacheWrite', 'inputOther', 'usageReasoning', 'content']} values={{
      inputTotal: totalInput != null ? num(totalInput) + ' tok' : undefined,
      cacheRead: values.cacheRead != null ? num(values.cacheRead) + ' tok' : undefined,
      cacheWrite: values.cacheWrite != null ? num(values.cacheWrite) + ' tok' : undefined,
      inputOther: values.input != null ? num(values.input) + ' tok' : undefined,
      output: values.output != null ? num(values.output) + ' tok' : undefined,
      usageReasoning: values.reasoning != null ? num(values.reasoning) + ' tok' : undefined,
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
        <UsageRows usage={cumulative} />
      </section>
    </div>
  )
}

function AssistantTimingPanel({ r }: { r: Entry }) {
  const t = useLabels()
  const total = r.durationMs
  const ttft = r.ttftMs
  const generation = r.decodeMs ?? (total != null && ttft != null ? Math.max(0, total - ttft) : undefined)
  const tokens = r.assistantTokens ?? r.usage
  const throughput = generation != null && generation > 0 && tokens?.outputTokens != null
    ? t('tokensPerSecond', { value: ((1000 * tokens.outputTokens) / generation).toFixed(1) })
    : undefined
  return (
    <Fields values={{
      startedAt: <StartedAtValue time={r.startedAt} />,
      totalDuration: total == null ? (r.startedAt ? t('statusPending') : t('timingNotRecorded')) : formatDurationMs(total, t),
      ttft: ttft == null ? (r.startedAt ? t('firstTokenUnavailable') : t('stepStartUnavailable')) : formatDurationMs(ttft, t),
      generation: generation == null ? (ttft == null ? t('firstTokenUnavailable') : t('statusPending')) : formatDurationMs(generation, t),
      throughput: throughput ?? (tokens == null ? t('usageUnavailable')
        : tokens.outputTokens == null ? t('outputTokensUnavailable')
          : ttft == null ? t('firstTokenUnavailable') : t('durationTooShort')),
    }} />
  )
}

function RecordTiming({ r, preview = false }: { r: Entry; preview?: boolean }) {
  const t = useLabels()
  return (
    <Fields values={{
      startedAt: <StartedAtValue time={r.startedAt} />,
      elapsed: formatDurationMillis(r.durationMs, t),
      timingSource: preview ? undefined : r.durationMs == null ? t('timingNotAvailable') : t('sessionTimestamps'),
    }} />
  )
}

function RequestTiming({ r }: { r: Entry }) {
  return r.type === 'assistant' && !r.requestOnly ? <AssistantTimingPanel r={r} /> : <RecordTiming r={r} />
}

function ToolCatalog({ tools }: { tools?: Data[] }) {
  const t = useLabels()
  const tree = useJsonTreeWrapping()
  if (!tools?.length) return <p className="text-muted-foreground">{t('toolsMissing')}</p>
  return (
    <div className="space-y-2">
      {tools.map((tool, i) => {
        const spec = object(tool.function).name ? object(tool.function) : tool
        const name = str(spec.name) ?? t('tool')
        const description = str(spec.description) ?? ''
        const parameters = spec.parameters && typeof spec.parameters === 'object' ? spec.parameters : {}
        return (
          <details key={i} className="rounded border px-2.5 py-1.5">
            <summary className="flex cursor-pointer items-center gap-1 text-[13px]">
              <Wrench size={12} className="shrink-0" />
              <span className="font-medium">{name}</span>
              {description && <span className="ml-2 truncate text-muted-foreground">{description}</span>}
              <ChevronRight size={12} className="ml-auto shrink-0" />
            </summary>
            {description && <p className="mt-1 text-xs text-muted-foreground">{description}</p>}
            <JsonTree data={parameters as object | unknown[]} label={t('namedParametersJson', { name })}
              labels={tree.labels} stringWrapping={tree.stringWrapping} />
          </details>
        )
      })}
    </div>
  )
}

interface DiffLine { kind: 'meta' | 'context' | 'added' | 'removed'; text: string }

function promptDiffLines(before: string, after: string): DiffLine[] {
  const patch = structuredPatch('', '', before, after, undefined, undefined, { context: 3 })
  return patch.hunks.flatMap((hunk, hunkIndex) => [
    ...(hunkIndex === 0 ? [] : [{ kind: 'meta' as const, text: '' }]),
    { kind: 'meta' as const, text: `@@ -${hunk.oldStart},${hunk.oldLines} +${hunk.newStart},${hunk.newLines} @@` },
    ...hunk.lines.flatMap((line): DiffLine[] => {
      if (line.startsWith('\\')) return []
      if (line.startsWith('+')) return [{ kind: 'added', text: line }]
      if (line.startsWith('-')) return [{ kind: 'removed', text: line }]
      return [{ kind: 'context', text: line }]
    }),
  ])
}

function DiffSection({ title, before, after }: { title: string; before: string; after: string }) {
  const lines = promptDiffLines(before, after)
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

/** Derive language from the recorded tool schema description, matching DSH codeProgram. */
function recordedLanguage(schemaRaw: unknown): 'typescript' | 'python' | undefined {
  const schema = typeof schemaRaw === 'string' ? parseSafe.parse(schemaRaw) : schemaRaw
  if (!schema || typeof schema !== 'object') return undefined
  const spec = object(schema)
  const declared = typeof spec.description === 'string'
    ? /^Execute a program in `([^`]+)`/.exec(spec.description)?.[1]?.toLowerCase()
    : undefined
  if (declared !== undefined && declared !== 'typescript' && declared !== 'python') return undefined
  const properties = object(object(spec.parameters).properties)
  const description = str(object(properties.code).description)
  const typescript = declared === 'typescript' || (!!description && /\bTypeScript\b/i.test(description))
  const python = declared === 'python' || (!!description && /\bPython\b/i.test(description))
  if (typescript === python) return undefined
  return typescript ? 'typescript' : 'python'
}

function programOf(r: Entry) {
  if (r.tool?.name !== 'run_code') return undefined
  const args = object(r.args)
  const code = str(args.code)
  if (code == null) return undefined
  return {
    language: recordedLanguage(r.schema),
    description: (str(args.description) || code.split(/\r?\n/).find(line => line.trim() !== '')?.trim() || ''),
    source: code,
    rawInput: JSON.stringify(r.args, null, 2),
  }
}

function ProgramInput({ program, onOpen }: { program: NonNullable<ReturnType<typeof programOf>>; onOpen?: () => void }) {
  const t = useLabels()
  const [wrapped, toggleWrapping] = useWrapping()
  const [showJson, setShowJson] = useState(false)
  const text = showJson ? program.rawInput : program.source
  const actions = (
    <span className="ml-auto flex shrink-0 items-center gap-1">
      {!showJson && program.language && (
        <span className="inline-flex items-center gap-1 rounded bg-muted px-1.5 text-[10px]">
          <FileCode2 size={11} />{program.language}
        </span>
      )}
      <Button variant="ghost" size="xs" aria-pressed={wrapped} onClick={toggleWrapping}>{t('wrapLines')}</Button>
      {onOpen === undefined && <Button variant="ghost" size="xs" aria-pressed={showJson} onClick={() => setShowJson(!showJson)}>JSON</Button>}
      <CopyButton className="h-6 px-2 text-xs" text={text} />
    </span>
  )
  const body = (
    <pre className={cn('text-xs leading-5', wrapped && 'whitespace-pre-wrap break-all')}>
      {showJson ? text : text.split('\n').map((line, i) => (
        <span key={i} className="flex"><span className="mr-2 inline-block w-7 shrink-0 select-none text-right text-muted-foreground">{i + 1}</span><span>{line}</span></span>
      ))}
    </pre>
  )
  if (onOpen !== undefined) {
    return <OverviewSection label={t('sourceCode')} onOpen={onOpen} actions={actions}>{body}</OverviewSection>
  }
  return (
    <section className="min-w-0">
      <h3 className="flex h-6 items-center gap-1 font-medium text-muted-foreground">
        <span>{t('sourceCode')}</span>
        {actions}
      </h3>
      {body}
    </section>
  )
}

function ProgramOutput({ r, onOpen }: { r: Entry; onOpen?: () => void }) {
  const t = useLabels()
  const output = r.result
  const empty = output == null || output === ''
  const body = empty
    ? <p className="text-muted-foreground">{t(r.status === 'pending' ? 'running' : 'noOutput')}</p>
    : <Payload value={output} preview={onOpen !== undefined} jsonLabel="outputJson" />
  if (onOpen !== undefined) {
    return (
      <OverviewSection label={t('codeOutput')} onOpen={onOpen}
        actions={!empty ? <CopyButton className="h-6 shrink-0 px-2 text-xs" text={output} /> : undefined}>
        {body}
      </OverviewSection>
    )
  }
  return (
    <section>
      <h3 className="font-medium">{t('codeOutput')}</h3>
      {!empty && <CopyButton className="ml-auto" text={output} />}
      {body}
    </section>
  )
}

function RecordSchema({ schema, preview = false }: { schema?: unknown; preview?: boolean }) {
  const t = useLabels()
  const tree = useJsonTreeWrapping()
  if (schema == null) return <p className="text-muted-foreground">{t('noSchema')}</p>
  const root = object(parseSafe.parse(schema))
  const spec = object(root.function).name ? object(root.function) : root
  const name = str(spec.name)
  const description = str(spec.description)
  const parameters = spec.parameters
  if (name && parameters && typeof parameters === 'object') {
    return (
      <div>
        <h3 className="font-mono text-[13px] font-semibold">{name}</h3>
        {description && <p className="text-muted-foreground">{description}</p>}
        <h4 className="mb-1 mt-3 text-xs font-medium text-muted-foreground">{t('parameters')}</h4>
        <JsonTree data={parameters as object | unknown[]} label={t('namedParametersJson', { name })}
          labels={tree.labels} stringWrapping={tree.stringWrapping}
          collapsedStringLines={preview ? 3 : 12} />
      </div>
    )
  }
  const parsed = parseSafe.parse(schema)
  return typeof parsed === 'object' && parsed !== null
    ? <JsonTree data={parsed as object | unknown[]} label={t('parametersJson')}
        labels={tree.labels} stringWrapping={tree.stringWrapping}
        collapsedStringLines={preview ? 3 : 12} />
    : <pre className="whitespace-pre-wrap break-words text-xs leading-5">{String(schema)}</pre>
}

function SourceBlocks({ blocks, jump }: { blocks: Data[]; jump: (callId: string) => void }) {
  const t = useLabels()
  return (
    <div className="space-y-2">
      {blocks.map((block, i) => {
        const spec = object(block)
        const callId = str(spec.callId ?? spec.id)
        const content = str(spec.content ?? spec.text) ?? JSON.stringify(spec)
        const label = t('blockLabel', { index: i + 1, type: str(spec.type) ?? 'text' })
        const attachment = spec.attachment ?? spec.file
        const name = str(object(attachment).name)
        if (attachment != null) {
          return (
            <details key={i} className="min-w-0 space-y-1">
              <summary className="flex cursor-pointer items-center gap-2 text-xs">
                <span className="text-muted-foreground">{label}</span>
                {name && <span className="truncate font-medium" title={name}>{name}</span>}
              </summary>
              <pre className="whitespace-pre-wrap break-words text-xs leading-5">{content}</pre>
            </details>
          )
        }
        return (
          <section key={i} className="min-w-0 space-y-1">
            {callId ? (
              <button type="button" className="flex cursor-pointer items-center gap-px text-xs text-muted-foreground hover:text-foreground"
                title={t('openBlock')} onClick={() => jump(callId)}>
                {label}<ChevronRight size={11} />
              </button>
            ) : <div className="text-xs text-muted-foreground">{label}</div>}
            <pre className="whitespace-pre-wrap break-words text-xs leading-5">{content}</pre>
          </section>
        )
      })}
    </div>
  )
}

function AssistantToolCalls({ calls, jump }: { calls: NonNullable<Entry['calls']>; jump: (callId: string) => void }) {
  const t = useLabels()
  if (!calls.length) return null
  return (
    <ul className="mx-3.5 mb-2 mt-0.5 max-w-full list-none font-mono text-[11px] leading-[17px] text-foreground/75">
      {calls.map((call, i) => (
        <li key={call.callId ?? i} className="min-w-0">
          <button type="button"
            className="group -ml-1 flex h-[19px] w-[calc(100%+4px)] min-w-0 cursor-pointer items-center rounded-sm px-1 text-left hover:bg-muted focus-visible:bg-muted"
            title={t('openBlock')} onClick={() => { if (call.recordId) jump(call.recordId) }}>
            <Wrench size={12} strokeWidth={1.8} className="mr-[5px] shrink-0 text-muted-foreground group-hover:text-foreground" />
            <span className="mr-[5px] shrink-0 font-medium">{call.name || t('tool')}</span>
            {call.argsRaw && <span className="min-w-0 truncate text-muted-foreground">{call.argsRaw}</span>}
          </button>
        </li>
      ))}
    </ul>
  )
}

type DetailTab = 'system-prompt' | 'tools' | 'overview' | 'rendered' | 'raw' | 'source'
  | 'input' | 'output' | 'schema' | 'options' | 'usage' | 'timing' | 'diff'
interface DetailTabItem { id: DetailTab; labelKey: string }

function detailTabs(r: Entry, isRunCode: boolean): DetailTabItem[] {
  if (r.type === 'system') {
    if (r.promptDetail === undefined && r.systemPromptDetail !== undefined) {
      return [{ id: 'system-prompt', labelKey: 'systemPrompt' }]
    }
    const base: DetailTabItem[] = [{ id: 'system-prompt', labelKey: 'systemPrompt' }, { id: 'tools', labelKey: 'tools' }]
    return r.previousPromptDetail == null ? base : [{ id: 'diff', labelKey: 'diff' }, ...base]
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
    ...(r.result != null || r.attachments?.length || isRunCode ? [{ id: 'output', labelKey: 'result' } as const] : []),
    { id: 'schema', labelKey: 'schema' },
    { id: 'timing', labelKey: 'timing' },
  ]
}

function OverviewSection({ label, onOpen, actions, children }: {
  label: string
  onOpen: () => void
  actions?: ReactNode
  children: ReactNode
}) {
  const previewRef = useRef<HTMLDivElement>(null)
  const [hasMore, setHasMore] = useState(false)
  const measureOverflow = useCallback((preview: HTMLElement) => {
    setHasMore(preview.scrollHeight - preview.clientHeight - preview.scrollTop > 1)
  }, [])
  useLayoutEffect(() => {
    const preview = previewRef.current
    if (!preview) return
    const measure = () => { measureOverflow(preview) }
    measure()
    if (typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(measure)
    observer.observe(preview)
    for (const child of preview.children) observer.observe(child)
    return () => { observer.disconnect() }
  }, [children, measureOverflow])
  return (
    <section className="flex min-h-6 max-h-[max-content] flex-1 basis-0 flex-col overflow-hidden [&+&]:pt-0.5">
      <h3 className="flex h-6 shrink-0 items-center gap-1">
        <button type="button" className="flex items-center gap-1 font-medium text-muted-foreground hover:text-foreground"
          onClick={onOpen}>
          {label}<ChevronRight size={12} />
        </button>
        {actions}
      </h3>
      <div ref={previewRef} data-scroll-more={hasMore || undefined}
        onScroll={event => measureOverflow(event.currentTarget)}
        className={cn('min-h-0 flex-1 overflow-auto overscroll-contain',
          hasMore && '[mask-image:linear-gradient(to_bottom,#000_calc(100%-12px),transparent)]')}>
        {children}
      </div>
    </section>
  )
}

export function Inspector({
  record: r, close, jump, hierarchy = [], request, setRequest,
  cumulativeUsage, onSelectRequest, tabHistory = [], onTabUsed,
  requestTarget, requestResult, requestNumber, purpose,
}: {
  record: Entry
  close: () => void
  jump: (callId: string) => void
  hierarchy?: { label: string; go: () => void }[]
  request: boolean
  setRequest: (show: boolean) => void
  cumulativeUsage?: Usage
  onSelectRequest?: (row: Entry, timing?: boolean) => void
  tabHistory?: readonly string[]
  onTabUsed?: (tab: DetailTab) => void
  requestTarget?: Entry
  requestResult?: Entry
  requestNumber?: number
  purpose?: string
}) {
  const t = useLabels()
  const tree = useJsonTreeWrapping()
  const kind = r.type
  const isAssistant = kind === 'assistant'
  const isTool = kind === 'tool' || kind === 'subtool'
  const isMarkdown = kind === 'user' || kind === 'context' || isAssistant
  const program = programOf(r)
  const isRunCode = program !== undefined
  const source = r.messageSource
  const requestLabel = requestNumber != null || r.requestNumber != null
    ? t('requestNo', { n: requestNumber ?? r.requestNumber! }) : t('request')
  const position = [
    r.turn != null && t('turn', { n: r.turn }),
    !request && (isAssistant ? t('message') : r.step != null && t('stepNo', { n: r.step })),
  ].filter(Boolean).join(' · ')
  const link = (label: string, action: () => void) => (
    <button type="button" className="group inline-flex max-w-full cursor-pointer items-center gap-px align-top text-foreground/75 hover:text-foreground focus-visible:text-foreground" onClick={action}>
      <span className="truncate">{label}</span><ChevronRight size={11} className="shrink-0 text-muted-foreground group-hover:text-foreground group-focus-visible:text-foreground" />
    </button>
  )

  const frames = r.requestFrames ?? r.frames
  const config = r.config?.current
  const retries = frames.filter(frame => frame.type === 'llm/retry')
  const lastRetry = retries.at(-1) ? object(retries.at(-1)!.data) : undefined
  const retryDelayMs = lastRetry != null ? number(lastRetry.delayMs) : undefined
  const maxRetries = frames.map(frame => number(object(frame.data).maxRetries)).find(v => v != null)
  const retryFailure = lastRetry
    ? str(object(lastRetry.failure).message) ?? str(lastRetry.failure) ?? str(lastRetry.message)
    : undefined
  const failureCode = str(object(lastRetry?.failure).code) ?? str(object(r.failure).code)
  const options = r.options === undefined ? config?.config : r.options
  const usage = r.usage
  const tokens = r.assistantTokens ?? usage
  const timingRecord = requestResult?.type === 'assistant' ? requestResult : r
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
  const [splitShare, setSplitShare] = useState(36)
  const splitRef = useRef<HTMLDivElement>(null)

  const section = (labelKey: string, id: DetailTab, node: ReactNode) => (
    <OverviewSection key={id} label={t(labelKey)} onOpen={() => setTab(id)}>{node}</OverviewSection>
  )

  const markdownContent = (rendered: boolean, preview = false) => {
    const blocks = r.blocks ?? r.outputBlocks
    const attachments = r.attachments ?? []
    const parts = blocks?.filter(block => block.type === 'text' || ['image', 'attachment', 'file'].includes(String(block.type))) ?? []
    let attachmentIndex = 0
    return (
      <div className="space-y-2">
        {r.reasoning && rendered && (
          <ThinkingBlock text={r.reasoning} previewOnly={preview && !r.preview && !r.result} />
        )}
        {r.reasoning && !rendered && !blocks?.length && <pre className="whitespace-pre-wrap text-xs leading-5">{r.reasoning}</pre>}
        {!rendered && blocks?.length ? <SourceBlocks blocks={blocks} jump={id => jump(r.calls?.find(call => call.callId === id)?.recordId ?? id)} /> : (
          rendered && parts.length > 0 && !isAssistant ? parts.map((part, index) => {
            if (part.type === 'text') return <MarkdownText key={index} text={str(part.text ?? part.content) ?? ''} />
            const file = attachments[attachmentIndex++]
            return file ? <Attachment key={index} file={file} compactImage /> : null
          }) : r.preview || r.result ? rendered
            ? <MarkdownText text={r.preview || r.result || ''} />
            : <pre className="whitespace-pre-wrap text-xs leading-5">{r.preview || r.result}</pre>
            : null
        )}
        {rendered && (isAssistant || !parts.length) && attachments.length > 0 ? attachments.map((file, i) => <Attachment key={i} file={file} compactImage />) : null}
        {rendered && <AssistantToolCalls calls={r.calls ?? []} jump={jump} />}
        {r.tools?.length && rendered ? <Payload value={r.tools} /> : null}
      </div>
    )
  }
  const rendered = markdownContent(true)
  const renderedPreview = markdownContent(true, true)
  const raw = markdownContent(false)
  const args = <Payload value={r.args} program={isRunCode} patchable />
  const result = (preview: boolean) => (
    <>
      {r.result != null && <Payload value={r.result} patchable preview={preview} jsonLabel="outputJson" />}
      {r.attachments?.map((file, i) => <Attachment key={i} file={file} compactImage />)}
    </>
  )

  const errorText = r.failure || (request && retryFailure) ? r.failure || retryFailure : undefined
  const localizedError = failureCode === 'AUTH' ? t('authError')
    : errorText === 'trajectory.compaction-interrupted' ? t('compactionInterrupted')
      : errorText
  const requestFields = {
    status: stateLabel,
    ...(purpose === 'compaction' && { purpose: t('compactionPurpose') }),
    provider: str(config?.provider ?? r.model?.provider ?? object(config?.config).provider),
    model: str(config?.model ?? object(config?.config).model ?? object(config?.options).model) ?? r.model?.model,
    toolCalls: r.requestToolCalls ?? 0,
    subtoolCalls: r.requestSubtoolCalls || undefined,
    ...(localizedError ? { [status !== 'failed' && retries.length > 0 ? 'lastAttemptError' : 'lastError']: localizedError } : {}),
    retry: retries.length ? (maxRetries != null ? `${retries.length}/${maxRetries}` : retries.length) : undefined,
    retryDelay: retryDelayMs != null ? formatDurationMs(retryDelayMs, t) : undefined,
    result: r.requestResultId ? link(purpose === 'compaction' ? t('compacted') : isAssistant ? t('assistantMessage') : t('compacted'), () => jump(r.requestResultId!))
      : request && !r.requestOnly && requestTarget ? link(t('assistantMessage'), () => setRequest(false)) : undefined,
  }
  const recordFields = {
    ...(isAssistant && r.requestId && requestTarget && onSelectRequest
      ? { source: link(requestLabel, () => onSelectRequest(requestTarget)) }
      : source != null && { source: link(messageSourceLabel(source, t), () => setTab('source')) }),
    ...(hierarchy.length && {
      hierarchy: <span className="flex gap-3.5">{hierarchy.map((item, i) => (
        <span key={i} className="min-w-0">{link(item.label, item.go)}</span>
      ))}</span>,
    }),
    status: stateLabel,
    ...(isAssistant ? {
      usageTokens: tokens?.outputTokens == null ? '—' : num(tokens.outputTokens) + ' tok',
      usageReasoning: tokens?.reasoningTokens != null ? num(tokens.reasoningTokens) + ' tok' : undefined,
      content: tokens?.outputTokens != null && tokens.reasoningTokens != null
        ? num(tokens.outputTokens - tokens.reasoningTokens) + ' tok' : undefined,
    } : {}),
    ...((kind === 'user' || kind === 'context') && { elapsed: formatDurationMillis(r.durationMs, t) }),
  }

  const overviewSections: ReactNode[] = []
  if (request) {
    if (options !== undefined) overviewSections.push(section('options', 'options', <Payload value={options} preview jsonLabel="optionsJson" />))
    overviewSections.push(section('usage', 'usage', <UsageRows usage={usage} />))
    overviewSections.push(section('timing', 'timing', <RequestTiming r={timingRecord} />))
  } else if (!isMarkdown && kind !== 'system' && kind !== 'compacted') {
    if (program) overviewSections.push(<ProgramInput key="program-input" program={program} onOpen={() => setTab('input')} />)
    else if (r.args !== undefined) overviewSections.push(section('args', 'input', <Payload value={r.args} program={isRunCode} patchable preview jsonLabel="payloadJson" />))
    if (program) overviewSections.push(<ProgramOutput key="program-output" r={r} onOpen={() => setTab('output')} />)
    else if (r.result != null || r.attachments?.length) overviewSections.push(section('result', 'output', result(true)))
    overviewSections.push(section('schema', 'schema', <RecordSchema schema={r.schema} preview />))
    if (isTool) overviewSections.push(section('timing', 'timing', <RecordTiming r={r} preview />))
  } else if (isMarkdown) {
    overviewSections.push(section('preview', 'rendered', renderedPreview))
    if (isAssistant && r.requestId && requestTarget && onSelectRequest) {
      overviewSections.push(
        <OverviewSection key="request-timing" label={t('requestTiming')} onOpen={() => onSelectRequest(requestTarget, true)}>
          <AssistantTimingPanel r={r} />
        </OverviewSection>,
      )
    }
  }

  const panels: Record<DetailTab, ReactNode> = {
    overview: (
      <>
        {program?.description && <p className="shrink-0 text-muted-foreground">{program.description}</p>}
        <div className="min-h-0 shrink overflow-auto">
          <Fields indented={request || kind === 'compacted' ? [] : ['usageReasoning', 'content']} values={request ? requestFields : kind === 'compacted' ? {
            status: stateLabel,
            elapsed: formatDurationMillis(r.durationMs, t),
            tokens: tokens?.outputTokens == null ? '—' : num(tokens.outputTokens) + ' tok',
          } : recordFields} />
        </div>
        {kind === 'compacted' && r.preview ? <div className="min-h-0 flex-1 overflow-auto"><MarkdownText text={r.preview} /></div> : null}
        {overviewSections.length > 0 && (
          <div className="flex min-h-0 flex-1 flex-col overflow-hidden">{overviewSections}</div>
        )}
      </>
    ),
    rendered,
    raw,
    source: source != null ? <JsonTree
        data={(typeof source === 'object' && source !== null ? source : { value: source }) as object | unknown[]}
        label={t('messageSourceJson')} labels={tree.labels} stringWrapping={tree.stringWrapping}
        collapsedStringLines={12} />
      : <p className="text-muted-foreground">{t('sourceNotRecorded')}</p>,
    input: program ? <ProgramInput program={program} /> : args,
    output: isTool ? (
      <div ref={splitRef} className="flex min-w-0 flex-col gap-2 sm:flex-row"
        style={{ '--tool-share': splitShare + '%' } as React.CSSProperties}>
        <section className="min-w-0 sm:shrink-0" style={{ width: 'var(--tool-share)' } as React.CSSProperties}>
          <h3 className="font-medium">{t('rawResult')}</h3>
          <pre className="whitespace-pre-wrap break-all text-xs leading-5">{r.result}</pre>
        </section>
        <div
          role="separator"
          aria-label={t('resizeSplit')}
          aria-orientation="vertical"
          className="hidden w-1 shrink-0 cursor-col-resize touch-none hover:bg-info/30 sm:block"
          onDoubleClick={() => setSplitShare(36)}
          onPointerDown={e => e.currentTarget.setPointerCapture(e.pointerId)}
          onPointerMove={e => {
            if (!e.currentTarget.hasPointerCapture(e.pointerId)) return
            const width = splitRef.current?.getBoundingClientRect().width
            if (!width) return
            const next = splitShare + (e.movementX / width) * 100
            setSplitShare(Math.min(480 / width * 100, Math.max(180 / width * 100, Math.round(next / 2) * 2)))
          }}
        />
        <section className="min-w-0 flex-1">
          <h3 className="font-medium">{t('renderedResult')}</h3>
          {program ? <ProgramOutput r={r} /> : result(false)}
        </section>
      </div>
    ) : <Payload value={r.result} patchable jsonLabel="outputJson" />,
    schema: <RecordSchema schema={r.schema} />,
    options: <Payload value={options} jsonLabel="optionsJson" />,
    usage: <RequestUsagePanel usage={usage} cumulative={cumulativeUsage} />,
    timing: request ? <RequestTiming r={timingRecord} /> : isAssistant ? <AssistantTimingPanel r={r} /> : <RecordTiming r={r} />,
    'system-prompt': (() => {
      const prompt = r.promptDetail ? r.promptDetail.system : r.systemPromptDetail
      return prompt ? <MarkdownText text={prompt} /> : <p className="text-muted-foreground">{t('systemPromptMissing')}</p>
    })(),
    tools: <ToolCatalog tools={r.promptDetail?.tools} />,
    diff: <SystemPromptDiff prompt={r.promptDetail?.system ?? ''} previousPrompt={r.previousPromptDetail?.system ?? ''}
      tools={r.promptDetail?.tools} previousTools={r.previousPromptDetail?.tools} />,
  }
  return (
    <aside className="flex h-[48vh] min-w-0 flex-col border-t text-[13px] min-[1281px]:h-[68vh] min-[1281px]:border-l min-[1281px]:border-t-0">
      <div className="flex items-center gap-2 px-3 py-1">
        {request ? <span className="font-mono text-xs">● {requestLabel}</span> :
          <span className={cn('rounded px-1.5 text-[10px] font-semibold leading-[19px]', tint(kind))}>{t(kind === 'assistant' ? 'assistant' : kind)}</span>}
        <span className="truncate font-mono text-[11px] text-muted-foreground">
          {request ? `${purpose === 'compaction' ? t('compacted') + ' · ' : ''}${r.turn != null ? t('turn', { n: r.turn }) : t('context')}`
            : kind === 'system' ? (r.changeKind ? t(SYSTEM_CHANGE_KEY[r.changeKind]) : r.preview) : position}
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
          <TabsContent
            className={cn('px-3.5 py-3', item.id === 'overview'
              ? 'flex min-h-0 flex-1 flex-col overflow-hidden' : 'overflow-auto')}
            key={item.id} value={item.id}>
            {panels[item.id]}
          </TabsContent>
        ))}
      </Tabs>
    </aside>
  )
}

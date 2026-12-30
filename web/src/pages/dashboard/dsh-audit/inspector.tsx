import Markdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import { Attachment } from './attachments'
import { object, str, number } from './conversation-timeline'
import { useState, type ReactNode } from 'react'
import { ChevronRight, X } from 'lucide-react'
import { Button } from '@/shared/ui/button'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui/tabs'
import type { Entry } from './api'
import { CopyButton } from '@/shared/components/copy-button'
import { tint } from './timeline'
import { cn } from '@/shared/lib/utils'
import { num, Tokens, useLabels } from './common'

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

function Payload({ value, program = false, patchable = false }: { value: unknown; program?: boolean; patchable?: boolean }) {
  const t = useLabels()
  const [wrapped, setWrapped] = useState(readWrapping)
  function toggleWrapping() {
    setWrapped(!wrapped)
    try {
      localStorage.setItem(wrappingKey, String(!wrapped))
    } catch {
      // Keep the current panel usable when browser storage is blocked.
    }
  }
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
      {Object.entries(values).map(([key, value]) => (
        <div key={key} className="grid grid-cols-[94px_minmax(0,1fr)] px-3.5">
          <dt className="truncate text-muted-foreground" title={t(key)}>{t(key)}</dt>
          <dd className="truncate tabular-nums" title={typeof value === 'string' ? value : undefined}>
            {value ?? t('unrecorded')}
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

function promptDiff(before: string, after: string) {
  const prior = before.split('\n')
  const next = after.split('\n')
  const priorLines = new Set(prior)
  const nextLines = new Set(next)
  return [
    ...prior.filter(line => !nextLines.has(line)).map(line => '- ' + line),
    ...next.filter(line => !priorLines.has(line)).map(line => '+ ' + line),
  ].join('\n')
}

function millis(value?: number) {
  return value == null ? undefined : num(value) + ' ms'
}

type DetailTab = 'overview' | 'preview' | 'raw' | 'rawOutput' | 'source' | 'args' | 'result'
  | 'schema' | 'timing' | 'systemPrompt' | 'tools' | 'diff' | 'options' | 'usage'
type SectionTab = Extract<DetailTab, 'preview' | 'args' | 'result' | 'schema' | 'timing' | 'options' | 'usage'>

export function Inspector({
  record: r, close, jump, parent, request, setRequest,
}: {
  record: Entry
  close: () => void
  jump: (callId: string) => void
  parent?: () => void
  request: boolean
  setRequest: (show: boolean) => void
}) {
  const t = useLabels()
  const [unix, setUnix] = useState(false)
  const time = r.startedAt
  const kind = r.type
  const isAssistant = kind === 'assistant'
  const isTool = kind === 'tool' || kind === 'subtool'
  const isMarkdown = kind === 'user' || kind === 'context' || isAssistant
  const isRunCode = r.tool?.name === 'run_code'
  const source = r?.messageSource
  const requestLabel = r?.requestNumber != null ? t('requestNo', { n: r.requestNumber }) : t('request')
  const position = [
    r?.turn != null && t('turn', { n: r.turn }),
    !request && (isAssistant ? t('message') : r?.step != null && t('stepNo', { n: r.step })),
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
  const usage = r?.usage
  const status = r?.status
  const stateLabel = !status ? t('unrecorded') : status === 'max-tokens' ? t('tokenLimit') : status === 'interrupted' ? t('interrupted')
    : status === 'failed' ? t('failed') : status === 'completed' ? t('done') : t('waiting')

  const timing = (
    <Fields values={{
      start: time && link(unix ? String(new Date(time).getTime()) : new Date(time).toLocaleString(), () => setUnix(!unix)),
      duration: millis(r?.durationMs),
      ...(isAssistant && {
        ttft: millis(r?.ttftMs),
        decode: millis(r?.decodeMs),
        speed: r?.decodeMs && r.usage?.outputTokens != null
          ? ((1000 * r.usage.outputTokens) / r.decodeMs).toFixed(1) + ' tok/s' : undefined,
      }),
    }} />
  )

  // Tab sets mirror DSH 0.2.2-rc.5 TrajectoryTable.detailTabs / REQUEST_TABS.
  const tabs: DetailTab[] = request
    ? ['overview', ...(options !== undefined ? ['options'] as const : []), 'usage', 'timing']
    : kind === 'system'
      ? [...(r.previousPrompt != null ? ['diff'] as const : []), 'systemPrompt', 'tools']
      : kind === 'compacted'
        ? ['overview', 'rawOutput']
        : isMarkdown
          ? ['overview', 'preview', 'raw', ...(source != null ? ['source'] as const : [])]
          : ['overview', 'args', ...(r.result != null || isRunCode ? ['result'] as const : []), 'schema', 'timing']
  const [tab, setTab] = useState<DetailTab>(tabs[0] ?? 'overview')

  const preview = (
    <div className="space-y-2">
      {r.reasoning && (
        <details className="border-l-2 pl-2 text-muted-foreground">
          <summary className="cursor-pointer">{t('reasoning')}</summary>
          <Payload value={r.reasoning} />
        </details>
      )}
      {r.preview || r.result ? <MarkdownText text={r.preview || r.result || ''} /> : <Payload value={undefined} />}
      {r.attachments?.length ? <>{r.attachments.map((file, i) => <Attachment key={i} file={file} metadata />)}</> : null}
      {r.calls?.map((call) => (
        <div key={call.callId}>{call.recordId ? link(call.name || call.callId || t('tool'), () => call.recordId && jump(call.recordId)) : call.name}</div>
      ))}
      {r.tools?.length ? <Payload value={r.tools} /> : null}
    </div>
  )
  const args = <><Payload value={r.args} program={isRunCode} patchable />{r.attachments?.length ? r.attachments.map((file, i) => <Attachment key={i} file={file} metadata />) : null}</>
  const result = <><Payload value={r.result} patchable />{r.attachments?.length ? r.attachments.map((file, i) => <Attachment key={i} file={file} metadata />) : null}</>

  const sections: Partial<Record<SectionTab, ReactNode>> = request ? {
    ...(options !== undefined && { options: <Payload value={options} /> }),
    usage: <Tokens usage={usage} />,
    timing,
  } : isTool ? {
    args,
    ...((r.result != null || isRunCode) && { result }),
    schema: <Payload value={r.schema} />,
    timing,
  } : isMarkdown ? {
    preview,
    ...(isAssistant && { timing }),
  } : {}

  const fields = request ? {
    status: stateLabel,
    model: str(config?.model ?? object(config?.config).model ?? object(config?.options).model) ?? r.model?.model,
    retryCount: r.requestId ? retries.length : undefined,
    retryDelay: delays.length && delays.every(d => d != null) ? millis(delays.reduce<number>((a, b) => a + (b ?? 0), 0)) : undefined,
    assistant: !r.requestOnly ? link(t('message'), () => setRequest(false)) : undefined,
  } : kind === 'compacted' ? {
    status: stateLabel,
    duration: millis(r.durationMs),
    tokens: '—',
  } : {
    ...(source != null && { source: link(typeof source.kind === 'string' ? source.kind : t('source'), () => setTab('source')) }),
    ...(isAssistant && { source: link(requestLabel, () => setRequest(true)) }),
    ...(isTool && { hierarchy: parent && link(t(kind === 'subtool' ? 'tool' : 'assistantMessage'), parent) }),
    status: stateLabel,
    ...(isAssistant ? {
      tokens: usage?.outputTokens == null ? '—' : num(usage.outputTokens) + ' tok',
      reasoning: num(usage?.reasoningTokens),
      content: usage?.outputTokens != null && usage.reasoningTokens != null
        ? num(usage.outputTokens - usage.reasoningTokens) : undefined,
    } : { duration: millis(r?.durationMs) }),
  }

  const panels: Record<DetailTab, ReactNode> = {
    overview: (
      <>
        <Fields values={fields} />
        {(r.failure || (request && retryFailure)) && (
          <p className="whitespace-pre-wrap break-words px-3.5 text-destructive">{r.failure || retryFailure}</p>
        )}
        {kind === 'compacted' && r.preview ? <div className="px-3.5"><MarkdownText text={r.preview} /></div> : null}
        {Object.entries(sections).map(([name, node]) => (
          <section key={name}>
            <button className="flex h-6 items-center gap-1 px-3.5 font-medium text-muted-foreground hover:text-foreground" onClick={() => setTab(name as SectionTab)}>
              {t(name)}<ChevronRight size={12} />
            </button>
            <div className={cn('max-h-52 overflow-auto', name !== 'timing' && 'px-3.5')}>{node}</div>
          </section>
        ))}
      </>
    ),
    preview,
    raw: <Payload value={r.preview || r.result} />,
    rawOutput: r.preview ? <MarkdownText text={r.preview} /> : <Payload value={undefined} />,
    source: <Payload value={source} />,
    args,
    result,
    schema: <Payload value={r.schema} />,
    timing,
    systemPrompt: r.preview ? <MarkdownText text={r.preview} /> : <p className="px-3.5 text-muted-foreground">{t('systemPromptMissing')}</p>,
    tools: r.tools?.length ? <Payload value={r.tools} /> : <p className="px-3.5 text-muted-foreground">{t('toolsMissing')}</p>,
    diff: <Payload value={r.previousPrompt != null ? promptDiff(r.previousPrompt, r.preview ?? '') : undefined} />,
    options: <Payload value={options} />,
    usage: <Tokens usage={usage} />,
  }
  return (
    <aside className="flex h-[48vh] min-w-0 flex-col border-t text-[13px] min-[1281px]:h-[68vh] min-[1281px]:border-l min-[1281px]:border-t-0">
      <div className="flex items-center gap-2 px-3 py-1">
        {request ? <span className="font-mono text-xs">● {requestLabel}</span> :
          <span className={cn('rounded px-1.5 text-[10px] font-semibold leading-[19px]', tint(kind))}>{t(kind === 'unknown' ? 'unknownEvent' : kind)}</span>}
        <span className="truncate font-mono text-[11px] text-muted-foreground">{kind === 'system' ? t('system') : position}</span>
        <Button className="ml-auto" variant="ghost" size="icon" aria-label={t('close')} onClick={close}><X size={15} /></Button>
      </div>
      <Tabs className="flex min-h-0 flex-1 flex-col" value={tabs.includes(tab) ? tab : tabs[0]}
        onValueChange={value => setTab(value as DetailTab)}>
        <TabsList className="flex w-full shrink-0 gap-0 overflow-x-auto px-2 [&>button[aria-selected=true]]:border-info [&>button[aria-selected=true]]:text-info">
          {tabs.map((name) => (
            <TabsTrigger className="h-[34px] shrink-0 px-2 py-0 text-[13px] font-normal" value={name} key={name}>
              {t(name)}
            </TabsTrigger>
          ))}
        </TabsList>
        {tabs.map((name) => (
          <TabsContent className={cn('overflow-auto py-3', name !== 'timing' && name !== 'overview' && 'px-3.5')} key={name} value={name}>
            {panels[name]}
          </TabsContent>
        ))}
      </Tabs>
    </aside>
  )
}

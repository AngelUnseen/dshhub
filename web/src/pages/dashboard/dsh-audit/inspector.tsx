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

function millis(value?: number) {
  return value == null ? undefined : num(value) + ' ms'
}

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
  const [tab, setTab] = useState('overview')
  const time = r.startedAt
  const kind = r.type
  const isAssistant = kind === 'assistant'
  const isTool = kind === 'tool' || kind === 'subtool'
  const source = r?.messageSource
  const requestLabel = r?.requestNumber != null ? t('requestNo', { n: r.requestNumber }) : t('request')
  const position = [
    r?.turn != null && t('turn', { n: r.turn }),
    !request && (isAssistant ? t('message') : r?.step != null && t('stepNo', { n: r.step })),
  ].filter(Boolean).join(' · ')
  const link = (label: string, action: () => void) => (
    <button type="button" className="max-w-full truncate align-top text-info hover:underline" onClick={action}>{label}</button>
  )
  const preview = (
    <div className="space-y-2">
      {r.reasoning && (
        <details className="border-l-2 pl-2 text-muted-foreground">
          <summary className="cursor-pointer">{t('reasoning')}</summary>
          <Payload value={r.reasoning} />
        </details>
      )}
      <Payload value={r.preview || r.result} />
      {r.attachments?.length ? <>{r.attachments.map((file, i) => <Attachment key={i} file={file} metadata />)}</> : null}
      {r.calls?.map((call) => (
        <div key={call.callId}>{call.recordId ? link(call.name || call.callId || t('tool'), () => call.recordId && jump(call.recordId)) : call.name}</div>
      ))}
      {r.tools?.length ? <Payload value={r.tools} /> : null}
    </div>
  )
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
  const usage = r?.usage
  const config = r.config?.current
  const frames = r.requestFrames ?? r.frames
  const input = frames.flatMap(frame => {
    const data = object(frame.data)
    const header = object(data.header)
    const value = header.messages ?? data.messages ?? data.input ?? object(data.request).messages
    return value === undefined ? [] : [value]
  }).at(-1)
  const sources = [...new Set(Object.values(r.config?.origins ?? {}))]
  const retries = frames.filter(frame => frame.type === 'llm/retry')
  const delays = retries.map(frame => number(object(frame.data).delayMs))
  const sections: Record<string, ReactNode> = request ? {
    options: <Payload value={r.options === undefined ? config?.config : r.options} />,
    requestInput: <Payload value={input} />,
    requestConfig: <Payload value={config && Object.keys(config).length ? config : undefined} />,
    previousConfig: <Payload value={r.config?.previous} />,
    configSources: <Payload value={sources.length ? sources : undefined} />,
    ...(retries.length && { retry: <Payload value={retries} /> }),
    tokens: <Tokens usage={usage} />,
    timing,
  } : kind === 'command' ? {
    args: <Payload value={r.args} />, result: <Payload value={r.result} />, timing,
  } : isTool ? {
    args: <Payload value={r.args} program={r.tool?.name === 'run_code'} patchable />,
    result: <Payload value={r.result} patchable />,
    schema: <Payload value={r.schema} />,
    ...(r.attachments?.length && { attachments: <>{r.attachments.map((file, i) => <Attachment key={i} file={file} metadata />)}</> }),
    timing,
  } : { preview, ...((isAssistant || kind === 'compacted') && { timing }) }
  const panels: Record<string, ReactNode> = {
    ...sections,
    ...(!request && source != null && {
      source: <details open><summary className="cursor-pointer">{t('source')}</summary><Payload value={source} /></details>,
    }),
    raw: <Payload value={request ? frames : r.frames.length === 1 ? r.frames[0] : r.frames} />,
  }
  const status = r?.status
  const stateLabel = !status ? t('unrecorded') : status === 'max-tokens' ? t('tokenLimit') : status === 'interrupted' ? t('interrupted')
    : status === 'failed' ? t('failed') : status === 'completed' ? t('done') : t('waiting')
  const fields = request ? {
    status: stateLabel,
    model: str(config?.model ?? object(config?.config).model ?? object(config?.options).model) ?? r.model?.model,
    retryCount: r.requestId ? retries.length : undefined,
    retryDelay: delays.length && delays.every(d => d != null) ? millis(delays.reduce<number>((a, b) => a + (b ?? 0), 0)) : undefined,
    assistant: !r.requestOnly ? link(t('message'), () => setRequest(false)) : undefined,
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
  return (
    <aside className="flex h-[48vh] min-w-0 flex-col border-t text-[13px] min-[1281px]:h-[68vh] min-[1281px]:border-l min-[1281px]:border-t-0">
      <div className="flex items-center gap-2 px-3 py-1">
        {request ? <span className="font-mono text-xs">● {requestLabel}</span> :
          <span className={cn('rounded px-1.5 text-[10px] font-semibold leading-[19px]', tint(kind))}>{t(kind === 'unknown' ? 'unknownEvent' : kind)}</span>}
        <span className="truncate font-mono text-[11px] text-muted-foreground">{kind === 'system' ? t('system') : position}</span>
        <Button className="ml-auto" variant="ghost" size="icon" aria-label={t('close')} onClick={close}><X size={15} /></Button>
      </div>
      <Tabs className="flex min-h-0 flex-1 flex-col" value={tab} onValueChange={setTab}>
        <TabsList className="flex w-full shrink-0 gap-0 overflow-x-auto px-2 [&>button[aria-selected=true]]:border-info [&>button[aria-selected=true]]:text-info">
          {['overview', ...Object.keys(panels)].map((name) => (
            <TabsTrigger className="h-[34px] shrink-0 px-2 py-0 text-[13px] font-normal" value={name} key={name}>
              {t(name)}
            </TabsTrigger>
          ))}
        </TabsList>
        <TabsContent className="space-y-2 overflow-auto py-2" value="overview">
          <Fields values={fields} />
          {r.failure && <p className="whitespace-pre-wrap break-words px-3.5 text-destructive">{r.failure}</p>}
          {Object.entries(sections).map(([name, node]) => (
            <section key={name}>
              <button className="flex h-6 items-center gap-1 px-3.5 font-medium text-muted-foreground hover:text-foreground" onClick={() => setTab(name)}>
                {t(name)}<ChevronRight size={12} />
              </button>
              <div className={cn('max-h-52 overflow-auto', name !== 'timing' && 'px-3.5')}>{node}</div>
            </section>
          ))}
        </TabsContent>
        {Object.entries(panels).map(([name, node]) => (
          <TabsContent className={cn('overflow-auto py-3', name !== 'timing' && 'px-3.5')} key={name} value={name}>{node}</TabsContent>
        ))}
      </Tabs>
    </aside>
  )
}

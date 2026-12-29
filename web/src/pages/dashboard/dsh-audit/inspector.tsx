import { useState, type ReactNode } from 'react'
import { ChevronRight, X } from 'lucide-react'
import { Button } from '@/shared/ui/button'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui/tabs'
import type { Entry } from './api'
import { CopyButton } from '@/shared/components/copy-button'
import { tint } from './timeline'
import { cn } from '@/shared/lib/utils'
import { num, Tokens, useLabels } from './common'

function Payload({ value }: { value: unknown }) {
  const t = useLabels()
  const [wrapped, setWrapped] = useState(true)
  const text = typeof value === 'string' ? value : JSON.stringify(value, null, 2)
  return (
    <div className="group relative">
      <Button variant="ghost" size="xs" aria-pressed={wrapped} onClick={() => setWrapped(!wrapped)}>
        {t('wrapLines')}
      </Button>
      {value != null && <CopyButton className="absolute right-1 top-1 h-6 px-2 text-xs opacity-0 group-hover:opacity-100 focus-visible:opacity-100"
        text={text} />}
      <pre className={cn('max-h-72 overflow-auto text-xs leading-5', wrapped && 'whitespace-pre-wrap break-all')}>
        {text === '' || value == null ? t('unrecorded') : text}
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
      {r.attachments?.length ? <Payload value={r.attachments} /> : null}
      {r.calls?.map((call) => (
        <div key={call.callId}>{call.callId ? link(call.name || call.callId, () => call.callId && jump(call.callId)) : call.name}</div>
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
  const sections: Record<string, ReactNode> = request ? {
    options: <Payload value={r.options} />,
    tokens: <Tokens usage={usage} />,
    timing,
  } : kind === 'command' ? {
    args: <Payload value={r.args} />, result: <Payload value={r.result} />, timing,
  } : isTool ? {
    args: <Payload value={r.args ?? t('noArgs')} />,
    result: <Payload value={r.result || t('noResult')} />,
    schema: <Payload value={r.schema ?? t('noSchema')} />,
    timing,
  } : { preview, ...(isAssistant && { timing }) }
  const panels: Record<string, ReactNode> = {
    ...sections,
    ...(!request && source != null && {
      source: <details open><summary className="cursor-pointer">{t('source')}</summary><Payload value={source} /></details>,
    }),
    ...(!request && { raw: <Payload value={r.frames.length === 1 ? r.frames[0] : r.frames} /> }),
  }
  const status = r?.status
  const stateLabel = status === 'max-tokens' ? t('tokenLimit') : status === 'interrupted' ? t('interrupted')
    : status === 'failed' ? t('failed') : status === 'completed' ? t('done') : t('waiting')
  const fields = request ? {
    status: stateLabel,
    model: r?.model?.model,
    assistant: link(t('message'), () => setRequest(false)),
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
          <span className={cn('rounded px-1.5 text-[10px] font-semibold leading-[19px]', tint(kind))}>{kind && t(kind)}</span>}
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

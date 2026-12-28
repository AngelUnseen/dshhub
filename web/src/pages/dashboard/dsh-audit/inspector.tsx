import { useState, type ReactNode } from 'react'
import { X } from 'lucide-react'
import { Button } from '@/shared/ui/button'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui/tabs'
import { useAuditRead, type Schema } from './api'
import { duration, Feedback, Metrics, Tokens, useLabels } from './common'

function Payload({ value }: { value: unknown }) {
  const t = useLabels()
  return (
    <pre className="max-h-96 overflow-auto whitespace-pre-wrap break-all rounded-lg bg-muted/60 p-3 text-xs">
      {value == null || value === ''
        ? t('unrecorded')
        : typeof value === 'string'
          ? value
          : JSON.stringify(value, null, 2)}
    </pre>
  )
}

export function Inspector({
  path,
  id,
  close,
  jump,
}: {
  path: string
  id: string
  close: () => void
  jump: (callId: string) => void
}) {
  const t = useLabels()
  const [unix, setUnix] = useState(false)
  const query = useAuditRead<Schema['DshTrajectoryRecordDetailResponse']>(
    path + '/trajectory/records/' + encodeURIComponent(id),
  )
  const { record: r, assistant, toolCall, systemPrompt, raw, options } = query.data ?? {}
  const time = r?.startedAt || raw?.time
  const preview = (
    <>
      {assistant?.reasoning && (
        <details>
          <summary className="cursor-pointer">{t('reasoning')}</summary>
          <Payload value={assistant.reasoning} />
        </details>
      )}
      <Payload value={assistant?.text || systemPrompt?.text || r?.preview} />
      {assistant?.toolCalls?.map((call) => (
        <Button key={call.callId} variant="outline" onClick={() => call.callId && jump(call.callId)}>
          {call.name}
        </Button>
      ))}
      {systemPrompt?.tools?.length ? <Payload value={systemPrompt.tools} /> : null}
    </>
  )
  const timing = (
    <>
      <button className="mb-2 break-all font-mono text-xs underline" onClick={() => setUnix(!unix)}>
        {time ? (unix ? new Date(time).getTime() : new Date(time).toLocaleString()) : t('unrecorded')}
      </button>
      <Metrics
        values={{
          duration: duration(r?.durationMs),
          ttft: duration(r?.ttftMs),
          decode: duration(r?.decodeMs),
          speed:
            r?.decodeMs && r.usage?.outputTokens
              ? ((1000 * r.usage.outputTokens) / r.decodeMs).toFixed(1) + ' tok/s'
              : undefined,
        }}
      />
    </>
  )
  const panels: Record<string, ReactNode> = {
    overview: (
      <>
        <Metrics
          values={{
            kind: r?.type && t(r.type),
            status: t(r?.status === 'failed' ? 'failed' : r?.status === 'completed' ? 'done' : 'unrecorded'),
            model: r?.model?.model,
            step: r?.step,
            duration: duration(r?.durationMs),
            output: r?.usage?.outputTokens,
          }}
        />
        {toolCall ? (
          <>
            <Payload value={toolCall.arguments} />
            <Payload value={toolCall.result || toolCall.error} />
          </>
        ) : (
          preview
        )}
      </>
    ),
    ...(toolCall
      ? {
          args: <Payload value={toolCall.arguments} />,
          result: <Payload value={toolCall.result || toolCall.error} />,
          schema: <Payload value={toolCall.schemaAvailable ? t('unrecorded') : t('unavailable')} />,
        }
      : { preview }),
    ...(r?.messageSource != null ? { source: <Payload value={r.messageSource} /> } : {}),
    ...(assistant || r?.usage
      ? {
          tokens: <Tokens usage={r?.usage} />,
          options: <Payload value={options?.recorded ? options.value : null} />,
        }
      : {}),
    timing,
    raw: <Payload value={raw?.payload} />,
  }
  return (
    <aside className="min-w-0 space-y-2 overflow-auto border-t p-3 text-sm min-[1281px]:max-h-[70vh] min-[1281px]:border-l min-[1281px]:border-t-0">
      <div className="flex items-center justify-between gap-2">
        <strong className="truncate">
          {r?.tool?.name || (r?.type ? t(r.type) : t('inspector'))} · {id}
        </strong>
        <Button variant="ghost" size="icon" aria-label={t('close')} onClick={close}>
          <X size={16} />
        </Button>
      </div>
      {query.data ? (
        <Tabs defaultValue="overview">
          <TabsList className="mb-3 flex w-full flex-wrap gap-x-3 gap-y-0">
            {Object.keys(panels).map((name) => (
              <TabsTrigger value={name} key={name}>
                {t(name)}
              </TabsTrigger>
            ))}
          </TabsList>
          {Object.entries(panels).map(([name, node]) => (
            <TabsContent className="space-y-2" key={name} value={name}>
              {node}
            </TabsContent>
          ))}
        </Tabs>
      ) : (
        <Feedback parsing error={query.error} retry={() => query.refetch()} />
      )}
    </aside>
  )
}

import type { Usage } from './api'
import { list, object, type Data, type TimelineTurn } from './conversation-timeline'

const count = (n: unknown): n is number => typeof n === 'number' && Number.isSafeInteger(n) && n >= 0

function reportedUsage(data: Data) {
  const stream = list(data.stream)
  let raw = data.usage
  for (let i = stream.length - 1; raw == null && i >= 0; i--) {
    const chunk = object(stream[i])
    const value = chunk.type === 'chunk' ? object(chunk.chunk) : chunk
    if (value.type === 'usage') raw = value.usage
  }
  return raw == null ? undefined : object(raw)
}

// Timing needs only the reported output count. Aggregate totals still require a complete sample.
export function assistantTokens(data: Data) {
  const usage = reportedUsage(data)
  if (!usage) return
  const { outputTokens, reasoningTokens } = usage
  return {
    outputTokens: count(outputTokens) ? outputTokens : undefined,
    reasoningTokens: count(reasoningTokens) && count(outputTokens) && reasoningTokens <= outputTokens
      ? reasoningTokens : undefined,
  }
}

export function sampleUsage(data: Data): Usage | undefined {
  const u = reportedUsage(data)
  if (!u) return
  const input = u.uncachedInputTokens ?? u.inputTokens
  const { outputTokens, cacheReadTokens, cacheWriteTokens, reasoningTokens, totalTokens } = u
  if (!count(input) || !count(outputTokens)) return
  const read = count(cacheReadTokens) ? cacheReadTokens : undefined
  const write = count(cacheWriteTokens) ? cacheWriteTokens : undefined
  if (read !== cacheReadTokens || write !== cacheWriteTokens) return
  const minimum = input + outputTokens + (read ?? 0) + (write ?? 0)
  const complete = read != null && write != null
  const total = totalTokens === undefined && complete ? minimum : totalTokens
  if (!count(total) || total < minimum || (complete && total !== minimum)) return
  if (reasoningTokens !== undefined && (!count(reasoningTokens) || reasoningTokens > outputTokens)) return
  return { uncachedInputTokens: input, outputTokens, cacheReadTokens: read, cacheWriteTokens: write,
    reasoningTokens, totalTokens: total }
}

export function sumUsage(samples: Usage[]): Usage {
  const sum = (key: keyof Usage) => {
    let total = 0
    for (const sample of samples) {
      const n = sample[key]
      if (!count(n) || !count(total + n)) return undefined
      total += n
    }
    return total
  }
  return { uncachedInputTokens: sum('uncachedInputTokens'), outputTokens: sum('outputTokens'),
    totalTokens: sum('totalTokens'), cacheReadTokens: sum('cacheReadTokens'),
    cacheWriteTokens: sum('cacheWriteTokens'), reasoningTokens: sum('reasoningTokens') }
}

// Only publish a turn total when every attempt is accounted for. A retry
// closes the previous attempt; it must never bill its sample a second time.
export function turnUsage(turn: TimelineTurn): Usage | undefined {
  if (!turn.endReason || turn.events[0]?.raw.type !== 'turn/start') return
  let state: 'idle' | 'open' | 'attempt' | 'message' | 'retry' = 'idle'
  let activeStep: unknown
  const samples: Usage[] = []
  for (const { raw, data } of turn.events) {
    if (raw.type !== 'step/start' && state !== 'idle' && data.step != null && activeStep != null && data.step !== activeStep
      && ['assistant/message', 'assistant/attempt', 'llm/retry', 'llm/retry-started', 'step/end'].includes(raw.type ?? '')) return
    switch (raw.type) {
      case 'step/start':
        if (state !== 'idle') return
        activeStep = data.step
        state = 'open'
        break
      case 'llm/retry-started':
        if (state !== 'retry') return
        state = 'open'
        break
      case 'assistant/attempt':
      case 'assistant/message': {
        if (state !== 'open') return
        const sample = sampleUsage(data)
        if (!sample) return
        samples.push(sample)
        state = raw.type === 'assistant/message' ? 'message' : 'attempt'
        break
      }
      case 'llm/retry':
        if (state !== 'attempt') return
        state = 'retry'
        break
      case 'step/end':
        if (state === 'idle' || state === 'open') return
        state = 'idle'
    }
  }
  if (state === 'idle' && samples.length) return sumUsage(samples)
}

import type { Schema, Usage } from './api'

// OpenAPI represents Jackson JsonNode as Record<string, never>. The payload
// varies by event kind, so narrow it before inspecting individual fields.
export type Frame = Omit<Schema['DshSessionEvent'], 'data'> & { data?: unknown }
export type Data = Record<string, unknown>
export function object(value: unknown): Data {
  return typeof value === 'object' && value !== null && !Array.isArray(value) ? value as Data : {}
}
export const list = (value: unknown): unknown[] => Array.isArray(value) ? value : []
export const str = (value: unknown) => typeof value === 'string' ? value : undefined
export const number = (value: unknown) => typeof value === 'number' && Number.isFinite(value) ? value : undefined
export const display = (value: unknown) => value == null ? undefined : str(value) ?? JSON.stringify(value)
export function parseArguments(value: unknown): unknown {
  if (typeof value !== 'string') return value
  try { return JSON.parse(value) } catch { return value }
}

export function elapsed(start?: string, end?: string) {
  if (!start || !end) return undefined
  const diff = Date.parse(end) - Date.parse(start)
  return Number.isFinite(diff) ? Math.max(0, diff) : undefined
}

export function usageOf(raw: unknown): Required<Usage> {
  const u = object(raw)
  const count = (v: unknown) => Math.max(0, number(v) ?? 0)
  const uncachedInputTokens = count(u.uncachedInputTokens ?? u.inputTokens)
  const outputTokens = count(u.outputTokens)
  const cacheReadTokens = count(u.cacheReadTokens)
  const cacheWriteTokens = count(u.cacheWriteTokens)
  return { uncachedInputTokens, outputTokens, cacheReadTokens, cacheWriteTokens,
    reasoningTokens: count(u.reasoningTokens),
    totalTokens: uncachedInputTokens + outputTokens + cacheReadTokens + cacheWriteTokens }
}

export function addUsage(total: Required<Usage>, delta: Required<Usage>) {
  for (const key of Object.keys(total) as (keyof Usage)[]) total[key] += delta[key]
}

export function firstToken(data: Data, time?: string) {
  if (!Array.isArray(data.stream)) {
    const stream = object(data.stream)
    const delta = list(stream.dt).find(v => (number(v) ?? 0) > 0)
    const start = number(stream.time0) ?? Date.parse(time ?? '')
    return Number.isFinite(start) && typeof delta === 'number' ? start + delta : undefined
  }
  for (const raw of data.stream) {
    const chunk = object(raw)
    let at = number(chunk.time0)
    if (at == null) continue
    const dt = list(chunk.dt)
    for (const [i, text] of list(chunk.texts ?? chunk.args).entries()) {
      if (i) at += number(dt[i - 1]) ?? 0
      if (str(text)) return at
    }
  }
}

export function contentOf(data: Data) {
  const message = object(data.message)
  const content = message.content ?? data.content
  const blocks = list(content).map(object)
  const joined = (kind: string) => blocks.filter(p => (p.type ?? p.kind) === kind).map(p => str(p.text)).join('')
  const attachments = blocks.filter(p => ['image', 'attachment'].includes(String(p.type ?? p.kind)))
    .map(p => object(p.attachment ?? p)).map(a => ({
      name: str(a.name), mediaType: str(a.mediaType), sizeBytes: number(a.bytes ?? a.sizeBytes),
    }))
  return {
    text: joined('text') || str(content) || str(data.text) || str(message.text) || '',
    reasoning: joined('reasoning'), attachments,
    calls: blocks.filter(p => (p.type ?? p.kind) === 'tool-call'),
    source: object(data.source ?? message.source),
  }
}

export interface LocatedEvent {
  raw: Frame
  data: Data
  step?: number
  id: string
}
export interface TimelineTurn {
  turn: number
  events: LocatedEvent[]
  startedAt?: string
  endedAt?: string
  endReason?: string
}

// Events without a turn (notably slash commands) retain their position
// between turns. Explicit turn numbers outside a live turn remain intact.
export function buildTimeline(events: Frame[]) {
  const turns: TimelineTurn[] = []
  let active: TimelineTurn | undefined
  let step: number | undefined
  let standalone = -1
  let explicit = false
  const usedIds = new Set<string>()
  for (const [index, raw] of events.entries()) {
    const data = object(raw.data)
    const n = number(data.turn)
    if (raw.type === 'turn/start' || !active || (!explicit && n != null && active.turn !== n)) {
      explicit = raw.type === 'turn/start'
      active = { turn: n ?? (raw.type === 'turn/start' ? turns.length + 1 : standalone--), events: [], startedAt: raw.time }
      turns.push(active)
      step = undefined
    }
    if (raw.type === 'step/start') step = number(data.step)
    const base = 'e-' + (raw.seq ?? index)
    const id = usedIds.has(base) ? base + '-' + index : base
    usedIds.add(id)
    active.events.push({ raw, data, id, step: step ?? number(data.step) })
    active.endedAt = raw.time ?? active.endedAt
    if (raw.type === 'step/end') step = undefined
    if (raw.type === 'turn/end') {
      active.endReason = str(object(data.reason).kind ?? data.reason) ?? 'completed'
      active = undefined
      step = undefined
    }
  }
  return turns
}

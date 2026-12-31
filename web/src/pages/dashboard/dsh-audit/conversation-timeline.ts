import type { Schema } from './api'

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

export function firstToken(data: Data, time?: string) {
  if (!Array.isArray(data.stream)) {
    const stream = object(data.stream)
    const delta = list(stream.dt).find(v => (number(v) ?? 0) > 0)
    const start = number(stream.time0) ?? Date.parse(time ?? '')
    return Number.isFinite(start) && typeof delta === 'number' ? start + delta : undefined
  }
  for (const raw of data.stream) {
    const chunk = object(raw)
    const delta = object(chunk.chunk)
    if (chunk.type === 'chunk' && ['text-delta', 'reasoning-delta', 'tool-call-delta'].includes(String(delta.type))
      && (delta.text || delta.delta || delta.args) && number(chunk.time) != null) return number(chunk.time)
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
  const blocks = (Array.isArray(content) ? content : [content ?? data.text ?? message.text])
    .filter(value => value != null).map((value): Data => typeof value === 'string'
      ? { type: 'text', text: value } : { ...object(value), type: object(value).type ?? object(value).kind ?? 'unknown' })
  // Some events store files alongside the message instead of interleaving them with text.
  if (!blocks.some(block => ['image', 'attachment', 'file'].includes(String(block.type)))) {
    for (const attachment of list(message.attachments ?? data.attachments)) {
      blocks.push({ type: 'attachment', attachment })
    }
  }
  const joined = (kind: string) => blocks.filter(p => (p.type ?? p.kind) === kind).map(p => str(p.text)).join('')
  const attachments = blocks.filter(p => ['image', 'attachment', 'file'].includes(String(p.type ?? p.kind)))
    .map(p => {
      const a = object(p.attachment ?? p.file ?? p)
      const entryPath = [a.entryPath, a.path, a.relativePath, a.url, object(a.source).path, p.entryPath, p.path, p.attachment, p.file]
        .find((value): value is string => typeof value === 'string' && /^(media|files)\//.test(value))
      return {
        entryPath, attachmentId: str(a.attachmentId ?? p.attachmentId),
        name: str(a.name ?? a.fileName), mediaType: str(a.mediaType ?? a.mimeType),
        sizeBytes: number(a.bytes ?? a.sizeBytes),
      }
    })
  return {
    blocks, text: joined('text') || str(content) || str(data.text) || str(message.text) || '',
    reasoning: joined('reasoning'), attachments,
    calls: blocks.filter(p => (p.type ?? p.kind) === 'tool-call'),
    source: object(data.source ?? message.source),
  }
}

export interface LocatedEvent {
  steering?: boolean
  late?: boolean
  waking?: boolean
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

interface InboxItem {
  id: string
  kind?: string
}

interface InboxState {
  pending: InboxItem[]
  claimed: Set<string>
  claimSeq: number
  firstClaimedHuman?: string
}

function emptyInbox(): InboxState {
  return { pending: [], claimed: new Set(), claimSeq: -1 }
}

function applyInboxSplice(state: InboxState, data: Data, seq: number) {
  const inserted = list(data.inserted).map((item): InboxItem => {
    const record = object(item)
    return { id: str(record.id) ?? '', kind: str(object(record.source).kind) }
  })
  const start = number(data.start) ?? 0
  const removedCount = number(data.removedCount) ?? 0
  if (removedCount > 0 && data.outcome !== 'canceled') {
    const removed = state.pending.splice(start, removedCount, ...inserted)
    state.claimed = new Set(removed.map(item => item.id))
    state.claimSeq = seq
    state.firstClaimedHuman = removed.find(item => item.kind === 'user')?.id
    return
  }
  state.pending.splice(start, removedCount, ...inserted)
  for (const item of inserted) state.claimed.delete(item.id)
}

// Events without a turn (notably slash commands) retain their position
// between turns. Explicit turn numbers outside a live turn remain intact.
export function buildTimeline(events: Frame[]) {
  const turns: TimelineTurn[] = []
  let active: TimelineTurn | undefined
  let step: number | undefined
  let standalone = -1
  let nextTurn = 1
  let turnStartSeq: number | undefined
  const known = new Map<number, TimelineTurn>()
  const inbox = { 'next-step': emptyInbox(), 'next-turn': emptyInbox() }
  const usedIds = new Set<string>()
  for (const [index, raw] of events.entries()) {
    const data = object(raw.data)
    const n = number(data.turn)
    const seq = number(raw.seq) ?? index
    if (raw.type === 'agent/inbox/spliced') {
      const target = str(data.target)
      if (target === 'next-step' || target === 'next-turn') applyInboxSplice(inbox[target], data, seq)
    }
    const messageSource = object(data.source ?? object(data.message).source)
    const messageId = str(data.id) ?? str(object(data.message).id) ?? ''
    const messageKind = str(messageSource.kind)
    // DSH classifies steering only for human messages (source.kind === 'user');
    // messages without a recorded kind are injected context.
    const steering = raw.type === 'user/message' && messageKind === 'user'
      && inbox['next-step'].claimed.has(messageId)
    const existing = n == null ? undefined : known.get(n)
    const late = !!existing && existing !== active
    if (!late && (raw.type === 'turn/start' || !active || (n != null && active.turn !== n))) {
      const turn = n ?? (raw.type === 'turn/start' ? nextTurn : standalone--)
      nextTurn = Math.max(nextTurn, turn + 1)
      active = { turn, events: [], startedAt: raw.time }
      if (turn >= 0) known.set(turn, active)
      turns.push(active)
      step = undefined
      turnStartSeq = raw.type === 'turn/start' ? seq : undefined
    }
    const target = late ? existing : active
    if (!target) continue
    let waking = false
    if (raw.type === 'user/message' && messageKind && messageKind !== 'user') {
      const nextStep = inbox['next-step']
      const idleSteer = !late && step === 1 && turnStartSeq !== undefined
        && nextStep.claimSeq > turnStartSeq && inbox['next-turn'].claimSeq < turnStartSeq
        && nextStep.firstClaimedHuman === undefined && nextStep.claimed.has(messageId)
      waking = inbox['next-turn'].claimed.has(messageId) || idleSteer
    }
    if (!late && raw.type === 'step/start') step = number(data.step)
    const base = 'e-' + (raw.seq ?? index)
    const id = usedIds.has(base) ? base + '-' + index : base
    usedIds.add(id)
    target.events.push({ raw, data, id, steering, late, waking, step: number(data.step) ?? (late ? undefined : step) })
    if (late || !active) continue
    active.endedAt = raw.time ?? active.endedAt
    if (raw.type === 'step/end') step = undefined
    if (raw.type === 'turn/end') {
      active.endReason = str(object(data.reason).kind ?? data.reason) ?? 'completed'
      active = undefined
      step = undefined
      turnStartSeq = undefined
    }
  }
  return turns
}

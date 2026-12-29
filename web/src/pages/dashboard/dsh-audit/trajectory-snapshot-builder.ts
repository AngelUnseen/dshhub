import type { Schema, Usage } from './api'
import {
  buildTimeline, contentOf, display, elapsed, firstToken, object, parseArguments,
  str, type Data, type Frame, type TimelineTurn,
} from './conversation-timeline'

import { sampleUsage, sumUsage, turnUsage } from './turn-usage'

function failure(value: unknown) {
  const error = object(value)
  const code = str(error.code) ?? (typeof error.code === 'number' ? String(error.code) : undefined)
  return [code, str(error.message) ?? str(value)].filter(Boolean).join(' · ') || display(value)
}

type Kind = 'user' | 'context' | 'system' | 'assistant' | 'tool' | 'subtool' | 'compacted' | 'command' | 'retry'
export interface Entry extends Omit<Schema['Record'], 'messageSource'> {
  id: string
  type: Kind
  frames: Frame[]
  failure?: string
  requestOnly?: boolean
  messageSource?: Data
  parentId?: string
  reasoning?: string
  attachments?: Schema['DshConversationAttachment'][]
  options?: unknown
  tools?: Data[]
  calls?: { callId?: string; name?: string }[]
  args?: unknown
  result?: string
  schema?: unknown
  compactedBy?: string
  summary?: string
}
export interface Turn {
  turn: number
  records: Entry[]
  startedAt?: string
  endedAt?: string
  endReason?: string
  failure?: string
  durationMs?: number
  usage?: Usage
  routes: Schema['Route'][]
  cacheHitPercent?: number
}

interface SessionIndex {
  requests: number
  tools: Data[]
  commands: Map<string, Entry>
  compact: Map<string, Entry>
  sources: Map<string, string>
}

function projectTurn(frame: TimelineTurn, counter: SessionIndex) {
  const records: Entry[] = []
  const calls = new Map<string, Entry>()
  const children = new Map<string, Entry>()
  const pending = new Set<Entry>()
  let request: Entry | undefined
  let lastAssistant: Entry | undefined
  let turnFailure: string | undefined
  function closeStep(end: Frame) {
    if (request) {
      request.durationMs = elapsed(request.startedAt, end.time)
      request.frames.push(end)
      request.status = frame.endReason === 'interrupted' || frame.endReason === 'aborted' ? 'interrupted' : 'failed'
      request.failure = failure(object(end.data).error)
      records.push(request)
      lastAssistant = request
      request = undefined
    }
    for (const row of pending) {
      row.status = 'interrupted'
      row.durationMs = elapsed(row.startedAt, end.time)
      row.frames.push(end)
    }
    pending.clear()
  }
  const owners = new Map<string, Entry>()
  const { commands, compact, sources } = counter
  const steps = new Map<number, { start?: string; first?: number; options?: unknown }>()
  const usage = turnUsage(frame)
  const routes = new Map<string, Schema['Route']>()
  let system: Entry | undefined
  let tools: Data[] = counter.tools
  let previous: Entry | undefined
  const declared = new Set(frame.events.filter(e => e.raw.type === 'tool/call').map(e => str(e.data.callId)))
  const declarations = new Map<string, Data>()
  for (const { raw, data, step, id } of frame.events) {
    const { type, time } = raw
    const message = object(data.message)
    const key = step ?? -1
    const timing = steps.get(key) ?? {}
    steps.set(key, timing)
    const append = (kind: Kind, fields: Partial<Entry> = {}) => {
      const entry: Entry = { id, type: kind, turn: frame.turn, step, startedAt: time,
        status: 'completed', frames: [raw], ...fields }
      records.push(entry)
      return entry
    }
    const root = str(data.rootCallId ?? data.parentCallId)
    const childKey = (child: string) => JSON.stringify([root, child])
    const tool = (block: Data, callId: string, nested = false, rowId = id) => {
      const parent = str(block.parentCallId) ?? ''
      const owner = nested ? (parent === root ? calls.get(parent) : children.get(childKey(parent))) : owners.get(callId) ??
        (previous?.step === step ? previous : undefined)
      const name = str(block.name) ?? owner?.calls?.find(call => call.callId === callId)?.name
      const args = block.arguments ?? declarations.get(callId)?.arguments
      const row = append(nested ? 'subtool' : 'tool', {
        id: rowId, parentId: owner?.id, tool: { callId, name }, status: 'pending',
        args: parseArguments(args), argumentsPreview: display(args)?.slice(0, 512),
        schema: tools.find(t => t.name === name || object(t.function).name === name),
      })
      if (nested) children.set(childKey(callId), row)
      else calls.set(callId, row)
      pending.add(row)
      return row
    }
    switch (type) {
      case 'step/start':
        request = { id, type: 'assistant', step, turn: frame.turn, requestNumber: ++counter.requests,
          requestOnly: true, startedAt: time, status: 'pending', frames: [raw] }
        steps.set(key, { start: time })
        previous = undefined
        break
      case 'step/end':
        closeStep(raw)
        break
      case 'turn/end': {
        closeStep(raw)
        const reason = object(data.reason)
        turnFailure = failure(reason.error ?? data.error ?? (frame.endReason === 'error' && reason.message ? reason : undefined)) ?? lastAssistant?.failure
        if (lastAssistant && ['error', 'interrupted', 'max-tokens'].includes(frame.endReason ?? '')) {
          lastAssistant.status = frame.endReason === 'error' ? 'failed' : frame.endReason
          lastAssistant.failure = turnFailure ?? lastAssistant.failure
          if (!lastAssistant.frames.includes(raw)) lastAssistant.frames.push(raw)
        }
        break
      }
      case 'session/end-seed':
        for (const row of compact.values()) {
          if (row.status !== 'pending') continue
          row.status = 'interrupted'
          row.durationMs = elapsed(row.startedAt, time)
          row.frames.push(raw)
        }
        break
      case 'system/message':
        system = append('system', { preview: contentOf(data).text })
        break
      case 'request/header': {
        const header = object(data.header ?? data)
        timing.options = header.options
        if (request) {
          request.options = header.options
          request.frames.push(raw)
        }
        if (Array.isArray(header.tools)) {
          tools = header.tools.map(object)
          counter.tools = tools
        }
        if (!system && header.systemPrompt) system = append('system', { preview: display(header.systemPrompt) })
        if (system) {
          system.tools = tools
          if (system.id !== id) system.frames.push(raw)
          system = undefined
        }
        break
      }
      case 'user/message':
      case 'developer/message': {
        const { text, source, attachments } = contentOf(data)
        const human = type === 'user/message' && (!source.kind || source.kind === 'user')
        const compactId = str(source.compactionId)
        const sourceCommand = str(source.sourceCommandId)
        if (compactId && sourceCommand) sources.set(compactId, sourceCommand)
        if (compactId && compact.has(compactId)) {
          compact.get(compactId)?.frames.push(raw)
          break
        }
        append(human ? 'user' : 'context', {
          preview: text, messageSource: source, attachments, label: str(source.label ?? source.kind),
        })
        break
      }
      case 'assistant/attempt':
        timing.first ??= firstToken(data, time)
        request?.frames.push(raw)
        break
      case 'assistant/message': {
        const body = contentOf(data)
        const model = { provider: str(body.source.provider), model: str(body.source.model) }
        if (model.provider || model.model) routes.set(JSON.stringify(model), model)
        const first = timing.first ?? firstToken(data, time)
        const start = timing.start
        const delta = sampleUsage(data)
        previous = append('assistant', {
          requestNumber: request?.requestNumber ?? ++counter.requests, preview: body.text, reasoning: body.reasoning,
          attachments: body.attachments, options: data.options ?? timing.options, model,
          startedAt: start ?? time, durationMs: elapsed(start, time), usage: delta,
          ttftMs: first != null && start ? Math.max(0, first - Date.parse(start)) : undefined,
          decodeMs: first != null && time ? Math.max(0, Date.parse(time) - first) : undefined,
          status: data.interrupted ? 'interrupted' : 'completed',
          calls: body.calls.map(c => ({ callId: str(c.id ?? c.callId), name: str(c.name) })),
        })
        request = undefined
        lastAssistant = previous
        for (const [i, block] of body.calls.entries()) {
          const callId = str(block.id ?? block.callId) ?? id + '-' + i
          owners.set(callId, previous)
          declarations.set(callId, block)
          if (!declared.has(callId)) tool(block, callId, false, id + '-call-' + i)
        }
        break
      }
      case 'tool/call':
      case 'tool/ptc-dispatch-start':
        tool(data, str(data.subCallId ?? data.callId) ?? id, type !== 'tool/call')
        break
      case 'tool/result':
      case 'tool/ptc-dispatch': {
        const callId = str(data.subCallId ?? object(message.source).callId ?? message.toolCallId ?? data.callId ?? data.toolCallId) ?? id
        const nested = type === 'tool/ptc-dispatch'
        const row = (nested ? children.get(childKey(callId)) : calls.get(callId)) ?? tool(data, callId, nested)
        pending.delete(row)
        row.failure = failure(data.error ?? message.error)
        if (row.id !== id) {
          row.frames.push(raw)
          row.durationMs = elapsed(row.startedAt, time)
        }
        row.result = contentOf(data).text || display(data.result ?? data.output ?? data.error ?? message.content ?? data.content)
        row.resultPreview = row.result?.slice(0, 512)
        row.status = message.isError || data.isError || object(data.result).isError || data.error || data.status === 'failed' ? 'failed' : 'completed'
        break
      }
      case 'command/run':
      case 'command/done': {
        const commandId = str(data.commandId) ?? id
        const row = commands.get(commandId) ?? append('command', {
          label: '/' + (str(data.name) ?? commandId).replace(/^\//, ''), args: data.args, preview: display(data.args), status: 'pending',
        })
        commands.set(commandId, row)
        if (type === 'command/done') {
          if (row.id !== id) row.frames.push(raw)
          row.status = data.kind === 'error' ? 'failed' : 'completed'
          row.durationMs = elapsed(row.startedAt, time)
          row.result = str(data.text)
        }
        break
      }
      case 'compaction/start':
      case 'compaction/summary':
      case 'compaction/end': {
        const compactId = str(data.compactionId ?? data.id) ?? 'turn:' + frame.turn
        const sourceCommand = str(data.sourceCommandId)
        if (sourceCommand) sources.set(compactId, sourceCommand)
        const row = compact.get(compactId) ?? append('compacted', { status: 'pending' })
        compact.set(compactId, row)
        if (row.id !== id) row.frames.push(raw)
        if (data.summary != null) row.preview = display(data.summary)
        if (type === 'compaction/end') {
          row.status = data.error ? 'failed' : 'completed'
          row.failure = failure(data.error)
          row.durationMs = elapsed(row.startedAt, time)
        }
        break
      }
      case 'llm/retry':
        append('retry', { preview: display(data.error ?? data.reason ?? data) })
        break
    }
  }
  if (request) records.push(request)
  const input = (usage?.totalTokens ?? 0) - (usage?.outputTokens ?? 0)
  const turn: Turn = {
    turn: frame.turn, startedAt: frame.startedAt, endedAt: frame.endedAt, endReason: frame.endReason, records,
    durationMs: elapsed(frame.startedAt, frame.endedAt), usage, failure: turnFailure,
    routes: [...routes.values()], cacheHitPercent: input && usage?.cacheReadTokens != null ? Math.round(1000 * usage.cacheReadTokens / input) / 10 : undefined,
  }
  return turn
}

export function buildSnapshot(events: Frame[]) {
  const timeline = buildTimeline(events)
  const counter: SessionIndex = { requests: 0, tools: [], commands: new Map(), compact: new Map(), sources: new Map() }
  const turns = timeline.map(turn => projectTurn(turn, counter)).filter(t => t.turn >= 0 || t.records.length)
  // Manual /compact is one chat card but keeps both records in trajectory.
  for (const [compactId, commandId] of counter.sources) {
    const command = counter.commands.get(commandId)
    const summary = counter.compact.get(compactId)
    if (command && summary) {
      command.summary = summary.preview
      summary.compactedBy = command.id
    }
  }
  const answered = new Set(turns.filter(t => t.turn >= 0 && t.records.some(row => row.type === 'assistant' && !row.requestOnly)).map(t => t.turn))
  const stats = { turns: answered.size, steps: 0, llmMs: 0, toolMs: 0,
    ttftMs: 0, ttftSteps: 0, decodeMs: 0, decodeTokens: 0 }
  const billed = turns.filter(turn => turn.usage || turn.records.some(row => row.type === 'assistant' || row.type === 'retry'))
  const usage = sumUsage(billed.map(turn => turn.usage ?? {}))
  for (const turn of turns) {
    for (const row of turn.records) {
      if (row.type === 'tool') stats.toolMs += row.durationMs ?? 0
      if (row.type !== 'assistant' || row.requestOnly) continue
      stats.steps++
      stats.llmMs += row.durationMs ?? 0
      if (row.ttftMs != null) {
        stats.ttftSteps++
        stats.ttftMs += row.ttftMs
      }
      if (row.decodeMs && row.usage?.outputTokens) {
        stats.decodeMs += row.decodeMs
        stats.decodeTokens += row.usage.outputTokens
      }
    }
  }
  return { turns, stats, usage }
}
export type SessionSnapshot = ReturnType<typeof buildSnapshot>

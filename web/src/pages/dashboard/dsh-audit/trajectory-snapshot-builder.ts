import { requestHistory, type RequestState } from './request-history'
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

// DSH Chat 只为唤醒轮次的通知来源显示 source.kind 标题；runtime-context、
// skill-catalog、time-context 等属于普通 Context 行，标题用通用「上下文」。
// 原始 kind 仍保留在 messageSource，供检查器查看与轨迹检索。
const NOTIFICATION_KINDS = new Set([
  'schedule', 'tool-jobs', 'cordis-host-runner', 'job', 'plugin',
  'goal', 'agent', 'team', 'subagent', 'subagent-settled',
  'webhook', 'github',
])

type Kind = 'user' | 'context' | 'system' | 'assistant' | 'tool' | 'subtool' | 'compacted' | 'command' | 'retry' | 'unknown'
export interface Entry extends Omit<Schema['Record'], 'messageSource'> {
  id: string
  type: Kind
  frames: Frame[]
  failure?: string
  requestOnly?: boolean
  config?: RequestState
  requestId?: string
  requestFrames?: Frame[]
  blocks?: Data[]
  steering?: boolean
  late?: boolean
  messageSource?: Data
  parentId?: string
  reasoning?: string
  attachments?: (Schema['DshConversationAttachment'] & { entryPath?: string; attachmentId?: string })[]
  options?: unknown
  tools?: Data[]
  calls?: { recordId?: string; callId?: string; name?: string }[]
  args?: unknown
  result?: string
  schema?: unknown
  compactedBy?: string
  summary?: string
  /** Chat-only process rows (slash commands, model retries) not shown by DSH Trajectory. */
  chatOnly?: boolean
  /** Previous system prompt / tool catalog for the trajectory system-prompt diff tab. */
  previousPrompt?: string
  previousTools?: Data[]
  /** Request inspector associations computed after the whole snapshot is projected. */
  requestResultId?: string
  requestToolCalls?: number
  requestSubtoolCalls?: number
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
  history: Map<Frame, RequestState>
  requests: number
  tools: Data[]
  commands: Map<string, Entry>
  compact: Map<string, Entry>
  sources: Map<string, string>
}

type Append = (kind: Kind, fields?: Partial<Entry>) => Entry

function projectCommand(index: SessionIndex, raw: Frame, data: Data, id: string, turn: number, append: Append) {
  const { commands, compact, sources } = index
  const { type, time } = raw
  switch (type) {
    case 'command/run':
    case 'command/done': {
      const commandId = str(data.commandId) ?? id
      const row = commands.get(commandId) ?? append('command', {
        label: '/' + (str(data.name) ?? commandId).replace(/^\//, ''), args: data.args, preview: display(data.args), status: 'pending',
        chatOnly: true,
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
      const compactId = str(data.compactionId ?? data.id) ?? 'turn:' + turn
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
  }
}

type Timing = { start?: string; first?: number; options?: unknown }

function assistantFields(raw: Frame, timing: Timing, request: Entry | undefined, requestNumber: number,
  config?: RequestState): Partial<Entry> {
  const data = object(raw.data)
  const time = raw.time
  const body = contentOf(data)
  const model = { provider: str(body.source.provider), model: str(body.source.model) }
  const first = timing.first ?? firstToken(data, time)
  const start = timing.start
  const delta = sampleUsage(data)
  return {
    config, blocks: body.blocks, requestId: request?.id, requestFrames: request?.frames,
    requestNumber, preview: body.text, reasoning: body.reasoning,
    attachments: body.attachments, options: data.options ?? config?.current.options ?? timing.options, model,
    startedAt: start ?? time, durationMs: elapsed(start, time), usage: delta,
    ttftMs: first != null && start ? Math.max(0, first - Date.parse(start)) : undefined,
    decodeMs: first != null && time ? Math.max(0, Date.parse(time) - first) : undefined,
    status: data.interrupted ? 'interrupted' : 'completed',
    calls: body.calls.map(c => ({ callId: str(c.id ?? c.callId), name: str(c.name) })),
  }
}

function toolResult(data: Data): Partial<Entry> {
  const message = object(data.message)
  const output = data.result ?? data.output
  const body = contentOf({
    ...data, attachments: data.attachments ?? object(output).attachments,
    content: data.content ?? object(output).content ?? (Array.isArray(output) ? output : undefined),
  })
  const result = body.text || display(data.result ?? data.output ?? data.error ?? message.content ?? data.content)
  const failed = message.isError || data.isError || object(data.result).isError || data.error || message.error || data.status === 'failed'
  return {
    result, resultPreview: result?.slice(0, 512), attachments: body.attachments,
    failure: failure(data.error ?? message.error), status: failed ? 'failed' : 'completed',
  }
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
      request.failure = failure(object(end.data).error ?? object(end.data).failure) ?? request.failure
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
  const { compact, sources } = counter
  const steps = new Map<number, Timing>()
  const usage = turnUsage(frame)
  const routes = new Map<string, Schema['Route']>()
  let system: Entry | undefined
  let tools: Data[] = counter.tools
  let previous: Entry | undefined
  const declared = new Set(frame.events.filter(e => e.raw.type === 'tool/call').map(e => str(e.data.callId)))
  const declarations = new Map<string, Data>()
  for (const { raw, data, step, id, steering, late } of frame.events) {
    const { type, time } = raw
    const message = object(data.message)
    const key = step ?? -1
    const timing = steps.get(key) ?? {}
    steps.set(key, timing)
    const append = (kind: Kind, fields: Partial<Entry> = {}) => {
      const entry: Entry = { id, steering, late, type: kind, turn: frame.turn, step, startedAt: time,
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
      const declaration = nested ? undefined : owner?.calls?.find(call => call.callId === callId)
      if (declaration) declaration.recordId = row.id
      if (nested) children.set(childKey(callId), row)
      else calls.set(callId, row)
      pending.add(row)
      return row
    }
    switch (type) {
      case 'step/start':
        if (request || pending.size) closeStep(raw)
        request = { id, requestId: id, type: 'assistant', step, turn: frame.turn, requestNumber: ++counter.requests,
          config: counter.history.get(raw), requestOnly: true, startedAt: time, status: 'pending', frames: [raw] }
        steps.set(key, { start: time })
        previous = undefined
        break
      case 'step/end':
        if (!request && lastAssistant?.requestFrames) lastAssistant.requestFrames.push(raw)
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
          request.config = counter.history.get(raw)
          request.options = request.config?.current.options ?? header.options ?? timing.options
          request.frames.push(raw)
        }
        if (Object.hasOwn(header, 'tools')) {
          tools = Array.isArray(header.tools) ? header.tools.map(object) : []
          counter.tools = tools
        }
        if (!system && header.systemPrompt) system = append('system', { preview: display(header.systemPrompt) })
        if (system) {
          system.tools = tools
          const previous = counter.history.get(raw)?.previous
          if (typeof previous?.systemPrompt === 'string') system.previousPrompt = previous.systemPrompt
          if (Array.isArray(previous?.tools)) system.previousTools = previous.tools.map(object)
          if (system.id !== id) system.frames.push(raw)
          system = undefined
        }
        break
      }
      case 'user/message':
      case 'developer/message': {
        const { text, source, attachments, blocks } = contentOf(data)
        const human = type === 'user/message' && (!source.kind || source.kind === 'user')
        const compactId = str(source.compactionId)
        const sourceCommand = str(source.sourceCommandId)
        if (compactId && sourceCommand) sources.set(compactId, sourceCommand)
        if (compactId) {
          const transaction = compact.get(compactId)
          if (transaction) transaction.frames.push(raw)
          else compact.set(compactId, append('compacted', { preview: text, status: undefined }))
          break
        }
        const kind = str(source.kind)
        append(human ? 'user' : 'context', {
          blocks, preview: text, messageSource: source, attachments,
          label: kind && NOTIFICATION_KINDS.has(kind) ? str(source.label ?? source.kind) : undefined,
        })
        break
      }
      case 'llm/retry-started':
        request?.frames.push(raw)
        break
      case 'assistant/chunk':
      case 'assistant/attempt':
        timing.first ??= firstToken(data, time)
        request?.frames.push(raw)
        break
      case 'assistant/message': {
        const fields = assistantFields(raw, timing, request, request?.requestNumber ?? ++counter.requests, counter.history.get(raw))
        previous = append('assistant', fields)
        const model = previous.model
        if (model && (model.provider || model.model)) routes.set(JSON.stringify(model), model)
        request = undefined
        lastAssistant = previous
        for (const [i, block] of contentOf(data).calls.entries()) {
          const callId = str(block.id ?? block.callId) ?? id + '-' + i
          const call = previous.calls?.[i]
          if (call) call.callId = callId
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
        if (row.id !== id) {
          row.frames.push(raw)
          row.durationMs = elapsed(row.startedAt, time)
        }
        Object.assign(row, toolResult(data))
        break
      }
      case 'command/run':
      case 'command/done':
      case 'compaction/start':
      case 'compaction/summary':
      case 'compaction/end':
        projectCommand(counter, raw, data, id, frame.turn, append)
        break
      case 'turn/start':
      case 'agent/inbox/spliced':
        break
      case 'llm/retry':
        if (request) {
          request.frames.push(raw)
          request.failure = failure(data.failure ?? data.error ?? data.reason)
        }
        append('retry', { preview: failure(data.failure ?? data.error ?? data.reason ?? data), chatOnly: true })
        break
      default:
        // DSH Trajectory only registers node definitions for the cases above.
        // Other session events (job/*, approval/*, session/title, request/context, ...)
        // exist in the archive but produce no trajectory row.
        break
    }
  }
  if (request) records.push(request)
  return finishTurn(frame, records, usage, [...routes.values()], turnFailure)
}

function finishTurn(frame: TimelineTurn, records: Entry[], usage: Usage | undefined, routes: Turn['routes'], turnFailure?: string) {
  const input = (usage?.totalTokens ?? 0) - (usage?.outputTokens ?? 0)
  const turn: Turn = {
    turn: frame.turn, startedAt: frame.startedAt, endedAt: frame.endedAt, endReason: frame.endReason, records,
    durationMs: elapsed(frame.startedAt, frame.endedAt), usage, failure: turnFailure,
    routes, cacheHitPercent: input && usage?.cacheReadTokens != null ? Math.round(1000 * usage.cacheReadTokens / input) / 10 : undefined,
  }
  return turn
}

export function buildSnapshot(events: Frame[]) {
  const timeline = buildTimeline(events)
  const counter: SessionIndex = { history: requestHistory(events), requests: 0, tools: [], commands: new Map(), compact: new Map(), sources: new Map() }
  const turns = timeline.map(turn => projectTurn(turn, counter)).filter(t => t.turn >= 0 || t.records.length)
  // Associate each step/start request row with its result and tool rows in the same step,
  // matching DSH TrajectoryView's per-request grouped records for the request inspector.
  const byStep = new Map<string, Entry[]>()
  for (const turn of turns) {
    for (const row of turn.records) {
      const key = row.turn + '\u0000' + row.step
      const group = byStep.get(key) ?? []
      group.push(row)
      byStep.set(key, group)
    }
  }
  for (const group of byStep.values()) {
    const request = group.find(row => row.requestOnly)
    const assistant = group.find(row => row.type === 'assistant' && !row.requestOnly)
    const target = request ?? assistant
    if (!target) continue
    const toolCalls = group.filter(row => row.type === 'tool').length
    const subtoolCalls = group.filter(row => row.type === 'subtool').length
    for (const row of request ? [request, ...(assistant ? [assistant] : [])] : [assistant!]) {
      row.requestToolCalls = toolCalls
      row.requestSubtoolCalls = subtoolCalls
    }
    if (request) {
      request.requestResultId = assistant?.id ?? group.find(row => row.type === 'compacted')?.id
    }
  }
  // Manual /compact is one chat card but keeps both records in trajectory.
  for (const [compactId, commandId] of counter.sources) {
    const command = counter.commands.get(commandId)
    const summary = counter.compact.get(compactId)
    if (command && summary) {
      command.summary = summary.preview
      summary.compactedBy = command.id
    }
  }
  return summarize(turns)
}

function summarize(turns: Turn[]) {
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

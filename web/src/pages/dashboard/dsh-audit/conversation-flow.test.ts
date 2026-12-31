import { searchIndex, searchRows } from './trajectory-search'
import { describe, expect, it } from 'vitest'
import { conversationFlow } from './conversation-flow'
import { deriveTrajectoryTimeline } from './timeline'
import { buildSnapshot } from './trajectory-snapshot-builder'

const event = (type: string, data: unknown, ms = 0) => ({ type, data, time: new Date(ms).toISOString() })
describe('session event projections', () => {
  it('pairs out-of-order results and preserves standalone calls between replies', () => {
    const { turns, stats, usage } = buildSnapshot([
      event('turn/start', { turn: 5 }),
      event('step/start', { step: 1 }, 120),
      event('assistant/message', { stream: [{ time0: 130, texts: ['', '', 'a'], dt: [2, 3] }],
        usage: { inputTokens: 3, cacheReadTokens: 2, cacheWriteTokens: 0, outputTokens: 5, reasoningTokens: 1 },
        message: { content: [{ type: 'text', text: 'one' }, { type: 'tool-call', id: 'a', name: 'read' }] } }, 220),
      event('tool/call', { callId: 'a', name: 'read' }, 225),
      event('tool/call', { callId: 'b', name: 'bash' }, 230),
      event('tool/result', { message: { source: { callId: 'b' }, content: 'B' } }, 235),
      event('tool/result', { message: { toolCallId: 'a', content: 'A' } }, 250),
      event('step/end', {}, 251),
      event('step/start', { step: 2 }, 260),
      event('assistant/message', { text: 'two', usage: { inputTokens: 0, outputTokens: 0, cacheReadTokens: 0, cacheWriteTokens: 0, totalTokens: 0 } }, 260),
      event('step/end', {}, 265),
      event('turn/end', {}, 270),
    ])
    expect(conversationFlow(turns[0])).toMatchObject([
      { kind: 'reply', text: 'one' },
      { kind: 'group', parts: [{ name: 'read', resultPreview: 'A' }, { name: 'bash', resultPreview: 'B' }] },
      { kind: 'reply', text: 'two' },
    ])
    expect(stats).toMatchObject({ turns: 1, llmMs: 100, ttftMs: 15, toolMs: 30, decodeMs: 85 })
    expect(usage.totalTokens).toBe(10)
    expect(turns[0].cacheHitPercent).toBe(40)
  })

  it('correlates slash commands and nested tools and keeps the original frame sequence', () => {
    const { turns } = buildSnapshot([
      event('command/run', { commandId: 'x', name: 'help' }),
      event('command/done', { commandId: 'x', kind: 'success', text: 'usage' }),
      event('turn/start', { turn: 1 }), event('tool/call', { callId: 'p', name: 'run_code' }),
      event('tool/ptc-dispatch-start', { parentCallId: 'p', subCallId: 's', name: 'read_file' }),
      event('tool/ptc-dispatch', { parentCallId: 'p', subCallId: 's', result: 'child' }),
      event('future/event', {}),
    ])
    expect(turns[0].records).toMatchObject([{ type: 'command', label: '/help', result: 'usage' }])
    expect(turns[1].records[1]).toMatchObject({ type: 'subtool', parentId: turns[1].records[0].id, result: 'child' })
    expect(turns[1].records[1].frames.map(f => f.type)).toEqual(['tool/ptc-dispatch-start', 'tool/ptc-dispatch'])
  })
  it('joins manual compaction without losing the independent trajectory frames', () => {
    const { turns } = buildSnapshot([
      event('command/run', { commandId: 'a', name: 'compact' }),
      event('compaction/start', { compactionId: 'b' }),
      event('compaction/summary', { compactionId: 'b', summary: 'checkpoint' }),
      event('compaction/end', { compactionId: 'b' }),
      event('user/message', { source: { kind: 'compaction', compactionId: 'b', sourceCommandId: 'a' } }),
      event('command/done', { commandId: 'a', kind: 'success' }),
    ])
    expect(turns[0].records).toHaveLength(3)
    const request = turns[0].records.find(row => row.requestOnly)
    expect(request).toMatchObject({
      type: 'assistant', requestNumber: 1, status: 'completed',
      requestResultId: turns[0].records.find(row => row.type === 'compacted')?.id, requestToolCalls: 0,
    })
    expect(turns[0].records.find(row => row.type === 'compacted')).toMatchObject({
      preview: 'checkpoint', status: 'completed',
    })
    expect(conversationFlow(turns[0])).toMatchObject([{ kind: 'node', entry: { label: '/compact', summary: 'checkpoint' } }])
  })

  it('emits DSH prompt change rows for system prompt and tool updates', () => {
    const { turns } = buildSnapshot([
      event('system/message', { text: 'v1' }),
      event('turn/start', { turn: 1 }),
      event('step/start', { step: 1 }),
      event('request/header', { header: { systemPrompt: 'v1', tools: [{ name: 'a' }] } }),
      event('assistant/message', { text: 'first' }), event('step/end', {}),
      event('step/start', { step: 2 }),
      event('request/header', { header: { tools: [{ name: 'b' }] } }),
      event('assistant/message', { text: 'second' }), event('step/end', {}),
      event('turn/end', {}),
    ])
    const systems = turns.flatMap(turn => turn.records).filter(row => row.type === 'system')
    expect(systems).toHaveLength(2)
    expect(systems[0]).toMatchObject({
      changeKind: 'initial', systemPromptDetail: 'v1', tools: [{ name: 'a' }],
      promptDetail: { system: 'v1', tools: [{ name: 'a' }] },
    })
    expect(systems[1]).toMatchObject({ changeKind: 'tools', preview: 'v1', tools: [{ name: 'b' }] })
    expect(systems[1].previousPromptDetail?.tools).toEqual([{ name: 'a' }])
  })

  it('treats a user/message without source.kind as injected context like DSH', () => {
    const { turns } = buildSnapshot([
      event('turn/start', { turn: 1 }),
      event('user/message', { text: 'no kind' }),
      event('user/message', { text: 'human', source: { kind: 'user' } }),
    ])
    expect(turns[0].records.map(row => row.type)).toEqual(['context', 'user'])
  })

  it('models compaction as a numbered request with config, usage and interrupted failure', () => {
    const completed = buildSnapshot([
      event('turn/start', { turn: 1 }),
      event('step/start', { step: 1 }), event('assistant/message', { text: 'ok' }), event('step/end', {}),
      event('compaction/start', { compactionId: 'k', turn: 1 }),
      event('compaction/summary', { compactionId: 'k', summary: [{ type: 'text', text: 'summary text' }],
        provider: 'demo', model: 'compact-model', maxTokens: 512,
        usage: { inputTokens: 10, outputTokens: 4, cacheReadTokens: 2, cacheWriteTokens: 0, reasoningTokens: 0 } }),
      event('compaction/end', { compactionId: 'k' }),
      event('turn/end', {}),
    ]).turns[0].records
    const request = completed.find(row => row.requestOnly && row.groupId === 'compaction:k')
    const compacted = completed.find(row => row.type === 'compacted')
    expect(request).toMatchObject({
      requestNumber: 2, status: 'completed',
      model: { provider: 'demo', model: 'compact-model' },
      options: { provider: 'demo', model: 'compact-model', purpose: 'compaction', maxTokens: 512 },
      usage: { uncachedInputTokens: 10, outputTokens: 4, cacheReadTokens: 2, cacheWriteTokens: 0,
        reasoningTokens: 0, totalTokens: 16 },
      requestResultId: compacted?.id, requestToolCalls: 0,
    })
    expect(compacted).toMatchObject({ preview: 'summary text', status: 'completed' })

    const interrupted = buildSnapshot([
      event('compaction/start', { compactionId: 'k', turn: 2 }),
      event('session/end-seed', {}),
    ]).turns.flatMap(turn => turn.records)
    expect(interrupted.map(row => [row.type, row.requestOnly === true, row.status, row.failure])).toEqual([
      ['assistant', true, 'failed', 'trajectory.compaction-interrupted'],
      ['compacted', false, 'failed', 'trajectory.compaction-interrupted'],
    ])
  })

  it('keeps parallel calls overlapping when idle time is removed', () => {
    const rows = [0, 5, 100].map((start, i) => ({
      id: String(i), type: 'tool' as const, startedAt: new Date(start).toISOString(), durationMs: 10, frames: [],
    }))
    expect(deriveTrajectoryTimeline(rows, 'duration')?.spans.map(s => s.start)).toEqual([0, 5, 15])
    expect(deriveTrajectoryTimeline(rows, 'actual')?.end).toBe(110)
    expect(deriveTrajectoryTimeline(rows, 'sequence')?.end).toBe(3)
  })
})

describe('audit accuracy', () => {
  const start = [event('turn/start', { turn: 1 }), event('step/start', { step: 1 }, 100)]
  const end = [event('step/end', {}, 500), event('turn/end', {}, 510)]
  it('retains a failed request without an assistant message and its error code', () => {
    const { turns } = buildSnapshot([...start, end[0], event('turn/end', {
      reason: { kind: 'error', error: { code: 'LIMIT', message: 'Rate limited' } },
    }, 510)])
    expect(turns[0].records).toMatchObject([{ requestOnly: true, requestNumber: 1, status: 'failed',
      durationMs: 400, failure: 'LIMIT · Rate limited' }])
    expect(conversationFlow(turns[0])).toEqual([])
  })
  it('uses first attempt timing, counts streamed retry usage once and respects exact totals', () => {
    const { turns, usage, stats } = buildSnapshot([...start,
      event('assistant/attempt', { stream: [
        { type: 'text-chunks', time0: 130, texts: ['first'] },
        { type: 'chunk', chunk: { type: 'usage', usage: { inputTokens: 2, outputTokens: 1, totalTokens: 3 } } },
      ] }, 160),
      event('llm/retry', {}, 170), event('llm/retry-started', {}, 220),
      event('assistant/message', { stream: [{ type: 'text-chunks', time0: 350, texts: ['answer'] }],
        usage: { inputTokens: 5, outputTokens: 3, totalTokens: 20 } }, 450), ...end])
    expect(stats.ttftMs).toBe(30)
    expect(usage.totalTokens).toBe(23)
    expect(turns[0].cacheHitPercent).toBeUndefined()
  })
  it('does not infer exact totals from incomplete or contradictory samples', () => {
    for (const usage of [{ outputTokens: 42 }, { inputTokens: 5, outputTokens: 3, totalTokens: 1 }]) {
      const result = buildSnapshot([...start, event('assistant/message', { usage }), ...end])
      expect(result.turns[0].usage).toBeUndefined()
      expect(result.usage.totalTokens).toBeUndefined()
    }
  })
  it('isolates identical child IDs per root and closes unfinished calls at the step boundary', () => {
    const { turns } = buildSnapshot([...start, ...['a', 'b'].flatMap(callId => [
      event('tool/call', { callId }, 200),
      event('tool/ptc-dispatch-start', { rootCallId: callId, parentCallId: callId, subCallId: 'x' }, 210),
    ]), event('tool/ptc-dispatch', { rootCallId: 'a', parentCallId: 'a', subCallId: 'x', result: 'A' }, 300), ...end])
    expect(turns[0].records.slice(0, 4)).toMatchObject([
      { status: 'interrupted', durationMs: 300 }, { status: 'completed', result: 'A', durationMs: 90 },
      { status: 'interrupted', durationMs: 300 }, { status: 'interrupted', durationMs: 290 },
    ])
  })
})

it('keeps mixed blocks and claimed next-step input in order without counting commands', () => {
  const { turns } = buildSnapshot([
    event('command/run', { commandId: 'c' }), event('turn/start', {}),
    event('assistant/message', { content: [
      { type: 'reasoning', text: 'why' }, { type: 'text', text: 'before' },
      { type: 'tool-call', id: 'x', name: 'read' }, { type: 'image', name: 'file' },
      { type: 'text', text: 'after' },
    ] }),
    event('agent/inbox/spliced', { target: 'next-step', start: 0, inserted: [{ id: 'a' }] }),
    event('agent/inbox/spliced', { target: 'next-step', start: 0, removedCount: 1, inserted: [] }),
    event('user/message', { id: 'a', text: 'more', source: { kind: 'user' } }),
    event('turn/end', {}), event('turn/start', {}), event('future', { turn: 1 }),
  ])
  expect(turns.map(t => t.turn)).toEqual([-1, 1, 2])
  expect(turns[1].records.at(-1)).toMatchObject({ type: 'user', steering: true })
  expect(turns.flatMap(t => t.records).some(row => row.type === 'unknown')).toBe(false)
  expect(conversationFlow(turns[1])).toMatchObject([
    { kind: 'group' }, { text: 'before' }, { kind: 'group', parts: [{ name: 'read' }] },
    { attachments: [{ name: 'file' }] }, { text: 'after' }, { entry: { steering: true } },
  ])
})

it('freezes each request and searches inherited and replaced prompt fields', () => {
  const rows = buildSnapshot([
    event('turn/start', { turn: 7 }), { ...event('system/message', { text: 'Original' }), seq: 10 },
    event('step/start', { step: 1 }), event('request/header', { header: { config: { model: 'Alpha' }, tools: [{ name: 'lookup' }] } }),
    event('assistant/message', { text: 'first' }), event('step/end', {}),
    event('step/start', { step: 2 }), event('llm/retry', { delayMs: 30, failure: { code: 'E' } }),
    event('assistant/message', { text: 'second' }), event('step/end', {}),
    { ...event('system/message', { text: 'Replacement' }), surfaceOp: '{"startSeq":10,"endSeq":10}' },
    event('step/start', { step: 3 }), event('request/header', { header: { tools: [], config: { temperature: 0 } } }),
    event('assistant/message', { text: 'third' }), event('step/end', {}),
    event('tool/call', { callId: 'X', name: 'lookup', arguments: { query: 'a'.repeat(600) + 'Needle' } }),
    event('tool/result', { callId: 'X', result: 'Answer' }),
  ]).turns[0].records
  const replies = rows.filter(row => row.type === 'assistant')
  expect(replies[0].config?.previous).toBeUndefined()
  expect(replies[1].config?.current).toEqual(replies[0].config?.current)
  expect(replies[1].requestFrames?.map(frame => frame.type)).toEqual(['step/start', 'llm/retry', 'step/end'])
  expect(replies[2].config?.current).toEqual({ systemPrompt: 'Replacement', config: { model: 'Alpha', temperature: 0 }, tools: [] })
  expect(replies[2].config?.previous).toMatchObject({ systemPrompt: 'Original', tools: [{ name: 'lookup' }] })
  const index = searchIndex(rows)
  const systemRow = rows.find(row => row.changeKind === 'system')
  expect([...(searchRows(index, 'ALPHA original replacement') ?? [])].sort())
    .toEqual([replies[2].id, systemRow?.id].sort())
  expect([...(searchRows(index, 'lookup   needle ANSWER') ?? [])]).toEqual([rows.at(-1)?.id])
  expect(searchRows(index, '')).toBeNull()
})

it('keeps canceled steering out of the next claim and captures failure without a reply', () => {
  const { turns } = buildSnapshot([
    event('turn/start', { turn: 1 }),
    event('agent/inbox/spliced', { target: 'next-step', start: 0, inserted: [{ id: 'u' }] }),
    event('agent/inbox/spliced', { target: 'next-step', start: 0, removedCount: 1, inserted: [], outcome: 'canceled' }),
    event('user/message', { id: 'u', source: { kind: 'user' }, text: 'normal' }),
    event('step/start', { step: 1 }), event('llm/retry', { failure: { code: 'E_TIMEOUT' } }),
    event('llm/retry-started', {}), event('step/end', {}), event('turn/end', { reason: { kind: 'error' } }),
  ])
  expect(turns[0].records[0].steering).toBe(false)
  const request = turns[0].records.find(row => row.requestOnly)
  expect(request?.failure).toBe('E_TIMEOUT')
  expect(request?.frames.map(frame => frame.type)).toEqual(['step/start', 'llm/retry', 'llm/retry-started', 'step/end', 'turn/end'])
})

it('keeps images on their tool result and in assistant block order', () => {
  const { turns } = buildSnapshot([
    event('turn/start', { turn: 0 }),
    event('assistant/message', { message: { content: [
      { type: 'tool-call', id: 'a', name: 'capture' },
      { type: 'image', path: 'media/answer.png' }, { type: 'text', text: 'after' },
    ] } }),
    event('tool/call', { name: 'capture', callId: 'a' }),
    event('tool/result', { callId: 'a', result: { content: [
      { type: 'image', attachment: { entryPath: 'media/capture.png' } },
    ] } }),
  ])
  expect(conversationFlow(turns[0])).toMatchObject([
    { kind: 'group', parts: [{ attachments: [{ entryPath: 'media/capture.png' }] }] },
    { kind: 'reply', attachments: [{ entryPath: 'media/answer.png' }] }, { text: 'after' },
  ])
})

it('groups ordinary context into the process and keeps inbox-woken notices as turn inputs', () => {
  const { turns } = buildSnapshot([
    event('turn/start', { turn: 1 }),
    event('agent/inbox/spliced', { target: 'next-turn', start: 0, inserted: [{ id: 'n1', source: { kind: 'tool-jobs' } }] }),
    event('agent/inbox/spliced', { target: 'next-turn', start: 0, removedCount: 1, inserted: [] }),
    event('user/message', { id: 'n1', source: { kind: 'tool-jobs' }, text: 'notice' }),
    event('user/message', { source: { kind: 'runtime-context' }, text: 'runtime' }),
    event('user/message', { source: { kind: 'time-context' }, text: 'time' }),
    event('assistant/message', { text: 'answer' }),
    event('turn/end', {}),
  ])
  expect(turns[0].records.map(row => [row.type, row.waking])).toEqual([
    ['context', true], ['context', false], ['context', false], ['assistant', undefined],
  ])
  expect(conversationFlow(turns[0])).toMatchObject([
    { kind: 'node', entry: { type: 'context', waking: true, preview: 'notice' } },
    { kind: 'group', parts: [{ kind: 'context', text: 'runtime' }, { kind: 'context', text: 'time' }],
      items: [{ kind: 'context', count: 2 }] },
    { kind: 'reply', text: 'answer' },
  ])
})

it('does not count context beside tools as a process activity', () => {
  const { turns } = buildSnapshot([
    event('turn/start', { turn: 1 }),
    event('user/message', { source: { kind: 'runtime-context' }, text: 'runtime' }),
    event('tool/call', { callId: 'a', name: 'read_file' }),
  ])
  expect(conversationFlow(turns[0])).toMatchObject([
    { kind: 'group', parts: [{ kind: 'context' }, { kind: 'tool-call', name: 'read_file' }],
      items: [{ kind: 'read', count: 1 }] },
  ])
})

it('does not count reasoning as activity and maps goal tools like DSH', () => {
  const { turns } = buildSnapshot([
    event('turn/start', { turn: 1 }),
    event('assistant/message', { content: [{ type: 'reasoning', text: 'why' }] }),
    event('tool/call', { callId: 'goal', name: 'create_goal' }),
    event('tool/call', { callId: 'input', name: 'request_user_input' }),
    event('turn/end', {}),
  ])
  expect(conversationFlow(turns[0])).toMatchObject([{
    kind: 'group',
    parts: [{ kind: 'reasoning', text: 'why' }, { kind: 'tool-call', name: 'create_goal' },
      { kind: 'tool-call', name: 'request_user_input' }],
    items: [{ kind: 'plan', count: 1 }, { kind: 'questions', count: 1 }],
  }])
})

it('leaves an activity-less process group for the thinking fallback title', () => {
  const { turns } = buildSnapshot([
    event('turn/start', { turn: 1 }),
    event('user/message', { source: { kind: 'runtime-context' }, text: 'runtime' }),
    event('assistant/message', { content: [{ type: 'reasoning', text: 'only thinking' }] }),
    event('turn/end', {}),
  ])
  expect(conversationFlow(turns[0])).toMatchObject([{
    kind: 'group',
    parts: [{ kind: 'context' }, { kind: 'reasoning' }],
    items: [],
  }])
})

it('preserves explicit references stored alongside the message', () => {
  const { turns } = buildSnapshot([
    event('turn/start', { turn: 0 }),
    event('user/message', { text: 'check', attachments: [{ path: 'files/report.pdf' }] }),
  ])
  expect(turns[0].records[0].attachments).toMatchObject([{ entryPath: 'files/report.pdf' }])
})

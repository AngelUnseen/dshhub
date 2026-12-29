import { describe, expect, it } from 'vitest'
import { conversationFlow } from './conversation-flow'
import { timelineSpans } from './timeline'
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
    expect(turns[0].records).toHaveLength(2)
    expect(conversationFlow(turns[0])).toMatchObject([{ kind: 'node', entry: { label: '/compact', summary: 'checkpoint' } }])
  })

  it('keeps parallel calls overlapping when idle time is removed', () => {
    const rows = [0, 5, 100].map((start, i) => ({
      id: String(i), type: 'tool' as const, startedAt: new Date(start).toISOString(), durationMs: 10, frames: [],
    }))
    expect(timelineSpans(rows, true, false).spans.map(s => s.left)).toEqual([0, 5, 15])
    expect(timelineSpans(rows, true, true).total).toBe(110)
    expect(timelineSpans(rows, false, false).total).toBe(3)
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

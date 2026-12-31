import { describe, expect, it } from 'vitest'
import { searchIndex, searchRows } from './trajectory-search'
import { projectTrajectoryRows, groupTrajectoryVirtualRows, collapsibleOf } from './trajectory-rows'
import { deriveTrajectoryTimeline, trajectoryTimelineFocusIndexes } from './timeline'
import { buildSnapshot } from './trajectory-snapshot-builder'

const t = (key: string, params?: Record<string, string | number>) => {
  const count = params?.count ?? ''
  const map: Record<string, string> = {
    turn: '第 ' + params?.n + ' 轮',
    stepNo: '第 ' + params?.n + ' 步',
    message: '消息',
    context: '上下文',
    summaryToolCalls: count + ' 个工具调用',
    summaryStepsOne: count + ' 个步骤',
    summaryStepsOther: count + ' 个步骤',
  }
  return map[key] ?? key
}

const event = (type: string, data: unknown, ms = 0) => ({ type, data, time: new Date(ms).toISOString() })

function sample() {
  return buildSnapshot([
    event('turn/start', { turn: 1 }, 0),
    event('user/message', { text: 'Explainalpha', source: { kind: 'user' } }, 10),
    event('step/start', { step: 1 }, 20),
    event('assistant/message', { message: { content: [
      { type: 'text', text: 'beta reply' },
      { type: 'tool-call', id: 'c1', name: 'read_file' },
    ] } }, 60),
    event('tool/call', { callId: 'c1', name: 'read_file', arguments: { path: 'gamma.ts' } }, 70),
    event('tool/result', { callId: 'c1', result: 'delta result' }, 90),
    event('step/end', {}, 100),
    event('turn/end', {}, 110),
  ])
}

describe('DSH trajectory search index', () => {
  it('matches terms across fields of one record and excludes request-only anchors', () => {
    const rows = sample().turns.flatMap(turn => turn.records)
    const index = searchIndex(rows)
    expect(index.some(entry => entry.id === rows.find(row => row.requestOnly)?.id)).toBe(false)
    const hits = [...(searchRows(index, 'read_file gamma.ts') ?? [])]
    expect(hits).toEqual([rows.find(row => row.tool?.name === 'read_file')?.id])
    expect([...(searchRows(index, 'Explainalpha beta') ?? [])]).toHaveLength(0)
    expect(searchRows(index, '')).toBeNull()
  })
})

describe('DSH three-level fold projection', () => {
  it('generates 20px summary rows for turns, assistants and tools', () => {
    const { turns } = buildSnapshot([
      event('turn/start', { turn: 1 }, 0),
      event('user/message', { text: 'question', source: { kind: 'user' } }, 10),
      event('step/start', { step: 1 }, 20),
      event('assistant/message', { message: { content: [
        { type: 'text', text: 'answer' },
        { type: 'tool-call', id: 'c1', name: 'read_file' },
        { type: 'tool-call', id: 'c2', name: 'bash' },
      ] } }, 30),
      event('tool/call', { callId: 'c1', name: 'read_file' }, 40),
      event('tool/result', { callId: 'c1', result: 'ok' }, 50),
      event('tool/ptc-dispatch-start', { parentCallId: 'c1', subCallId: 's1', name: 'bash' }, 60),
      event('tool/ptc-dispatch', { parentCallId: 'c1', subCallId: 's1', result: 'child' }, 70),
      event('step/end', {}, 80),
      event('turn/end', {}, 90),
    ])
    const rows = turns.flatMap(turn => turn.records)
    const collapsible = collapsibleOf(projectTrajectoryRows(turns, rows, null, {
      turns: new Set(), assistants: new Set(), tools: new Set(),
    }, t).allRecords)
    expect(collapsible.turns).toEqual([1])
    expect(collapsible.assistants).toHaveLength(1)
    expect(collapsible.tools).toHaveLength(1)

    const turnFolded = projectTrajectoryRows(turns, rows, null, {
      turns: new Set([1]), assistants: new Set(), tools: new Set(),
    }, t)
    const turnSummary = turnFolded.records.find(row => row.summaryKind === 'turn')
    expect(turnSummary?.summary).toBe('1 个步骤 · 3 个工具调用')
    expect(groupTrajectoryVirtualRows(turnFolded.records).find(row => row.key === turnSummary?.key)?.height).toBe(20)

    const assistantFolded = projectTrajectoryRows(turns, rows, null, {
      turns: new Set(), assistants: new Set(collapsible.assistants), tools: new Set(),
    }, t)
    const assistantSummary = assistantFolded.records.find(row => row.summaryKind === 'assistant')
    expect(assistantSummary?.summary).toContain('3 个工具调用')
    expect(assistantSummary?.summary).toContain('read_file')

    const toolFolded = projectTrajectoryRows(turns, rows, null, {
      turns: new Set(), assistants: new Set(), tools: new Set(collapsible.tools),
    }, t)
    expect(toolFolded.records.find(row => row.summaryKind === 'tool')?.summary).toBe('1 个工具调用 · bash')
  })
})

describe('DSH four-mode timeline', () => {
  it('excludes request-only anchors and tracks turn boundaries', () => {
    const rows = sample().turns.flatMap(turn => turn.records)
    const sequence = deriveTrajectoryTimeline(rows, 'sequence')
    expect(sequence?.spans).toHaveLength(rows.filter(row => !row.requestOnly).length)
    expect(sequence?.turnBoundaries).toHaveLength(1)
    expect(trajectoryTimelineFocusIndexes(rows, { start: 0, end: 1 }, 'sequence')).toEqual(new Set([0, 1]))
  })
  it('compresses idle in duration mode and preserves it in actual mode', () => {
    const rows = [0, 5, 100].map((start, i) => ({
      id: String(i), type: 'tool' as const, startedAt: new Date(start).toISOString(), durationMs: 10, frames: [],
    }))
    expect(deriveTrajectoryTimeline(rows, 'duration')?.spans.map(span => span.start)).toEqual([0, 5, 15])
    expect(deriveTrajectoryTimeline(rows, 'actual')?.end).toBe(110)
    expect(deriveTrajectoryTimeline(rows, 'time')?.spans.map(span => span.start)).toEqual([0, 5, 100])
    expect(deriveTrajectoryTimeline(rows, 'time')?.end).toBe(100)
  })
})

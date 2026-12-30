import type { ChatTurn, Entry } from './api'

export const CONTENT_ROW_HEIGHT = 30
export const COLLAPSED_SUMMARY_HEIGHT = 20
export const TERMINAL_BOUNDARY_HEIGHT = 9

export type SummaryKind = 'turn' | 'assistant' | 'tool'

export interface TableRecord {
  record: Entry
  position: number
  section: number
  group: string
  groupStart: boolean
  turnStart: boolean
  turnEnd: boolean
  requestOnly: boolean
  summary?: string
  summaryKind?: SummaryKind
  key: string
}

export interface VirtualRowEntry {
  logicalIndex: number
  record: TableRecord
}

export interface VirtualRow {
  entries: VirtualRowEntry[]
  height: number
  key: string
}

export type Translator = (key: string, params?: Record<string, string | number>) => string

/** DSH `promptChangeLabel`: system cells display the kind of prompt change. */
export const SYSTEM_CHANGE_KEY: Record<NonNullable<Entry['changeKind']>, string> = {
  initial: 'initialSystemPrompt',
  system: 'systemPromptUpdated',
  tools: 'toolsUpdated',
  'system-and-tools': 'systemPromptAndToolsUpdated',
}

export function groupKey(turn: number | undefined, step: number | undefined, groupId?: string) {
  return groupId != null ? `${turn ?? -1}\u0000${groupId}` : `${turn ?? -1}\u0000${step ?? 'message'}`
}

export function groupTitle(step: number | undefined, t: Translator) {
  return step != null ? t('stepNo', { n: step }) : t('message')
}

export function sectionLabel(turn: number | undefined, t: Translator) {
  return turn != null ? t('turn', { n: turn }) : t('context')
}

export function recordKey(record: TableRecord) {
  return record.summaryKind === undefined
    ? encodeURIComponent(record.record.id)
    : `${encodeURIComponent(record.record.id)}\u0000summary\u0000${record.summaryKind}`
}

export function flattenRecords(turns: ChatTurn[], t: Translator): TableRecord[] {
  const out: TableRecord[] = []
  for (const [section, turn] of turns.entries()) {
    let firstInSection = true
    const records = turn.records.map((record, index): TableRecord => {
      const turnStart = firstInSection
        && !record.requestOnly
        && record.type !== 'system'
        && (record.type !== 'compacted' || turn.turn < 0)
      if (turnStart) firstInSection = false
      return {
        record,
        position: 0,
        section,
        group: groupTitle(record.step, t),
        groupStart: index === 0,
        turnStart,
        turnEnd: false,
        requestOnly: record.requestOnly === true,
        key: record.id,
      }
    })
    if (records.length) records[records.length - 1].turnEnd = true
    out.push(...records)
  }
  return out.map((record, position) => ({ ...record, position }))
}

export function filterRecords(records: TableRecord[], matches: ReadonlySet<string>): TableRecord[] {
  const filtered = records
    .filter(record => !record.requestOnly && matches.has(record.record.id))
    .map(record => ({ ...record, groupStart: false, turnStart: false, turnEnd: false }))
  const started = new Set<number>()
  for (const [i, record] of filtered.entries()) {
    const previous = filtered[i - 1]
    const next = filtered[i + 1]
    record.groupStart = previous === undefined || previous.section !== record.section || previous.group !== record.group
    record.turnStart = !started.has(record.section)
      && record.record.type !== 'system'
      && (record.record.type !== 'compacted' || record.record.turn == null)
    if (record.turnStart) started.add(record.section)
    record.turnEnd = next === undefined || next.section !== record.section
  }
  return filtered
}

function summarizeTurn(records: TableRecord[], requestGroups: ReadonlySet<string>, t: Translator) {
  const steps = new Set(
    records.map(record => groupKey(record.record.turn, record.record.step, record.record.groupId))
      .filter(key => requestGroups.has(key)),
  ).size
  const toolCalls = records.filter(record => record.record.type === 'tool' || record.record.type === 'subtool').length
  return [
    t(steps === 1 ? 'summaryStepsOne' : 'summaryStepsOther', { count: steps }),
    t('summaryToolCalls', { count: toolCalls }),
  ].join(' · ')
}

function collapseTurnRecords(
  records: TableRecord[],
  collapsedTurns: ReadonlySet<number>,
  requestGroups: ReadonlySet<string>,
  t: Translator,
): TableRecord[] {
  const byTurn = new Map<number, TableRecord[]>()
  for (const record of records) {
    const turn = record.record.turn
    if (turn == null) continue
    const list = byTurn.get(turn) ?? []
    list.push(record)
    byTurn.set(turn, list)
  }
  return records.flatMap((record) => {
    const turn = record.record.turn
    if (turn == null || !collapsedTurns.has(turn)) return [record]
    const turnRecords = byTurn.get(turn) ?? [record]
    if (record.requestOnly || record.record.type === 'system') return [record]
    const content = turnRecords.filter(candidate => !candidate.requestOnly && candidate.record.type !== 'system')
    if (content.length <= 1) return [record]
    if (record.record.id !== content[0]?.record.id) return []
    const summary = summarizeTurn(content.slice(1), requestGroups, t)
    return [
      { ...record, turnEnd: false },
      {
        ...record,
        groupStart: false,
        turnStart: false,
        turnEnd: true,
        summary,
        summaryKind: 'turn' as const,
        key: `${record.record.id}\u0000summary\u0000turn`,
      },
    ]
  })
}

function summarizeCalls(calls: TableRecord[], t: Translator) {
  const names = [...new Set(calls.map(call => call.record.tool?.name ?? '')
    .filter(Boolean))]
  const count = t('summaryToolCalls', { count: calls.length })
  return names.length ? `${count} · ${names.join(', ')}` : count
}

function collapseCallRecords(
  records: TableRecord[],
  collapsedIds: ReadonlySet<string>,
  kind: 'assistant' | 'tool',
  t: Translator,
): TableRecord[] {
  const out: TableRecord[] = []
  const ownerKind = kind === 'assistant' ? 'assistant' : 'tool'
  for (let i = 0; i < records.length; i++) {
    const record = records[i]
    if (!record) continue
    out.push(record)
    if (record.summaryKind !== undefined || record.record.type !== ownerKind || !collapsedIds.has(record.record.id)) continue
    const calls: TableRecord[] = []
    for (let j = i + 1; j < records.length; j++) {
      const candidate = records[j]
      if (!candidate || candidate.summaryKind !== undefined) break
      if (candidate.record.type !== 'tool' && candidate.record.type !== 'subtool') break
      if (kind === 'tool' && candidate.record.type !== 'subtool') break
      calls.push(candidate)
    }
    if (!calls.length) continue
    const last = calls.at(-1)!
    out[out.length - 1] = { ...record, turnEnd: false }
    out.push({
      ...record,
      groupStart: false,
      turnStart: false,
      turnEnd: last.turnEnd,
      summary: summarizeCalls(calls, t),
      summaryKind: kind,
      key: `${record.record.id}\u0000summary\u0000${kind}`,
    })
    i += calls.length
  }
  return out
}

/** Attach zero-height request-only separators to the next content row. */
export function groupTrajectoryVirtualRows(records: TableRecord[]): VirtualRow[] {
  const rows: VirtualRow[] = []
  let pending: VirtualRowEntry[] = []
  for (const [logicalIndex, record] of records.entries()) {
    const entry = { logicalIndex, record }
    if (record.requestOnly) {
      pending.push(entry)
      continue
    }
    rows.push({
      entries: [...pending, entry],
      height: record.summaryKind === undefined ? CONTENT_ROW_HEIGHT : COLLAPSED_SUMMARY_HEIGHT,
      key: recordKey(record),
    })
    pending = []
  }
  if (pending.length) {
    rows.push({
      entries: pending,
      height: TERMINAL_BOUNDARY_HEIGHT,
      key: pending.map(candidate => recordKey(candidate.record)).join('|'),
    })
  }
  return rows
}

export interface CollapsibleSets {
  turns: number[]
  assistants: string[]
  tools: string[]
}

export function collapsibleOf(records: TableRecord[]): CollapsibleSets {
  const turns = new Set<number>()
  const assistants = new Set<string>()
  const tools = new Set<string>()
  for (const [i, record] of records.entries()) {
    if (record.requestOnly || record.record.type === 'system') continue
    if (record.record.turn != null) {
      let count = 0
      for (const candidate of records) {
        if (candidate.record.turn === record.record.turn
          && !candidate.requestOnly && candidate.record.type !== 'system') count++
      }
      if (count > 1) turns.add(record.record.turn)
    }
    if (record.record.type === 'assistant') {
      let count = 0
      for (let j = i + 1; j < records.length; j++) {
        const type = records[j]?.record.type
        if (type !== 'tool' && type !== 'subtool') break
        count++
      }
      if (count) assistants.add(record.record.id)
    }
    if (record.record.type === 'tool') {
      let count = 0
      for (let j = i + 1; j < records.length; j++) {
        if (records[j]?.record.type !== 'subtool') break
        count++
      }
      if (count) tools.add(record.record.id)
    }
  }
  return {
    turns: [...turns].sort((a, b) => a - b),
    assistants: [...assistants],
    tools: [...tools],
  }
}

export function projectTrajectoryRows(
  turns: ChatTurn[],
  rows: Entry[],
  matches: ReadonlySet<string> | null,
  collapsed: { turns: ReadonlySet<number>; assistants: ReadonlySet<string>; tools: ReadonlySet<string> },
  t: Translator,
) {
  const allRecords = flattenRecords(turns, t)
  const requestGroups = new Set(
    rows.filter(row => row.requestOnly || row.type === 'assistant')
      .map(row => groupKey(row.turn, row.step, row.groupId)),
  )
  const records = matches !== null
    ? filterRecords(allRecords, matches)
    : collapseCallRecords(
      collapseCallRecords(
        collapseTurnRecords(allRecords, collapsed.turns, requestGroups, t),
        collapsed.assistants,
        'assistant',
        t,
      ),
      collapsed.tools,
      'tool',
      t,
    )
  return {
    allRecords,
    records,
    virtualRows: groupTrajectoryVirtualRows(records),
    collapsible: collapsibleOf(allRecords),
    requestGroups,
  }
}

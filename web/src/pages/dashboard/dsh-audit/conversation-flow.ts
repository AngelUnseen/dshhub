import { display, str, contentOf } from './conversation-timeline'
import type { Entry, ChatTurn, Schema } from './api'

export type ContextPart = {
  kind: 'context'
  text?: string
  source?: Entry['messageSource']
  blocks?: Entry['blocks']
  attachments?: Entry['attachments']
}
type ContentPart = Schema['DshConversationContent'] & {
  attachments?: Entry['attachments']
  /** Nested sub-tool names, counted by DSH process activity but not shown as rows. */
  subtools?: string[]
}
export type Part = ContentPart | ContextPart
type Item = Schema['DshConversationProcessItem']

export type FlowRow =
  | { kind: 'node'; entry: Entry }
  | { kind: 'reply'; text: string; attachments?: Entry['attachments'] }
  | { kind: 'group'; parts: Part[]; items: Item[] }

// Mirrors DSH process-activity.ts activity(name), plus legacy aliases kept for older archives.
const activities: Record<string, string> = {
  read: 'read', read_file: 'read', read_image: 'readImage',
  grep: 'search', glob: 'search', search: 'search',
  write: 'write', write_file: 'write', edit: 'edit', edit_file: 'edit', apply_patch: 'edit',
  bash: 'commands', pwsh: 'commands', exec_command: 'commands', write_stdin: 'commands', run_code: 'code',
  web_search: 'webSearch', web_fetch: 'webFetch', subagent: 'subagents',
  todo_write: 'plan', create_goal: 'plan', update_goal: 'plan', get_goal: 'plan',
  ask_user_question: 'questions', request_user_input: 'questions',
}

function activity(name: string) {
  if (name.endsWith('_inspect')) return 'search'
  if (name.startsWith('terminal_')) return 'commands'
  if (name.startsWith('subagent_')) return 'subagents'
  return Object.prototype.hasOwnProperty.call(activities, name) ? activities[name] : 'tools'
}

export function conversationFlow(turn: ChatTurn) {
  const rows: FlowRow[] = []
  let parts: Part[] = []
  const subtools = new Map<string, Entry[]>()
  for (const row of turn.records) {
    if (row.type !== 'subtool' || !row.parentId) continue
    const children = subtools.get(row.parentId) ?? []
    children.push(row)
    subtools.set(row.parentId, children)
  }
  const subNames = (id: string): string[] => (subtools.get(id) ?? [])
    .flatMap(row => [row.tool?.name ?? '', ...subNames(row.id)])
  function flush() {
    if (!parts.length) return
    const counts = new Map<string, number>()
    const contextsOnly = parts.every(part => part.kind === 'context')
    for (const part of parts) {
      // DSH: only tool calls contribute counts; Context beside other members adds no activity.
      if (part.kind !== 'tool-call') continue
      for (const name of [part.name ?? '', ...(part.subtools ?? [])]) {
        const kind = activity(name)
        counts.set(kind, (counts.get(kind) ?? 0) + 1)
      }
    }
    if (contextsOnly) counts.set('context', parts.length)
    rows.push({ kind: 'group', parts, items: [...counts].map(([kind, count]) => ({ kind, count })) })
    parts = []
  }
  const tools = new Map(turn.records.filter(row => row.type === 'tool').map(row => [row.id, row]))
  function addTool(entry: Entry) {
    tools.delete(entry.id)
    parts.push({ kind: 'tool-call', ...entry.tool, arguments: display(entry.args),
      attachments: entry.attachments, resultPreview: entry.result, error: entry.failure !== entry.result ? entry.failure : undefined,
      durationMs: entry.durationMs, status: entry.status === 'failed' ? 'FAILED' : entry.status,
      subtools: subNames(entry.id) })
  }
  for (const entry of turn.records) {
    if (entry.requestOnly) continue
    if (entry.type === 'assistant') {
      let call = 0
      for (const block of entry.blocks ?? []) {
        if (block.type === 'reasoning') {
          if (str(block.text)?.trim()) parts.push({ kind: 'reasoning', text: str(block.text) })
        } else if (block.type === 'tool-call') {
          const tool = tools.get(entry.calls?.[call++]?.recordId ?? '')
          if (tool) addTool(tool)
        } else {
          flush()
          const { text, attachments } = contentOf({ content: [block] })
          rows.push({ kind: 'reply', text: text || (attachments.length ? '' : display(block) ?? ''), attachments })
        }
      }
    } else if (entry.type === 'tool') {
      if (tools.has(entry.id)) addTool(entry)
    } else if (entry.type === 'context' && !entry.waking) {
      // Ordinary injected context belongs to the process group like a tool call.
      parts.push({
        kind: 'context', text: entry.preview, source: entry.messageSource,
        blocks: entry.blocks, attachments: entry.attachments,
      })
    } else if (entry.type !== 'unknown' && entry.type !== 'system' && entry.type !== 'subtool' && !entry.compactedBy) {
      flush()
      rows.push({ kind: 'node', entry })
    }
  }
  flush()
  return rows
}

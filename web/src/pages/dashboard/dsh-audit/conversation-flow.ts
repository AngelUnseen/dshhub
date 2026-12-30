import { display, str, contentOf } from './conversation-timeline'
import type { Entry, ChatTurn, Schema } from './api'

export type Part = Schema['DshConversationContent'] & { attachments?: Entry['attachments'] }
type Item = Schema['DshConversationProcessItem']

export type FlowRow =
  | { kind: 'node'; entry: Entry }
  | { kind: 'reply'; text: string; attachments?: Entry['attachments'] }
  | { kind: 'group'; parts: Part[]; items: Item[] }

const activities: Record<string, string> = {
  read: 'read', read_file: 'read', read_image: 'readImage',
  grep: 'search', glob: 'search', search: 'search',
  write: 'write', write_file: 'write', edit: 'edit', edit_file: 'edit', apply_patch: 'edit',
  bash: 'commands', pwsh: 'commands', exec_command: 'commands', run_code: 'code',
  web_search: 'webSearch', web_fetch: 'webFetch', subagent: 'subagents',
  todo_write: 'plan', ask_user_question: 'questions',
}

function activity(part: Part) {
  if (part.kind !== 'tool-call') return 'thinking'
  const name = part.name ?? ''
  if (name.endsWith('_inspect')) return 'search'
  if (name.startsWith('terminal_')) return 'commands'
  if (name.startsWith('subagent_')) return 'subagents'
  return Object.prototype.hasOwnProperty.call(activities, name) ? activities[name] : 'tools'
}

export function conversationFlow(turn: ChatTurn) {
  const rows: FlowRow[] = []
  let parts: Part[] = []
  function flush() {
    if (!parts.length) return
    const counts = new Map<string, number>()
    for (const part of parts) {
      const kind = activity(part)
      counts.set(kind, (counts.get(kind) ?? 0) + 1)
    }
    rows.push({ kind: 'group', parts, items: [...counts].map(([kind, count]) => ({ kind, count })) })
    parts = []
  }
  const tools = new Map(turn.records.filter(row => row.type === 'tool').map(row => [row.id, row]))
  function addTool(entry: Entry) {
    tools.delete(entry.id)
    parts.push({ kind: 'tool-call', ...entry.tool, arguments: display(entry.args),
      attachments: entry.attachments, resultPreview: entry.result, error: entry.failure !== entry.result ? entry.failure : undefined,
      durationMs: entry.durationMs, status: entry.status === 'failed' ? 'FAILED' : entry.status })
  }
  for (const entry of turn.records) {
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
    } else if (entry.type !== 'unknown' && entry.type !== 'system' && entry.type !== 'subtool' && !entry.compactedBy) {
      flush()
      rows.push({ kind: 'node', entry })
    }
  }
  flush()
  return rows
}

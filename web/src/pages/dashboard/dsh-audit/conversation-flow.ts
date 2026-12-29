import { display } from './conversation-timeline'
import type { Entry, ChatTurn, Schema } from './api'

type Part = Schema['DshConversationContent']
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
  for (const entry of turn.records) {
    if (entry.type === 'assistant') {
      if (entry.reasoning?.trim()) parts.push({ kind: 'reasoning', text: entry.reasoning })
      if (entry.preview?.trim() || entry.attachments?.length) {
        flush()
        rows.push({ kind: 'reply', text: entry.preview ?? '', attachments: entry.attachments })
      }
    } else if (entry.type === 'tool') {
      parts.push({ kind: 'tool-call', ...entry.tool, arguments: display(entry.args),
        resultPreview: entry.result, error: entry.failure !== entry.result ? entry.failure : undefined,
        durationMs: entry.durationMs, status: entry.status === 'failed' ? 'FAILED' : entry.status })
    } else if (entry.type !== 'system' && entry.type !== 'subtool' && !entry.compactedBy) {
      flush()
      rows.push({ kind: 'node', entry })
    }
  }
  flush()
  return rows
}

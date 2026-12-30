import type { Entry } from './api'

/**
 * Full-text index matching DSH TrajectorySearchIndex: every term must match
 * the merged lowercase text of one record (terms may span different fields).
 * Request-only boundary anchors are excluded from the ledger search.
 */
export interface SearchIndexEntry {
  id: string
  text: string
}

function jsonText(value: unknown): string {
  if (value === undefined) return ''
  try {
    return JSON.stringify(value)
  } catch {
    return ''
  }
}

function partsOf(row: Entry): string[] {
  const { config } = row
  const group = row.step != null ? 'step ' + row.step : 'message'
  const blocks = [...(row.blocks ?? [])]
  return [
    row.turn != null ? 'turn ' + row.turn : 'between turns',
    group,
    row.type,
    row.type === 'assistant' ? 'assistant' : '',
    row.label ?? '',
    row.changeKind ?? '',
    row.preview ?? '',
    row.systemPromptDetail ?? '',
    row.reasoning ?? '',
    row.result ?? '',
    row.resultPreview ?? '',
    row.argumentsPreview ?? '',
    row.failure ?? '',
    row.summary ?? '',
    row.tool?.callId ?? '',
    row.tool?.name ?? '',
    row.status ?? '',
    ...row.calls?.flatMap(call => [call.name ?? '', call.callId ?? '', call.recordId ?? '']) ?? [],
    ...row.attachments?.flatMap(file => [file.name ?? '', file.entryPath ?? '']) ?? [],
    ...blocks.flatMap(block => [str(block.type), str(block.content), str(block.callId), str(block.toolName)]),
    jsonText(row.messageSource),
    jsonText(config?.current),
    jsonText(config?.previous),
    jsonText(row.options),
    jsonText(row.args),
    jsonText(row.schema),
    jsonText(row.tools),
    jsonText(row.model),
    jsonText(row.promptDetail),
    jsonText(row.previousPromptDetail),
  ]
}

function str(value: unknown): string {
  return typeof value === 'string' ? value : ''
}

export function searchIndex(rows: Entry[]): SearchIndexEntry[] {
  const result: SearchIndexEntry[] = []
  for (const row of rows) {
    if (row.requestOnly) continue
    result.push({ id: row.id, text: partsOf(row).join('\n').toLocaleLowerCase() })
  }
  return result
}

export function searchRows(index: SearchIndexEntry[], query: string): Set<string> | null {
  const terms = query.trim().toLocaleLowerCase().split(/\s+/).filter(Boolean)
  if (!terms.length) return null
  return new Set(index.filter(entry => terms.every(term => entry.text.includes(term))).map(entry => entry.id))
}

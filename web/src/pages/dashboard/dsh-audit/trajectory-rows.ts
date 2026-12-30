import type { ChatTurn, Entry } from './api'
import type { Selection } from './timeline'

export function trajectoryRows(turns: ChatTurn[], rows: Entry[], byId: Map<string, Entry>,
  indices: Map<string, number>, visible: Set<string>, collapsed: number[], folded: string[], range: Selection) {
  const groups = new Set(rows.flatMap(row => row.parentId && visible.has(row.id) && visible.has(row.parentId) ? [row.parentId] : []))
  const owners = [...groups].filter(id => byId.get(id)?.type === 'assistant')
  const parents = [...groups].filter(id => byId.get(id)?.type !== 'assistant')
  const closedTurns = new Set(collapsed)
  const foldedIds = new Set(folded)
  const hidden = new Set(folded)
  const table = turns.flatMap(turn => {
    const closed = closedTurns.has(turn.turn)
    const records = turn.records.filter(row => {
      if (row.parentId && hidden.has(row.parentId)) {
        hidden.add(row.id)
        return false
      }
      return visible.has(row.id)
    })
    const summary = records.find(row => row.type === 'user') ?? records[0]
    return (closed && summary ? [summary] : records).map((record, i) => {
      const index = indices.get(record.id) ?? 0
      return { record, first: i === 0, collapsed: closed, folded: foldedIds.has(record.id), hasCalls: groups.has(record.id),
        dim: !!range && (index < range[0] || index > range[1]) }
    })
  })
  return { table, parents, owners }
}

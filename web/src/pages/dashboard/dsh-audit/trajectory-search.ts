import type { Entry } from './api'

export function searchIndex(rows: Entry[]) {
  const cache = new WeakMap<object, string>()
  function encode(value?: object) {
    if (!value) return ''
    let text = cache.get(value)
    if (text == null) {
      text = JSON.stringify(value).toLowerCase()
      cache.set(value, text)
    }
    return text
  }
  return rows.map(row => {
    const { config } = row
    const text = [row.type, row.turn, row.step, row.label, row.result, row.preview, row.reasoning,
      row.failure, row.summary, row.tool?.callId, row.tool?.name, row.status,
      ...Object.values(config?.origins ?? {}).map(frame => frame.type)].join(' ').toLowerCase()
    const fields = [text, encode(row.calls), encode(row.attachments), encode(row.messageSource), encode(row.model),
      encode(config?.current), encode(config?.previous)]
    for (const value of [row.args, row.schema, row.options]) {
      if (value != null) fields.push(typeof value === 'object' ? encode(value) : String(value).toLowerCase())
    }
    return { id: row.id, fields }
  })
}

export function searchRows(index: ReturnType<typeof searchIndex>, query: string) {
  const words = query.trim().toLowerCase().split(/\s+/).filter(Boolean)
  return new Set(index.filter(row => words.every(word => row.fields.some(field => field.includes(word))))
    .map(row => row.id))
}

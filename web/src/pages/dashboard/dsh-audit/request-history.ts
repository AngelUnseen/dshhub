import { contentOf, number, object, parseArguments, type Data, type Frame } from './conversation-timeline'

export interface RequestState {
  current: Data
  previous?: Data
  origins: Record<string, Frame>
}

// Apply updates in archive order, before turns are grouped (including late frames).
export function requestHistory(events: Frame[]) {
  const states = new Map<Frame, RequestState>()
  let current: Data = {}
  let origins: Record<string, Frame> = {}
  let previous: Data | undefined
  let lastRequest: Data | undefined
  let pending = false
  let system: { position: number; text: string }[] = []
  const positions = new Map<number, number>()
  for (const [index, frame] of events.entries()) {
    const data = object(frame.data)
    const op = frame.surfaceOp?.startsWith('{') ? object(parseArguments(frame.surfaceOp)) : {}
    const start = number(op.startSeq)
    const end = number(op.endSeq)
    let position = frame.seq ?? index
    const before = system.at(-1)
    if (start != null && end != null) {
      position = positions.get(start) ?? start
      const last = positions.get(end) ?? end
      system = system.filter(item => item.position < position || item.position > last)
      if (frame.seq != null) positions.set(frame.seq, position)
    }
    if (frame.type === 'system/message') {
      system.push({ position, text: contentOf(data).text })
      system.sort((a, b) => a.position - b.position)
    }
    const changes: Data = {}
    if (before !== system.at(-1)) changes.systemPrompt = system.at(-1)?.text ?? ''
    if (frame.type === 'request/header') {
      const header = object(data.header ?? data)
      for (const key of ['systemPrompt', 'tools', 'config', 'options', 'model']) {
        if (!Object.hasOwn(header, key)) continue
        const value = header[key]
        changes[key] = (key === 'config' || key === 'options') && Object.keys(object(value)).length
          ? { ...object(current[key]), ...object(value) } : value
      }
    }
    if (Object.keys(changes).length) {
      current = { ...current, ...changes }
      origins = { ...origins }
      for (const key of Object.keys(changes)) origins[key] = frame
    }
    if (frame.type === 'step/start' || frame.type === 'request/header' || frame.type === 'assistant/message') {
      if (frame.type === 'step/start' || !pending) {
        previous = lastRequest
        pending = true
      }
      states.set(frame, { current, previous, origins })
      lastRequest = current
      if (frame.type === 'assistant/message') pending = false
    }
    if (frame.type === 'step/end' || frame.type === 'turn/end') pending = false
  }
  return states
}

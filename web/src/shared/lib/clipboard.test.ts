/** @vitest-environment jsdom */
import { afterEach, describe, expect, it, vi } from 'vitest'
import { copyToClipboard } from './clipboard'

const clipboardDescriptor = Object.getOwnPropertyDescriptor(navigator, 'clipboard')
const execCommandDescriptor = Object.getOwnPropertyDescriptor(document, 'execCommand')

function setClipboard(writeText?: (text: string) => Promise<void>) {
  if (writeText) {
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } })
  } else if (clipboardDescriptor) {
    Object.defineProperty(navigator, 'clipboard', clipboardDescriptor)
  } else {
    Reflect.deleteProperty(navigator, 'clipboard')
  }
}

function setExecCommand(implementation: (command: string) => boolean) {
  Object.defineProperty(document, 'execCommand', { configurable: true, writable: true, value: vi.fn(implementation) })
}

afterEach(() => {
  vi.restoreAllMocks()
  setClipboard()
  if (execCommandDescriptor) Object.defineProperty(document, 'execCommand', execCommandDescriptor)
  else Reflect.deleteProperty(document, 'execCommand')
  document.body.innerHTML = ''
})

describe('copyToClipboard', () => {
  it('prefers the async Clipboard API when it succeeds', async () => {
    const writeText = vi.fn(async () => {})
    setClipboard(writeText)
    setExecCommand(() => true)

    await copyToClipboard('@global/demo')

    expect(writeText).toHaveBeenCalledWith('@global/demo')
    expect(document.execCommand).not.toHaveBeenCalled()
  })

  it('falls back to selection copy when the Clipboard API is rejected', async () => {
    setClipboard(() => Promise.reject(new Error('NotAllowedError')))
    const execCommand = vi.fn(() => true)
    setExecCommand(execCommand)

    await copyToClipboard('@global/demo')

    expect(execCommand).toHaveBeenCalledWith('copy')
    expect(document.querySelector('textarea')).toBeNull()
  })

  it('falls back to selection copy when the Clipboard API is unavailable', async () => {
    setClipboard()
    const execCommand = vi.fn(() => true)
    setExecCommand(execCommand)

    await copyToClipboard('fallback text')

    expect(execCommand).toHaveBeenCalledWith('copy')
  })

  it('reports failure and cleans up when both copy paths fail', async () => {
    setClipboard(() => Promise.reject(new Error('NotAllowedError')))
    setExecCommand(() => false)

    await expect(copyToClipboard('cannot copy')).rejects.toThrow('Failed to copy text to clipboard')
    expect(document.querySelector('textarea')).toBeNull()
  })
})

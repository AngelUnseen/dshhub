import { useCallback, useRef, useState } from 'react'

/** 通过临时 textarea + selection 复制，兼容不支持 Clipboard API 或被拒绝授权的环境。 */
function copyBySelection(text: string): void {
  if (typeof document === 'undefined') {
    throw new Error('Clipboard is not available')
  }

  const previouslyFocused = document.activeElement as HTMLElement | null
  const textarea = document.createElement('textarea')
  textarea.value = text
  textarea.readOnly = true
  textarea.style.position = 'fixed'
  textarea.style.top = '0'
  textarea.style.left = '0'
  textarea.style.width = '1px'
  textarea.style.height = '1px'
  textarea.style.opacity = '0'
  document.body.appendChild(textarea)

  try {
    textarea.focus({ preventScroll: true })
    textarea.select()
    textarea.setSelectionRange?.(0, textarea.value.length)
    if (typeof document.execCommand !== 'function' || !document.execCommand('copy')) {
      throw new Error('Failed to copy text to clipboard')
    }
  } finally {
    document.body.removeChild(textarea)
    previouslyFocused?.focus({ preventScroll: true })
  }
}

/**
 * Copy text to clipboard with a selection fallback for insecure contexts,
 * iframes and browsers that reject the async Clipboard API (observed on 方德/Ubuntu).
 */
export async function copyToClipboard(text: string): Promise<void> {
  if (navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(text)
      return
    } catch {
      // 权限拒绝或策略禁用时退回同步复制，不把错误直接抛给调用方。
    }
  }
  copyBySelection(text)
}

/**
 * React hook for clipboard copy with auto-reset "copied" state.
 *
 * @param timeout - ms before `copied` resets to false (default 2000)
 * @returns `[copied, copy]` — boolean status and an async copy function
 *
 * @example
 * const [copied, copy] = useCopyToClipboard()
 * <button onClick={() => copy('hello')}>
 *   {copied ? 'Copied!' : 'Copy'}
 * </button>
 */
export function useCopyToClipboard(timeout = 2000) {
  const [copied, setCopied] = useState(false)
  const timerRef = useRef<ReturnType<typeof setTimeout> | undefined>(undefined)

  const copy = useCallback(async (text: string) => {
    await copyToClipboard(text)
    setCopied(true)
    if (timerRef.current) {
      clearTimeout(timerRef.current)
    }
    timerRef.current = setTimeout(() => setCopied(false), timeout)
  }, [timeout])

  return [copied, copy] as const
}

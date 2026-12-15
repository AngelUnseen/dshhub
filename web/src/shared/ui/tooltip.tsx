import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState, type FocusEvent, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { CopyButton } from '@/shared/components/copy-button'
import { cn } from '@/shared/lib/utils'

interface TooltipProps {
  /** 浮框内容；允许换行，长文本在浮框内滚动。 */
  content: string
  children: ReactNode
  className?: string
  panelClassName?: string
}

interface TooltipPosition {
  top: number
  left: number
}

const GAP = 4
const VIEWPORT_MARGIN = 8
/** 离开触发元素或浮框后的延迟关闭时间，留出把鼠标移入浮框的窗口。 */
const CLOSE_DELAY = 200

/**
 * 悬停/聚焦时展示完整内容的轻量浮框。
 *
 * 浮框通过 Portal 挂到 body 并用 fixed 定位，避免被表格/卡片的 `overflow-auto` 裁剪，
 * 也不会在悬停最后一行时撑出滚动区域；空间不足时自动翻到触发元素上方，并限制在视口内。
 * 浮框可交互：鼠标可以移入其中选中文本或点击复制按钮，离开后延迟关闭。
 * `tabIndex=0` 让键盘用户也能读到并复制被截断的全文（例如审计详情 JSON）。
 */
export function Tooltip({ content, children, className, panelClassName }: TooltipProps) {
  const [open, setOpen] = useState(false)
  const [position, setPosition] = useState<TooltipPosition | null>(null)
  const triggerRef = useRef<HTMLSpanElement>(null)
  const panelRef = useRef<HTMLSpanElement>(null)
  const closeTimerRef = useRef<ReturnType<typeof setTimeout> | undefined>(undefined)
  const tooltipId = useId()

  const cancelClose = useCallback(() => {
    if (closeTimerRef.current) {
      clearTimeout(closeTimerRef.current)
      closeTimerRef.current = undefined
    }
  }, [])

  const closeNow = useCallback(() => {
    cancelClose()
    setOpen(false)
  }, [cancelClose])

  const scheduleClose = useCallback(() => {
    cancelClose()
    closeTimerRef.current = setTimeout(() => {
      closeTimerRef.current = undefined
      setOpen(false)
    }, CLOSE_DELAY)
  }, [cancelClose])

  useEffect(() => cancelClose, [cancelClose])

  const updatePosition = useCallback(() => {
    const trigger = triggerRef.current
    const panel = panelRef.current
    if (!trigger || !panel) return

    const triggerRect = trigger.getBoundingClientRect()
    const panelRect = panel.getBoundingClientRect()
    const viewportWidth = window.innerWidth
    const viewportHeight = window.innerHeight

    const spaceBelow = viewportHeight - triggerRect.bottom - GAP - VIEWPORT_MARGIN
    const spaceAbove = triggerRect.top - GAP - VIEWPORT_MARGIN
    const placeAbove = panelRect.height > spaceBelow && spaceAbove > spaceBelow

    const rawTop = placeAbove
      ? triggerRect.top - GAP - panelRect.height
      : triggerRect.bottom + GAP
    const maxTop = viewportHeight - panelRect.height - VIEWPORT_MARGIN
    const top = Math.max(VIEWPORT_MARGIN, Math.min(rawTop, maxTop))

    const maxLeft = viewportWidth - panelRect.width - VIEWPORT_MARGIN
    const left = Math.max(VIEWPORT_MARGIN, Math.min(triggerRect.right - panelRect.width, maxLeft))

    setPosition({ top, left })
  }, [])

  useLayoutEffect(() => {
    if (!open) {
      setPosition(null)
      return
    }
    updatePosition()
  }, [open, content, updatePosition])

  useEffect(() => {
    if (!open) return

    const handleViewportChange = () => updatePosition()
    const handlePointerDown = (event: PointerEvent) => {
      const target = event.target as Node
      if (triggerRef.current?.contains(target) || panelRef.current?.contains(target)) return
      closeNow()
    }
    window.addEventListener('resize', handleViewportChange)
    window.addEventListener('scroll', handleViewportChange, true)
    document.addEventListener('pointerdown', handlePointerDown)
    return () => {
      window.removeEventListener('resize', handleViewportChange)
      window.removeEventListener('scroll', handleViewportChange, true)
      document.removeEventListener('pointerdown', handlePointerDown)
    }
  }, [open, updatePosition, closeNow])

  const handleBlur = (event: FocusEvent<HTMLSpanElement>) => {
    const next = event.relatedTarget as Node | null
    if (next && (triggerRef.current?.contains(next) || panelRef.current?.contains(next))) return
    scheduleClose()
  }

  return (
    <span
      ref={triggerRef}
      className={cn('inline-flex max-w-full', className)}
      tabIndex={0}
      aria-describedby={open ? tooltipId : undefined}
      onMouseEnter={() => {
        cancelClose()
        setOpen(true)
      }}
      onMouseLeave={scheduleClose}
      onFocus={() => {
        cancelClose()
        setOpen(true)
      }}
      onBlur={handleBlur}
      onKeyDown={(event) => {
        if (event.key === 'Escape') closeNow()
      }}
    >
      {children}
      {open
        ? createPortal(
            <span
              ref={panelRef}
              id={tooltipId}
              role="tooltip"
              style={position ? { top: position.top, left: position.left } : undefined}
              onMouseEnter={cancelClose}
              onMouseLeave={scheduleClose}
              onBlur={handleBlur}
              className={cn(
                'pointer-events-auto fixed z-50 max-h-[calc(100vh-1rem)] w-max max-w-[min(32rem,calc(100vw-2rem))]',
                'select-text rounded-lg border border-border bg-popover p-2 text-left text-xs leading-5 text-popover-foreground shadow-lg',
                position ? 'block' : 'invisible',
                panelClassName
              )}
            >
              <span className="block max-h-[min(24rem,60vh)] overflow-auto whitespace-pre-wrap break-all">
                {content}
              </span>
              <span className="mt-2 flex justify-end">
                <CopyButton text={content} className="h-6 px-2 text-xs" />
              </span>
            </span>,
            document.body
          )
        : null}
    </span>
  )
}

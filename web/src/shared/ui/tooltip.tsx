import type { ReactNode } from 'react'
import { cn } from '@/shared/lib/utils'

interface TooltipProps {
  /** 浮框内容；允许换行，长文本在浮框内滚动。 */
  content: string
  children: ReactNode
  className?: string
  panelClassName?: string
}

/**
 * 悬停/聚焦时展示完整内容的轻量浮框。
 *
 * 用纯 CSS 的 `group-hover` / `group-focus-within` 控制显隐，避免为每一行挂载浮层状态；
 * `tabIndex=0` 让键盘用户也能读到被截断的全文（例如审计详情 JSON）。
 */
export function Tooltip({ content, children, className, panelClassName }: TooltipProps) {
  return (
    <span className={cn('group relative inline-flex max-w-full', className)} tabIndex={0}>
      {children}
      <span
        role="tooltip"
        className={cn(
          'pointer-events-none absolute right-0 top-full z-50 mt-1 hidden max-h-[min(24rem,60vh)] w-max max-w-[min(32rem,calc(100vw-2rem))] overflow-auto',
          'whitespace-pre-wrap break-all rounded-lg border border-border bg-popover p-2 text-left text-xs leading-5 text-popover-foreground shadow-lg',
          'group-hover:block group-focus-within:block',
          panelClassName
        )}
      >
        {content}
      </span>
    </span>
  )
}

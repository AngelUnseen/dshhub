import type { ReactNode } from 'react'
import { cn } from '@/shared/lib/utils'
import type { StatusTone } from '@/shared/lib/lifecycle-status'

/**
 * 控制台列表里的生命周期标签。
 *
 * 只负责「长什么样」；「哪个状态算哪一档」由 `lifecycle-status.ts` 单点决定，
 * 两个列表页因此不会各自写一套颜色。
 */
export function StatusPill({ tone = 'neutral', children, className, title }: {
  tone?: StatusTone
  children: ReactNode
  className?: string
  title?: string
}) {
  return <span title={title} className={cn('status-pill', `status-pill--${tone}`, className)}>{children}</span>
}

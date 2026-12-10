import type { MouseEvent, ReactNode } from 'react'
import { cn } from '@/shared/lib/utils'
import { Card } from '@/shared/ui/card'
import styles from './dashboard-item-card.module.css'

/**
 * 控制台「我的技能 / 我的插件」列表项的共用骨架。
 *
 * 两页此前各写一套行结构：技能页是带头像、摘要、元信息行的卡片，插件页只有「包名 + 状态
 * 徽标 + 一行元信息」的裸 `li`。同一个作者在两个列表里看到的信息量因此不对等，状态徽标的
 * 措辞与颜色也各说一套。此组件只固定**信息层级**（标题 → 状态 → 摘要 → 元信息 → 附加行），
 * 具体内容仍由页面传入：
 *
 * - `dense`：技能页的紧凑行（固定高度、元信息不换行）；插件页需要容纳在途提交块，用默认自适应高度。
 * - `actions`：右侧操作区自成一个点击孤岛，点它不会触发整卡跳转。
 */
export function DashboardItemCard({
  avatar,
  title,
  titleText,
  status,
  actions,
  summary,
  summaryTitle,
  meta,
  children,
  dense = false,
  interactive = false,
  className,
  analyticsId,
  onClick,
}: {
  avatar?: ReactNode
  /** 标题内容；通常是链接或纯文本。 */
  title: ReactNode
  /** 标题的 `title` 提示（标题被截断时显示原文）。 */
  titleText?: string
  status?: ReactNode
  actions?: ReactNode
  summary?: ReactNode
  summaryTitle?: string
  meta?: ReactNode
  children?: ReactNode
  dense?: boolean
  interactive?: boolean
  className?: string
  analyticsId?: string
  onClick?: (event: MouseEvent<HTMLDivElement>) => void
}) {
  return (
    <Card
      data-analytics-id={analyticsId}
      className={cn('shadow-none hover:shadow-none', styles.card, dense && styles.dense, interactive && styles.interactive, className)}
      onClick={onClick}
    >
      <div className="flex items-start gap-3">
        {avatar}
        <div className={cn(styles.content, 'min-w-0 flex-1')}>
          <div className={cn(styles.header, 'flex items-start justify-between gap-3')}>
            <div className={styles.titleGroup}>
              <h3 className={cn(styles.title, 'truncate')} title={titleText}>{title}</h3>
              {status}
            </div>
            {actions && (
              // 菜单 / 按钮自成一个点击孤岛：点操作不该顺带打开详情。
              // 允许换行：插件行的操作区有两个控件，窄屏下不换行会把标题挤没。
              <div className="flex shrink-0 flex-wrap items-center justify-end gap-2" onClick={event => event.stopPropagation()}>
                {actions}
              </div>
            )}
          </div>
          {summary !== undefined && summary !== null && (
            <p title={summaryTitle} className={cn(styles.description, 'truncate text-muted-foreground')}>{summary}</p>
          )}
          {meta && <div className={cn(styles.metadata, 'flex items-center text-muted-foreground')}>{meta}</div>}
          {children}
        </div>
      </div>
    </Card>
  )
}

/** 元信息行里的单个条目（图标 + 文本），两页同宽同色。 */
export function DashboardItemMeta({ icon, children, title, className }: {
  icon?: ReactNode
  children: ReactNode
  title?: string
  className?: string
}) {
  return (
    <span className={cn(styles.metadataItem, className)} title={title}>
      {icon}
      <span className="truncate">{children}</span>
    </span>
  )
}

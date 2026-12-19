import { cn } from '@/shared/lib/utils'

interface NamespaceBadgeProps {
  type: 'GLOBAL' | 'TEAM'
  name: string
  className?: string
  title?: string
}

/**
 * 命名空间徽标配色的唯一判定口径（设计基线：@global 绿色，@team 蓝色）。
 *
 * <p>调用方一律传命名空间 slug，不要自己写死 `type`：写死会让同一个命名空间在不同页面
 * 显示成两种颜色（技能详情页曾固定 GLOBAL、插件详情页按 slug 推导）。
 */
export function namespaceBadgeType(namespace: string | null | undefined): 'GLOBAL' | 'TEAM' {
  return namespace === 'global' ? 'GLOBAL' : 'TEAM'
}

export function NamespaceBadge({ type, name, className, title }: NamespaceBadgeProps) {
  return (
    <span
      title={title}
      className={cn(
        'inline-flex items-center rounded-full px-2.5 py-0.5 text-xs font-medium border transition-colors',
        type === 'GLOBAL'
          ? 'bg-emerald-500/10 text-emerald-700 dark:text-emerald-400 border-emerald-500/20'
          : 'bg-blue-500/10 text-blue-700 dark:text-blue-400 border-blue-500/20',
        className
      )}
    >
      {name}
    </span>
  )
}

import { Clock, Copy } from 'lucide-react'
import { useTranslation } from 'react-i18next'
import type { components } from '@/api/generated/schema'
import { NamespaceBadge, namespaceBadgeType } from '@/shared/components/namespace-badge'
import { formatCompactCount } from '@/shared/lib/number-format'
import { formatRelativeTime } from '@/shared/lib/format-relative-time'
import { Card } from '@/shared/ui/card'

type PluginSummary = components['schemas']['PluginSummaryResponse']

interface PluginMarketCardProps {
  item: PluginSummary
  onOpen: () => void
}

/**
 * 插件市场卡片：与技能市场卡片（`SkillCard variant="market"`）同一套骨架与观感——
 * 圆角/边框/阴影/hover 底色逐项照抄（含 `card-hover`、`overflow-hidden`、四边 16px 内边距），
 * 信息层级是「标题 + 命名空间徽标 → 三行简介 → 底部版本/复制次数 → 分隔线更新时间行」。
 *
 * <p>交互也与技能卡一致：标题只是文本，整卡承担 `role="link"`、Enter/Space 打开详情
 * （不再把标题包成 `<a>`，避免与整卡点击叠成两个可聚焦目标）。
 *
 * <p>与 PRD §4.2 一致：不渲染标签徽标、不渲染头像、不放"复制提示词"按钮（提示词只在详情页
 * 按确定版本生成），标题缺省回落 slug（与技能卡同形；npm 包名不是站内身份，见详情页坐标行的注释）。插件没有下载数/收藏/评分，底部信息行只保留
 * 「版本 + 复制次数」，因此整卡高度、底部两条信息带的位置与技能卡一致。
 */
export function PluginMarketCard({ item, onOpen }: PluginMarketCardProps) {
  const { t, i18n } = useTranslation()
  const title = item.displayName ?? item.slug ?? ''
  const version = item.publishedVersion?.version
  const copies = item.promptCopyCount ?? 0
  const copiesLabel = t('plugin.pages.copies', { count: copies })

  return (
    <Card
      className="group relative h-full min-w-0 cursor-pointer overflow-hidden rounded-md border border-border/60 bg-card p-4 text-card-foreground transition-[transform,box-shadow,border-color] duration-150 ease-out card-hover focus-visible:outline-none focus-visible:ring-4 focus-visible:ring-ring/15"
      style={{ borderColor: 'hsl(var(--border-card))', boxShadow: 'var(--shadow-card)' }}
      onClick={onOpen}
      onKeyDown={event => {
        if (event.key === 'Enter' || event.key === ' ') {
          event.preventDefault()
          onOpen()
        }
      }}
      role="link"
      tabIndex={0}
    >
      <div className="flex h-full flex-col">
        <div className="mb-4 flex min-w-0 items-start gap-3">
          <h3 className="min-w-0 flex-1 line-clamp-2 text-base font-semibold [overflow-wrap:anywhere]" title={title}>
            {title}
          </h3>
          {item.namespace && (
            <NamespaceBadge className="block max-w-[35%] shrink-0 truncate" type={namespaceBadgeType(item.namespace)} name={`@${item.namespace}`} title={`@${item.namespace}`} />
          )}
        </div>
        {item.summary && (
          <p className="skill-card-summary mb-3 text-sm leading-5 text-muted-foreground [overflow-wrap:anywhere]" title={item.summary}>
            {item.summary}
          </p>
        )}
        <div className="mt-auto flex flex-wrap items-center gap-x-3 gap-y-2 text-xs text-muted-foreground">
          {version && (
            <span title={`v${version}`} className="max-w-full truncate rounded-full bg-secondary/60 px-2.5 py-1 font-mono text-[11px] font-semibold text-secondary-foreground">
              v{version}
            </span>
          )}
          <span className="flex items-center gap-1" title={copiesLabel} aria-label={copiesLabel}>
            <Copy aria-hidden="true" className="h-3.5 w-3.5 shrink-0" />
            {formatCompactCount(copies)}
          </span>
        </div>
        {item.updatedAt ? (
          <div className="mt-2 flex min-w-0 items-center justify-between gap-3 border-t border-border/50 pt-2 text-xs text-muted-foreground">
            <span className="inline-flex min-w-0 items-center gap-1" title={new Date(item.updatedAt).toLocaleString(i18n.language)}>
              <Clock aria-hidden="true" className="h-3.5 w-3.5 shrink-0" />
              <span className="truncate">{formatRelativeTime(item.updatedAt, i18n.language)}</span>
            </span>
          </div>
        ) : null}
      </div>
    </Card>
  )
}

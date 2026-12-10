import { Link } from '@tanstack/react-router'
import { Copy } from 'lucide-react'
import { useTranslation } from 'react-i18next'
import type { components } from '@/api/generated/schema'
import { NamespaceBadge } from '@/shared/components/namespace-badge'
import { formatCompactCount } from '@/shared/lib/number-format'
import { Card } from '@/shared/ui/card'

type PluginSummary = components['schemas']['PluginSummaryResponse']

interface PluginMarketCardProps {
  item: PluginSummary
  onOpen: () => void
  /** 来源页地址：详情页的返回按钮据此原路回去（与技能卡同一约定）。 */
  returnTo?: string
}

/**
 * 插件市场卡片：与技能市场卡片（`SkillCard variant="market"`）同一套信息层级——
 * 标题 + 命名空间徽标、一句话简介、底部版本与复制次数。
 *
 * <p>与 PRD §4.2 一致：不渲染标签徽标、不渲染头像、不放"复制提示词"按钮（提示词只在详情页
 * 按确定版本生成），标题缺省回落 npm 包名。插件当前没有收藏能力，卡片只保留一个链接与
 * 整卡点击这条鼠标便捷路径。
 */
export function PluginMarketCard({ item, onOpen, returnTo }: PluginMarketCardProps) {
  const { t } = useTranslation()
  const title = item.displayName ?? item.packageName ?? item.slug ?? ''
  const version = item.publishedVersion?.version
  const copies = item.promptCopyCount ?? 0

  return (
    <Card
      className="group relative flex h-full min-w-0 cursor-pointer flex-col p-4"
      onClick={event => {
        // 标题本身就是链接：点它时让链接自己处理，别再叠一次整卡跳转。
        if ((event.target as HTMLElement).closest('a')) return
        onOpen()
      }}
    >
      <div className="mb-3 flex min-w-0 items-start gap-3">
        <h3 className="line-clamp-2 min-w-0 flex-1 text-base font-semibold transition-colors group-hover:text-primary [overflow-wrap:anywhere]" title={title}>
          <Link
            className="rounded-sm hover:underline focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
            to="/plugins/$namespace/$slug"
            params={{ namespace: item.namespace ?? '', slug: item.slug ?? '' }}
            search={returnTo ? { returnTo } : undefined}
          >
            {title}
          </Link>
        </h3>
        {item.namespace && (
          <NamespaceBadge className="block max-w-[35%] shrink-0 truncate" type="TEAM" name={`@${item.namespace}`} title={`@${item.namespace}`} />
        )}
      </div>
      {item.summary && (
        <p className="mb-3 line-clamp-3 text-sm leading-5 text-muted-foreground [overflow-wrap:anywhere]" title={item.summary}>
          {item.summary}
        </p>
      )}
      <div className="mt-auto flex items-center gap-3 text-xs text-muted-foreground">
        {version && (
          <span className="max-w-full truncate rounded-full bg-secondary/60 px-2.5 py-1 font-mono text-[11px] font-semibold text-secondary-foreground" title={`v${version}`}>
            v{version}
          </span>
        )}
        <span className="inline-flex min-w-0 items-center gap-1" title={t('plugin.pages.copies', { count: copies })}>
          <Copy aria-hidden="true" className="h-3.5 w-3.5 shrink-0" />
          {formatCompactCount(copies)}
        </span>
      </div>
    </Card>
  )
}

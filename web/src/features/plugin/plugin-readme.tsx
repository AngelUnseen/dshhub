import { useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { ChevronDown, ChevronUp } from 'lucide-react'
import { MarkdownRenderer } from '@/features/skill/markdown-renderer'
import { cn } from '@/shared/lib/utils'
import { Button } from '@/shared/ui/button'

/** 折叠阈值：与技能详情页概述同一量级（超出视口的一段就收起，交给「展开全部」）。 */
const README_MAX_HEIGHT = 560

/**
 * 插件概述正文：headline 版本的 README 快照（Markdown 原文），与技能详情页概述同一呈现方式。
 *
 * <p>复用技能侧的 `MarkdownRenderer`（sanitize + 代码高亮 + Mermaid 懒加载），这里只补折叠：
 * README 长度不可控，不折叠会把侧栏与版本页签推到很远。是否可折叠按内容实际高度判断，
 * 并以 `ResizeObserver` 跟踪图片异步加载后的高度变化。
 */
export function PluginReadme({ content }: { content: string }) {
  const { t } = useTranslation()
  const [expanded, setExpanded] = useState(false)
  const [collapsible, setCollapsible] = useState(false)
  const contentRef = useRef<HTMLDivElement | null>(null)

  useLayoutEffect(() => {
    const element = contentRef.current
    if (!element) return
    const measure = () => setCollapsible(element.scrollHeight > README_MAX_HEIGHT + 80)
    measure()
    if (typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(measure)
    observer.observe(element)
    return () => observer.disconnect()
  }, [content])

  const collapsed = collapsible && !expanded

  return (
    <div className="space-y-4">
      <div
        ref={contentRef}
        data-testid="plugin-readme"
        className={cn('relative overflow-hidden', collapsed && 'rounded-2xl')}
        style={collapsed ? { maxHeight: `${README_MAX_HEIGHT}px` } : undefined}
      >
        <MarkdownRenderer content={content} />
        {collapsed && (
          <div className="pointer-events-none absolute inset-x-0 bottom-0 h-28 bg-gradient-to-t from-card via-card/95 to-transparent" />
        )}
      </div>
      {collapsible && (
        <div className="flex justify-center">
          <Button data-analytics-id="plugin.readme.toggle"
            type="button"
            variant="outline"
            size="sm"
            className="gap-2 rounded-full border-border/70 bg-background/90 px-5 shadow-sm backdrop-blur-sm"
            aria-expanded={expanded}
            onClick={() => setExpanded(current => !current)}
          >
            {expanded ? <ChevronUp className="h-4 w-4" /> : <ChevronDown className="h-4 w-4" />}
            {expanded ? t('plugin.detail.collapseReadme') : t('plugin.detail.expandReadme')}
          </Button>
        </div>
      )}
    </div>
  )
}

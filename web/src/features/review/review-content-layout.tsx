import { useId, useState, type ReactNode } from 'react'
import { ChevronDown, Download, FolderOpen } from 'lucide-react'
import { useTranslation } from 'react-i18next'
import { buildApiUrl } from '@/api/client'
import { Button, buttonVariants } from '@/shared/ui/button'

export interface ReviewContentLayoutProps {
  /** 本次生效的版本号：技能侧取 `activeVersion`，插件侧取 `version`。 */
  version?: string | null
  /** 整包下载地址（相对 API 前缀）；没有时不出下载按钮。 */
  downloadHref?: string | null
  /** 下载按钮文案：技能包与插件包在语气上各自成句。 */
  downloadLabel: string
  /** 本次生效的一句话简介；空时显示「未提供」。 */
  summary?: string | null
  /**
   * 包内文件区的内容。
   *
   * <p>只在展开后才调用：技能侧直接从详情里取清单，插件侧才发起 staged 清单请求——
   * 两页因此都是「点开才读包」，不会因为进入页面就把整包读一遍。
   */
  renderFiles: () => ReactNode
  /** 详细概述区：加载 / 失败 / markdown 由调用方决定，版位在这里固定。 */
  overview: ReactNode
  /** 末段：技能页放合规声明，插件页放版本信息。 */
  footer?: ReactNode
}

/**
 * 审核页「内容」页签的公共骨架。
 *
 * <p>技能审核与插件审核共用这一个版式：展示内容页头（标题 + 绑定版本 + 浏览文件 + 下载包）→
 * 简要描述方框 → 可展开的包内文件区 → 详细概述 → 末段。差异只在数据来源与末段内容，
 * 段序、标题层级、默认收起、栅格与加载形态由这里统一，审核员不必为两种主体记两套版式。
 */
export function ReviewContentLayout({ version, downloadHref, downloadLabel, summary, renderFiles, overview, footer }: ReviewContentLayoutProps) {
  const { t } = useTranslation()
  const [filesExpanded, setFilesExpanded] = useState(false)
  const filesRegionId = useId()

  return (
    <div className="space-y-8">
      <section className="space-y-6" aria-label={t('reviewWorkbench.displayContent')}>
        <div className="flex flex-wrap items-start justify-between gap-4 border-b border-border/60 pb-5">
          <div className="space-y-2">
            <h2 className="text-xl font-semibold">{t('reviewWorkbench.displayContent')}</h2>
            <p className="text-xs leading-5 text-muted-foreground">{t('reviewWorkbench.boundContent', { version: version ?? '' })}</p>
          </div>
          <div className="flex flex-wrap gap-2">
            <Button data-analytics-id="review.files.expand" type="button" size="sm" variant="outline" aria-expanded={filesExpanded} aria-controls={filesRegionId} onClick={() => setFilesExpanded((expanded) => !expanded)}>
              <FolderOpen className="mr-2 h-4 w-4" aria-hidden="true" />{t('reviewWorkbench.browseFiles')}
              <ChevronDown className={`ml-2 h-3.5 w-3.5 ${filesExpanded ? 'rotate-180' : ''}`} aria-hidden="true" />
            </Button>
            {downloadHref && <a data-analytics-id="review.package.download" className={buttonVariants({ variant: 'outline', size: 'sm' })} href={buildApiUrl(downloadHref)}>
              <Download className="mr-2 h-4 w-4" aria-hidden="true" />{downloadLabel}
            </a>}
          </div>
        </div>
        <section className="space-y-3 rounded-lg border border-border/60 bg-secondary/50 p-5" aria-label={t('reviewWorkbench.summary')}>
          <h3 className="text-sm font-semibold">{t('reviewWorkbench.summary')}</h3>
          <p className="whitespace-pre-wrap break-words text-base leading-7">{summary || t('reviewWorkbench.notProvided')}</p>
        </section>
        <div id={filesRegionId} hidden={!filesExpanded}>
          {filesExpanded && renderFiles()}
        </div>
        <section className="space-y-5" aria-label={t('reviewWorkbench.overview')}>
          <h3 className="text-lg font-semibold">{t('reviewWorkbench.overview')}</h3>
          {overview}
        </section>
        {footer}
      </section>
    </div>
  )
}

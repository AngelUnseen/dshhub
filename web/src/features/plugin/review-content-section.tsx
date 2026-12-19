import { useTranslation } from 'react-i18next'
import type { ReviewPluginDetail } from '@/api/types'
import { MarkdownRenderer } from '@/features/skill/markdown-renderer'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { ReviewContentLayout } from '@/features/review/review-content-layout'
import { ReviewPresentationComparison } from '@/features/review/review-presentation-comparison'
import { PluginFileBrowser } from './review-files'
import { PluginReviewFields } from './review-fields'

interface PluginReviewContentSectionProps {
  detail?: ReviewPluginDetail
  /** 审核任务 id：审核文件内容/下载与技能侧共用 `GET /api/web/reviews/{id}/file`。 */
  reviewId?: number
  /** 审核任务自带的简介；版本快照没留简介时的兜底，与技能侧 `skill.summary` 同位。 */
  summary?: string | null
  isLoading?: boolean
  hasError?: boolean
  onRetry?: () => void
}

/**
 * 插件审核页的「内容」块。
 *
 * <p>与技能侧 `ReviewSkillDetailSection` 走同一个 `ReviewContentLayout`：页头（标题 + 绑定版本 +
 * 浏览文件 + 下载包）、简要描述、可展开的包内文件、详细概述、末段。概述来源沿用技能侧那套判断
 * （`overviewSource === 'README'` 时用包内 README 正文），所以两页对「这条概述是哪来的」给出同一个答案。
 *
 * <p>末段与技能页不同是主体的：技能放合规声明，插件放版本事实（包名 / 版本状态 / 构建证据）。
 */
export function PluginReviewContentSection({ detail, reviewId, summary, isLoading, hasError, onRetry }: PluginReviewContentSectionProps) {
  const { t } = useTranslation()

  if (isLoading) return <Card className="h-56 animate-shimmer" />
  if (hasError) return <Card className="space-y-3 p-5 text-sm" role="alert">
    <p className="text-destructive">{t('plugin.review.detailError')}</p>
    {onRetry && <Button data-analytics-id="review.content.retry" size="sm" variant="outline" onClick={onRetry}>{t('reviewWorkbench.retry')}</Button>}
  </Card>
  if (!detail) return null

  const presentation = detail.presentation
  const documentation = detail.documentationPath && detail.documentationContent
    ? { path: detail.documentationPath, content: detail.documentationContent }
    : null
  const overview = presentation?.overview
    ?? (presentation?.overviewSource === 'README' ? detail.documentationContent : null)

  return (
    <ReviewContentLayout
      version={detail.version}
      downloadHref={detail.downloadUrl}
      downloadLabel={t('plugin.review.downloadPackage')}
      summary={presentation?.summary ?? detail.plugin?.summary ?? summary}
      renderFiles={() => <PluginFileBrowser reviewId={reviewId} files={detail.files ?? []} documentation={documentation} />}
      overview={overview
        ? <MarkdownRenderer content={overview} />
        : <p className="text-sm text-muted-foreground">{t('reviewWorkbench.notProvided')}</p>}
      footer={<section className="space-y-3" aria-label={t('plugin.review.versionFacts')}>
        <h3 className="text-lg font-semibold">{t('plugin.review.versionFacts')}</h3>
        <PluginReviewFields details={detail} />
      </section>}
    />
  )
}

/**
 * 插件审核页的「变更」块。
 *
 * <p>与技能侧的 `ReviewSkillChangesSection` 共用同一个对照面板：`comparison` 是同一份契约记录
 * （基线展示三段 + 成员文件增删改），因此技能与插件在「变更」页签上给出同一种版式。
 * 插件没有版本合规快照，面板下不再挂合规差异。
 */
export function PluginReviewChangesSection({ detail, isLoading, hasError, onRetry }: {
  detail?: ReviewPluginDetail
  isLoading?: boolean
  hasError?: boolean
  onRetry?: () => void
}) {
  const { t } = useTranslation()
  if (isLoading) return <Card className="h-40 animate-shimmer" />
  // 与技能侧的 `ReviewSkillChangesSection` 同样的三段：骨架 → 读取失败可重试 → 面板。
  if (hasError) return (
    <Card className="space-y-3 p-5 text-sm" role="alert">
      <p className="text-destructive">{t('plugin.review.detailError')}</p>
      {onRetry && <Button size="sm" variant="outline" onClick={onRetry}>{t('reviewWorkbench.retry')}</Button>}
    </Card>
  )
  if (!detail) return null
  return <ReviewPresentationComparison
    detail={{ comparison: detail.comparison, versions: [], activeVersion: detail.version ?? undefined }} />
}

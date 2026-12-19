import { useMemo, useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { ApiError, buildApiUrl, pluginFilesApi, WEB_API_PREFIX } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { Card } from '@/shared/ui/card'
import { FileTree } from '@/features/skill/file-tree'
import { FilePreviewDialog } from '@/features/skill/file-preview-dialog'
import { MarkdownRenderer } from '@/features/skill/markdown-renderer'
import { canPreviewFile } from '@/features/skill/file-type-utils'
import type { FileTreeNode } from '@/features/skill/file-tree-builder'

/** 与技能侧 `FilePreviewDialog` 的 256 KiB 预览上限同一口径。 */
const MAX_PREVIEW_BYTES = 256 * 1024

interface PluginFileBrowserProps {
  reviewId?: number | null
  /** 包内文件清单由审核详情内联下发（与技能侧 `detail.files` 同位），不再单独请求。 */
  files: components['schemas']['PluginFileResponse'][]
  /** 与技能侧的说明文档同位：包根 README 快照；没有就是「未提供文档」。 */
  documentation: { path: string; content: string } | null
}

/**
 * 审核页的「包内文件」区块。
 *
 * <p>逐段照抄技能侧 `ReviewSkillDetailSection` 的文件区：同一段标题/说明排版、同一个
 * `xl` 双栏栅格（左侧文件树带条目数，右侧说明文档卡）、同一段加载骨架与「读取失败 + 重新加载」，
 * 点击文件同样打开共享的 `FilePreviewDialog`，并共用 `review.file.open` / `review.file.download` /
 * `review.file.close` / `review.file.copy` 语义标记。清单与技能侧一样随详情内联下发，
 * 差异只在数据来源——插件按审核任务 id 读取单文件内容（插件需要区分二进制文件）。
 */
export function PluginFileBrowser({ reviewId, files: packageFiles, documentation }: PluginFileBrowserProps) {
  const { t } = useTranslation()
  const [previewNode, setPreviewNode] = useState<FileTreeNode | null>(null)
  const [previewDialogOpen, setPreviewDialogOpen] = useState(false)
  const url = reviewId != null ? buildApiUrl(`${WEB_API_PREFIX}/reviews/${reviewId}/file`) : ''
  const files = useMemo(() => packageFiles.map((entry, id) => ({
    id, filePath: entry.filePath ?? '', fileSize: entry.fileSize ?? 0,
    contentType: entry.contentType ?? '', sha256: entry.sha256 ?? '',
  })), [packageFiles])
  const entriesByPath = useMemo(() => new Map(packageFiles.map(entry => [entry.filePath ?? '', entry])), [packageFiles])
  const previewEntry = previewNode ? entriesByPath.get(previewNode.path) : undefined
  const previewSize = previewNode?.file?.fileSize ?? 0
  const canPreview = !!previewNode && !!previewEntry && !previewEntry.binary
    && previewSize <= MAX_PREVIEW_BYTES && canPreviewFile(previewNode.name, previewSize).canPreview
  const previewContent = useQuery({
    queryKey: ['reviews', reviewId, 'file', previewNode?.path],
    enabled: reviewId != null && previewDialogOpen && canPreview,
    queryFn: async ({ signal }) => {
      if (reviewId == null) throw new ApiError('Review id is unavailable', 0)
      const content = await pluginFilesApi.reviewContent(reviewId, previewNode?.path ?? '', { signal })
      if (content.kind === 'text') return content.text
      throw new Error('Binary file cannot be previewed')
    },
    retry: false,
    gcTime: 0,
    refetchOnWindowFocus: false,
  })
  const handleDownloadFile = () => {
    if (!previewNode || reviewId == null) return
    const link = document.createElement('a')
    link.href = `${url}?path=${encodeURIComponent(previewNode.path)}`
    link.download = previewNode.name
    document.body.appendChild(link)
    link.click()
    link.remove()
  }

  return <>
    <section className="space-y-4 rounded-lg border border-border/60 p-4" aria-label={t('plugin.review.files.title')}>
      <div><h3 className="text-base font-semibold">{t('plugin.review.files.title')}</h3><p className="mt-1 text-xs leading-5 text-muted-foreground">{t('plugin.review.files.notice')}</p></div>
      {reviewId == null ? <p className="text-sm text-muted-foreground">{t('plugin.review.files.pending')}</p>
        : <div className="grid min-w-0 gap-3 xl:grid-cols-[minmax(160px,200px)_minmax(0,1fr)]">
          <Card className="min-w-0 p-3">
            <h3 className="mb-2 text-sm font-semibold">{t('fileTree.title')} <span className="font-normal text-muted-foreground">{files.length}</span></h3>
            {files.length > 0 ? (
              <div className="max-h-[620px] overflow-auto">
                <FileTree analyticsId="review.file.open" files={files} onFileClick={(node) => { setPreviewNode(node); setPreviewDialogOpen(true) }} bare compact
                  directorySummary={(count, size) => t('plugin.review.files.folderSummary', { count, size })} />
              </div>
            ) : <p className="text-sm text-muted-foreground">{t('skillDetail.noFiles')}</p>}
          </Card>
          <Card className="min-w-0 p-4">
            <h3 className="mb-3 text-sm font-semibold">{t('plugin.review.documentationTitle')}</h3>
            {documentation ? (
              <div className="min-w-0">
                <p className="mb-3 break-all font-mono text-xs text-muted-foreground">{documentation.path}</p>
                <MarkdownRenderer content={documentation.content} />
              </div>
            ) : <p className="text-sm text-muted-foreground">{t('review.noDocumentation')}</p>}
          </Card>
        </div>}
    </section>
    <FilePreviewDialog closeAnalyticsId="review.file.close" downloadAnalyticsId="review.file.download"
      open={previewDialogOpen}
      onOpenChange={setPreviewDialogOpen}
      node={previewNode}
      content={typeof previewContent.data === 'string' ? previewContent.data : null}
      isLoading={previewContent.isLoading}
      error={previewContent.error}
      onDownload={handleDownloadFile}
      maxPreviewBytes={MAX_PREVIEW_BYTES} copyAnalyticsId="review.file.copy"
    />
  </>
}

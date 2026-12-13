import { useMemo, useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { buildApiUrl, WEB_API_PREFIX } from '@/api/client'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { FileTree } from '@/features/skill/file-tree'
import { FilePreviewDialog } from '@/features/skill/file-preview-dialog'
import { MarkdownRenderer } from '@/features/skill/markdown-renderer'
import { canPreviewFile } from '@/features/skill/file-type-utils'
import type { FileTreeNode } from '@/features/skill/file-tree-builder'
import { resolvePluginError } from './plugin-error-codes'

interface StagedEntry {
  path: string
  size: number
  binary: boolean
  sensitive: boolean
}

interface StagedListing {
  /** 包（或构建后=产物）的 sha512；源码树受理的版本在构建完成前为 null。 */
  sha512: string | null
  /**
   * 内容指纹：`sha256:` 前缀，按 `path:sha256` 排序派生，与技能侧同算法。
   *
   * 文件内容缓存的 queryKey 用它而不是 `sha512`：服务端构建每次都会重写整包字节，
   * 用 `sha512` 会让同一份源码的缓存无端失效。历史版本（无逐文件行）为 null，回退到 sha512。
   */
  fingerprint?: string | null
  limits: { maxTextBytes: number }
  entries: StagedEntry[]
}

/** 与技能侧 `FilePreviewDialog` 的 256 KiB 预览上限同一口径。 */
const MAX_PREVIEW_BYTES = 256 * 1024

class StagedReadError extends Error {
  constructor(readonly status: number, readonly errorCode?: string) {
    super(String(status))
  }
}

async function readStaged(url: string, signal: AbortSignal) {
  const response = await fetch(url, { signal, cache: 'no-store' })
  if (!response.ok) {
    const error = await response.json().catch(() => null) as { errorCode?: string } | null
    throw new StagedReadError(response.status, error?.errorCode)
  }
  return response
}

function errorKey(error: unknown) {
  if (!(error instanceof StagedReadError)) return 'plugin.review.files.error'
  if (error.status === 409) return 'plugin.review.files.mismatch'
  if (error.errorCode === 'PLUGIN_ARCHIVE_LIMIT_EXCEEDED') return 'plugin.review.files.limitExceeded'
  if (error.status === 410) return 'plugin.review.files.purged'
  return error.errorCode ? resolvePluginError(error.errorCode).i18nKey : 'plugin.review.files.error'
}

interface PluginFileBrowserProps {
  versionId?: number | null
  /** 与技能侧的说明文档同位：包根 README 快照；没有就是「未提供文档」。 */
  documentation: { path: string; content: string } | null
}

/**
 * 审核页的「包内文件」区块。
 *
 * <p>逐段照抄技能侧 `ReviewSkillDetailSection` 的文件区：同一段标题/说明排版、同一个
 * `xl` 双栏栅格（左侧文件树带条目数，右侧说明文档卡）、同一段加载骨架与「读取失败 + 重新加载」，
 * 点击文件同样打开共享的 `FilePreviewDialog`，并共用 `review.file.open` / `review.file.download` /
 * `review.file.close` / `review.file.copy` 语义标记。差异只在数据来源——插件读的是按版本 id
 * 寻址的暂存包清单与单文件内容。
 */
export function PluginFileBrowser({ versionId, documentation }: PluginFileBrowserProps) {
  const { t } = useTranslation()
  const [previewNode, setPreviewNode] = useState<FileTreeNode | null>(null)
  const [previewDialogOpen, setPreviewDialogOpen] = useState(false)
  const url = buildApiUrl(`${WEB_API_PREFIX}/plugins/versions/${versionId}/files`)
  const listing = useQuery({
    queryKey: ['plugin-review-files', versionId],
    enabled: versionId != null,
    queryFn: async ({ signal }) => (await readStaged(url, signal)).json() as Promise<StagedListing>,
    retry: false,
    gcTime: 0,
  })
  const entries = listing.data?.entries
  const files = useMemo(() => (entries ?? []).map((entry, id) => ({
    id, filePath: entry.path, fileSize: entry.size, contentType: '', sha256: '',
  })), [entries])
  const entriesByPath = useMemo(() => new Map(entries?.map(entry => [entry.path, entry])), [entries])
  const previewSize = previewNode?.file?.fileSize ?? 0
  const canPreview = !!previewNode && previewSize <= MAX_PREVIEW_BYTES
    && canPreviewFile(previewNode.name, previewSize).canPreview
  const previewContent = useQuery({
    // 指纹优先、sha512 兜底：缓存键必须跟着「内容」走，而不是跟着「这次打包的字节」走。
    queryKey: ['plugin-review-file-content', versionId,
      listing.data?.fingerprint ?? listing.data?.sha512, previewNode?.path],
    enabled: listing.isSuccess && previewDialogOpen && canPreview,
    queryFn: async ({ signal }) => {
      const response = await readStaged(`${url}/content?path=${encodeURIComponent(previewNode?.path ?? '')}`, signal)
      const mediaType = response.headers.get('content-type')?.split(';')[0].trim()
      if (mediaType === 'text/plain') return response.text()
      if (mediaType === 'application/json') {
        const metadata = await response.json() as { binary?: boolean }
        throw new StagedReadError(metadata.binary === true ? 415 : 500)
      }
      throw new StagedReadError(500)
    },
    retry: false,
    gcTime: 0,
    refetchOnWindowFocus: false,
  })
  const handleDownloadFile = () => {
    if (!previewNode || versionId == null) return
    const link = document.createElement('a')
    link.href = `${url}/download?path=${encodeURIComponent(previewNode.path)}`
    link.download = previewNode.name
    document.body.appendChild(link)
    link.click()
    link.remove()
  }

  return <>
    <section className="space-y-4 rounded-lg border border-border/60 p-4" aria-label={t('plugin.review.files.title')}>
      <div><h3 className="text-base font-semibold">{t('plugin.review.files.title')}</h3><p className="mt-1 text-xs leading-5 text-muted-foreground">{t('plugin.review.files.notice')}</p></div>
      {versionId == null ? <p className="text-sm text-muted-foreground">{t('plugin.review.files.pending')}</p>
        : listing.isError ? <div className="space-y-2 text-sm text-muted-foreground">
          <p role="alert" className="text-destructive">{t(errorKey(listing.error))}</p>
          <Button data-analytics-id="review.content.retry" variant="outline" size="sm" onClick={() => void listing.refetch()}>{t('reviewWorkbench.retry')}</Button>
        </div>
        : listing.isPending ? <div className="h-24 animate-shimmer rounded-lg" role="status" aria-label={t('plugin.review.files.loading')} />
        : <div className="grid min-w-0 gap-3 xl:grid-cols-[minmax(160px,200px)_minmax(0,1fr)]">
          <Card className="min-w-0 p-3">
            <h3 className="mb-2 text-sm font-semibold">{t('fileTree.title')} <span className="font-normal text-muted-foreground">{files.length}</span></h3>
            {files.length > 0 ? (
              <div className="max-h-[620px] overflow-auto">
                <FileTree analyticsId="review.file.open" files={files} onFileClick={(node) => { setPreviewNode(node); setPreviewDialogOpen(true) }} bare compact
                  fileBadge={path => entriesByPath.get(path)?.sensitive ? t('plugin.review.files.sensitive') : undefined}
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

import { useMemo, useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { buildApiUrl, WEB_API_PREFIX } from '@/api/client'
import { Button, buttonVariants } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { FileTree } from '@/features/skill/file-tree'
import { formatFileSize } from '@/features/skill/file-tree-node'
import { CodeRenderer } from '@/features/skill/code-renderer'
import { canPreviewFile, getFileTypeLabel, getLanguageForHighlight } from '@/features/skill/file-type-utils'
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

export function PluginFileBrowser({ versionId }: { versionId?: number | null }) {
  const { t } = useTranslation()
  const [selectedPath, setSelectedPath] = useState<string>()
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
  const selected = selectedPath == null ? undefined : entriesByPath.get(selectedPath)
  const limit = listing.data?.limits.maxTextBytes ?? 0
  const tooLarge = selected != null && selected.size > limit
  const query = new URLSearchParams({ path: selected?.path ?? '' })
  const canPreview = selected != null && !selected.binary && !tooLarge && canPreviewFile(selected.path, selected.size).canPreview
  const content = useQuery({
    // 指纹优先、sha512 兜底：缓存键必须跟着「内容」走，而不是跟着「这次打包的字节」走。
    queryKey: ['plugin-review-file-content', versionId,
      listing.data?.fingerprint ?? listing.data?.sha512, selected?.path],
    enabled: !listing.isError && (canPreview || selected?.binary === true),
    queryFn: async ({ signal }) => {
      const response = await readStaged(`${url}/content?${query}`, signal)
      const mediaType = response.headers.get('content-type')?.split(';')[0].trim()
      if (mediaType === 'text/plain') return { text: await response.text() }
      if (mediaType === 'application/json') {
        const metadata = await response.json() as { binary?: boolean; detectedType?: string }
        if (metadata.binary === true) return { binary: true, detectedType: metadata.detectedType }
      }
      throw new Error('Unexpected staged file response')
    },
    retry: false,
    gcTime: 0,
    refetchOnWindowFocus: false,
  })

  return <Card className="space-y-4 p-4">
    <div className="sticky top-0 z-10 space-y-1 bg-card py-2">
      <h2 className="text-base font-semibold">{t('plugin.review.files.title')}</h2>
      <p role="note" className="text-sm text-muted-foreground">{t('plugin.review.files.notice')}</p>
    </div>
    {versionId == null ? <p className="text-sm">{t('plugin.review.files.pending')}</p>
      : listing.isError ? <div className="space-y-2">
        <p role="alert" className="text-sm">{t(errorKey(listing.error))}</p>
        <Button variant="outline" size="sm" onClick={() => void listing.refetch()}>{t('plugin.review.files.retry')}</Button>
      </div>
      : listing.isPending ? <p role="status" className="text-sm">{t('plugin.review.files.loading')}</p>
      : files.length === 0 ? <p className="text-sm">{t('plugin.review.files.empty')}</p>
      : <div className="grid gap-4 lg:grid-cols-[minmax(14rem,1fr)_minmax(0,2fr)]">
        <div className="max-h-[32rem] overflow-auto rounded-lg border">
          <FileTree files={files} onFileClick={node => setSelectedPath(node.path)} bare compact
            fileBadge={path => entriesByPath.get(path)?.sensitive ? t('plugin.review.files.sensitive') : undefined}
            directorySummary={(count, size) => t('plugin.review.files.folderSummary', { count, size })} />
        </div>
        <div className="min-w-0 space-y-3">
          {!selected ? <p className="text-sm text-muted-foreground">{t('plugin.review.files.chooseFile')}</p> : <>
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="min-w-0 break-all text-sm font-medium">{selected.path.split('/').at(-1)}</div>
              <a className={buttonVariants({ variant: 'outline', size: 'sm' })} href={`${url}/download?${query}`} download>{t('plugin.review.files.download')}</a>
            </div>
            {selected.sensitive && <p className="text-sm text-muted-foreground">{t('plugin.review.files.sensitive')}</p>}
            {tooLarge || (content.error instanceof StagedReadError && content.error.status === 413)
              ? <p className="text-sm">{t('plugin.review.files.tooLarge', { size: formatFileSize(selected.size), limit: formatFileSize(limit) })}</p>
              : content.isError ? <p role="alert" className="text-sm">{t(errorKey(content.error))}</p>
              : content.isFetching ? <p role="status" className="text-sm">{t('plugin.review.files.loading')}</p>
              : selected.binary || content.data?.binary || !canPreview
                ? <p className="text-sm">{t('plugin.review.files.binary', {
                  type: content.data?.detectedType ?? getFileTypeLabel(selected.path), size: formatFileSize(selected.size),
                })}</p>
                : content.data?.text != null && <CodeRenderer code={content.data.text} language={getLanguageForHighlight(selected.path)} />}
          </>}
        </div>
      </div>}
  </Card>
}

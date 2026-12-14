import { useCallback, useEffect, useId, useRef, useState, type DragEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { useDropzone, type FileRejection } from 'react-dropzone'
import { AlertCircle, CheckCircle2, FileArchive, Loader2, Upload } from 'lucide-react'
import { Button } from '@/shared/ui/button'
import { cn } from '@/shared/lib/utils'

/**
 * 插件包上传区：**只收已构建的包文件，不提供「选文件夹」**。
 *
 * <p>与技能页的 `UploadZone` 是同族但不同契约，所以刻意是两个组件：
 *
 * <ul>
 *   <li>技能包本身就是文件夹（SKILL.md 写在目录里，没有构建步骤），选文件夹是对的动作；</li>
 *   <li>插件包要求提交**构建产物**，而「选文件夹」必然把 lockfile、`src/`、`test/` 一起打进去，
 *       平台按 lockfile 判定源码树并当场 400。与其让人先传一次几 MB 再读一句拒绝，
 *       不如根本没有这个入口。</li>
 * </ul>
 *
 * <p>只接收 `.tgz` / `.tar.gz`：那正是 `npm pack` 的输出，也是作者手上现成的产物。
 * `.zip` 不再接受——服务端按字节头把它拒成 `PLUGIN_PACKAGE_TGZ_REQUIRED`，
 * 页面先在本地拦住同一个结论，省掉一次无意义的上传。
 */

/** 文件名判据就是唯一判据：`.tgz` 的 MIME 在浏览器里不稳定，按字节头认是服务端的事。 */
const PACKAGE_EXTENSIONS = ['.tgz', '.tar.gz']

export function isPluginPackageFileName(name: string): boolean {
  const lower = name.toLowerCase()
  return PACKAGE_EXTENSIONS.some((extension) => lower.endsWith(extension))
}

interface PluginPackageUploadZoneProps {
  analyticsId?: string
  onFileSelect: (file: File) => void
  selectedFile?: File | null
  previewStatus?: 'idle' | 'reading' | 'ready' | 'error'
  previewError?: string
  /** 预检失败但调用方没给出具体文案时的兜底键。 */
  previewErrorFallbackKey?: string
  /** 调用方的包要求说明；缺省用插件侧默认一句。 */
  formatHint?: string
  onRemove?: () => void
  replaceActionId?: string
  disabled?: boolean
}

/** One package picker; selection and publication remain separate steps. */
export function PluginPackageUploadZone({
  onFileSelect,
  selectedFile,
  previewStatus = 'idle',
  previewError,
  previewErrorFallbackKey = 'plugin.submit.preview.failed',
  formatHint,
  onRemove,
  replaceActionId,
  analyticsId,
  disabled = false,
}: PluginPackageUploadZoneProps) {
  const { t } = useTranslation()
  const hintId = useId()
  const errorId = useId()
  const [selectionError, setSelectionError] = useState<string | null>(null)
  const unavailable = disabled
  const unavailableRef = useRef(unavailable)
  const mountedRef = useRef(true)
  unavailableRef.current = unavailable

  useEffect(() => {
    mountedRef.current = true
    return () => { mountedRef.current = false }
  }, [])

  useEffect(() => { setSelectionError(null) }, [selectedFile])

  const onDrop = useCallback((acceptedFiles: File[], rejectedFiles: FileRejection[]) => {
    if (!mountedRef.current || unavailableRef.current) return
    // 整份选择要么全收要么全拒：静默发第一个文件，作者会以为发的是自己刚拖的那一份。
    if (acceptedFiles.length + rejectedFiles.length > 1) {
      setSelectionError('plugin.submit.upload.errors.singleFile')
    } else if (rejectedFiles.length) {
      setSelectionError('plugin.submit.upload.errors.packageRequired')
    } else if (acceptedFiles.length === 1) {
      setSelectionError(null)
      onFileSelect(acceptedFiles[0])
    } else {
      setSelectionError('plugin.submit.upload.errors.emptySelection')
    }
  }, [onFileSelect])

  const { getRootProps, getInputProps, isDragActive, open } = useDropzone({
    onDrop,
    // 不设 `accept`：react-dropzone 会按 MIME 校验，而 `.tgz` 常被报成
    // application/octet-stream 甚至空字符串，按 MIME 判会把正确产物挡在门外。
    // 文件名的后缀过滤放在 validator 里，字节层面由服务端按 magic bytes 认。
    validator: file => isPluginPackageFileName(file.name)
      ? null
      : { code: 'file-invalid-type', message: 'package-required' },
    maxFiles: 1,
    multiple: false,
    disabled: unavailable,
    // A native full-surface button supplies click and keyboard interaction; the visible
    // action button is a separate control, not a nested ARIA button.
    noClick: true,
    noKeyboard: true,
  })

  // 语义标记沿用 `skill.package.remove`：插件页此前用的就是共享 `UploadZone`，它挂的是这个 id。
  // 改名会动到 `docs/frontend-analytics-manifest.json` 的已发布口径，那是独立的一次决定，
  // 不该顺手夹在「换上传组件」里。

  const rejectDirectoryDrop = (event: DragEvent<HTMLElement>) => {
    if (unavailableRef.current) return
    const hasDirectory = Array.from(event.dataTransfer.items ?? [])
      .some(item => item.webkitGetAsEntry?.()?.isDirectory)
    if (hasDirectory) {
      event.preventDefault()
      event.stopPropagation()
      setSelectionError('plugin.submit.upload.errors.folderNotSupported')
    }
  }

  const showError = selectionError
    ? t(selectionError)
    : previewStatus === 'error' ? (previewError || t(previewErrorFallbackKey)) : undefined
  const inlinePreviewError = !!selectedFile && !!showError && previewStatus === 'error' && !selectionError
  const dragging = isDragActive && selectionError !== 'plugin.submit.upload.errors.folderNotSupported'
  const reading = previewStatus === 'reading'
  const status = t(previewStatus === 'reading'
    ? 'publish.readingPackage'
    : previewStatus === 'ready' ? 'publish.packageParsed' : 'publish.packagePreviewFailed')
  const visibleStatus = reading || previewStatus === 'ready' ? status : inlinePreviewError ? showError : undefined

  return (
    <div className="space-y-3">
      <div
        {...getRootProps({ onDrop: rejectDirectoryDrop })}
        data-analytics-id={unavailable ? undefined : analyticsId}
        data-analytics-event={!unavailable && analyticsId ? 'click+keydown+drop' : undefined}
        aria-busy={reading}
        className={cn(
          'relative rounded-xl border bg-background transition-colors',
          dragging ? 'border-primary bg-primary/5' : 'border-border',
          showError && 'border-destructive/60',
          unavailable && 'opacity-60',
        )}
      >
        <input
          {...getInputProps({ accept: PACKAGE_EXTENSIONS.join(',') })}
          data-analytics-id={unavailable ? undefined : analyticsId}
          disabled={unavailable}
        />
        {!selectedFile && <button
          type="button"
          aria-label={t('plugin.submit.upload.dragHint')}
          aria-describedby={showError ? errorId : selectedFile ? undefined : hintId}
          disabled={unavailable}
          onClick={open}
          className="absolute inset-0 rounded-xl focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-offset-2 disabled:cursor-not-allowed"
        />}
        {selectedFile ? (
          <div className="pointer-events-none flex items-start gap-4 p-5 sm:p-6">
            <div className="flex h-14 w-12 shrink-0 items-center justify-center rounded-lg border bg-muted/30 text-muted-foreground"><FileArchive className="h-6 w-6" aria-hidden="true" /></div>
            <div className="min-w-0 flex-1 space-y-2">
              <p className="break-all text-sm font-medium sm:text-base">{selectedFile.name}</p>
              <p className="text-xs text-muted-foreground">{(selectedFile.size / 1024).toFixed(1)} KB</p>
              <div className="flex flex-wrap items-center justify-between gap-x-4 gap-y-2">
                <p id={inlinePreviewError ? errorId : undefined} role={inlinePreviewError ? 'alert' : 'status'} className={cn('flex min-w-0 items-center gap-2 text-xs text-muted-foreground', previewStatus === 'ready' && 'text-emerald-700 dark:text-emerald-400', inlinePreviewError && 'text-destructive')}>
                  {reading ? <Loader2 className="h-4 w-4 shrink-0 animate-spin motion-reduce:animate-none" aria-hidden="true" /> : previewStatus === 'ready' ? <CheckCircle2 className="h-4 w-4 shrink-0" aria-hidden="true" /> : previewStatus === 'error' ? <AlertCircle className="h-4 w-4 shrink-0" aria-hidden="true" /> : null}
                  {visibleStatus}
                </p>
                <div className="pointer-events-auto relative z-10 flex flex-wrap items-center gap-2">
                  <Button id={replaceActionId} aria-describedby={showError ? errorId : undefined} type="button" variant="ghost" size="sm" disabled={unavailable} onClick={open}>{t('publish.replacePackage')}</Button>
                  {onRemove && <Button data-analytics-id="skill.package.remove" type="button" variant="ghost" size="sm" disabled={unavailable} onClick={() => { setSelectionError(null); onRemove() }}>{t('publish.removeSelectedFile')}</Button>}
                </div>
              </div>
            </div>
          </div>
        ) : (
          <div className="pointer-events-none flex min-h-[260px] flex-col items-center justify-center gap-3 px-5 py-6 text-center sm:px-8">
            <div className="flex h-12 w-12 items-center justify-center rounded-xl bg-muted/70 text-muted-foreground"><Upload className="h-6 w-6" aria-hidden="true" /></div>
            <p className="text-lg font-semibold">{t(dragging ? 'plugin.submit.upload.dropHint' : 'plugin.submit.upload.dragHint')}</p>
            <p id={hintId} className="text-sm text-muted-foreground">{formatHint ?? t('plugin.submit.upload.formatHint')}</p>
            <div className="pointer-events-auto relative z-10 mt-1 flex flex-wrap items-center justify-center gap-x-3 gap-y-1">
              <Button type="button" className="h-10" disabled={unavailable} onClick={open}>{t('plugin.submit.upload.selectFile')}</Button>
            </div>
          </div>
        )}
        {reading && <div role="progressbar" aria-label={status} className="mx-5 mb-3 h-0.5 overflow-hidden rounded-full bg-muted sm:mx-6"><div className="h-full w-1/3 bg-muted-foreground/60" /></div>}
      </div>
      {showError && !inlinePreviewError && <p id={errorId} role="alert" className="text-sm text-destructive">{showError}</p>}
    </div>
  )
}

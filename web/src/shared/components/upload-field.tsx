import { useId, useRef, useState, type DragEvent } from 'react'
import { AlertCircle, CheckCircle2, Upload } from 'lucide-react'
import { Button } from '@/shared/ui/button'
import { cn } from '@/shared/lib/utils'

export interface UploadFieldProps {
  /** Id of the underlying file input, so a sibling `<Label htmlFor>` still labels the field. */
  id: string
  accept?: string
  file: File | null
  /** Empty-state headline, e.g. 「把安装包拖到这里」. */
  title: string
  /** Requirement line: formats and limits; also the description while nothing is selected. */
  description: string
  /** Caller-formatted details for the selected file (size, count, parse result). */
  fileMeta?: string
  actionLabel: string
  removeLabel?: string
  /** Field-level problem; replaces the meta line and turns the action into a retry. */
  error?: string
  /** Marks the input required for assistive tech; the visible asterisk stays with the caller's label. */
  required?: boolean
  disabled?: boolean
  className?: string
  analyticsId?: string
  onSelect: (file: File) => void
  onRemove?: () => void
}

/**
 * 单个文件的选择区，对应设计系统的 UploadField 上传区契约
 * （`design-system/dshhub/components/index.json` → `upload-field`）。
 *
 * 只负责「选一个文件」的外观与交互；校验、上传和业务状态由调用方持有。
 * 虚线容器 + 左侧图标 + 标题/说明 + 右侧动作；拖拽只改描边与底色，不改高度。
 */
export function UploadField({
  id,
  accept,
  file,
  title,
  description,
  fileMeta,
  actionLabel,
  removeLabel,
  error,
  required = false,
  disabled = false,
  className,
  analyticsId,
  onSelect,
  onRemove,
}: UploadFieldProps) {
  const inputRef = useRef<HTMLInputElement>(null)
  const messageId = useId()
  const [dragging, setDragging] = useState(false)
  // 已选到文件后动作变成「移除」；出错时改成重新选择，所以仍走文件对话框。
  const removing = Boolean(file) && !error && Boolean(onRemove)
  const message = error ?? (file ? fileMeta ?? description : description)

  const openPicker = () => {
    if (disabled) return
    inputRef.current?.click()
  }

  const handleDrop = (event: DragEvent<HTMLDivElement>) => {
    setDragging(false)
    if (disabled) return
    event.preventDefault()
    const dropped = event.dataTransfer.files?.[0]
    if (dropped && acceptsFile(dropped, accept)) onSelect(dropped)
  }

  const handleDragOver = (event: DragEvent<HTMLDivElement>) => {
    if (disabled) return
    event.preventDefault()
    setDragging(true)
  }

  return (
    <div
      className={cn(
        'flex flex-wrap items-center gap-3 rounded-[var(--control-lg-radius)] border border-dashed px-4 py-3 transition-colors',
        // 底色取 sunken（--sh-bg-sunken）：亮色用 secondary 半透明，暗色压到页面以下。
        error
          ? 'border-destructive bg-background'
          : dragging
            ? 'border-foreground/25 bg-background'
            : 'border-border bg-secondary/50 hover:border-foreground/25 hover:bg-background dark:bg-black/20 dark:hover:bg-card',
        disabled && 'pointer-events-none opacity-60',
        className,
      )}
      onDragOver={handleDragOver}
      onDragLeave={() => setDragging(false)}
      onDrop={handleDrop}
    >
      <input
        ref={inputRef}
        id={id}
        type="file"
        accept={accept}
        className="sr-only"
        tabIndex={-1}
        required={required}
        disabled={disabled}
        onChange={(event) => {
          const picked = event.target.files?.[0]
          // 清空 value，重新选择同一个文件时仍会触发 change。
          event.target.value = ''
          if (picked) onSelect(picked)
        }}
      />

      <span
        aria-hidden="true"
        className={cn(
          'grid h-9 w-9 flex-none place-items-center rounded-[var(--control-radius)]',
          error ? 'bg-destructive/10 text-destructive' : 'bg-accent text-foreground',
        )}
      >
        {error ? (
          <AlertCircle className="h-4 w-4" />
        ) : file ? (
          <CheckCircle2 className="h-4 w-4" />
        ) : (
          <Upload className="h-4 w-4" />
        )}
      </span>

      <div className="flex min-w-0 flex-1 flex-col gap-0.5">
        <span className="truncate text-sm font-medium leading-[22px]">{file ? file.name : title}</span>
        <span
          id={messageId}
          role={error ? 'alert' : undefined}
          className={cn('truncate text-xs leading-4', error ? 'text-destructive' : 'text-muted-foreground')}
          title={message}
        >
          {message}
        </span>
      </div>

      <div className="ml-auto flex-none max-sm:ml-0 max-sm:w-full">
        <Button
          type="button"
          size="sm"
          variant={removing ? 'ghost' : 'outline'}
          className="max-sm:w-full"
          disabled={disabled}
          aria-describedby={messageId}
          data-analytics-id={analyticsId}
          onClick={removing ? onRemove : openPicker}
        >
          {removing ? removeLabel ?? actionLabel : actionLabel}
        </Button>
      </div>
    </div>
  )
}

/** 与原生 `accept` 同义的宽松匹配：后缀优先，其次 MIME 通配。 */
export function acceptsFile(file: File, accept?: string): boolean {
  const tokens = (accept ?? '')
    .split(',')
    .map((token) => token.trim().toLowerCase())
    .filter(Boolean)
  if (!tokens.length) return true
  const name = file.name.toLowerCase()
  const type = file.type.toLowerCase()
  return tokens.some((token) => {
    if (token.startsWith('.')) return name.endsWith(token)
    if (token.endsWith('/*')) return type.startsWith(token.slice(0, -1))
    return type === token
  })
}

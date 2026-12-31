import { createContext, useContext, useMemo, useState, type ReactNode } from 'react'
import { ChevronLeft, ChevronRight, FileText, RotateCcw, ZoomIn, ZoomOut } from 'lucide-react'
import { buildApiUrl } from '@/api/client'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogTitle } from '@/shared/ui/dialog'
import type { ChatTurn, Entry, Schema } from './api'
import { DownloadLink, useLabels } from './common'

type Item = Schema['DshAttachmentItem']
type Ref = NonNullable<Entry['attachments']>[number]
const image = (item: Item) => ['image/png', 'image/jpeg', 'image/webp'].includes(item.mediaType ?? '')
const url = (path: string, entryPath: string) =>
  buildApiUrl(path + '/attachments/preview?' + new URLSearchParams({ entryPath }))

const Files = createContext<{
  path: string
  index: Map<string, Item>
  resolve: (file: Ref) => string | null | undefined
  unlinked: Item[]
  missing: boolean
  show: (key: string) => void
} | null>(null)

export function AttachmentProvider({ path, stream, turns, children }: {
  path: string
  stream?: Schema['DshEventStreamResponse']
  turns?: ChatTurn[]
  children: ReactNode
}) {
  const [selected, show] = useState('')
  const value = useMemo(() => {
    const index = new Map<string, Item>()
    const byId = new Map<string, string | null>()
    for (const item of stream?.attachments ?? []) {
      const entry = item.entryPath
      if (!entry) continue
      index.set(entry, item)
      const digest = /^media\/sha256:([a-f0-9]{64})\.[^/.]+$/i.exec(entry)?.[1]
        ?? /^files\/[^/]+\/([a-f0-9]{64})\/[^/]+$/i.exec(entry)?.[1]
      if (digest) {
        const id = 'sha256:' + digest.toLowerCase()
        // Multiple entries with the same digest cannot uniquely identify an archive path.
        byId.set(id, byId.has(id) ? null : entry)
      }
    }
    const resolve = (file: Ref) => file.entryPath ?? byId.get(file.attachmentId?.toLowerCase() ?? '')
    const used = new Set(turns?.flatMap(turn => turn.records.filter(row =>
      ['user', 'assistant', 'tool'].includes(row.type) && !row.compactedBy).flatMap(row =>
      row.attachments?.map(resolve) ?? [])))
    const unlinked = [...index.values()].filter(file => !used.has(file.entryPath))
    return { path, index, resolve, unlinked, missing: !!stream?.attachmentsMissing, show }
  }, [path, stream, turns])
  return <Files.Provider value={value}>
    {children}
    {selected && value.index.has(selected) &&
      <Gallery selected={selected} items={[...value.index.values()].filter(image)} path={path} show={show} />}
  </Files.Provider>
}

export function UnlinkedFiles() {
  const files = useContext(Files)
  const t = useLabels()
  const [open, setOpen] = useState(false)
  if (!files) return null
  return <>
    {files.missing && <p className="py-2 text-sm text-muted-foreground">{t('missingFiles')}</p>}
    {!!files.unlinked.length && <details className="my-3 border-t py-3" onToggle={e => setOpen(e.currentTarget.open)}>
      <summary className="cursor-pointer text-sm">{t('unlinkedFiles')} ({files.unlinked.length})</summary>
      {open && files.unlinked.map(item => <Attachment key={item.entryPath} file={item} metadata />)}
    </details>}
  </>
}

export function Attachment({ file, metadata, compactImage }: { file: Ref; metadata?: boolean; compactImage?: boolean }) {
  const files = useContext(Files)
  const t = useLabels()
  const key = files?.resolve(file)
  const item = key && files?.index.get(key)
  const name = file.name || (item && item.fileName) || (compactImage ? item && item.mediaType : key) || file.mediaType || t('unrecorded')
  if (!files || !key || !item) return <div className="break-all rounded-lg border p-2 text-xs">
    {name} · {t(key || (key !== null && file.attachmentId) ? 'missingFile' : 'unresolvedFile')}
  </div>
  if (compactImage && image(item)) {
    return <Preview key={key} src={url(files.path, key)} name={name} open={() => files.show(key)} />
  }
  return <div className="my-1 w-fit max-w-full rounded-xl border bg-background p-2 text-foreground">
    {image(item) && <Preview key={key} src={url(files.path, key)} name={name} open={() => files.show(key)} />}
    <div className="flex items-center gap-2 text-xs">
      <FileText size={15} className="shrink-0" />
      <span className="min-w-0 truncate" title={name}>{name}</span>
      {item.sizeBytes != null && <span className="whitespace-nowrap text-muted-foreground">
        {item.sizeBytes < 1024 ? item.sizeBytes + ' B' : +(item.sizeBytes / 1024).toFixed(1) + ' KB'}
      </span>}
      <DownloadLink path={files.path} entry={key} />
    </div>
    {metadata && <div className="break-all text-xs text-muted-foreground">{item.mediaType} · {key}</div>}
  </div>
}

function Preview({ src, name, open }: { src: string; name: string; open?: () => void }) {
  const t = useLabels()
  const [failed, setFailed] = useState(false)
  if (failed) return <Button variant="outline" size="sm" onClick={() => setFailed(false)}>
    {t('previewFailed')} · {t('retry')}
  </Button>
  const picture = <img alt={name} src={src} loading={open ? 'lazy' : 'eager'} decoding="async"
    onError={() => setFailed(true)} draggable={false}
    className={open ? 'max-h-56 max-w-full rounded-lg object-contain' : 'max-h-full max-w-full object-contain'} />
  return open ? <button className="mb-2 block max-w-full cursor-zoom-in rounded-lg focus-visible:ring-2 focus-visible:ring-ring" onClick={open}>{picture}</button> : picture
}

function Gallery({ items, selected, path, show }: {
  items: Item[]; selected: string; path: string; show: (entry: string) => void
}) {
  const t = useLabels()
  const index = items.findIndex(item => item.entryPath === selected)
  const [view, setView] = useState({ scale: 1, x: 0, y: 0 })
  const zoom = (factor: number) => setView(old => ({ ...old, scale: Math.min(8, Math.max(0.25, old.scale * factor)) }))
  function move(step: number) {
    setView({ scale: 1, x: 0, y: 0 })
    show(items[(index + step + items.length) % items.length]?.entryPath ?? '')
  }
  const name = items[index]?.fileName || selected
  return <Dialog open onOpenChange={open => { if (!open) show('') }}>
    <DialogContent className="w-[94vw] max-w-6xl" aria-describedby={undefined} onKeyDown={event => {
      if (event.key === 'ArrowLeft') move(-1)
      if (event.key === 'ArrowRight') move(1)
    }}>
      <DialogTitle className="truncate pr-8">{name}</DialogTitle>
      <div className="flex h-[68vh] touch-none items-center justify-center overflow-hidden bg-muted"
        onPointerDown={e => { if (!(e.target as Element).closest('button')) e.currentTarget.setPointerCapture(e.pointerId) }}
        onPointerMove={e => {
          if (e.currentTarget.hasPointerCapture(e.pointerId)) {
            const { movementX, movementY } = e
            setView(old => ({ ...old, x: old.x + movementX, y: old.y + movementY }))
          }
        }}>
        <div className="flex h-full w-full cursor-grab items-center justify-center"
          style={{ transform: 'translate(' + view.x + 'px,' + view.y + 'px) scale(' + view.scale + ')' }}>
          <Preview key={selected} src={url(path, selected)} name={name} />
        </div>
      </div>
      <div className="flex flex-wrap items-center justify-center gap-2">
        <Button size="sm" variant="ghost" aria-label={t('previousImage')} onClick={() => move(-1)}><ChevronLeft /></Button>
        <span className="text-xs">{index + 1} / {items.length}</span>
        <Button size="sm" variant="ghost" aria-label={t('nextImage')} onClick={() => move(1)}><ChevronRight /></Button>
        <Button size="sm" variant="ghost" aria-label={t('zoomOut')} onClick={() => zoom(0.8)}><ZoomOut /></Button>
        <Button size="sm" variant="ghost" aria-label={t('resetImage')} onClick={() => move(0)}><RotateCcw /></Button>
        <Button size="sm" variant="ghost" aria-label={t('zoomIn')} onClick={() => zoom(1.25)}><ZoomIn /></Button>
        <DownloadLink path={path} entry={selected} />
      </div>
    </DialogContent>
  </Dialog>
}

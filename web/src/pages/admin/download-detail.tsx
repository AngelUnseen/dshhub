import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useParams } from '@tanstack/react-router'
import { ChevronLeft } from 'lucide-react'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { UploadField } from '@/shared/components/upload-field'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { handleApiError } from '@/shared/lib/api-error'
import { toast } from '@/shared/lib/toast'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { Switch } from '@/shared/ui/switch'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/shared/ui/table'
import { Textarea } from '@/shared/ui/textarea'
import {
  formatPackageSize,
  type ClientDownloadRelease,
} from '@/features/client-download/client-download'
import {
  EMPTY_RELEASE_FORM,
  validateReleaseForm,
  type ReleaseFormState,
} from '@/features/client-download/admin-download-forms'
import {
  useAdminClientDownloads,
  useCreateClientRelease,
  useDeleteClientRelease,
  useSetClientReleasePublished,
} from '@/features/client-download/use-client-downloads'

/** Installer formats the backend accepts; kept next to the field that filters on them. */
const RELEASE_FILE_ACCEPT = '.exe,.msi,.deb,.rpm,.AppImage,.tar.gz,.zip'

function statusPill(published: boolean, label: string) {
  const tone = published
    ? 'border-emerald-500/30 bg-emerald-500/10 text-emerald-600 dark:text-emerald-400'
    : 'border-border bg-secondary text-muted-foreground'
  return (
    <span className={`inline-flex items-center rounded-full border px-2.5 py-0.5 text-xs font-medium ${tone}`}>
      {label}
    </span>
  )
}

/**
 * Packages of a single platform. Each platform owns its own package list, so the platform
 * overview page never mixes the two concerns.
 */
export function AdminDownloadDetailPage() {
  const { t, i18n } = useTranslation()
  const { platformId } = useParams({ from: '/admin/downloads/$platformId' })
  const { data, isLoading } = useAdminClientDownloads()
  const createRelease = useCreateClientRelease()
  const setPublished = useSetClientReleasePublished()
  const deleteRelease = useDeleteClientRelease()

  const [releaseDialogOpen, setReleaseDialogOpen] = useState(false)
  const [releaseForm, setReleaseForm] = useState<ReleaseFormState>(EMPTY_RELEASE_FORM)
  const [releaseFileError, setReleaseFileError] = useState<string | null>(null)
  const [pendingDeleteRelease, setPendingDeleteRelease] = useState<ClientDownloadRelease | null>(null)
  const [pendingUnpublish, setPendingUnpublish] = useState<ClientDownloadRelease | null>(null)

  const platform = (data?.platforms ?? []).find((entry) => entry.id === platformId)
  const releases = (data?.releases ?? []).filter((release) => release.platformId === platformId)
  const liveCount = releases.filter((release) => release.published).length
  const totalDownloads = releases.reduce((sum, release) => sum + release.downloadCount, 0)

  const openUploadRelease = () => {
    setReleaseForm({ ...EMPTY_RELEASE_FORM, platformId })
    setReleaseFileError(null)
    setReleaseDialogOpen(true)
  }

  const submitRelease = async () => {
    const normalized: ReleaseFormState = {
      ...releaseForm,
      platformId,
      version: releaseForm.version.trim(),
      releaseNotes: releaseForm.releaseNotes.trim(),
    }
    const problem = validateReleaseForm(normalized)
    if (problem) {
      // 文件问题归上传区自己说明（设计系统 UploadField 的错误态），其余仍走 toast。
      if (problem.startsWith('adminDownloads.errorReleaseFile')) {
        setReleaseFileError(problem)
        return
      }
      toast.error(t('adminDownloads.errorTitle'), t(problem))
      return
    }

    if (!normalized.file) {
      setReleaseFileError('adminDownloads.errorReleaseFileRequired')
      return
    }

    try {
      const result = await createRelease.mutateAsync({
        platformId,
        version: normalized.version,
        releaseNotes: normalized.releaseNotes,
        published: normalized.published,
        file: normalized.file,
      })
      toast.success(
        t('adminDownloads.releaseCreatedTitle'),
        result.replacedVersion
          ? t('adminDownloads.releaseReplacedDescription', { previous: result.replacedVersion })
          : t('adminDownloads.releaseCreatedDescription'),
      )
      setReleaseDialogOpen(false)
    } catch (error) {
      handleApiError(error)
    }
  }

  const publishRelease = async (release: ClientDownloadRelease) => {
    try {
      const result = await setPublished.mutateAsync({ id: release.id, published: true })
      toast.success(
        t('adminDownloads.releaseUpdatedTitle'),
        result.replacedVersion
          ? t('adminDownloads.releaseReplacedDescription', { previous: result.replacedVersion })
          : t('adminDownloads.releasePublishedDescription'),
      )
    } catch (error) {
      handleApiError(error)
    }
  }

  const confirmUnpublish = async () => {
    if (!pendingUnpublish) return
    try {
      await setPublished.mutateAsync({ id: pendingUnpublish.id, published: false })
      toast.success(t('adminDownloads.releaseUpdatedTitle'), t('adminDownloads.releaseUnpublishedDescription'))
      setPendingUnpublish(null)
    } catch (error) {
      handleApiError(error)
    }
  }

  const confirmDeleteRelease = async () => {
    if (!pendingDeleteRelease) return
    try {
      await deleteRelease.mutateAsync(pendingDeleteRelease.id)
      toast.success(t('adminDownloads.releaseDeletedTitle'), t('adminDownloads.releaseDeletedDescription'))
      setPendingDeleteRelease(null)
    } catch (error) {
      handleApiError(error)
    }
  }

  return (
    <div className="space-y-8 animate-fade-up">
      <Link
        data-analytics-id="admin.downloads.platform.back"
        to="/admin/downloads"
        className="inline-flex items-center gap-1 text-sm text-muted-foreground transition-colors hover:text-foreground"
      >
        <ChevronLeft className="h-4 w-4" aria-hidden />
        {t('adminDownloads.backToPlatformsAction')}
      </Link>

      {!platform ? (
        <Card className="p-10 text-center">
          <p className="text-muted-foreground">{isLoading ? t('adminDownloads.loadingPlatform') : t('adminDownloads.platformMissing')}</p>
        </Card>
      ) : (
        <>
          <div className="flex flex-col gap-4 md:flex-row md:items-end md:justify-between">
            <div>
              <h1 className="mb-2 text-4xl font-bold font-heading">{platform.label}</h1>
              <p className="text-sm text-muted-foreground">
                <span className="font-mono text-xs">{platform.id}</span> · {platform.requirement}
              </p>
            </div>
            <Button data-analytics-id="admin.downloads.release.create" type="button" onClick={openUploadRelease}>
              {t('adminDownloads.uploadAction')}
            </Button>
          </div>

          <Card className="p-5">
            <div className="grid gap-4 md:grid-cols-3">
              <div>
                <div className="text-sm font-semibold text-foreground">{t('adminDownloads.summaryReleases')}</div>
                <div className="mt-1 text-3xl font-bold font-heading text-foreground">{releases.length}</div>
              </div>
              <div>
                <div className="text-sm font-semibold text-foreground">{t('adminDownloads.summaryPublished')}</div>
                <div className="mt-1 text-3xl font-bold font-heading text-foreground">{liveCount}</div>
              </div>
              <div>
                <div className="text-sm font-semibold text-foreground">{t('adminDownloads.summaryDownloads')}</div>
                <div className="mt-1 text-3xl font-bold font-heading text-foreground">{totalDownloads}</div>
              </div>
            </div>
          </Card>

          <section className="space-y-4">
            <div>
              <h2 className="text-xl font-semibold font-heading">{t('adminDownloads.releaseSectionTitle')}</h2>
              <p className="mt-1 text-sm text-muted-foreground">{t('adminDownloads.releaseSectionDescription')}</p>
            </div>

            {releases.length === 0 ? (
              <Card className="p-10 text-center">
                <p className="text-muted-foreground">{t('adminDownloads.emptyPlatformReleases')}</p>
              </Card>
            ) : (
              <Card>
                <Table>
                  <TableHeader>
                    <TableRow>
                      <TableHead>{t('adminDownloads.colVersion')}</TableHead>
                      <TableHead>{t('adminDownloads.colFileName')}</TableHead>
                      <TableHead>{t('adminDownloads.colSize')}</TableHead>
                      <TableHead>{t('adminDownloads.colDownloads')}</TableHead>
                      <TableHead>{t('adminDownloads.colStatus')}</TableHead>
                      <TableHead>{t('adminDownloads.colReleasedAt')}</TableHead>
                      <TableHead>{t('adminDownloads.colActions')}</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {releases.map((release) => (
                      <TableRow key={release.id}>
                        <TableCell className="font-medium">v{release.version}</TableCell>
                        <TableCell className="max-w-[16rem] truncate font-mono text-xs text-muted-foreground">
                          {release.fileName}
                        </TableCell>
                        <TableCell className="text-muted-foreground">{formatPackageSize(release.sizeBytes)}</TableCell>
                        <TableCell className="text-muted-foreground">{release.downloadCount}</TableCell>
                        <TableCell>
                          {statusPill(
                            release.published,
                            t(release.published ? 'adminDownloads.published' : 'adminDownloads.unpublished'),
                          )}
                        </TableCell>
                        <TableCell className="text-muted-foreground">
                          {formatLocalDateTime(release.releasedAt, i18n.language, { dateStyle: 'medium' })}
                        </TableCell>
                        <TableCell>
                          <div className="flex flex-wrap gap-2">
                            {release.published ? (
                              <Button
                                data-analytics-id="admin.downloads.release.unpublish"
                                type="button"
                                size="sm"
                                variant="ghost"
                                onClick={() => setPendingUnpublish(release)}
                              >
                                {t('adminDownloads.unpublishAction')}
                              </Button>
                            ) : (
                              <Button
                                data-analytics-id="admin.downloads.release.publish"
                                type="button"
                                size="sm"
                                variant="outline"
                                onClick={() => void publishRelease(release)}
                              >
                                {t('adminDownloads.publishAction')}
                              </Button>
                            )}
                            <Button
                              data-analytics-id="admin.downloads.release.delete"
                              type="button"
                              size="sm"
                              variant="ghost"
                              onClick={() => setPendingDeleteRelease(release)}
                            >
                              {t('adminDownloads.deleteAction')}
                            </Button>
                          </div>
                        </TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              </Card>
            )}
          </section>
        </>
      )}

      <Dialog open={releaseDialogOpen} onOpenChange={setReleaseDialogOpen}>
        <DialogContent className="max-w-xl">
          <DialogHeader>
            <DialogTitle>{t('adminDownloads.releaseDialogTitle')}</DialogTitle>
            <DialogDescription>
              {platform
                ? t('adminDownloads.releaseDialogPlatformDescription', { platform: platform.label })
                : t('adminDownloads.releaseDialogDescription')}
            </DialogDescription>
          </DialogHeader>
          <div className="space-y-4">
            <div className="space-y-2">
              <Label htmlFor="release-version">
                {t('adminDownloads.releaseVersionLabel')}{' '}
                <span aria-hidden className="text-destructive">*</span>
              </Label>
              <Input
                id="release-version"
                required
                value={releaseForm.version}
                placeholder={t('adminDownloads.releaseVersionPlaceholder')}
                onChange={(event) => setReleaseForm((current) => ({ ...current, version: event.target.value }))}
              />
            </div>
            <div className="space-y-2">
              <Label htmlFor="release-file">
                {t('adminDownloads.releaseFileLabel')}{' '}
                <span aria-hidden className="text-destructive">*</span>
              </Label>
              <UploadField
                id="release-file"
                accept={RELEASE_FILE_ACCEPT}
                file={releaseForm.file}
                required
                title={t('adminDownloads.releaseFileEmptyTitle')}
                description={t('adminDownloads.releaseFileHelp')}
                fileMeta={releaseForm.file ? formatPackageSize(releaseForm.file.size) : undefined}
                actionLabel={t('adminDownloads.chooseFileAction')}
                removeLabel={t('adminDownloads.removeFileAction')}
                error={releaseFileError ? t(releaseFileError) : undefined}
                analyticsId="admin.downloads.release.file"
                onSelect={(file) => {
                  setReleaseFileError(null)
                  setReleaseForm((current) => ({ ...current, file }))
                }}
                onRemove={() => {
                  setReleaseFileError(null)
                  setReleaseForm((current) => ({ ...current, file: null }))
                }}
              />
            </div>
            <div className="space-y-2">
              <Label htmlFor="release-notes">{t('adminDownloads.releaseNotesLabel')}</Label>
              <Textarea
                id="release-notes"
                rows={3}
                value={releaseForm.releaseNotes}
                placeholder={t('adminDownloads.releaseNotesPlaceholder')}
                onChange={(event) => setReleaseForm((current) => ({ ...current, releaseNotes: event.target.value }))}
              />
            </div>
            <div className="flex items-center justify-between gap-4 border-t pt-4">
              <div>
                <Label htmlFor="release-published">{t('adminDownloads.releasePublishLabel')}</Label>
                <p className="mt-1 text-xs text-muted-foreground">{t('adminDownloads.releasePublishHelp')}</p>
              </div>
              <Switch
                id="release-published"
                checked={releaseForm.published}
                onCheckedChange={(checked) => setReleaseForm((current) => ({ ...current, published: checked }))}
              />
            </div>
          </div>
          <DialogFooter>
            <Button type="button" variant="ghost" onClick={() => setReleaseDialogOpen(false)}>
              {t('adminDownloads.cancelAction')}
            </Button>
            <Button
              data-analytics-id="admin.downloads.release.save"
              type="button"
              disabled={createRelease.isPending}
              onClick={submitRelease}
            >
              {t('adminDownloads.saveAction')}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <ConfirmDialog
        open={Boolean(pendingDeleteRelease)}
        onOpenChange={(open) => !open && setPendingDeleteRelease(null)}
        title={t('adminDownloads.deleteReleaseTitle')}
        description={t('adminDownloads.deleteReleaseDescription')}
        confirmText={t('adminDownloads.deleteAction')}
        confirmAnalyticsId="admin.downloads.release.delete.confirm"
        variant="destructive"
        onConfirm={confirmDeleteRelease}
      />

      <ConfirmDialog
        open={Boolean(pendingUnpublish)}
        onOpenChange={(open) => !open && setPendingUnpublish(null)}
        title={t('adminDownloads.unpublishReleaseTitle')}
        description={t('adminDownloads.unpublishReleaseDescription')}
        confirmText={t('adminDownloads.unpublishAction')}
        confirmAnalyticsId="admin.downloads.release.unpublish.confirm"
        onConfirm={confirmUnpublish}
      />
    </div>
  )
}

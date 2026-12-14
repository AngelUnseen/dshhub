import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { ArrowDown, ArrowUp } from 'lucide-react'
import { Link } from '@tanstack/react-router'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { handleApiError } from '@/shared/lib/api-error'
import { toast } from '@/shared/lib/toast'
import { Button, buttonVariants } from '@/shared/ui/button'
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
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/shared/ui/table'
import type { ClientPlatform } from '@/features/client-download/client-download'
import {
  EMPTY_PLATFORM_FORM,
  normalizePlatformForm,
  validatePlatformForm,
  type PlatformFormState,
} from '@/features/client-download/admin-download-forms'
import {
  useAdminClientDownloads,
  useCreateClientPlatform,
  useDeleteClientPlatform,
  useMoveClientPlatform,
  useUpdateClientPlatform,
} from '@/features/client-download/use-client-downloads'

/**
 * Platform list for the DSH desktop client.
 *
 * Packages are managed inside a single platform (`/admin/downloads/$platformId`), so this page
 * only owns the platforms themselves: create, rename, reorder, delete.
 */
export function AdminDownloadsPage() {
  const { t } = useTranslation()
  const { data, isLoading } = useAdminClientDownloads()
  const createPlatform = useCreateClientPlatform()
  const updatePlatform = useUpdateClientPlatform()
  const deletePlatform = useDeleteClientPlatform()
  const movePlatform = useMoveClientPlatform()

  const [platformDialogOpen, setPlatformDialogOpen] = useState(false)
  const [editingPlatform, setEditingPlatform] = useState<ClientPlatform | null>(null)
  const [platformForm, setPlatformForm] = useState<PlatformFormState>(EMPTY_PLATFORM_FORM)
  const [pendingDeletePlatform, setPendingDeletePlatform] = useState<ClientPlatform | null>(null)

  const platforms = data?.platforms ?? []
  const releases = data?.releases ?? []
  const publishedCount = releases.filter((release) => release.published).length
  const totalDownloads = releases.reduce((sum, release) => sum + release.downloadCount, 0)

  const openCreatePlatform = () => {
    setEditingPlatform(null)
    setPlatformForm(EMPTY_PLATFORM_FORM)
    setPlatformDialogOpen(true)
  }

  const openEditPlatform = (platform: ClientPlatform) => {
    setEditingPlatform(platform)
    setPlatformForm({ id: platform.id, label: platform.label, requirement: platform.requirement })
    setPlatformDialogOpen(true)
  }

  const submitPlatform = async () => {
    const normalized = normalizePlatformForm(platformForm)
    const problem = validatePlatformForm(normalized)
    if (problem) {
      toast.error(t('adminDownloads.errorTitle'), t(problem))
      return
    }

    try {
      if (editingPlatform) {
        await updatePlatform.mutateAsync({
          id: editingPlatform.id,
          input: { label: normalized.label, requirement: normalized.requirement },
        })
        toast.success(t('adminDownloads.platformUpdatedTitle'), t('adminDownloads.platformUpdatedDescription'))
      } else {
        await createPlatform.mutateAsync(normalized)
        toast.success(t('adminDownloads.platformCreatedTitle'), t('adminDownloads.platformCreatedDescription'))
      }
      setPlatformDialogOpen(false)
    } catch (error) {
      handleApiError(error)
    }
  }

  const move = async (platform: ClientPlatform, direction: 'up' | 'down') => {
    try {
      await movePlatform.mutateAsync({ id: platform.id, direction })
    } catch (error) {
      handleApiError(error)
    }
  }

  const confirmDeletePlatform = async () => {
    if (!pendingDeletePlatform) return
    try {
      await deletePlatform.mutateAsync(pendingDeletePlatform.id)
      toast.success(t('adminDownloads.platformDeletedTitle'), t('adminDownloads.platformDeletedDescription'))
      setPendingDeletePlatform(null)
    } catch (error) {
      handleApiError(error)
    }
  }

  return (
    <div className="space-y-8 animate-fade-up">
      <div className="flex flex-col gap-4 md:flex-row md:items-end md:justify-between">
        <div>
          <h1 className="mb-2 text-4xl font-bold font-heading">{t('adminDownloads.title')}</h1>
          <p className="text-lg text-muted-foreground">{t('adminDownloads.subtitle')}</p>
        </div>
        <Button data-analytics-id="admin.downloads.platform.create" type="button" onClick={openCreatePlatform}>
          {t('adminDownloads.createPlatformAction')}
        </Button>
      </div>

      <Card className="p-5">
        <div className="grid gap-4 md:grid-cols-3">
          <div>
            <div className="text-sm font-semibold text-foreground">{t('adminDownloads.summaryPlatforms')}</div>
            <div className="mt-1 text-3xl font-bold font-heading text-foreground">{platforms.length}</div>
          </div>
          <div>
            <div className="text-sm font-semibold text-foreground">{t('adminDownloads.summaryPublished')}</div>
            <div className="mt-1 text-3xl font-bold font-heading text-foreground">{publishedCount}</div>
          </div>
          <div>
            <div className="text-sm font-semibold text-foreground">{t('adminDownloads.summaryDownloads')}</div>
            <div className="mt-1 text-3xl font-bold font-heading text-foreground">{totalDownloads}</div>
          </div>
        </div>
      </Card>

      <section className="space-y-4">
        <div>
          <h2 className="text-xl font-semibold font-heading">{t('adminDownloads.platformSectionTitle')}</h2>
          <p className="mt-1 text-sm text-muted-foreground">{t('adminDownloads.platformSectionDescription')}</p>
        </div>

        {isLoading ? (
          <div className="space-y-3">
            {Array.from({ length: 3 }).map((_, index) => (
              <div key={index} className="h-14 animate-shimmer rounded-lg" />
            ))}
          </div>
        ) : platforms.length === 0 ? (
          <Card className="p-10 text-center">
            <p className="text-muted-foreground">{t('adminDownloads.emptyPlatforms')}</p>
          </Card>
        ) : (
          <Card>
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>{t('adminDownloads.colPlatform')}</TableHead>
                  <TableHead>{t('adminDownloads.colRequirement')}</TableHead>
                  <TableHead>{t('adminDownloads.colReleases')}</TableHead>
                  <TableHead>{t('adminDownloads.colActions')}</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {platforms.map((platform, index) => {
                  const platformReleases = releases.filter((release) => release.platformId === platform.id)
                  const liveCount = platformReleases.filter((release) => release.published).length
                  const canMoveUp = index > 0
                  const canMoveDown = index < platforms.length - 1
                  return (
                    <TableRow key={platform.id}>
                      <TableCell>
                        <div className="font-medium">{platform.label}</div>
                        <div className="mt-0.5 font-mono text-xs text-muted-foreground">{platform.id}</div>
                      </TableCell>
                      <TableCell className="text-muted-foreground">{platform.requirement}</TableCell>
                      <TableCell className="text-muted-foreground">
                        {t('adminDownloads.releaseCounts', { total: platformReleases.length, live: liveCount })}
                      </TableCell>
                      <TableCell>
                        <div className="flex flex-wrap items-center gap-2">
                          <Link
                            data-analytics-id="admin.downloads.platform.view"
                            to="/admin/downloads/$platformId"
                            params={{ platformId: platform.id }}
                            className={buttonVariants({ variant: 'ghost', size: 'sm' })}
                          >
                            {t('adminDownloads.manageReleasesAction')}
                          </Link>
                          <Button
                            data-analytics-id="admin.downloads.platform.edit"
                            type="button"
                            size="sm"
                            variant="ghost"
                            onClick={() => openEditPlatform(platform)}
                          >
                            {t('adminDownloads.editAction')}
                          </Button>
                          <Button
                            data-analytics-id="admin.downloads.platform.delete"
                            type="button"
                            size="sm"
                            variant="ghost"
                            onClick={() => setPendingDeletePlatform(platform)}
                          >
                            {t('adminDownloads.deleteAction')}
                          </Button>
                          <Button
                            data-analytics-id="admin.downloads.platform.up"
                            type="button"
                            size="icon"
                            variant="ghost"
                            aria-label={t('adminDownloads.moveUpAction')}
                            title={t('adminDownloads.moveUpAction')}
                            disabled={!canMoveUp}
                            onClick={() => void move(platform, 'up')}
                          >
                            <ArrowUp className="h-4 w-4" aria-hidden />
                          </Button>
                          <Button
                            data-analytics-id="admin.downloads.platform.down"
                            type="button"
                            size="icon"
                            variant="ghost"
                            aria-label={t('adminDownloads.moveDownAction')}
                            title={t('adminDownloads.moveDownAction')}
                            disabled={!canMoveDown}
                            onClick={() => void move(platform, 'down')}
                          >
                            <ArrowDown className="h-4 w-4" aria-hidden />
                          </Button>
                        </div>
                      </TableCell>
                    </TableRow>
                  )
                })}
              </TableBody>
            </Table>
          </Card>
        )}
      </section>

      <Dialog open={platformDialogOpen} onOpenChange={setPlatformDialogOpen}>
        <DialogContent className="max-w-xl">
          <DialogHeader>
            <DialogTitle>
              {t(editingPlatform ? 'adminDownloads.platformDialogEditTitle' : 'adminDownloads.platformDialogCreateTitle')}
            </DialogTitle>
            <DialogDescription>{t('adminDownloads.platformDialogDescription')}</DialogDescription>
          </DialogHeader>
          <div className="space-y-4">
            <div className="space-y-2">
              <Label htmlFor="platform-id">
                {t('adminDownloads.platformIdLabel')}{' '}
                <span aria-hidden className="text-destructive">*</span>
              </Label>
              <Input
                id="platform-id"
                required
                value={platformForm.id}
                placeholder={t('adminDownloads.platformIdPlaceholder')}
                disabled={Boolean(editingPlatform)}
                onChange={(event) => setPlatformForm((current) => ({ ...current, id: event.target.value }))}
              />
              <p className="text-xs text-muted-foreground">{t('adminDownloads.platformIdHelp')}</p>
            </div>
            <div className="space-y-2">
              <Label htmlFor="platform-label">
                {t('adminDownloads.platformLabelLabel')}{' '}
                <span aria-hidden className="text-destructive">*</span>
              </Label>
              <Input
                id="platform-label"
                required
                value={platformForm.label}
                placeholder={t('adminDownloads.platformLabelPlaceholder')}
                onChange={(event) => setPlatformForm((current) => ({ ...current, label: event.target.value }))}
              />
            </div>
            <div className="space-y-2">
              <Label htmlFor="platform-requirement">
                {t('adminDownloads.platformRequirementLabel')}{' '}
                <span aria-hidden className="text-destructive">*</span>
              </Label>
              <Input
                id="platform-requirement"
                required
                value={platformForm.requirement}
                placeholder={t('adminDownloads.platformRequirementPlaceholder')}
                onChange={(event) => setPlatformForm((current) => ({ ...current, requirement: event.target.value }))}
              />
            </div>
            <p className="text-xs text-muted-foreground">{t('adminDownloads.platformOrderHelp')}</p>
          </div>
          <DialogFooter>
            <Button type="button" variant="ghost" onClick={() => setPlatformDialogOpen(false)}>
              {t('adminDownloads.cancelAction')}
            </Button>
            <Button
              data-analytics-id="admin.downloads.platform.save"
              type="button"
              disabled={createPlatform.isPending || updatePlatform.isPending}
              onClick={submitPlatform}
            >
              {t('adminDownloads.saveAction')}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <ConfirmDialog
        open={Boolean(pendingDeletePlatform)}
        onOpenChange={(open) => !open && setPendingDeletePlatform(null)}
        title={t('adminDownloads.deletePlatformTitle')}
        description={t('adminDownloads.deletePlatformDescription')}
        confirmText={t('adminDownloads.deleteAction')}
        confirmAnalyticsId="admin.downloads.platform.delete.confirm"
        variant="destructive"
        onConfirm={confirmDeletePlatform}
      />
    </div>
  )
}

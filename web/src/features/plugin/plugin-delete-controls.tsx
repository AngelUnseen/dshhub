import { useState } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { deletePlugin } from '@/features/plugin/plugin-delete'
import { toast } from '@/shared/lib/toast'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { Button } from '@/shared/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'

/**
 * 整个插件的彻底删除：两级确认（先警告，再输入 slug），与技能详情页逐字同形。
 *
 * <p>输入 slug 这一级不是仪式：删除不可恢复且包名会被释放，手打一次坐标是最低成本的防线。
 */
export function PluginDeleteButton({ namespace, slug, name, onDeleted }: {
  namespace: string
  slug: string
  name: string
  onDeleted?: () => void
}) {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const [confirmOpen, setConfirmOpen] = useState(false)
  const [inputOpen, setInputOpen] = useState(false)
  const [typed, setTyped] = useState('')

  const remove = useMutation({
    mutationFn: () => deletePlugin(namespace, slug),
    onSuccess: () => {
      // 详情本身已不存在：先清掉缓存再交给调用方导航，避免返回时闪回旧数据。
      void queryClient.cancelQueries({ queryKey: ['plugins', namespace, slug] })
      queryClient.removeQueries({ queryKey: ['plugins', namespace, slug] })
      void queryClient.invalidateQueries({ queryKey: ['plugins'] })
    },
  })

  const openInput = () => {
    setConfirmOpen(false)
    setTyped('')
    setInputOpen(true)
  }

  const handleConfirm = async () => {
    if (typed !== slug) return
    try {
      await remove.mutateAsync()
    } catch (error) {
      toast.error(t('plugin.delete.errorTitle'), error instanceof Error ? error.message : '')
      return
    }
    toast.success(
      t('plugin.delete.successTitle'),
      t('plugin.delete.successDescription', { plugin: name }),
    )
    setInputOpen(false)
    onDeleted?.()
  }

  return (
    <>
      <Button data-analytics-id="plugin.delete.request"
        variant="destructive"
        disabled={remove.isPending}
        onClick={() => setConfirmOpen(true)}
      >
        {remove.isPending ? t('plugin.delete.processing') : t('plugin.delete.deletePluginHard')}
      </Button>

      {/* 埋点与技能页彻底删除同形：第一级「继续」是 plugin.delete.continue，
          第二级输入 slug 后的最终确认才是 plugin.delete.confirm。 */}
      <ConfirmDialog confirmAnalyticsId="plugin.delete.continue" cancelAnalyticsId="plugin.delete.continue.cancel"
        open={confirmOpen}
        onOpenChange={setConfirmOpen}
        title={t('plugin.delete.confirmTitle')}
        description={t('plugin.delete.confirmDescription', { plugin: name })}
        confirmText={t('detail.deleteContinue')}
        variant="destructive"
        onConfirm={openInput}
      />

      <Dialog
        open={inputOpen}
        onOpenChange={open => {
          setInputOpen(open)
          if (!open) setTyped('')
        }}
      >
        <DialogContent closeAnalyticsId="plugin.delete.cancel">
          <DialogHeader>
            <DialogTitle>{t('plugin.delete.inputTitle')}</DialogTitle>
            <DialogDescription>{t('plugin.delete.inputDescription', { slug })}</DialogDescription>
          </DialogHeader>
          <div className="space-y-3">
            <div className="rounded-lg border border-destructive/20 bg-destructive/5 p-3 text-sm text-muted-foreground">
              {t('plugin.delete.warning')}
            </div>
            <Input value={typed} onChange={event => setTyped(event.target.value)}
              placeholder={t('plugin.delete.inputPlaceholder')} />
          </div>
          <DialogFooter>
            <Button data-analytics-id="plugin.delete.cancel" variant="outline" onClick={() => setInputOpen(false)}>
              {t('dialog.cancel')}
            </Button>
            <Button data-analytics-id="plugin.delete.confirm"
              variant="destructive"
              disabled={typed !== slug || remove.isPending}
              onClick={() => void handleConfirm()}
            >
              {remove.isPending ? t('plugin.delete.processing') : t('detail.deleteFinal')}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </>
  )
}

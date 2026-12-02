import { useMutation, useQueryClient } from '@tanstack/react-query'
import { labelApi } from '@/api/client'
import type { LabelItem } from '@/api/types'
import { ResourceLabelPanel } from '@/features/skill/skill-label-panel'
import { pluginLabelQueryKeys } from './plugin-label-queries'

interface PluginLabelPanelProps {
  namespace: string
  slug: string
  labels: LabelItem[]
  canManage: boolean
  isSuperAdmin: boolean
}

export function PluginLabelPanel({ namespace, slug, labels, canManage, isSuperAdmin }: PluginLabelPanelProps) {
  const queryClient = useQueryClient()
  const refreshLabels = async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: pluginLabelQueryKeys.detail(namespace, slug) }),
      queryClient.invalidateQueries({ queryKey: pluginLabelQueryKeys.list }),
      queryClient.invalidateQueries({ queryKey: pluginLabelQueryKeys.namespace(namespace) }),
    ])
  }
  const attach = useMutation({
    mutationFn: (labelSlug: string) => labelApi.updatePluginLabel(namespace, slug, labelSlug, 'PUT'),
    onSuccess: refreshLabels,
  })
  const detach = useMutation({
    mutationFn: (labelSlug: string) => labelApi.updatePluginLabel(namespace, slug, labelSlug, 'DELETE'),
    onSuccess: refreshLabels,
  })

  return (
    <ResourceLabelPanel
      initialLabels={labels}
      canManage={canManage}
      isSuperAdmin={isSuperAdmin}
      attachLabel={(labelSlug, callbacks) => attach.mutate(labelSlug, callbacks)}
      detachLabel={(labelSlug, callbacks) => detach.mutate(labelSlug, callbacks)}
      attachPending={attach.isPending}
      detachPending={detach.isPending}
      translationPrefix="plugin.labels"
      analyticsResource="plugin"
      visibleCandidatesOnly
    />
  )
}

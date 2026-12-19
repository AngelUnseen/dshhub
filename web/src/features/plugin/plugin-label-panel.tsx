import { useMutation, useQueryClient } from '@tanstack/react-query'
import { labelApi } from '@/api/client'
import type { LabelItem } from '@/api/types'
import { ResourceLabelPanel } from '@/features/skill/skill-label-panel'
import { pluginLabelQueryKeys, usePluginLabels } from './plugin-label-queries'

interface PluginLabelPanelProps {
  namespace: string
  slug: string
  /** 详情响应里的 labels：只做首帧占位，查询一旦有值就被覆盖（与技能页双轨同形）。 */
  labels: LabelItem[]
  canManage: boolean
  isSuperAdmin: boolean
}

export function PluginLabelPanel({ namespace, slug, labels, canManage, isSuperAdmin }: PluginLabelPanelProps) {
  const queryClient = useQueryClient()
  const { data: queriedLabels } = usePluginLabels(namespace, slug, canManage)

  // 详情必须一起失效：页面顶部 chips（PluginHeaderLabels）读的是 detail.data.labels，
  // 只失效标签查询会让面板正确、顶部停在旧值。
  const refreshLabels = async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: pluginLabelQueryKeys.labels(namespace, slug) }),
      queryClient.invalidateQueries({ queryKey: pluginLabelQueryKeys.detail(namespace, slug) }),
      queryClient.invalidateQueries({ queryKey: pluginLabelQueryKeys.list }),
      queryClient.invalidateQueries({ queryKey: pluginLabelQueryKeys.namespace(namespace) }),
    ])
  }
  const attach = useMutation({
    mutationFn: (labelSlug: string) => labelApi.attachPluginLabel(namespace, slug, labelSlug),
    onSuccess: refreshLabels,
  })
  const detach = useMutation({
    mutationFn: (labelSlug: string) => labelApi.detachPluginLabel(namespace, slug, labelSlug),
    onSuccess: refreshLabels,
  })

  return (
    <ResourceLabelPanel
      initialLabels={labels}
      currentLabels={queriedLabels}
      canManage={canManage}
      isSuperAdmin={isSuperAdmin}
      attachLabel={(labelSlug, callbacks) => attach.mutate(labelSlug, callbacks)}
      detachLabel={(labelSlug, callbacks) => detach.mutate(labelSlug, callbacks)}
      attachPending={attach.isPending}
      detachPending={detach.isPending}
      translationPrefix="plugin.labels"
      analyticsResource="plugin"
      // 刻意不传 visibleCandidatesOnly：超管候选与技能页一致走 admin 全量词表，
      // 否则「PRIVILEGED 且不在筛选器展示」的标签技能能挂、插件挂不上。
      // 注意这与 openspec/changes/add-plugin-market §8.3「候选取可见标签」是有意分叉。
    />
  )
}

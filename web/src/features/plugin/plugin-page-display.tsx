import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import type { components } from '@/api/generated/schema'
import { useCopyToClipboard } from '@/shared/lib/clipboard'
import { toast } from '@/shared/lib/toast'
import { Button } from '@/shared/ui/button'

export type PluginLifecycle = 'PENDING' | 'PUBLISHED' | 'HIDDEN' | 'ARCHIVED'

/** 插件生命周期版本快照；与技能侧 `SkillLifecycleVersionResponse` 同一组字段。 */
export type PluginLifecycleVersion = components['schemas']['PluginLifecycleVersionResponse']

/** 详情 / 卡片上版本展示所需的三个投影字段；字段名与技能侧一一对应。 */
export type PluginLifecycleCarrier = {
  headlineVersion?: PluginLifecycleVersion | null
  publishedVersion?: PluginLifecycleVersion | null
  ownerPreviewVersion?: PluginLifecycleVersion | null
  resolutionMode?: string
}

/** 页面应当展示的版本：已上架优先，无上架版本时是作者预览那份（由后端投影决定）。 */
export function getPluginHeadlineVersion(plugin: PluginLifecycleCarrier): PluginLifecycleVersion | null {
  return plugin.headlineVersion ?? null
}

export function getPluginPublishedVersion(plugin: PluginLifecycleCarrier): PluginLifecycleVersion | null {
  return plugin.publishedVersion ?? null
}

export function getPluginOwnerPreviewVersion(plugin: PluginLifecycleCarrier): PluginLifecycleVersion | null {
  return plugin.ownerPreviewVersion ?? null
}

/**
 * 详情页当前展示的是「只有作者能看的草稿」——与技能侧
 * `isOwnerPreviewResolution` 同一判定：口径是 OWNER_PREVIEW 且 headline 不是已上架版本。
 *
 * <p>单独判 `resolutionMode` 是不够的：已上架插件在作者视角下也可能带回预览模板，
 * 那一份不属于草稿页面。
 */
export function isPluginOwnerPreview(plugin: PluginLifecycleCarrier): boolean {
  return plugin.resolutionMode === 'OWNER_PREVIEW' && plugin.headlineVersion?.status !== 'PUBLISHED'
}

/**
 * 展示态由后端两个正交字段派生，和后端 `Plugin#isPublished()` 同一口径：
 * 归档优先；其次隐藏；最后「有没有已发布版本」。
 *
 * 四档是**派生展示态**，不是 `PluginStatus` 的取值——`PluginStatus` 只有 ACTIVE / ARCHIVED。
 * 命名与技能侧 `SkillVersionStatus.PUBLISHED` 对齐，不用 LISTED。
 */
export function pluginLifecycle(plugin: {
  status?: string
  hidden?: boolean
  publishedVersion?: PluginLifecycleVersion | null
}): PluginLifecycle {
  if (plugin.status === 'ARCHIVED') return 'ARCHIVED'
  if (plugin.hidden) return 'HIDDEN'
  return plugin.publishedVersion ? 'PUBLISHED' : 'PENDING'
}

export function PluginCopyButton({ value, prompt = false, onCopied }: { value: string | (() => string | Promise<string>); prompt?: boolean; onCopied?: () => void }) {
  const { t } = useTranslation()
  const [copied, copy] = useCopyToClipboard()
  const [copying, setCopying] = useState(false)

  async function handleCopy() {
    setCopying(true)
    try {
      const text = typeof value === 'function' ? value() : value
      await copy(typeof text === 'string' ? text : await text)
      onCopied?.()
    } catch {
      toast.error(t('plugin.pages.copyFailed'))
    } finally {
      setCopying(false)
    }
  }

  return (
    <Button variant="outline" size="sm" disabled={copying} onClick={() => void handleCopy()}>
      <span aria-live="polite">{t(copied ? 'plugin.pages.copied' : prompt ? 'plugin.pages.copyPrompt' : 'plugin.pages.copy')}</span>
    </Button>
  )
}

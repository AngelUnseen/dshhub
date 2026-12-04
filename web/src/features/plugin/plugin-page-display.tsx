import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import type { components } from '@/api/generated/schema'
import { useCopyToClipboard } from '@/shared/lib/clipboard'
import { toast } from '@/shared/lib/toast'
import { Button } from '@/shared/ui/button'

export function pluginText(text: components['schemas']['LocalizedText'] | undefined, locale: string) {
  const language = locale.split('-')[0]
  const localized = language === 'zh' || language === 'ko' || language === 'ru' ? text?.[language] : text?.en
  return localized || text?.en || text?.zh || text?.ko || text?.ru
}

export type PluginLifecycle = 'PENDING' | 'PUBLISHED' | 'HIDDEN' | 'ARCHIVED'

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
  publishedVersion?: unknown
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

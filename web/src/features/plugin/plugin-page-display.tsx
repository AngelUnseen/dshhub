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

export function PluginCopyButton({ value, prompt = false, onCopied }: { value: string; prompt?: boolean; onCopied?: () => void }) {
  const { t } = useTranslation()
  const [copied, copy] = useCopyToClipboard()
  return (
    <Button variant="outline" size="sm" onClick={() => void copy(value).then(
      () => onCopied?.(),
      () => toast.error(t('plugin.pages.copyFailed')),
    )}>
      <span aria-live="polite">{t(copied ? 'plugin.pages.copied' : prompt ? 'plugin.pages.copyPrompt' : 'plugin.pages.copy')}</span>
    </Button>
  )
}

import { useState } from 'react'
import { Check, Copy } from 'lucide-react'
import { useTranslation } from 'react-i18next'
import { useCopyToClipboard } from '@/shared/lib/clipboard'
import { toast } from '@/shared/lib/toast'

interface InstallForDshButtonProps {
  /** 与 PluginCopyButton 同口径：可传函数，点击时才解析（陈旧详情会先刷新再取提示词）。 */
  value: string | (() => string | Promise<string>)
  analyticsId?: string
  disabled?: boolean
  onCopied?: () => void
}

/**
 * 侧栏的「复制给 DSH 安装」入口。
 *
 * 与技能侧 install-for-agent-button 同形：侧栏里的独立整宽按钮（不在任何卡片内），
 * 图标 + 文案居中，复制成功后切到完成态并自动复原。插件侧的安装句由页面用
 * `plugin-install-prompt.ts` 组装（服务端只下发包名与版本），因此这里只负责复制与反馈。
 */
export function InstallForDshButton({ value, analyticsId, disabled = false, onCopied }: InstallForDshButtonProps) {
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

  const label = t(copied ? 'plugin.detail.copyForDsh.copied' : 'plugin.detail.copyForDsh.button')

  return (
    <button data-analytics-id={analyticsId}
      type="button"
      data-testid="install-for-dsh-button"
      onClick={() => void handleCopy()}
      disabled={disabled || copying}
      aria-label={label}
      className="relative w-full overflow-hidden rounded-xl border border-border/60 bg-background px-4 py-3 transition-colors hover:bg-accent/50 active:bg-accent/70 disabled:cursor-not-allowed disabled:opacity-50"
    >
      <div className="flex items-center justify-center gap-2">
        {copied ? <Check className="h-4 w-4" /> : <Copy className="h-4 w-4" />}
        <span className="text-[13px] leading-relaxed text-foreground sm:text-sm" aria-live="polite">{label}</span>
      </div>
    </button>
  )
}

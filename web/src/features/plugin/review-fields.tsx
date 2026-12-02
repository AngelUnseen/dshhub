import { useTranslation } from 'react-i18next'
import type { ReviewTask } from '@/api/types'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { Card } from '@/shared/ui/card'

export function PluginReviewFields({ review }: { review: ReviewTask }) {
  const { t, i18n } = useTranslation()
  const details = review.pluginVersion
  if (!details) {
    return <p className="text-sm text-destructive">{t('review.scanLoadFailed')}</p>
  }

  const rows = [
    [t('plugin.review.packageName'), details.packageName],
    [t('review.version'), details.version],
    [t('plugin.review.sha512'), details.tarballSha512],
    [t('plugin.review.scanFingerprint'), details.scanFingerprint],
    [t('plugin.scan.toolVersion', { version: details.scanToolVersion ?? '—' }), null],
    [t('plugin.scan.scannedAt', { time: details.scannedAt ? formatLocalDateTime(details.scannedAt, i18n.language) : '—' }), null],
    [t('review.scanSummary'), details.verdict && t(`plugin.scan.verdict.${details.verdict}`, { defaultValue: details.verdict })],
    [t('plugin.review.capabilities'), details.capabilities?.map(code => t(`plugin.scan.capability.${code}`, { defaultValue: code })).join(', ')],
    [t('plugin.review.redLines'), details.redLines?.map(code => t(`plugin.scan.redLine.${code}`, { defaultValue: code })).join(', ')],
  ]

  return <Card className="p-4">
    <dl className="grid gap-4 sm:grid-cols-2">
      {rows.map(([label, value]) => (
        <div key={label} className="min-w-0">
          <dt className="text-sm text-muted-foreground">{label}</dt>
          {value !== null && <dd className="break-all text-sm">{value || '—'}</dd>}
        </div>
      ))}
    </dl>
  </Card>
}

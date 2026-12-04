import { useTranslation } from 'react-i18next'
import type { PluginVersionReview } from '@/api/types'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { Card } from '@/shared/ui/card'

function formatReport(report: string) {
  try {
    return JSON.stringify(JSON.parse(report), null, 2)
  } catch {
    return report
  }
}

export function PluginReviewFields({ details }: { details: PluginVersionReview }) {
  const { t, i18n } = useTranslation()

  const rows = [
    ...(details.requestedVisibility ? [
      [t('plugin.visibility.change.previous'), t(`skillVisibility.${details.previousVisibility}`)],
      [t('plugin.visibility.change.requested'), t(`skillVisibility.${details.requestedVisibility}`)],
    ] : []),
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
    {details.report && <details className="mt-4">
      <summary className="cursor-pointer font-medium">{t('reviewWorkbench.viewScanEvidence')}</summary>
      {details.reportTruncated && <p role="note" className="text-sm">{t('plugin.review.reportTruncated')}</p>}
      <pre className="mt-2 max-h-96 overflow-auto whitespace-pre-wrap break-all text-xs">{formatReport(details.report)}</pre>
    </details>}
  </Card>
}

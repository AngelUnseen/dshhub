import { useQuery } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { fetchJson } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { useAuth } from '@/features/auth/use-auth'
import { Card } from '@/shared/ui/card'

/** The caller renders this only in the authorized management area. The server checks again. */
export function PluginScanReport({ namespace, slug, version }: { namespace: string; slug: string; version: string }) {
  const { t } = useTranslation()
  const { user } = useAuth()
  const report = useQuery({
    queryKey: ['plugins', 'scan-report', namespace, slug, version, user?.userId],
    queryFn: () => fetchJson<components['schemas']['PluginScanReportResponse']>(
      `/api/v1/plugins/${encodeURIComponent(namespace)}/${encodeURIComponent(slug)}/versions/${encodeURIComponent(version)}/security-scan/report`,
    ),
    enabled: Boolean(user),
    retry: false,
  })
  if (report.isPending) return <p role="status">{t('common.loading')}</p>
  if (report.isError) return <p role="alert">{t('plugin.labels.detailFailed')}</p>
  if (!report.data) return null
  return <Card className="space-y-3 p-4">
    <h2 className="font-semibold">{t('review.scanSummary')}</h2>
    <p>{report.data.verdict ? t(`plugin.scan.verdict.${report.data.verdict}`) : '—'}</p>
    {report.data.report && <details>
      <summary className="cursor-pointer">{t('reviewWorkbench.viewScanEvidence')}</summary>
      <pre className="mt-2 max-h-96 overflow-auto whitespace-pre-wrap break-all text-xs">{JSON.stringify(report.data.report, null, 2)}</pre>
    </details>}
  </Card>
}

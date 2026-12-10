import { useQuery } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { ApiError, fetchJson, WEB_API_PREFIX } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { useAuth } from '@/features/auth/use-auth'
import { Card } from '@/shared/ui/card'

/** The caller renders this only in the authorized management area. The server checks again. */
export function PluginScanReport({ namespace, slug, version }: { namespace: string; slug: string; version: string }) {
  const { t } = useTranslation()
  const { user } = useAuth()
  const report = useQuery({
    queryKey: ['plugins', 'scan-report', namespace, slug, version, user?.userId],
    queryFn: async ({ signal }) => {
      try {
        return await fetchJson<components['schemas']['PluginScanReportResponse']>(
          `${WEB_API_PREFIX}/plugins/${encodeURIComponent(namespace)}/${encodeURIComponent(slug)}/versions/${encodeURIComponent(version)}/security-scan/report`,
          { signal },
        )
      } catch (error) {
        // 与技能侧 useSecurityAudits 同口径：404 表示这一版没有留报告（扫描失败 / 尚未产出），
        // 是常态而非取数失败——返回空，页面据此整块不渲染，也不弹全局错误。
        if (error instanceof ApiError && error.status === 404) {
          return null
        }
        throw error
      }
    },
    enabled: Boolean(user),
    retry: false,
    // 上面已把 404 收敛成空：其余错误由本区块自己说明，不再叠一条全局 toast。
    meta: { skipGlobalErrorHandler: true },
  })
  if (report.isPending) {
    return (
      <Card className="p-5" role="status">
        <p className="text-sm text-muted-foreground">{t('common.loading')}</p>
      </Card>
    )
  }
  if (report.isError) {
    return (
      <Card className="p-5" role="alert">
        <p className="text-sm text-destructive">{t('plugin.scan.reportUnavailable')}</p>
      </Card>
    )
  }
  if (!report.data) return null
  return <Card className="space-y-3 p-5">
    <h2 className="text-sm font-semibold font-heading text-foreground">{t('review.scanSummary')}</h2>
    <p className="text-sm text-foreground">{report.data.verdict ? t(`plugin.scan.verdict.${report.data.verdict}`) : '—'}</p>
    {report.data.report && <details>
      <summary className="cursor-pointer text-sm text-muted-foreground">{t('reviewWorkbench.viewScanEvidence')}</summary>
      <pre className="mt-2 max-h-96 overflow-auto whitespace-pre-wrap break-all text-xs">{JSON.stringify(report.data.report, null, 2)}</pre>
    </details>}
  </Card>
}

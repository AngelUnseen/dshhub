import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { fetchJson } from '@/api/client'
import type { components } from '@/api/generated/schema'
import { useAuth } from '@/features/auth/use-auth'
import { REPORT_TEXT_WRAP_CLASS_NAME } from '@/features/report/report-text'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { Pagination } from '@/shared/components/pagination'

type PluginReportPage = components['schemas']['PageResponsePluginReportSummaryResponse']

export function PluginReportList() {
  const { t, i18n } = useTranslation()
  const { user } = useAuth()
  const [page, setPage] = useState(0)
  const reports = useQuery({
    queryKey: ['plugin-reports', user?.userId, page],
    queryFn: ({ signal }) => fetchJson<PluginReportPage>(`/api/v1/plugins/reports?page=${page}`, { signal }),
  })
  if (reports.isPending) return <p role="status">{t('common.loading')}</p>
  if (reports.isError) return (
    <div role="alert" className="flex flex-wrap items-center gap-2">
      {t('plugin.report.listFailed')}
      <Button size="sm" variant="outline" onClick={() => void reports.refetch()}>{t('plugin.labels.retry')}</Button>
    </div>
  )
  const { items = [], total = 0, size = 0 } = reports.data
  if (!items.length) return <Card className="p-12 text-center">{t('reports.empty')}</Card>
  const totalPages = size > 0 ? Math.ceil(total / size) : 0
  return (
    <div className="space-y-4">
      <ul className="space-y-3">
        {items.map(report => (
          <li key={report.id}>
            <Card className="space-y-2 p-4">
              <p className={REPORT_TEXT_WRAP_CLASS_NAME}>{report.packageName}{report.version && `@${report.version}`}</p>
              {report.reasonCode && <p>{t(`plugin.report.reasons.${report.reasonCode}`)}</p>}
              <p className={REPORT_TEXT_WRAP_CLASS_NAME}>{report.reporter}</p>
              {report.createdAt && <time dateTime={report.createdAt}>{formatLocalDateTime(report.createdAt, i18n.language)}</time>}
            </Card>
          </li>
        ))}
      </ul>
      {totalPages > 1 && <Pagination page={page} totalPages={totalPages} onPageChange={setPage} />}
    </div>
  )
}

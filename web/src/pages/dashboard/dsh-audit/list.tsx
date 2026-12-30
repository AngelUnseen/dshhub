import { useState } from 'react'
import { Search } from 'lucide-react'
import { Button } from '@/shared/ui/button'
import { Link } from '@tanstack/react-router'
import { Table, TableBody, TableCell, TableRow } from '@/shared/ui/table'
import { type Filter, type Schema, listUrl, useAuditRead } from './api'
import { Columns, DateTime, Feedback, num, Pages, State, useLabels } from './common'
import { Filters } from './filters'

export function DshAuditList() {
  const t = useLabels()
  const [filter, setFilter] = useState<Filter>({})
  const [page, setPage] = useState(0)
  const url = listUrl({ ...filter, page, size: 20 })
  const query = useAuditRead<Schema['DshSessionListResponse']>(url)
  const { data } = query
  const filtered = !!(filter.q || filter.userId?.length || filter.parseStatus || filter.sessionStartFrom || filter.sessionStartTo)
  return (
    <div className="min-w-0 space-y-4">
      <h1 className="text-[27px] font-semibold">{t('title')}</h1>
      <Filters
        id="audit-filters"
        apply={(next) => {
          if (url === listUrl({ ...next, page: 0, size: 20 })) void query.refetch()
          setFilter(next)
          setPage(0)
        }}
      />
      {query.isError || !data ? (
        <Feedback error={query.error} retry={() => query.refetch()} />
      ) : (
        <>
          <dl className="grid gap-3 sm:grid-cols-3" aria-busy={query.isFetching}>
            {(['sessionCount', 'userCount', 'totalTokens'] as const).map((key) => (
              <div className="rounded-xl border bg-card px-4 py-3.5" key={key}>
                <dt className="text-xs text-muted-foreground">{t(key)}</dt>
                <dd className="mt-1.5 break-words text-2xl leading-[30px] tracking-tight font-semibold tabular-nums">
                  {num(data.stats?.[key])}
                  {key === 'totalTokens' && (
                    <span className="ml-1 text-xs font-normal text-muted-foreground">{t('unit')}</span>
                  )}
                </dd>
              </div>
            ))}
          </dl>
          {!data.items?.length ? (
            <div role="status" className="rounded-xl border px-4 py-12 text-center text-[13px]">
              <Search className="mx-auto mb-3 text-muted-foreground" size={24} />
              <p className="font-medium">{t(filtered ? 'noMatch' : 'noSessions')}</p>
              <p className="mt-1 text-muted-foreground">{t(filtered ? 'adjust' : 'collect')}</p>
              {filtered && (
                <Button form="audit-filters" type="reset" size="sm" variant="outline" className="mt-3">
                  {t('clearFilters')}
                </Button>
              )}
            </div>
          ) : (
            <div className="overflow-hidden rounded-xl border">
              <Table className="text-[13px] tabular-nums [&_td]:px-2 [&_td]:py-2.5 xl:min-w-[820px] xl:whitespace-nowrap xl:[&_td]:px-3">
                <Columns names={['session', 'user', 'appVersion', 'created', 'received', 'status', 'actions']} />
                <TableBody>
                  {data.items?.map((item) => (
                    <TableRow key={item.id} className="group">
                      <TableCell className="w-[30%] max-w-44 xl:max-w-64">
                        <div className="truncate font-medium" title={item.displayTitle}>
                          {item.displayTitle || item.sessionId}
                        </div>
                        <div className="truncate font-mono text-xs text-muted-foreground" title={item.sessionId}>
                          {item.sessionId}
                        </div>
                      </TableCell>
                      <TableCell className="max-w-20 truncate whitespace-nowrap font-medium xl:max-w-32" title={item.userId}>
                        {item.userName || item.userId}
                      </TableCell>
                      <TableCell
                        className="max-w-24 truncate whitespace-nowrap font-mono text-xs xl:max-w-28"
                        title={item.dshApplicationVersion}
                      >
                        {item.dshApplicationVersion || '—'}
                      </TableCell>
                      <TableCell>
                        <DateTime value={item.firstTurnStartAt} />
                      </TableCell>
                      <TableCell>
                        <DateTime value={item.sessionReceivedAt} />
                      </TableCell>
                      <TableCell>
                        <State status={item.parseStatus} />
                      </TableCell>
                      <TableCell className="whitespace-nowrap text-right">
                        {item.id != null && (
                          <Link
                            className="text-muted-foreground group-hover:text-foreground hover:text-foreground hover:underline"
                            to="/dashboard/dsh-audit/$id"
                            params={{ id: String(item.id) }}
                          >
                            {t('view')}
                          </Link>
                        )}
                      </TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            </div>
          )}
          <Pages total={data.total} page={page} change={setPage} />
        </>
      )}
    </div>
  )
}

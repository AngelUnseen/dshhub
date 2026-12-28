import { useState } from 'react'
import { Link } from '@tanstack/react-router'
import { Table, TableBody, TableCell, TableRow } from '@/shared/ui/table'
import { type Filter, type Schema, listUrl, useAuditRead } from './api'
import { Columns, date, Feedback, num, Pages, State, useLabels } from './common'
import { Filters } from './filters'

export function DshAuditList() {
  const t = useLabels()
  const [filter, setFilter] = useState<Filter>({})
  const [page, setPage] = useState(0)
  const url = listUrl({ ...filter, page, size: 20 })
  const query = useAuditRead<Schema['DshSessionListResponse']>(url)
  const { data } = query
  return (
    <div className="min-w-0 space-y-4">
      <h1 className="text-[27px] font-semibold">{t('title')}</h1>
      <Filters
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
              <div className="rounded-xl border bg-card p-4" key={key}>
                <dt className="text-xs text-muted-foreground">{t(key)}</dt>
                <dd className="mt-2 break-words text-2xl font-semibold tabular-nums">
                  {num(data.stats?.[key])}
                  {key === 'totalTokens' && (
                    <span className="ml-1 text-xs font-normal text-muted-foreground">{t('unit')}</span>
                  )}
                </dd>
              </div>
            ))}
          </dl>
          <div className="overflow-hidden rounded-xl border">
            <Table className="min-w-[820px] whitespace-nowrap">
              <Columns names={['session', 'user', 'version', 'created', 'received', 'status', 'actions']} />
              <TableBody>
                {data.items?.map((item) => (
                  <TableRow key={item.id}>
                    <TableCell className="w-[30%] max-w-64">
                      <div className="truncate font-medium" title={item.displayTitle}>
                        {item.displayTitle || item.sessionId}
                      </div>
                      <div className="truncate font-mono text-xs text-muted-foreground" title={item.sessionId}>
                        {item.sessionId}
                      </div>
                    </TableCell>
                    <TableCell className="max-w-32 truncate" title={item.userId}>
                      {item.userName || item.userId}
                    </TableCell>
                    <TableCell className="font-mono text-xs">{item.dshApplicationVersion || '—'}</TableCell>
                    <TableCell>{date(item.sessionCreatedAt)}</TableCell>
                    <TableCell>{date(item.sessionReceivedAt)}</TableCell>
                    <TableCell>
                      <State status={item.parseStatus} />
                    </TableCell>
                    <TableCell className="text-right">
                      {item.id != null && (
                        <Link
                          className="hover:underline"
                          to="/dashboard/dsh-audit/$id"
                          params={{ id: String(item.id) }}
                        >
                          {t('view')}
                        </Link>
                      )}
                    </TableCell>
                  </TableRow>
                ))}
                {!data.items?.length && (
                  <TableRow>
                    <TableCell colSpan={7} className="h-32 text-center text-muted-foreground">
                      {t('empty')}
                    </TableCell>
                  </TableRow>
                )}
              </TableBody>
            </Table>
          </div>
          <Pages total={data.total} page={page} change={setPage} />
        </>
      )}
    </div>
  )
}

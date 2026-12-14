import { useMemo, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { Card } from '@/shared/ui/card'
import { Input } from '@/shared/ui/input'
import { Button } from '@/shared/ui/button'
import { SearchableSelect, type SearchableSelectGroup } from '@/shared/ui/searchable-select'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/shared/ui/table'
import { Tooltip } from '@/shared/ui/tooltip'
import { useAuditLog } from '@/features/admin/use-audit-log'
import { resolveAuditActionLabel } from '@/features/governance/audit-action-label'

interface AuditActionGroup {
  /** 分组标题的 i18n 键；顺序即下拉里的分组顺序。 */
  labelKey: string
  actions: readonly string[]
}

/**
 * 筛选项的动作码。技能与插件两侧成对出现：漏一侧会让管理员在审计页
 * 找不到对应动作，只能改用全量列表翻页。
 *
 * 这里刻意不列全部 141 个动作码——头像机审、文件浏览这类高频噪声动作留在
 * 全量列表里，筛选只暴露治理与生命周期主干。
 */
const ACTION_GROUPS: readonly AuditActionGroup[] = [
  {
    labelKey: 'auditLog.filterGroup.skillGovernance',
    actions: [
      'SKILL_SUBMIT_REVIEW',
      'SKILL_CONFIRM_PUBLISH',
      'SKILL_REVIEW_WITHDRAW',
      'RERELEASE_SKILL_VERSION',
      'DELETE_SKILL_VERSION',
      'DELETE_SKILL_HARD',
      'REVOKE_PROMOTION_TARGET',
      'YANK_SKILL_VERSION',
      'HIDE_SKILL',
      'UNHIDE_SKILL',
      'ARCHIVE_SKILL',
      'UNARCHIVE_SKILL',
      'SKILL_VISIBILITY_CHANGED',
      'SKILL_VISIBILITY_SUBMITTED',
    ],
  },
  {
    labelKey: 'auditLog.filterGroup.pluginGovernance',
    actions: [
      'PLUGIN_VERSION_ACCEPTED',
      'PLUGIN_SUBMIT_REVIEW',
      'PLUGIN_CONFIRM_PUBLISH',
      'PLUGIN_REVIEW_WITHDRAW',
      'RERELEASE_PLUGIN_VERSION',
      'DELETE_PLUGIN_VERSION',
      'DELETE_PLUGIN',
      'PLUGIN_VERSION_LISTED',
      'PLUGIN_VERSION_UPLOADED',
      'PLUGIN_VERSION_AWAITING_REVIEW',
      'PLUGIN_VERSION_PUBLISH_FAILED',
      'PLUGIN_VERSION_PUBLISH_RETRY',
      'PLUGIN_VERSION_REVIEW_APPROVED',
      'PLUGIN_VERSION_REVIEW_REJECTED',
      'PLUGIN_VISIBILITY_CHANGED',
      'PLUGIN_VISIBILITY_SUBMITTED',
      'YANK_PLUGIN_VERSION',
      'HIDE_PLUGIN',
      'UNHIDE_PLUGIN',
      'ARCHIVE_PLUGIN',
      'UNARCHIVE_PLUGIN',
    ],
  },
  {
    labelKey: 'auditLog.filterGroup.review',
    actions: [
      'REVIEW_SUBMIT',
      'REVIEW_APPROVE',
      'REVIEW_REJECT',
      'REVIEW_WITHDRAW',
      'REPORT_SKILL',
      'RESOLVE_SKILL_REPORT',
      'DISMISS_SKILL_REPORT',
    ],
  },
  {
    labelKey: 'auditLog.filterGroup.promotion',
    actions: [
      'PROMOTION_SUBMIT',
      'PROMOTION_APPROVE',
      'PROMOTION_REJECT',
      'PROMOTION_REVOCATION_SUBMIT',
      'PROMOTION_REVOCATION_APPROVE',
      'PROMOTION_REVOCATION_REJECT',
      'PROMOTION_REVOCATION_DIRECT',
    ],
  },
  {
    labelKey: 'auditLog.filterGroup.platform',
    actions: ['COMPAT_PUBLISH', 'REBUILD_SEARCH_INDEX'],
  },
]

/**
 * Admin audit log page with server-backed filtering. The route owns filter state
 * because the query model maps almost one-to-one to the backend search API.
 */
export function AuditLogPage() {
  const { t, i18n } = useTranslation()
  const [actionFilter, setActionFilter] = useState<string>('')
  const [userIdFilter, setUserIdFilter] = useState('')
  const [requestIdFilter, setRequestIdFilter] = useState('')
  const [ipFilter, setIpFilter] = useState('')
  const [resourceTypeFilter, setResourceTypeFilter] = useState('')
  const [resourceIdFilter, setResourceIdFilter] = useState('')
  const [startTimeFilter, setStartTimeFilter] = useState('')
  const [endTimeFilter, setEndTimeFilter] = useState('')
  const [page, setPage] = useState(0)

  const { data, isLoading } = useAuditLog({
    action: actionFilter || undefined,
    userId: userIdFilter || undefined,
    requestId: requestIdFilter || undefined,
    ipAddress: ipFilter || undefined,
    resourceType: resourceTypeFilter || undefined,
    resourceId: resourceIdFilter || undefined,
    startTime: startTimeFilter ? new Date(startTimeFilter).toISOString() : undefined,
    endTime: endTimeFilter ? new Date(endTimeFilter).toISOString() : undefined,
    page,
    size: 20,
  })

  const actionGroups = useMemo<SearchableSelectGroup[]>(() => [
    { options: [{ value: '', label: t('auditLog.filterAll'), keywords: 'all 全部' }] },
    ...ACTION_GROUPS.map((group) => ({
      label: t(group.labelKey),
      options: group.actions.map((action) => ({
        value: action,
        label: resolveAuditActionLabel(action, t),
        // 原始码作为检索词：英文界面下也能用 SUBMIT_REVIEW 这类码定位。
        keywords: action,
      })),
    })),
  ], [t])

  const formatDate = (dateString: string) => {
    return formatLocalDateTime(dateString, i18n.language)
  }

  const applySearchIndexRebuildFilter = () => {
    setActionFilter('REBUILD_SEARCH_INDEX')
    setResourceTypeFilter('SEARCH_INDEX')
    setPage(0)
  }

  const clearFilters = () => {
    setActionFilter('')
    setUserIdFilter('')
    setRequestIdFilter('')
    setIpFilter('')
    setResourceTypeFilter('')
    setResourceIdFilter('')
    setStartTimeFilter('')
    setEndTimeFilter('')
    setPage(0)
  }

  return (
    <div className="space-y-8 animate-fade-up">
      <div>
        <h1 className="text-4xl font-bold font-heading mb-2">{t('auditLog.title')}</h1>
        <p className="text-muted-foreground text-lg">{t('auditLog.subtitle')}</p>
      </div>

      <Card className="p-5">
        <div className="mb-4 flex flex-wrap gap-2">
          <Button data-analytics-id="admin.audit.rebuild.filter" type="button" variant="outline" size="sm" onClick={applySearchIndexRebuildFilter}>
            {t('auditLog.quickFilterSearchRebuild')}
          </Button>
          <Button data-analytics-id="admin.audit.clear" type="button" variant="outline" size="sm" onClick={clearFilters}>
            {t('auditLog.clearFilters')}
          </Button>
        </div>

        <div className="grid gap-4 md:grid-cols-2 xl:grid-cols-4">
          <SearchableSelect
            data-analytics-id="admin.audit.action.interact"
            searchAnalyticsId="admin.audit.action.search"
            aria-label={t('auditLog.actionFilterLabel')}
            triggerClassName="w-[200px]"
            value={actionFilter}
            onValueChange={(value) => {
              setActionFilter(value)
              setPage(0)
            }}
            groups={actionGroups}
            placeholder={t('auditLog.filterAll')}
            searchPlaceholder={t('auditLog.actionSearchPlaceholder')}
            emptyText={t('auditLog.actionSearchEmpty')}
          />
          <Input data-analytics-id="admin.audit.user.filter"
            placeholder={t('auditLog.userIdPlaceholder')}
            value={userIdFilter}
            onChange={(e) => {
              setUserIdFilter(e.target.value)
              setPage(0)
            }}
          />
          <Input data-analytics-id="admin.audit.request.filter"
            placeholder={t('auditLog.requestIdPlaceholder')}
            value={requestIdFilter}
            onChange={(e) => {
              setRequestIdFilter(e.target.value)
              setPage(0)
            }}
          />
          <Input data-analytics-id="admin.audit.ip.filter"
            placeholder={t('auditLog.ipPlaceholder')}
            value={ipFilter}
            onChange={(e) => {
              setIpFilter(e.target.value)
              setPage(0)
            }}
          />
          <Input data-analytics-id="admin.audit.type.filter"
            placeholder={t('auditLog.resourceTypePlaceholder')}
            value={resourceTypeFilter}
            onChange={(e) => {
              setResourceTypeFilter(e.target.value)
              setPage(0)
            }}
          />
          <Input data-analytics-id="admin.audit.resource.filter"
            placeholder={t('auditLog.resourceIdPlaceholder')}
            value={resourceIdFilter}
            onChange={(e) => {
              setResourceIdFilter(e.target.value)
              setPage(0)
            }}
          />
          <Input data-analytics-id="admin.audit.start.filter"
            type="datetime-local"
            value={startTimeFilter}
            onChange={(e) => {
              setStartTimeFilter(e.target.value)
              setPage(0)
            }}
          />
          <Input data-analytics-id="admin.audit.end.filter"
            type="datetime-local"
            value={endTimeFilter}
            onChange={(e) => {
              setEndTimeFilter(e.target.value)
              setPage(0)
            }}
          />
        </div>
      </Card>

      {isLoading ? (
        <div className="space-y-3">
          {Array.from({ length: 5 }).map((_, i) => (
            <div key={i} className="h-14 animate-shimmer rounded-lg" />
          ))}
        </div>
      ) : !data || data.items.length === 0 ? (
        <Card className="p-12 text-center">
          <p className="text-muted-foreground">{t('auditLog.empty')}</p>
        </Card>
      ) : (
        <>
          <Card>
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>{t('auditLog.colTime')}</TableHead>
                  <TableHead>{t('auditLog.colAction')}</TableHead>
                  <TableHead>{t('auditLog.colUserId')}</TableHead>
                  <TableHead>{t('auditLog.colUsername')}</TableHead>
                  <TableHead>{t('auditLog.colIp')}</TableHead>
                  <TableHead>{t('auditLog.colDetail')}</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {data.items.map((log) => {
                  const detail = log.details || `${log.resourceType || '-'}:${log.resourceId || '-'}`
                  return (
                    <TableRow key={log.id}>
                      <TableCell>{formatDate(log.timestamp)}</TableCell>
                      {/* 操作列展示本地化名称；未知码回退原始码，便于发现漏配文案的动作。 */}
                      <TableCell className="whitespace-nowrap font-medium">
                        {resolveAuditActionLabel(log.action, t)}
                      </TableCell>
                      <TableCell>{log.userId || '-'}</TableCell>
                      <TableCell>{log.username || '-'}</TableCell>
                      <TableCell>{log.ipAddress || '-'}</TableCell>
                      <TableCell className="max-w-md">
                        <Tooltip content={detail} className="w-full">
                          <span className="block w-full truncate text-left">{detail}</span>
                        </Tooltip>
                      </TableCell>
                    </TableRow>
                  )
                })}
              </TableBody>
            </Table>
          </Card>

          <div className="flex justify-between items-center">
            <p className="text-sm text-muted-foreground">
              {t('auditLog.totalRecords', { total: data.total, page: page + 1 })}
            </p>
            <div className="flex gap-2">
              <Button data-analytics-id="admin.audit.previous"
                variant="outline"
                size="sm"
                disabled={page === 0}
                onClick={() => setPage(page - 1)}
              >
                {t('auditLog.prevPage')}
              </Button>
              <Button data-analytics-id="admin.audit.next"
                variant="outline"
                size="sm"
                disabled={(page + 1) * 20 >= data.total}
                onClick={() => setPage(page + 1)}
              >
                {t('auditLog.nextPage')}
              </Button>
            </div>
          </div>
        </>
      )}
    </div>
  )
}

import { Link } from '@tanstack/react-router'
import { buildApiUrl } from '@/api/client'
import { useTranslation } from 'react-i18next'
import type { GovernanceNotification } from '@/api/types'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { Card } from '@/shared/ui/card'
import { Button } from '@/shared/ui/button'

const PLUGIN_WAIVER_REVOKED = 'PLUGIN_WAIVER_REVOKED'

function parseWaiverRevocation(raw: string) {
  try {
    const payload: unknown = JSON.parse(raw)
    if (typeof payload === 'object' && payload !== null && 'reason' in payload && typeof payload.reason === 'string') {
      return {
        reason: payload.reason,
        reportId: 'reportId' in payload && typeof payload.reportId === 'number' ? payload.reportId : undefined,
      }
    }
  } catch {
    return undefined
  }
}

function WaiverRevocation({ raw }: { raw: string }) {
  const { t } = useTranslation()
  const detail = parseWaiverRevocation(raw)
  return (
    <div className="space-y-1 text-sm text-muted-foreground">
      <p>{t('plugin.scanGovernance.red')}</p>
      {detail && <p className="whitespace-pre-wrap break-words">{t('plugin.scanGovernance.reason')} · {detail.reason}</p>}
      <div className="flex flex-wrap gap-3">
        {detail?.reportId != null && <a className="underline" target="_blank" rel="noreferrer"
          href={buildApiUrl('/api/v1/plugins/scan-reports/' + detail.reportId)}>{t('plugin.scanGovernance.evidence')}</a>}
        <Link to="/dashboard/plugins" className="underline">{t('plugin.scanGovernance.nextAction')}</Link>
      </div>
    </div>
  )
}

interface GovernanceNotificationsProps {
  items?: GovernanceNotification[]
  isLoading: boolean
  onMarkRead: (id: number) => void
  isMarkingRead: boolean
}

/**
 * Displays governance notifications and exposes the minimal interaction needed
 * by the dashboard: mark unread items as read. More complex navigation remains
 * outside this component because notification payloads are heterogeneous.
 */
export function GovernanceNotifications({ items, isLoading, onMarkRead, isMarkingRead }: GovernanceNotificationsProps) {
  const { t, i18n } = useTranslation()

  if (isLoading) {
    return <div className="h-32 animate-shimmer rounded-xl" />
  }

  if (!items || items.length === 0) {
    return <Card className="p-10 text-center text-muted-foreground">{t('governance.emptyNotifications')}</Card>
  }

  return (
    <div className="space-y-3">
      {items.map((item) => (
        <Card key={`${item.category}-${item.id ?? item.entityId}`} className="p-4 space-y-2">
          <div className="flex items-center justify-between gap-3">
            <div className="font-medium">{item.category === PLUGIN_WAIVER_REVOKED ? t('plugin.scanGovernance.revoked') : item.title}</div>
            <span className={`rounded-full px-2 py-0.5 text-xs font-semibold ${item.status === 'UNREAD' ? 'bg-primary/10 text-primary' : 'bg-secondary text-secondary-foreground'}`}>
              {item.status}
            </span>
          </div>
          {item.createdAt ? (
            <div className="text-xs text-muted-foreground">
              {formatLocalDateTime(item.createdAt, i18n.language)}
            </div>
          ) : null}
          {item.category === PLUGIN_WAIVER_REVOKED ? <WaiverRevocation raw={item.bodyJson ?? ''} />
            : item.bodyJson ? <div className="text-sm text-muted-foreground break-all">{item.bodyJson}</div> : null}
          {item.status === 'UNREAD' && item.id ? (
            <div className="flex justify-end">
              <Button data-analytics-id="notification.read.request" size="sm" variant="outline" disabled={isMarkingRead} onClick={() => onMarkRead(item.id as number)}>
                {t('governance.markRead')}
              </Button>
            </div>
          ) : null}
        </Card>
      ))}
    </div>
  )
}

import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Shield } from 'lucide-react'
import { Card } from '@/shared/ui/card'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogHeader, DialogTitle, DialogDescription } from '@/shared/ui/dialog'
import { toast } from '@/shared/lib/toast'
import {
  usePluginSecurityAudits,
  useRetryPluginSecurityScan,
  useRetrySecurityScan,
  useSecurityAudits,
} from './use-security-audit'
import { getSecurityAuditDisplayState } from './display-state'
import { VerdictBadge } from './verdict-badge'
import { SecurityAuditSection } from './security-audit-section'

/** 插件版本按 `namespace/slug/version` 寻址；技能版本按 `skillId/versionId`。 */
export interface SecurityAuditPluginTarget {
  namespace: string
  slug: string
  version: string
}

type SecurityAuditSummaryProps = {
  versionStatus?: string
  canRetry?: boolean
} & (
  | { skillId: number; versionId: number; plugin?: undefined }
  | { plugin: SecurityAuditPluginTarget; skillId?: undefined; versionId?: undefined }
)

/**
 * 侧栏的扫描摘要卡。技能与插件共用这一张卡：标题、扫描器行、裁决徽标、
 * 问题总数、重试与「查看详情」入口都只有一份实现，两侧只差寻址方式。
 */
export function SecurityAuditSummary({ skillId, versionId, plugin, versionStatus, canRetry = false }: SecurityAuditSummaryProps) {
  const { t } = useTranslation()
  const skillAudits = useSecurityAudits(skillId, versionId)
  const pluginAudits = usePluginSecurityAudits(plugin?.namespace, plugin?.slug, plugin?.version)
  const audits = plugin ? pluginAudits.data : skillAudits.data
  const [dialogOpen, setDialogOpen] = useState(false)
  const retrySkill = useRetrySecurityScan(skillId ?? 0, versionId ?? 0)
  const retryPlugin = useRetryPluginSecurityScan(plugin?.namespace, plugin?.slug, plugin?.version)
  const retryPending = plugin ? retryPlugin.isPending : retrySkill.isPending
  const retry = () => {
    const options = {
      onSuccess: () => toast.success(t('securityAudit.retrySuccess')),
      onError: (error: unknown) => toast.error(
        t('securityAudit.retryError'),
        error instanceof Error ? error.message : undefined,
      ),
    }
    if (plugin) {
      retryPlugin.mutate(undefined, options)
      return
    }
    retrySkill.mutate(undefined, options)
  }

  if (!audits || audits.length === 0) {
    return null
  }

  const totalFindings = audits.reduce((sum, a) => sum + a.findingsCount, 0)

  return (
    <>
      <Card className="p-5 space-y-3">
        <div className="flex items-center gap-2">
          <Shield className="w-4 h-4 text-muted-foreground" />
          <span className="text-sm font-semibold font-heading text-foreground">
            {t('securityAudit.title')}
          </span>
        </div>
        <div className="space-y-2">
          {audits.map((audit) => (
            <div
              key={audit.id}
              className="flex items-center justify-between rounded-xl border border-border/60 bg-secondary/20 p-3"
            >
              <span className="text-xs font-mono text-muted-foreground">{audit.scannerType}</span>
              <VerdictBadge displayState={getSecurityAuditDisplayState(audit, versionStatus)} />
            </div>
          ))}
        </div>
        <p className="text-xs text-muted-foreground">
          {t('securityAudit.totalFindings', { count: totalFindings })}
        </p>
        {canRetry && versionStatus === 'SCAN_FAILED' && (
          <Button data-analytics-id="security.scan.retry"
            size="sm"
            className="w-full"
            disabled={retryPending}
            onClick={retry}
          >
            {retryPending ? t('securityAudit.retrying') : t('securityAudit.retry')}
          </Button>
        )}
        <Button data-analytics-id="security.scan.open" variant="outline" size="sm" className="w-full" onClick={() => setDialogOpen(true)}>
          {t('securityAudit.viewDetails')}
        </Button>
      </Card>

      <Dialog open={dialogOpen} onOpenChange={setDialogOpen}>
        <DialogContent closeAnalyticsId="security.scan.close" className="w-[min(calc(100vw-2rem),48rem)] max-h-[calc(100vh-2rem)] overflow-hidden flex flex-col">
          <DialogHeader className="shrink-0">
            <DialogTitle>{t('securityAudit.title')}</DialogTitle>
            <DialogDescription>{t('securityAudit.dialogDescription')}</DialogDescription>
          </DialogHeader>
          <div className="-mx-8 -mb-8 overflow-y-auto overscroll-contain px-8 pb-8">
            <SecurityAuditSection audits={audits} versionStatus={versionStatus} bare />
          </div>
        </DialogContent>
      </Dialog>
    </>
  )
}

import { useQuery } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { ApiError, fetchJson, WEB_API_PREFIX } from '@/api/client'
import { useAuth } from '@/features/auth/use-auth'
import type { SecurityAuditRecord, SecurityVerdict } from '@/features/security-audit/types'
import { Card } from '@/shared/ui/card'

/**
 * 把统一审计的裁决投影回治理侧沿用的四档文案。
 *
 * <p>技能侧与插件侧共用一张 `security_audit` 表，`verdict` 是 `SAFE/SUSPICIOUS/DANGEROUS/BLOCKED`。
 * 文案键仍按旧的四档（clear/review/red）保留：它们是 S26 门禁里逐语言锁死的键，
 * 改名只会让两边分叉，投影放在这一层最省事；`BLOCKED` 与 `DANGEROUS` 都落到"有红线"。
 */
function verdictKey(verdict: SecurityVerdict): string {
  switch (verdict) {
    case 'SAFE':
      return 'clear'
    case 'SUSPICIOUS':
      return 'review'
    default:
      return 'red'
  }
}

/** Only the management area mounts this; the server re-checks access on every request. */
export function PluginScanReport({ namespace, slug, version }: { namespace: string; slug: string; version: string }) {
  const { t } = useTranslation()
  const { user } = useAuth()
  const audits = useQuery({
    queryKey: ['plugins', 'security-audit', namespace, slug, version, user?.userId],
    queryFn: async ({ signal }) => {
      try {
        return await fetchJson<SecurityAuditRecord[]>(
          `${WEB_API_PREFIX}/plugins/${encodeURIComponent(namespace)}/${encodeURIComponent(slug)}/versions/${encodeURIComponent(version)}/security-audit`,
          { signal },
        )
      } catch (error) {
        // 与技能侧 useSecurityAudits 同口径：404 表示这一版没有留审计（扫描失败 / 尚未产出），
        // 是常态而非取数失败——返回空，页面据此整块不渲染，也不弹全局错误。
        if (error instanceof ApiError && error.status === 404) {
          return []
        }
        throw error
      }
    },
    enabled: Boolean(user),
    retry: false,
    // 上面已把 404 收敛成空：其余错误由本区块自己说明，不再叠一条全局 toast。
    meta: { skipGlobalErrorHandler: true },
  })
  if (audits.isPending) {
    return (
      <Card className="p-5" role="status">
        <p className="text-sm text-muted-foreground">{t('common.loading')}</p>
      </Card>
    )
  }
  if (audits.isError) {
    return (
      <Card className="p-5" role="alert">
        <p className="text-sm text-destructive">{t('plugin.scan.reportUnavailable')}</p>
      </Card>
    )
  }
  const latest = audits.data?.[0]
  if (!latest) return null
  return <Card className="space-y-3 p-5">
    <h2 className="text-sm font-semibold font-heading text-foreground">{t('review.scanSummary')}</h2>
    <p className="text-sm text-foreground">
      {latest.verdict ? t(`plugin.scan.verdict.${verdictKey(latest.verdict)}`) : '—'}
    </p>
    {latest.findings && latest.findings.length > 0 && <details>
      <summary className="cursor-pointer text-sm text-muted-foreground">{t('reviewWorkbench.viewScanEvidence')}</summary>
      <pre className="mt-2 max-h-96 overflow-auto whitespace-pre-wrap break-all text-xs">{JSON.stringify(latest.findings, null, 2)}</pre>
    </details>}
  </Card>
}

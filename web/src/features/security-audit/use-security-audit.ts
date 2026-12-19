import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ApiError, fetchJson, getCsrfHeaders, WEB_API_PREFIX } from '@/api/client'
import type { SecurityAuditRecord } from './types'

async function fetchSecurityAudits(
  skillId: number,
  versionId: number
): Promise<SecurityAuditRecord[]> {
  try {
    return await fetchJson(`/api/v1/skills/${skillId}/versions/${versionId}/security-audit`)
  } catch (error) {
    // Treat 404 (no audit exists) as empty — this is the expected state
    // for skills that have not been scanned.
    if (error instanceof ApiError && error.status === 404) {
      return []
    }
    throw error
  }
}

export function useSecurityAudits(
  skillId: number | undefined,
  versionId: number | undefined
) {
  return useQuery({
    queryKey: ['security-audits', skillId, versionId],
    queryFn: () => fetchSecurityAudits(skillId!, versionId!),
    enabled: !!skillId && !!versionId,
    staleTime: 30_000,
    // Most versions have no audit; avoid retrying on expected empty/404.
    retry: false,
  })
}

export function useRetrySecurityScan(skillId: number, versionId: number) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: () => fetchJson(`/api/v1/skills/${skillId}/versions/${versionId}/security-audit/retry`, {
      method: 'POST',
      headers: getCsrfHeaders(),
    }),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['security-audits', skillId, versionId] })
      void queryClient.invalidateQueries({ queryKey: ['skills'] })
    },
  })
}

/**
 * 插件版本的扫描轮次，与技能侧同一条查询语义、同一个表（`security_audit`），
 * 只有寻址方式不同：技能按 skillId + versionId，插件按 `namespace/slug/version`。
 *
 * <p>404 表示这一版还没有留审计（扫描中 / 扫描失败 / 尚未产出），是常态，
 * 与技能侧一样收敛成空数组——调用方据此整块不渲染。
 */
export function usePluginSecurityAudits(namespace?: string, slug?: string, version?: string) {
  return useQuery({
    queryKey: ['plugins', 'security-audit', namespace, slug, version],
    queryFn: async (): Promise<SecurityAuditRecord[]> => {
      const path = [namespace, slug].map(part => encodeURIComponent(part ?? '')).join('/')
      try {
        return await fetchJson(
          `${WEB_API_PREFIX}/plugins/${path}/versions/${encodeURIComponent(version ?? '')}/security-audit`,
        )
      } catch (error) {
        if (error instanceof ApiError && error.status === 404) {
          return []
        }
        throw error
      }
    },
    enabled: !!namespace && !!slug && !!version,
    staleTime: 30_000,
    retry: false,
    // 本区块自己说明取数失败，不再叠一条全局 toast。
    meta: { skipGlobalErrorHandler: true },
  })
}

/** 插件版本的重扫；端点与技能侧同形（`POST .../security-audit/retry`）。 */
export function useRetryPluginSecurityScan(namespace?: string, slug?: string, version?: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: () => {
      const path = [namespace, slug].map(part => encodeURIComponent(part ?? '')).join('/')
      return fetchJson(
        `${WEB_API_PREFIX}/plugins/${path}/versions/${encodeURIComponent(version ?? '')}/security-audit/retry`,
        { method: 'POST', headers: getCsrfHeaders() },
      )
    },
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['plugins', 'security-audit', namespace, slug, version] })
      void queryClient.invalidateQueries({ queryKey: ['plugins'] })
    },
  })
}

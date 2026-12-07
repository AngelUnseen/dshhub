import { useQuery } from '@tanstack/react-query'
import { fetchJson, WEB_API_PREFIX } from '@/api/client'
import type { PagedResponse } from '@/api/types'
import type { components } from '@/api/generated/schema'
import { getPluginVersionsQueryKey } from '@/shared/hooks/query-keys'

type PluginVersionSummary = components['schemas']['PluginVersionSummaryResponse']

/**
 * 插件版本历史（只读）。
 *
 * <p>与技能侧 `useSkillVersions` 同形：接口分页返回，这里只取当前页的 `items`；详情响应
 * 不再内联 `versions`，历史区块单独取 `GET /plugins/{namespace}/{slug}/versions`。
 * 未上架插件没有可读版本（该接口 404），所以只在已上架口径下发起请求——草稿横幅自己交代状态。
 */
export function usePluginVersions(namespace: string, slug: string, enabled = true) {
  const path = [namespace, slug].map(encodeURIComponent).join('/')
  return useQuery({
    queryKey: getPluginVersionsQueryKey(namespace, slug),
    queryFn: async ({ signal }) => {
      const page = await fetchJson<PagedResponse<PluginVersionSummary>>(
        `${WEB_API_PREFIX}/plugins/${path}/versions`,
        { signal },
      )
      return page.items
    },
    enabled: enabled && !!namespace && !!slug,
  })
}

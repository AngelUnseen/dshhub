import { useQuery } from '@tanstack/react-query'
import { fetchJson, WEB_API_PREFIX } from '@/api/client'
import type { PagedResponse } from '@/api/types'
import type { components } from '@/api/generated/schema'
import { getPluginVersionsQueryKey } from '@/shared/hooks/query-keys'

type PluginVersion = components['schemas']['PluginVersionResponse']

/**
 * 插件版本历史（只读）。
 *
 * <p>与技能侧 `useSkillVersions` 同形：接口分页返回，这里只取当前页的 `items`；详情响应
 * 不再内联 `versions`，历史区块单独取 `GET /plugins/{namespace}/{slug}/versions`。
 *
 * <p>可见范围由服务端按身份判定：作者与空间治理者拿到全部状态，其他人只有 `PUBLISHED`；
 * 从未上架的插件仅作者本人能列出（其余 404）。因此这不带"仅已上架才请求"的门——草稿态的
 * 作者同样要看见自己的版本历史，与技能侧一致。
 */
export function usePluginVersions(namespace: string, slug: string, enabled = true) {
  const path = [namespace, slug].map(encodeURIComponent).join('/')
  return useQuery({
    queryKey: getPluginVersionsQueryKey(namespace, slug),
    queryFn: async ({ signal }) => {
      const page = await fetchJson<PagedResponse<PluginVersion>>(
        `${WEB_API_PREFIX}/plugins/${path}/versions`,
        { signal },
      )
      return page.items
    },
    enabled: enabled && !!namespace && !!slug,
  })
}

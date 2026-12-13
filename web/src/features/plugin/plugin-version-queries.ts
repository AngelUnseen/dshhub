import { useQuery } from '@tanstack/react-query'
import { fetchJson, WEB_API_PREFIX } from '@/api/client'
import type { PagedResponse } from '@/api/types'
import type { components } from '@/api/generated/schema'
import { getPluginVersionsQueryKey } from '@/shared/hooks/query-keys'
import { PLUGIN_IN_FLIGHT_STATUSES } from '@/features/plugin/plugin-label-queries'

type PluginVersion = components['schemas']['PluginVersionResponse']

/**
 * 版本行。服务端已经下发 `fileCount`（与技能侧同名字段同义），但本地生成的
 * `schema.d.ts` 还没跟上——下次 `pnpm generate-api` 后可以把这条扩展删掉，
 * 换成 `PluginVersionResponse` 即可，读法不变。
 */
export type PluginVersionRow = PluginVersion & { fileCount?: number | null }

const PLUGIN_POLL_INTERVAL_MS = 5_000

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
  // 与详情同口径：路由参数里可能带 `@` 前缀，请求前统一去掉。
  const resolvedNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
  const path = [resolvedNamespace, slug].map(encodeURIComponent).join('/')
  return useQuery({
    queryKey: getPluginVersionsQueryKey(resolvedNamespace, slug),
    queryFn: async ({ signal }) => {
      const page = await fetchJson<PagedResponse<PluginVersionRow>>(
        `${WEB_API_PREFIX}/plugins/${path}/versions`,
        { signal },
      )
      return page.items
    },
    enabled: enabled && !!namespace && !!slug,
    // 与技能侧 useSkillVersions 同形：任一版本还在扫描中就 5s 轮询，版本行自己走到终态。
    refetchInterval: query => query.state.status !== 'error'
      && (query.state.data ?? []).some(version =>
        (PLUGIN_IN_FLIGHT_STATUSES as readonly string[]).includes(version.status ?? ''))
      ? PLUGIN_POLL_INTERVAL_MS : false,
  })
}

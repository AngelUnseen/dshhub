import { useQuery } from '@tanstack/react-query'
import { fetchJson, WEB_API_PREFIX } from '@/api/client'
import type { PagedResponse } from '@/api/types'
import type { components } from '@/api/generated/schema'
import { getPluginVersionsQueryKey } from '@/shared/hooks/query-keys'
import { PLUGIN_IN_FLIGHT_STATUSES } from '@/features/plugin/plugin-label-queries'

type PluginVersion = components['schemas']['PluginVersionResponse']

/**
 * 版本行：直接取生成契约。`fileCount` 已随 `generate-api` 落地（与技能侧同名字段同义），
 * 不再需要手写扩展。
 */
export type PluginVersionRow = PluginVersion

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
    // 与同页其它只读 query 一致：版本列表是匿名可读的详情附属数据，
    // 读取失败只影响本区块，不触发全局 401 硬跳登录（否则未登录访客会被整页踢走）。
    meta: { skipGlobalErrorHandler: true },
    // 与技能侧 useSkillVersions 同形：任一版本还在扫描中就 5s 轮询，版本行自己走到终态。
    refetchInterval: query => query.state.status !== 'error'
      && (query.state.data ?? []).some(version =>
        (PLUGIN_IN_FLIGHT_STATUSES as readonly string[]).includes(version.status ?? ''))
      ? PLUGIN_POLL_INTERVAL_MS : false,
  })
}

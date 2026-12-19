import { useQuery } from '@tanstack/react-query'
import { fetchText, WEB_API_PREFIX } from '@/api/client'

/**
 * 概述正文取数：`GET /api/web/plugins/{ns}/{slug}/versions/{version}/file?path=README.md`，
 * 与技能详情页的 `useSkillReadme` **同一个端点形状**（版本段 + `path` query param + 纯文本）。
 *
 * <p>插件版本只保留 README 快照，服务端因此只认包根 README 的候选名（`README.md` 等），
 * 其余路径回 404「文件不存在」。正文不进详情包；这个版本没有 README 时服务端回 204，
 * `fetchText` 得到空串——**空串是正常结果，不是错误**。
 */
export function pluginReadmeQueryKey(namespace: string, slug: string, version: string) {
  return ['plugins', namespace, slug, 'versions', version, 'file', 'README.md'] as const
}

export function usePluginReadme(namespace: string, slug: string, version: string | null, enabled = true) {
  const cleanNamespace = namespace.startsWith('@') ? namespace.slice(1) : namespace
  return useQuery({
    queryKey: pluginReadmeQueryKey(namespace, slug, version ?? ''),
    queryFn: ({ signal }) => fetchText(
      `${WEB_API_PREFIX}/plugins/${cleanNamespace}/${encodeURIComponent(slug)}`
        + `/versions/${encodeURIComponent(version ?? '')}/file?path=README.md`,
      { signal },
    ),
    enabled: enabled && !!namespace && !!slug && !!version,
    // 204 / 权限外的错误都在页面内自成一块展示：不叠全局 toast（与扫描报告同一条纪律）。
    meta: { skipGlobalErrorHandler: true },
    retry: false,
  })
}

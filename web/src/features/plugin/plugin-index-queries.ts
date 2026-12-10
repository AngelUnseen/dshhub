import { useQuery } from '@tanstack/react-query'
import { pluginIndexUrl } from './plugin-index-url'
import { getPluginIndexSourceQueryKey } from '@/shared/hooks/query-keys'

const PROBE_TIMEOUT_MS = 8_000

/**
 * 索引源地址（前端拼 + 同源探测）。
 *
 * <p>地址由 {@link pluginIndexUrl} 按"当前源站 + 部署 base path"拼出，随后真的请求一次
 * `/dsh/index.json`：拿不到就不再展示地址，页面改为错误文案。理由是市场页要把地址交给用户
 * 复制到 DSH 客户端，展示一个 404（索引未构建、market 关闭、纯静态托管没有反代）的链接
 * 比不展示更糟。
 *
 * <p>只探测可用性、不读正文：索引 JSON 随插件数增长，每次打开市场页拉一遍不值得。
 * `content-type` 必须含 json——base path 漏配时请求会落到 SPA 兜底返回 200 的 HTML，
 * 只看状态码会把假地址判成可用。
 *
 * <p>`enabled` 供"地址只在弹窗里展示"的入口使用：探测是给复制者用的，弹窗没打开时没必要发。
 */
export function usePluginIndexUrl({ enabled = true }: { enabled?: boolean } = {}) {
  const url = pluginIndexUrl(window.location.origin)
  return useQuery({
    queryKey: getPluginIndexSourceQueryKey(url),
    queryFn: ({ signal }) => probePluginIndex(url, signal),
    // 索引构建状态变化不快，探测结果短时复用，避免列表翻页时反复打同一个地址。
    staleTime: 5 * 60 * 1000,
    retry: 1,
    enabled,
  })
}

async function probePluginIndex(url: string, signal: AbortSignal): Promise<string> {
  const response = await fetch(url, {
    method: 'HEAD',
    cache: 'no-store',
    signal: withProbeTimeout(signal),
  })
  if (!response.ok) {
    throw new Error(`plugin index probe failed: ${response.status}`)
  }
  const contentType = response.headers.get('content-type') ?? ''
  if (!contentType.toLowerCase().includes('json')) {
    throw new Error(`plugin index probe got unexpected content-type: ${contentType}`)
  }
  return url
}

/** 探测是页面装饰性的请求，不能把用户挂在加载态上：超时即按不可用处理。 */
function withProbeTimeout(signal: AbortSignal): AbortSignal {
  if (typeof AbortSignal.timeout !== 'function' || typeof AbortSignal.any !== 'function') {
    return signal
  }
  return AbortSignal.any([signal, AbortSignal.timeout(PROBE_TIMEOUT_MS)])
}

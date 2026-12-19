import { BASE_PATH } from '@/shared/lib/base-path'

/** 索引文档路径：`/dsh/**` 一直是后端接口，不是前端产物。 */
export const PLUGIN_INDEX_PATH = '/dsh/index.json'

/**
 * 索引源地址 = 当前源站 + 部署 base path + `/dsh/index.json`。
 *
 * <p>走的是前端同源反代：Web 容器 nginx 的 `location ^~ /dsh/`、vite dev 的 `/dsh` 代理、
 * ingress 把 `/` 交给 web 容器，三者都让这个地址落在"用户此刻访问的域名"下。
 * 所以域名取 `window.location.origin`，而不是部署配置里的公网地址——
 * 用户从哪个域名打开页面，也就只能从那个域名访问到索引。
 *
 * <p>不覆盖"前端纯静态托管、后端只在另一个域"的拓扑：那里没有 `/dsh/` 反代，
 * 页面探测会失败并报错，而不是展示一个不存在的链接。
 *
 * @param origin 浏览器地址栏的源站（含端口）
 * @param basePath Vite `base`（默认取构建时的部署 base path，恒以 `/` 结尾）
 */
export function pluginIndexUrl(origin: string, basePath: string = BASE_PATH): string {
  const prefix = basePath === '/' ? '' : basePath.replace(/\/+$/, '')
  return `${origin.replace(/\/+$/, '')}${prefix}${PLUGIN_INDEX_PATH}`
}

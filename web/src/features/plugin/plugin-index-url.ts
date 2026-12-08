import { withBasePath } from '@/shared/lib/base-path'

/**
 * 索引源地址：页面按当前访问的域名（或 IP）拼出的固定文本。
 *
 * <p>它是一份静态约定，不依赖任何接口：`/dsh/index.json` 由后端直接提供，绝对前缀
 * 就是用户此刻访问的源站（含部署 base path），与索引文档里 `homepage` 的生成口径一致。
 * 因此不再为这一个字符串发请求，也就没有"索引暂不可用"这种只能靠接口失败才出现的状态。
 */
export function pluginIndexUrl(origin: string): string {
  return `${origin.replace(/\/+$/, '')}${withBasePath('/dsh/index.json')}`
}

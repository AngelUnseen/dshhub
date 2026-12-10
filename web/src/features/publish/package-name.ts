/**
 * npm 包名的「主体段」：`@team/demo` → `demo`，`demo` → `demo`。
 *
 * 展示坐标与派生插件 slug 都只用这一段。后端 `PluginSlugRules#fromPackageName` 同样取最后一个
 * `/` 之后的段，因此这里对「包名主体」的理解与后端一致（归一化只在 slug 侧发生）。
 */
export function packageBareName(packageName: string): string {
  const trimmed = packageName.trim()
  const slash = trimmed.lastIndexOf('/')
  return slash >= 0 ? trimmed.slice(slash + 1) : trimmed
}

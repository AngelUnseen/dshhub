/**
 * 插件安装提示词的前端组装（服务端 PluginQueryService#installPrompt 已删除）。
 *
 * 设计口径（design §7.2.1 修订）：
 * - 服务端只下发 `packageName` 与 `publishedVersion.version` 两个事实字段，不再渲染整句；
 * - 句中出现的包名与版本由**同一个** `coordinate` 变量派生，因此天然逐字符一致
 *   （原 S17 的"两处版本必须相等"约束由单变量保证，而不是靠服务端拼两次）；
 * - 命令形态退回 DSH 插件命令：`dsh plugin --profile <profile> add pkg@ver`；
 *   已上架版本解析出 registry 时追加 `--registry <url>`（内网源的包不带源会装到公网同名包或 404）。
 *   `<profile>` 保持字面占位——profile 是 DSH 侧的本机配置，站点无从得知，
 *   由复制者在 DSH 里替换；提示词因此必须显式交代"要替换占位符"，否则复制出去是条假命令。
 */

/** 详情超过 60s 就重取，避免复制到已撤版本（沿用原 S17 的续命窗口）。 */
export const INSTALL_PROMPT_MAX_AGE_MS = 60_000

/**
 * 拼 `pkg@version` 坐标；包名或版本缺一即返回 `null`（页面据此不渲染安装块）。
 * 未上架、或不在公开索引（受限范围）的插件都不会走到这里：版本取自已上架版本。
 */
export function pluginInstallCoordinate(
  packageName?: string | null,
  version?: string | null,
): string | null {
  if (!packageName || !version) return null
  return `${packageName}@${version}`
}

/** DSH 插件命令；`<profile>` 为占位符，逐字符保留（PRD §5.3 ③ 的命令骨架）。 */
export function pluginInstallCommand(coordinate: string, registry?: string | null): string {
  const command = `dsh plugin --profile <profile> add ${coordinate}`
  // 内网源的包必须显式带源：不带时 npm 会去公网同名包或直接 404。
  return registry ? `${command} --registry ${registry}` : command
}

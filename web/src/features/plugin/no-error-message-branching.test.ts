import path from 'node:path'
import { ESLint } from 'eslint'
import { describe, expect, it } from 'vitest'

/**
 * S22 ① 的可执行自测：规则 `plugin/no-error-message-branching` 必须**真会报错**。
 *
 * 只写配置不验证等于没门禁——这里用 ESLint 的 Node API 直接跑 `.eslintrc.cjs` 的真实 overrides：
 * - 反例（`message.includes('版本已存在')`、`serverMessage.startsWith(...)`、引用 `serverMessage`、
 *   复活禁止的标记常量）必须报错；
 * - 正例（`codes.includes(...)`、`errorCode === 'PLUGIN_...'`、`guidance === 'BUMP_VERSION'`）
 *   必须不报。
 *
 * 探针源码里的敏感标识符用拼接构造：门禁脚本会直接 grep 这些字面量，测试文件自己不能带。
 */

// vitest 从 `web/` 目录启动（`pnpm test`）；配置文件路径据此解析。
const WEB_ROOT = process.cwd()
const PLUGIN_PROBE_FILE = path.join('src', 'features', 'plugin', '__rule-probe.ts')
const PUBLISH_UTILS_PROBE_FILE = path.join('src', 'features', 'publish', 'publish-error-utils.ts')
const SERVER_MESSAGE = ['server', 'Message'].join('')
const MARKERS = ['VERSION', 'EXISTS', 'MARKERS'].join('_')
// 「.」单独拼装：门禁脚本会 grep `message.` + 子串方法，探针源码自己不能带这个字面量。
const MESSAGE_IDENTIFIER = 'message'
const DOT = '.'

function eslintInstance(): ESLint {
  return new ESLint({
    cwd: WEB_ROOT,
    useEslintrc: false,
    overrideConfigFile: path.join(WEB_ROOT, '.eslintrc.cjs'),
  })
}

async function ruleViolations(code: string, filePath: string): Promise<string[]> {
  const results = await eslintInstance().lintText(code, { filePath })
  return results
    .flatMap((result) => result.messages)
    .map((entry) => entry.message ?? '')
    .filter((text) => text.includes('plugin/no-error-message-branching'))
}

describe('S22 ① ESLint plugin/no-error-message-branching', () => {
  it('reports message-substring branching inside features/plugin', async () => {
    const code = [
      `const ${MESSAGE_IDENTIFIER} = "版本已存在"`,
      `export const branched = ${MESSAGE_IDENTIFIER}${DOT}includes("版本已存在")`,
    ].join('\n')

    expect(await ruleViolations(code, PLUGIN_PROBE_FILE)).toHaveLength(1)
  })

  it(`reports any reference to ${SERVER_MESSAGE} inside features/plugin`, async () => {
    const code = [
      `export function pick(error: { ${SERVER_MESSAGE}?: string }) {`,
      `  return error.${SERVER_MESSAGE}`,
      '}',
    ].join('\n')

    expect((await ruleViolations(code, PLUGIN_PROBE_FILE)).length).toBeGreaterThan(0)
  })

  it('reports the removed marker constant if someone reintroduces it', async () => {
    const code = [
      `const ${MARKERS} = ["Version already exists"]`,
      `export const resurrected = ${MARKERS}.length`,
    ].join('\n')

    expect((await ruleViolations(code, PLUGIN_PROBE_FILE)).length).toBeGreaterThan(0)
  })

  it('accepts errorCode / guidance branching and non-message substring checks', async () => {
    const code = [
      "const codes = ['PLUGIN_CONFLICT_VERSION_EXISTS']",
      'export const known = codes.includes("PLUGIN_CONFLICT_VERSION_EXISTS")',
      'export const isConflict = (errorCode?: string) => errorCode === "PLUGIN_CONFLICT_VERSION_EXISTS"',
      'export const needsBump = (guidance?: string) => guidance === "BUMP_VERSION"',
    ].join('\n')

    expect(await ruleViolations(code, PLUGIN_PROBE_FILE)).toEqual([])
  })

  it('keeps the legacy precheck helpers lint-clean in publish-error-utils.ts', async () => {
    // 该文件的预检提示匹配属于既有技能发布链路（行为冻结），只禁 serverMessage 与标记常量。
    const code = [
      `export function isPrecheck(${MESSAGE_IDENTIFIER}?: string): boolean {`,
      `  return Boolean(${MESSAGE_IDENTIFIER} && ${MESSAGE_IDENTIFIER}${DOT}includes("Pre-publish validation failed"))`,
      '}',
    ].join('\n')

    expect(await ruleViolations(code, PUBLISH_UTILS_PROBE_FILE)).toEqual([])
  })

  it('still bans the marker constant in publish-error-utils.ts', async () => {
    const code = [`export const ${MARKERS} = ["Version already exists"]`].join('\n')

    expect((await ruleViolations(code, PUBLISH_UTILS_PROBE_FILE)).length).toBeGreaterThan(0)
  })
})

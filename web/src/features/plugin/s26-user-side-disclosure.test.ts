import { readdirSync, readFileSync, statSync } from 'node:fs'
import path from 'node:path'
import { describe, expect, it } from 'vitest'

/**
 * S26（v2.20 ②）：用户侧不展示任何扫描披露，治理侧仍完整。
 *
 * 这份用例与 `make web-lint-gate` 的 S26 段是**两条独立的防线**：
 * - 门禁脚本守仓库级"不要写出来"（提交前就会拦）；
 * - 这里守"已经写出来的代码里没有出现"，并且可以断言 i18n 键的实际存在性。
 *
 * 但两条防线的**扫描面必须是同一份数据**：`scripts/s26-user-side-scope.json`。
 * T07 首版把用户侧写成两个页面文件的白名单，QA 用两个探针就证明整类逃逸：
 * ① `shared/components/scan-note.tsx` 里写治理侧键、页面只 import 一下；
 * ② T11 才建的 `pages/dashboard/my-plugins.tsx` 完全不在白名单里。
 * 两份清单各写一遍就是同一个洞的两份拷贝，所以规则数据只有这一份文件：
 * 改它，python 门禁与这份用例同时生效；不存在"A 侧改了 B 侧没改"。
 *
 * 四条纪律：
 * 1. 四类披露组件（`security-disclosure` / `verdict-meta` / `capability-labels` /
 *    `red-line-labels`）在任何用户侧源码里都不得出现；
 * 2. 治理侧专用 i18n 前缀（`plugin.scan.*`）四语言必须齐全，但用户侧界面不得渲染它；
 * 3. 用户侧任何界面都不得出现浏览数（PRD §11 验收 4），市场卡片与「我的插件」都只给复制次数；
 * 4. 市场卡片 / 详情页（T09 创建）不得渲染裁决、能力、红线、证据、免责节点。
 *
 * 组件名与键前缀都用**拼接构造**：门禁脚本会 grep 这些字面量，测试文件自己不能带，
 * 否则"断言不存在"的用例会变成"存在"的来源（与 `no-error-message-branching.test.ts` 同一手法）。
 */
const WEB_ROOT = process.cwd()
const REPO_ROOT = path.resolve(WEB_ROOT, '..')
const SRC_DIR = path.join(WEB_ROOT, 'src')
const SCOPE_FILE = path.join(REPO_ROOT, 'scripts', 's26-user-side-scope.json')
const GATE_SCRIPT = path.join(REPO_ROOT, 'scripts', 'check-plugin-web-lint-gate.py')
const SCOPE_SCHEMA_VERSION = 1

const USER_PAGES = [
  path.join(SRC_DIR, 'pages', 'plugins.tsx'),
  path.join(SRC_DIR, 'pages', 'plugin-detail.tsx'),
]
const DISCLOSURE_MODULES = [
  ['security', 'disclosure'].join('-'),
  ['verdict', 'meta'].join('-'),
  ['capability', 'labels'].join('-'),
  ['red', 'line', 'labels'].join('-'),
]
const GOVERNANCE_I18N_PREFIX = ['plugin', 'scan', ''].join('.')
const GOVERNANCE_I18N_CONSTANT = ['PLUGIN', 'GOVERNANCE', 'ONLY', 'I18N', 'PREFIX'].join('_')
const VIEW_COUNT_TOKEN = ['view', 'Count'].join('')

/** 契约文件唯一被放行的声明行（与 scope JSON 的 lineExempt.match 逐字符一致）。 */
const GOVERNANCE_PREFIX_DECLARATION = `export const ${GOVERNANCE_I18N_CONSTANT} = '${GOVERNANCE_I18N_PREFIX}'`

/** 用户侧不得渲染的披露节点标识（T09 页面里出现即失败）。 */
const FORBIDDEN_RENDER_TOKENS = [
  'verdict',
  'capabilit',
  'redLine',
  'red_line',
  'evidence',
  'disclaimer',
  'toolVersion',
  'scannedAt',
  VIEW_COUNT_TOKEN,
]

interface ScopeRoot {
  readonly path?: string
  readonly basenamePrefix?: string
}

interface ScopeExemption {
  readonly path: string
  readonly reason: string
  readonly expectedFrom?: string
  /** 行级豁免：该文件只有命中 match 的代码行被放行，其余照查（与 python `_line_exempt_matches` 对齐）。 */
  readonly lineExempt?: { readonly match: string }
}

interface ScopeSection {
  readonly roots: readonly (string | ScopeRoot)[]
  readonly exemptions?: readonly ScopeExemption[]
}

interface ScopeFile {
  readonly schemaVersion: number
  readonly suffixes: readonly string[]
  readonly testSuffixes: readonly string[]
  readonly userSide: ScopeSection & { readonly exemptions: readonly ScopeExemption[] }
  readonly endorsement: ScopeSection
}

interface SourceFile {
  readonly path: string
  readonly text: string
  /** 行级豁免的 match 串：命中任一串的代码行被放行（空数组 = 无行级豁免）。 */
  readonly exemptLines: readonly string[]
}

/**
 * 仓库刻意不依赖 `@types/node`：`web/test/*.d.ts` 只声明了测试需要的最小 Node 面
 * （`readFileSync` / `readdirSync` / `statSync` / `path.join`）。因此这里用 `statSync`
 * 的抛错来表达"不存在"，而不是再往共享声明文件里加成员。
 */
function fileExists(absolute: string): boolean {
  try {
    statSync(absolute)
    return true
  } catch {
    return false
  }
}

function toPosix(value: string): string {
  return value.split('\\').join('/')
}

function basenameOf(absolute: string): string {
  const parts = toPosix(absolute).split('/')
  return parts[parts.length - 1] ?? ''
}

/** 用字符串前缀裁剪而不是 `path.relative`：同一份最小 Node 面在 Windows 与 POSIX 都要成立。 */
function relative(absolute: string): string {
  const normalized = toPosix(absolute)
  const root = toPosix(REPO_ROOT)
  return normalized.startsWith(`${root}/`) ? normalized.slice(root.length + 1) : normalized
}

function listSourceFiles(directory: string, suffixes: readonly string[]): string[] {
  if (!fileExists(directory)) {
    return []
  }
  const found: string[] = []
  for (const entry of readdirSync(directory)) {
    const absolute = path.join(directory, entry)
    if (statSync(absolute).isDirectory()) {
      found.push(...listSourceFiles(absolute, suffixes))
      continue
    }
    if (suffixes.some((suffix) => entry.endsWith(suffix))) {
      found.push(absolute)
    }
  }
  return found
}

/** 唯一真源。缺失或架构版本不符直接抛错：宁可红，也不要静默退化成"空扫描面 = 永远通过"。 */
function loadScope(): ScopeFile {
  const scope = JSON.parse(readFileSync(SCOPE_FILE, 'utf8')) as ScopeFile
  if (scope.schemaVersion !== SCOPE_SCHEMA_VERSION) {
    throw new Error(
      `${relative(SCOPE_FILE)} schemaVersion=${scope.schemaVersion}, `
      + `this test expects ${SCOPE_SCHEMA_VERSION}; update the gate and this test together`,
    )
  }
  return scope
}

/** 文件级豁免按"精确文件或该目录下的任意文件"匹配；带 lineExempt 的条目不算文件级豁免，与 `_file_exempt` 逐字对齐。 */
function isFileExempt(relativePath: string, exemptions: readonly ScopeExemption[]): boolean {
  return exemptions.some((entry) => {
    if (entry.lineExempt) {
      return false
    }
    const exempt = entry.path.replace(/\/+$/, '')
    return relativePath === exempt || relativePath.startsWith(`${exempt}/`)
  })
}

/** 行级豁免的 match 串集合，与 `_line_exempt_matches` 逐字对齐：普通子串包含，不用正则。 */
function lineExemptMatches(relativePath: string, exemptions: readonly ScopeExemption[]): string[] {
  const matches: string[] = []
  for (const entry of exemptions) {
    if (!entry.lineExempt) {
      continue
    }
    const exempt = entry.path.replace(/\/+$/, '')
    if (relativePath === exempt || relativePath.startsWith(`${exempt}/`)) {
      matches.push(entry.lineExempt.match)
    }
  }
  return matches
}

/** 把 scope 的 roots / exemptions / suffixes 解析成文件清单，与 `resolve_scope` 逐字对齐。 */
function resolveScope(section: ScopeSection, scope: ScopeFile): string[] {
  const resolved = new Set<string>()
  for (const rootSpec of section.roots) {
    const rootPath = typeof rootSpec === 'string' ? rootSpec : (rootSpec.path ?? '')
    const basenamePrefix = typeof rootSpec === 'string' ? '' : (rootSpec.basenamePrefix ?? '')
    for (const absolute of listSourceFiles(path.join(REPO_ROOT, rootPath), scope.suffixes)) {
      if (scope.testSuffixes.some((suffix) => absolute.endsWith(suffix))) {
        continue
      }
      const relativePath = relative(absolute)
      if (isFileExempt(relativePath, scope.userSide.exemptions)) {
        continue
      }
      if (basenamePrefix && !basenameOf(absolute).startsWith(basenamePrefix)) {
        continue
      }
      resolved.add(relativePath)
    }
  }
  return [...resolved].sort()
}

function userSideFiles(): SourceFile[] {
  const scope = loadScope()
  return resolveScope(scope.userSide, scope).map((relativePath) => ({
    path: relativePath,
    text: readFileSync(path.join(REPO_ROOT, relativePath), 'utf8'),
    exemptLines: lineExemptMatches(relativePath, scope.userSide.exemptions),
  }))
}

/**
 * 治理侧键（`plugin.scan.*`）的扫描面 = 整个 `web/src`（测试文件除外），与
 * `collect_governance_i18n_sources` 逐字对齐。比用户侧 roots 宽是刻意的：键可以经任何共享模块
 * 再导出后由用户侧页面 import 渲染——页面那行只有干净标识符，静态 grep 穿不过去，
 * 所以必须在字面量产地拦。
 */
function governanceI18nFiles(): SourceFile[] {
  const scope = loadScope()
  const files: SourceFile[] = []
  for (const absolute of listSourceFiles(SRC_DIR, scope.suffixes)) {
    if (scope.testSuffixes.some((suffix) => absolute.endsWith(suffix))) {
      continue
    }
    const relativePath = relative(absolute)
    if (isFileExempt(relativePath, scope.userSide.exemptions)) {
      continue
    }
    files.push({
      path: relativePath,
      text: readFileSync(absolute, 'utf8'),
      exemptLines: lineExemptMatches(relativePath, scope.userSide.exemptions),
    })
  }
  return files
}

/** 行级豁免判定，与 `_exempt_line` 逐字对齐：声明行本身放行，其余照查。 */
function isExemptLine(text: string, matches: readonly string[]): boolean {
  return matches.some((match) => text.includes(match))
}

/** 代码行（跳过 `//` 与块注释续行）：注释里提到禁令不算违规。 */
function codeLines(file: SourceFile): { line: number; text: string }[] {
  return file.text
    .split(/\r?\n/)
    .map((text, index) => ({ line: index + 1, text }))
    .filter(({ text }) => {
      const trimmed = text.trim()
      return !trimmed.startsWith('//') && !trimmed.startsWith('*') && !trimmed.startsWith('/*')
    })
}

describe('S26 user-side disclosure removal', () => {
  it('ships no scan-disclosure component anywhere under src', () => {
    // 与门禁同一套豁免语义：治理侧豁免路径（features/plugin/scan 等）不查"引用四类组件名"，
    // 否则 T11 按 design 建治理侧组件 + barrel 时这里必然假红。行号一并点名，便于直接定位。
    const scope = loadScope()
    const offenders: string[] = []
    for (const absolute of listSourceFiles(SRC_DIR, scope.suffixes)) {
      if (scope.testSuffixes.some((suffix) => absolute.endsWith(suffix))) {
        continue
      }
      const relativePath = relative(absolute)
      if (isFileExempt(relativePath, scope.userSide.exemptions)) {
        continue
      }
      const exemptLines = lineExemptMatches(relativePath, scope.userSide.exemptions)
      const contents = readFileSync(absolute, 'utf8')
      for (const { line, text } of codeLines({ path: relativePath, text: contents, exemptLines })) {
        if (isExemptLine(text, exemptLines)) {
          continue
        }
        for (const moduleName of DISCLOSURE_MODULES) {
          if (text.includes(moduleName)) {
            offenders.push(`${relativePath}:${line} -> ${moduleName}`)
          }
        }
      }
    }
    expect(offenders).toEqual([])
  })

  it('never consumes the governance-only i18n prefix anywhere under src', () => {
    const offenders: string[] = []
    for (const file of governanceI18nFiles()) {
      for (const { line, text } of codeLines(file)) {
        if (isExemptLine(text, file.exemptLines)) {
          // 契约文件只有 `PLUGIN_GOVERNANCE_ONLY_I18N_PREFIX` 的声明行被放行（scope JSON lineExempt）；
          // 文件级豁免是洗白通道：往里塞 `plugin.scan.verdict.clear` 会在这里与门禁同时红。
          continue
        }
        if (text.includes(GOVERNANCE_I18N_PREFIX) || text.includes(GOVERNANCE_I18N_CONSTANT)) {
          offenders.push(`${file.path}:${line}`)
        }
      }
    }
    expect(offenders).toEqual([])
  })

  it('keeps plugin.scan.* keys in all four locales for the governance side', () => {
    const requiredKeys = [
      'plugin.scan.verdict.clear',
      'plugin.scan.verdict.review',
      'plugin.scan.verdict.red',
      'plugin.scan.capability.shell',
      'plugin.scan.redLine.install-script',
      'plugin.scan.evidence.title',
      'plugin.scan.disclaimer.title',
    ]
    for (const locale of ['zh', 'en', 'ko', 'ru']) {
      const bundle = JSON.parse(
        readFileSync(path.join(SRC_DIR, 'i18n', 'locales', `${locale}.json`), 'utf8'),
      ) as Record<string, unknown>
      for (const key of requiredKeys) {
        const value = key.split('.').reduce<unknown>((node, segment) => {
          if (node && typeof node === 'object' && segment in (node as Record<string, unknown>)) {
            return (node as Record<string, unknown>)[segment]
          }
          return undefined
        }, bundle)
        expect(typeof value, `${locale} missing ${key}`).toBe('string')
      }
    }
  })

  it('renders no verdict / capability / red-line / evidence / disclaimer node on user pages', () => {
    const existingPages = USER_PAGES.filter((page) => fileExists(page))
    if (existingPages.length === 0) {
      // 页面由 T09 创建；此时**显式跳过**而不是写成永远为真的假断言。
      console.warn(
        'S26 ① deferred to T09: web/src/pages/plugins.tsx and '
        + 'web/src/pages/plugin-detail.tsx do not exist yet; '
        + 'the user-side scope above already covers them and applies on landing.',
      )
      return
    }
    const offenders: string[] = []
    for (const absolute of existingPages) {
      const file: SourceFile = { path: relative(absolute), text: readFileSync(absolute, 'utf8'), exemptLines: [] }
      for (const { line, text } of codeLines(file)) {
        for (const token of FORBIDDEN_RENDER_TOKENS) {
          if (text.includes(token)) {
            offenders.push(`${file.path}:${line} -> ${token}`)
          }
        }
      }
    }
    expect(offenders).toEqual([])
  })

  it('never mentions a view count on any user-side surface (PRD §11 验收 4)', () => {
    const offenders: string[] = []
    for (const file of userSideFiles()) {
      for (const { line, text } of codeLines(file)) {
        if (isExemptLine(text, file.exemptLines)) {
          continue
        }
        if (text.includes(VIEW_COUNT_TOKEN)) {
          offenders.push(`${file.path}:${line}`)
        }
      }
    }
    expect(offenders).toEqual([])
  })

  it('shares one scope definition with the static gate (no second hand-written file list)', () => {
    const scope = loadScope()
    // 门禁脚本必须读同一份 JSON；一旦有人在 python 侧另写一份清单，这里立刻红。
    const gate = readFileSync(GATE_SCRIPT, 'utf8')
    expect(gate).toContain('s26-user-side-scope.json')
    expect(gate).toContain(`S26_SCOPE_SCHEMA_VERSION = ${SCOPE_SCHEMA_VERSION}`)
    // 兜底全域：三个 root 少一个就会重新出现 QA 探针 ①② 那类整类逃逸。
    const roots = scope.userSide.roots.map((root) => (typeof root === 'string' ? root : root.path))
    expect(roots).toEqual(['web/src/pages', 'web/src/shared/components', 'web/src/features/plugin'])
    // 豁免必须窄：不许出现 `web/src/features` 这种整目录豁免，且每条都要写清为什么。
    for (const exemption of scope.userSide.exemptions) {
      expect(exemption.reason.length, `${exemption.path} must explain why it is exempt`).toBeGreaterThan(0)
      expect(exemption.path.split('/').length, `${exemption.path} is too broad`).toBeGreaterThan(3)
    }
    // B1（QA 第二轮）：文件级豁免是洗白通道——往契约文件里塞一个导出常量双防线全绿。
    // 因此契约文件的豁免必须是行级，且 match 与真实声明行逐字符一致；
    // 谁把它改回文件级豁免（删掉 lineExempt），这里立刻红。
    const contractExemption = scope.userSide.exemptions.find(
      (entry) => entry.path === 'web/src/features/plugin/plugin-contracts.ts',
    )
    expect(contractExemption, 'plugin-contracts.ts must stay in scope under a line-level exemption').toBeDefined()
    expect(
      contractExemption?.lineExempt?.match,
      'plugin-contracts.ts must not be file-exempt; only its declaration line may be exempt',
    ).toBe(GOVERNANCE_PREFIX_DECLARATION)
    // 扫描面不能是空集：空集等于永远通过。（纵深防御；root 写错会先被上面的 roots 相等断言拦下。）
    expect(userSideFiles().length).toBeGreaterThan(0)
    expect(resolveScope(scope.endorsement, scope).length).toBeGreaterThan(0)
  })
})

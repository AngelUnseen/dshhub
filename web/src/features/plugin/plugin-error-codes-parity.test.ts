/**
 * 护栏：前端码表必须与服务端冻结契约 `PluginMarketContract#ERROR_CODES` **逐条相等**。
 *
 * 为什么要有这条测试：码表是"发布后只能新增、不能改名"的冻结资产，两侧手工维护。
 * 一旦服务端新增了码而前端没登记，用户看到的是降级后的通用文案
 * （「操作未完成，请稍后重试或联系管理员」），丢掉的正是那句可执行的下一步——
 * 例如 `PLUGIN_CONFLICT_BUMP_VERSION` 丢了"请改用新的版本号"。这类缺陷不会让任何构建失败，
 * 只能靠差集断言挡住。
 *
 * 读的是源文件而非运行时产物：前端测试进程拿不到 Java 类，而契约本身就是一段字符串数组，
 * 正则提取即可，且不需要起后端。
 */

import { describe, expect, it } from 'vitest'
import { readFileSync } from 'node:fs'
import { PLUGIN_ERROR_CODES } from './plugin-error-codes'

const CONTRACT_PATH = '../server/dshhub-domain/src/main/java/com/scb/dshhub/domain/plugin/PluginMarketContract.java'

/** 契约里的错误码都是 `Set.of(...)` 里的字符串字面量；带引号匹配可排除同名的 int 常量
 *  （`PLUGIN_KEY_HEX_LENGTH` / `PLUGIN_INDEX_FORMAT`），它们不是错误码。 */
function contractErrorCodes(): Set<string> {
  const source = readFileSync(CONTRACT_PATH, 'utf8')
  return new Set((source.match(/"PLUGIN_[A-Z0-9_]+"/g) ?? []).map(literal => literal.slice(1, -1)))
}

describe('frontend errorCode table ≡ backend frozen contract', () => {
  it('registers every code the server can emit', () => {
    const missing = [...contractErrorCodes()].filter(code => !PLUGIN_ERROR_CODES.includes(code as never))
    // 服务端新增了码却未登记 → 该码在 UI 上会降级成通用文案。
    expect(missing, `未登记的服务端错误码：${missing.join(', ')}`).toEqual([])
  })

  it('never invents a code the server cannot emit', () => {
    const contract = contractErrorCodes()
    const extra = PLUGIN_ERROR_CODES.filter(code => !contract.has(code))
    // 前端多出的码说明拼写漂移或服务端已删除，两种情况都要当场发现。
    expect(extra, `服务端契约里不存在的错误码：${extra.join(', ')}`).toEqual([])
  })
})

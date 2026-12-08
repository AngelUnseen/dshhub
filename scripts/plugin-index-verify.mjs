// 用官方 DSH 校验库校验一份索引文件（design §8.5）。
//
// 为什么不用 `npx <pkg> validate <file>`：锁定的 0.2.3-alpha.3 只发布库入口
// （parseMarketIndex），没有 `bin`，`npx` 必然报 "could not determine executable
// to run"。这里直接 import 库入口，等价于官方校验，且错误信息带 $.path 定位。
//
// 用法：
//   node plugin-index-verify.mjs <index.json> [sourceUrl]
// 调用方负责把本文件放进已安装依赖的目录（ESM 下 NODE_PATH 不生效）。

import { readFileSync } from 'node:fs'
import { parseMarketIndex } from '@deepseek-ai/dsh-plugin-market-index'

const file = process.argv[2]
if (!file) {
  console.error('plugin-index-verify: missing index file argument')
  process.exit(2)
}
const sourceUrl = process.argv[3] ?? 'https://hub.example.com/dsh/index.json'

let document
try {
  document = JSON.parse(readFileSync(file, 'utf8'))
} catch (e) {
  console.error(`plugin-index-verify: not valid JSON: ${e.message}`)
  process.exit(1)
}

try {
  const result = parseMarketIndex(document, sourceUrl)
  console.log(
    `plugin-index-verify: OK plugins=${result.plugins.length} ` +
    `categories=${Object.keys(result.metadata.categories).length}`
  )
} catch (e) {
  console.error(`plugin-index-verify: FAIL ${e.path}: ${e.reason}`)
  process.exit(1)
}

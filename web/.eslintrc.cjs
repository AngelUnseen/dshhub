/**
 * ESLint 配置（eslintrc 格式，ESLint 8.57）。
 *
 * S22 规则 `plugin/no-error-message-branching`（design §16 S22 手段 ①，error 级）：
 * `web/src/features/plugin/**` 与 `web/src/features/publish/publish-error-utils.ts` 不得按
 * 「面向人的错误文案」分支，一切分支只许用 `errorCode` 或 `details.guidance`。
 *
 * 实现路线说明（仓库没有 `eslint-plugin-local-rules` 依赖，也不为此联网装包）：
 * 用 core 规则 `no-restricted-syntax` 表达同一批 AST 约束——选择器与规则名一一对应地写在
 * `message` 里，报错可读性与自定义规则等价，且不需要新增依赖或 `--rulesdir`。
 * 配套自测见 `src/features/plugin/no-error-message-branching.test.ts`（用 ESLint Node API
 * 对本配置跑正例/反例）。
 */

/** ① 禁止在错误文案上做子串/前缀/正则判断。 */
const NO_MESSAGE_SUBSTRING_BRANCH = {
  selector:
    "CallExpression[callee.property.name=/^(includes|startsWith|endsWith|indexOf|match|search|localeCompare)$/]"
    + "[callee.object.name=/^(message|errorMessage|errorText|rawMessage|serverMessage|responseMessage)$/]",
  message:
    'plugin/no-error-message-branching: 禁止按错误文案分支（message.includes/startsWith/... 一律禁止），'
    + '请改用 errorCode 或 details.guidance（design §16 S22）。',
}

/** ② 禁止引用本地化后的服务端文案字段。 */
const NO_SERVER_MESSAGE_REFERENCE = {
  selector: "Identifier[name='serverMessage']",
  message:
    'plugin/no-error-message-branching: 禁止引用 serverMessage（本地化文案，随语言变化）；'
    + '请改用 serverMessageKey / errorCode（design §16 S22）。',
}

/** ③ 反面案例常量不得复活（已按 T04 从 publish-error-utils.ts 移除）。 */
const NO_VERSION_EXISTS_MARKERS = {
  selector: "Identifier[name='VERSION_EXISTS_MARKERS']",
  message:
    'plugin/no-error-message-branching: VERSION_EXISTS_MARKERS 是 S22 的反面案例，不得恢复或复制；'
    + '版本冲突判定只认 serverMessageKey === "error.skill.version.exists"。',
}

module.exports = {
  root: true,
  env: { browser: true, es2020: true },
  extends: [
    'eslint:recommended',
    'plugin:@typescript-eslint/recommended',
    'plugin:react-hooks/recommended',
  ],
  ignorePatterns: ['dist', '.eslintrc.cjs'],
  parser: '@typescript-eslint/parser',
  plugins: ['react-refresh'],
  rules: {
    'react-refresh/only-export-components': 'off',
    '@typescript-eslint/no-unused-vars': ['warn', { argsIgnorePattern: '^_' }],
    '@typescript-eslint/no-explicit-any': 'warn',
  },
  overrides: [
    {
      // 插件市场前端：S22 全量生效。
      files: ['src/features/plugin/**/*.ts', 'src/features/plugin/**/*.tsx'],
      rules: {
        'no-restricted-syntax': [
          'error',
          NO_MESSAGE_SUBSTRING_BRANCH,
          NO_SERVER_MESSAGE_REFERENCE,
          NO_VERSION_EXISTS_MARKERS,
        ],
      },
    },
    {
      // 遗留技能发布工具：只保留「稳定码」相关的两条门禁。
      // 该文件里预检提示（PRECHECK_*）仍是技能侧既有行为、已冻结在回归保护表里，
      // 不属于本次变更范围，因此这里不禁用 message 子串匹配，避免连带改动技能发布链路。
      files: ['src/features/publish/publish-error-utils.ts'],
      rules: {
        'no-restricted-syntax': [
          'error',
          NO_SERVER_MESSAGE_REFERENCE,
          NO_VERSION_EXISTS_MARKERS,
        ],
      },
    },
  ],
}

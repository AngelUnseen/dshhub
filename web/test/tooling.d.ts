// Minimal declarations for the S22 rule self-test (design §16 S22 手段 ①).
// Only tests use these APIs; production code never imports Node or ESLint internals,
// and the project intentionally does not depend on @types/node / @types/eslint.
declare module 'node:path' {
  export function join(...parts: string[]): string
  export function resolve(...parts: string[]): string
}

declare const process: {
  cwd(): string
}

declare module 'eslint' {
  export interface LintMessage {
    ruleId?: string | null
    message?: string
  }

  export interface LintResult {
    filePath?: string
    messages: LintMessage[]
  }

  export interface ESLintOptions {
    cwd?: string
    useEslintrc?: boolean
    overrideConfigFile?: string
  }

  export class ESLint {
    constructor(options?: ESLintOptions)
    lintText(code: string, options?: { filePath?: string }): Promise<LintResult[]>
  }
}

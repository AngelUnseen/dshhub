import { printResult } from '../shared/output'
import { EXIT } from '../shared/constants'
import { CliError } from '../shared/errors'

export const commands = {
  help: {
    summary: 'Show available commands',
    usage: 'dshhub help [command] [--json]',
    examples: ['dshhub help', 'dshhub help install', 'dshhub help --json']
  },
  version: {
    summary: 'Show installed CLI version',
    usage: 'dshhub version [--json]',
    examples: ['dshhub version', 'dshhub version --json', 'dshhub --version', 'dshhub -v']
  },
  login: {
    summary: 'Log in with OAuth Device Flow or an API token',
    usage: 'dshhub login [--token <token>] [--no-open] [--registry <url>] [--json]',
    examples: [
      'dshhub login --registry https://dshhub.example.com',
      'dshhub login --registry https://dshhub.example.com --no-open',
      'dshhub login --token sk_xxx'
    ]
  },
  logout: {
    summary: 'Remove local token',
    usage: 'dshhub logout [--registry <url>] [--json]',
    examples: ['dshhub logout']
  },
  whoami: {
    summary: 'Verify current token',
    usage: 'dshhub whoami [--token <token>] [--registry <url>] [--json]',
    examples: ['dshhub whoami', 'dshhub whoami --json']
  },
  search: {
    summary: 'Search published skills',
    usage: 'dshhub search [query] [--limit <n>] [--registry <url>] [--token <token>] [--json]',
    examples: ['dshhub search', 'dshhub search pdf', 'dshhub search pdf --token sk_xxx']
  },
  install: {
    summary: 'Install a skill locally',
    usage: 'dshhub install <coordinate> [--scope <user|project>] [--namespace <slug>] [--version <v>] [--agent <profile>] [--dir <path>] [--force] [--registry <url>] [--token <token>] [--json]',
    examples: [
      'dshhub install pdf-parser',
      'dshhub install team/my-skill',
      'dshhub install @team/my-skill',
      'dshhub install team--my-skill',
      'dshhub install pdf-parser --scope user',
      'dshhub install pdf-parser --scope project --agent codex'
    ]
  },
  suite: {
    summary: 'Manage Skill Suites on compatible registries',
    usage: 'dshhub suite <install|check|upgrade|remove> <coordinate> [options]',
    examples: [
      'dshhub suite install @global/marketing --scope user',
      'dshhub suite check @global/marketing',
      'dshhub suite upgrade @global/marketing --check',
      'dshhub suite remove @global/marketing'
    ]
  },
  upgrade: {
    summary: 'Upgrade explicitly selected installed skills',
    usage: 'dshhub upgrade <coordinate...> [--namespace <slug>] [--agent <profile>] [--dir <path>] [--registry <url>] [--token <token>] [--check] [--force] [--json]',
    examples: [
      'dshhub upgrade @global/dshhub-cli',
      'dshhub upgrade @team/code-review @team/java-guide --check --json',
      'dshhub upgrade code-review --namespace team --agent codex'
    ]
  },
  outdated: {
    summary: 'List installed skills with newer registry versions (read-only)',
    usage: 'dshhub outdated [--namespace <slug>] [--agent <profile>] [--dir <path>] [--registry <url>] [--token <token>] [--json]',
    examples: [
      'dshhub outdated',
      'dshhub outdated --namespace team --agent codex',
      'dshhub outdated --json'
    ]
  },
  sync: {
    summary: 'Synchronize and maintain namespace workspaces',
    usage: 'dshhub sync pull --namespace <slug> [--skill <slug>] [options] | dshhub sync <status|diff|push> --namespace <slug> [options]',
    examples: [
      'dshhub sync pull --namespace team-a --skill code-review',
      'dshhub sync status --namespace team-a --json',
      'dshhub sync push --all --namespace team-a --submit-review'
    ]
  },
  list: {
    summary: 'List local installs',
    usage: 'dshhub list [--agent <profile>] [--dir <path>] [--registry <url>] [--json]',
    examples: ['dshhub list', 'dshhub list --agent codex']
  },
  remove: {
    summary: 'Remove local or remote skill',
    usage: 'dshhub remove <coordinate> [--agent <profile>] [--all] [--remote] [--hard] [--namespace <slug>] [--registry <url>] [--token <token>] [--json]',
    examples: [
      'dshhub remove pdf-parser',
      'dshhub remove team/my-skill',
      'dshhub remove my-skill --namespace team',
      'dshhub remove pdf-parser --remote --hard'
    ]
  },
  doctor: {
    summary: 'Scan project and merge into local inventory (preserves entries outside scan scope)',
    usage: 'dshhub doctor [--json]',
    examples: ['dshhub doctor', 'dshhub doctor --json']
  },
  publish: {
    summary: 'Publish a local skill package',
    usage: 'dshhub publish <path> [--namespace <slug>] [--visibility <public|namespace-only|private>] [--dry-run] [--registry <url>] [--token <token>] [--json]',
    examples: ['dshhub publish ./my-skill', 'dshhub publish ./my-skill --namespace myspace']
  },
  update: {
    summary: 'Check or update CLI itself',
    usage: 'dshhub update [--check] [--json]',
    examples: ['dshhub update --check', 'dshhub update']
  }
} as const

export function formatCommandList(): string {
  return Object.entries(commands).map(([name, detail]) => `${name.padEnd(10)} ${detail.summary}`).join('\n')
}

export async function helpCommand(args: string[]): Promise<string> {
  const json = args.includes('--json')
  const topic = args.find(arg => !arg.startsWith('--'))
  const detail = topic ? commands[topic as keyof typeof commands] : undefined
  if (topic && !detail) {
    throw new CliError(`unknown help topic: ${topic}`, EXIT.usage, {
      topic,
      next: 'run `dshhub help` to list available commands'
    })
  }
  if (json) {
    if (topic && detail) {
      return printResult({ ok: true, command: topic, ...detail }, true)
    }
    return printResult({
      ok: true,
      commands: Object.entries(commands).map(([name, detail]) => ({ name, description: detail.summary }))
    }, true)
  }
  if (topic && detail) {
    return [
      `${topic} - ${detail.summary}`,
      `Usage: ${detail.usage}`,
      'Examples:',
      ...detail.examples.map(example => `  ${example}`)
    ].join('\n')
  }
  return formatCommandList()
}

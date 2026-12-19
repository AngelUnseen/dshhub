import { describe, expect, test } from 'bun:test'
import { detectInstallMode } from '../../../src/platform/package-manager'

describe('detectInstallMode', () => {
  test('detects npx from _npx/ in argv', () => {
    const result = detectInstallMode(['/usr/bin/bun', '/tmp/_npx/abc/dshhub'], {})
    expect(result).toBe('npx')
  })

  test('detects npm-global from npm_config_prefix', () => {
    const result = detectInstallMode(
      ['/usr/bin/bun', '/usr/local/lib/node_modules/.bin/dshhub'],
      { npm_config_prefix: '/usr/local' }
    )
    expect(result).toBe('npm-global')
  })

  test('detects bun-global from BUN_INSTALL', () => {
    const result = detectInstallMode(
      ['/usr/bin/bun', '/home/user/.bun/bin/dshhub'],
      { BUN_INSTALL: '/home/user/.bun' }
    )
    expect(result).toBe('bun-global')
  })

  test('returns unknown as fallback', () => {
    const result = detectInstallMode(['/usr/bin/bun', '/random/path/dshhub'], {})
    expect(result).toBe('unknown')
  })
})

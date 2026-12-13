import { describe, expect, it } from 'vitest'
import {
  MAX_PACKAGE_BYTES,
  formatPackageSize,
  platformShortLabel,
  type ClientPlatform,
} from './client-download'

const platform = (id: string, label: string, sortOrder: number): ClientPlatform => ({
  id,
  label,
  requirement: `${label} 要求`,
  sortOrder,
})

describe('package size formatting', () => {
  it('uses megabytes below one gigabyte and gigabytes above it', () => {
    expect(formatPackageSize(88_600_000)).toBe('88.6 MB')
    expect(formatPackageSize(1_240_000_000)).toBe('1.2 GB')
  })
})

describe('download button label', () => {
  it('drops the architecture so the button reads like the reference page', () => {
    expect(platformShortLabel(platform('windows7', 'Windows 7（64 位）', 0))).toBe('Windows 7')
    expect(platformShortLabel(platform('founder', '方德 (64 位)', 1))).toBe('方德')
  })

  it('keeps a label that carries no architecture', () => {
    expect(platformShortLabel(platform('macos', 'macOS', 0))).toBe('macOS')
  })
})

describe('upload limit', () => {
  it('matches the server-side 500MB cap', () => {
    expect(MAX_PACKAGE_BYTES).toBe(500 * 1024 * 1024)
  })
})

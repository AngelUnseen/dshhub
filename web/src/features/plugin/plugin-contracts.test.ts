import { describe, expect, it } from 'vitest'
import {
  PLUGIN_ICON_EXTENSIONS,
  PLUGIN_INDEX_FORMAT,
  PLUGIN_INDEX_GENERATION_DIGITS,
  PLUGIN_INDEX_OBJECT_KEY_PREFIX,
  PLUGIN_INDEX_POINTER_FIELDS,
  PLUGIN_INDEX_POINTER_KEY,
  PLUGIN_I18N_NAMESPACE,
  PLUGIN_GOVERNANCE_ONLY_I18N_PREFIX,
  PLUGIN_STAGING_KEY_PREFIX,
  buildAvatarObjectKey,
  buildIndexObjectKey,
  buildIndexPointer,
  buildStagingObjectKey,
  computePluginKey,
} from './plugin-contracts'

describe('T01 shared contract: pluginKey', () => {
  it('is lower(hex(sha1(utf8(package_name))))[0:16] for plain and scoped names', async () => {
    await expect(computePluginKey('my-plugin')).resolves.toBe('f3d549927e7ae177')
    await expect(computePluginKey('@team/bar')).resolves.toBe('0c981653eb38f219')
    await expect(computePluginKey('com.example/demo-plugin')).resolves.toBe('d331f3c29f0a77eb')
  })

  it('returns exactly 16 lowercase hex characters and rejects an empty name', async () => {
    const key = await computePluginKey('scoped/任何名字')
    expect(key).toMatch(/^[0-9a-f]{16}$/)
    await expect(computePluginKey('')).rejects.toBeInstanceOf(TypeError)
  })
})

describe('T01 shared contract: object keys', () => {
  it('freezes the versioned index body key shape plugin-index/v{gen:010d}.json', () => {
    expect(PLUGIN_INDEX_OBJECT_KEY_PREFIX).toBe('plugin-index/')
    expect(PLUGIN_INDEX_GENERATION_DIGITS).toBe(10)
    expect(buildIndexObjectKey(42)).toBe('plugin-index/v0000000042.json')
    expect(buildIndexObjectKey(0)).toBe('plugin-index/v0000000000.json')
    expect(() => buildIndexObjectKey(-1)).toThrow(RangeError)
  })

  it('freezes the pointer key and avatar key shape', () => {
    expect(PLUGIN_INDEX_POINTER_KEY).toBe('plugin-index/current.json')
    expect([...PLUGIN_ICON_EXTENSIONS]).toEqual(['svg', 'png', 'jpg', 'webp'])
    expect(buildAvatarObjectKey(3, '0c981653-eb38-4f21-9a01-000000000001', 'svg'))
      .toBe('plugin-avatars/3/0c981653-eb38-4f21-9a01-000000000001.svg')
    expect(buildAvatarObjectKey('3', '0c981653-eb38-4f21-9a01-000000000001', 'webp'))
      .toBe('plugin-avatars/3/0c981653-eb38-4f21-9a01-000000000001.webp')
    expect(() => buildAvatarObjectKey(0, '0c981653-eb38-4f21-9a01-000000000001', 'png')).toThrow(TypeError)
    expect(() => buildAvatarObjectKey(3, 'ABCDEF0123456789', 'png')).toThrow(TypeError)
  })

  it('uses the version id for plugin/staging/{versionId}/package.tgz', () => {
    expect(PLUGIN_STAGING_KEY_PREFIX).toBe('plugin/staging/')
    expect(buildStagingObjectKey(123)).toBe('plugin/staging/123/package.tgz')
    expect(() => buildStagingObjectKey('../escape')).toThrow(TypeError)
  })
})

describe('T01 shared contract: pointer object', () => {
  it('uses exactly {format, gen, key, sha256, size, builtAt, previous}', () => {
    const pointer = buildIndexPointer({
      gen: 42,
      sha256: '9f2c',
      size: 182734,
      builtAt: '2026-11-25T10:12:31Z',
      previous: 'plugin-index/v0000000041.json',
    })
    expect(Object.keys(pointer)).toEqual([...PLUGIN_INDEX_POINTER_FIELDS])
    expect(pointer).toEqual({
      format: 1,
      gen: 42,
      key: 'plugin-index/v0000000042.json',
      sha256: '9f2c',
      size: 182734,
      builtAt: '2026-11-25T10:12:31Z',
      previous: 'plugin-index/v0000000041.json',
    })
    expect(Object.isFrozen(pointer)).toBe(true)
    expect(PLUGIN_INDEX_FORMAT).toBe(1)
  })

  it('keeps previous null for the first generation', () => {
    const pointer = buildIndexPointer({ gen: 0, sha256: 'abc', size: 0, builtAt: '2026-01-01T00:00:00Z' })
    expect(pointer.previous).toBeNull()
    expect(pointer.key).toBe('plugin-index/v0000000000.json')
  })
})

describe('T01 shared contract: i18n namespace', () => {
  it('uses plugin.* and keeps scan disclosure keys governance-only', () => {
    expect(PLUGIN_I18N_NAMESPACE).toBe('plugin')
    expect(PLUGIN_GOVERNANCE_ONLY_I18N_PREFIX).toBe('plugin.scan.')
  })
})

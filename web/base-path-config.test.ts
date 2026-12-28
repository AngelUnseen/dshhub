import { describe, expect, it } from 'vitest'
import { validateBasePath } from './base-path-config'

describe('validateBasePath', () => {
  it.each(['/dshhub/', '/foo.bar/', '/a_b~c/'])('accepts %s', (value) => {
    expect(validateBasePath(value)).toBe(value)
  })

  it('accepts root deployment', () => {
    expect(validateBasePath('/')).toBe('/')
  })

  it.each([
    '//cdn.example/',
    '/foo//bar/',
    '/foo/../bar/',
    '/foo/./bar/',
    '/foo bar/',
    'dshhub/',
    '/dshhub',
  ])('rejects unsafe or malformed value %s', (value) => {
    expect(() => validateBasePath(value)).toThrow(/VITE_BASE_PATH/)
  })

  it.each([
    '/api/',
    '/oauth2/',
    '/login/',
    '/assets/',
    '/registry/',
    '/nginx-health/',
    '/.well-known/',
    '/runtime-config.js/',
    '/api/nested/',
    '/_dshhub-analytics/',
    '/_dshhub-analytics/nested/',
    '/dsh/',
    '/plugin-avatars/',
  ])('rejects reserved first segment %s', (value) => {
    expect(() => validateBasePath(value)).toThrow(/reserved by the DSHHub server/)
  })
})

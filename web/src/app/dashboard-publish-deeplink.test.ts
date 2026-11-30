import { readFileSync } from 'node:fs'
import { describe, expect, it, vi } from 'vitest'

/**
 * Regression guard 1 (activation: T09).
 * The six /dashboard/publish search parameters and their prefill branches must
 * stay byte-for-byte compatible when plugin routes are added in T09.
 */

vi.mock('./layout', () => ({ Layout: () => null }))
vi.mock('@/api/client', () => ({ getCurrentUser: vi.fn().mockResolvedValue(null) }))
vi.mock('@/shared/components/role-guard', () => ({ RoleGuard: ({ children }: { children: unknown }) => children }))
vi.mock('@/shared/lib/search-query', () => ({ normalizeSearchQuery: (q: string) => q.trim() }))

import { router } from './router'

type SearchValidator = (search: Record<string, unknown>) => Record<string, unknown>
type RouteNode = {
  fullPath?: string
  options?: { validateSearch?: SearchValidator }
}

const publishRoute = (): RouteNode => {
  const children = (router.routeTree.children ?? []) as RouteNode[]
  const route = children.find((child) => child.fullPath === '/dashboard/publish')
  expect(route?.options?.validateSearch).toBeTypeOf('function')
  return route!
}

const source = (relative: string): string =>
  readFileSync(`src/${relative}`, 'utf8')

describe('regression guard 1: /dashboard/publish six deep-link parameters (activation T09)', () => {
  const validate = (search: Record<string, unknown>) => publishRoute().options!.validateSearch!(search)

  it('parses all six parameters without dropping or renaming them', () => {
    expect(validate({
      namespace: 'team-a',
      visibility: 'PUBLIC',
      updateName: 'demo',
      updateSkill: 'skill-id',
      resubmitSkill: 'other-skill',
      resubmitVersion: '2.0.0',
      ignored: 'drop-me',
    })).toEqual({
      namespace: 'team-a',
      visibility: 'PUBLIC',
      updateName: 'demo',
      updateSkill: 'skill-id',
      resubmitSkill: 'other-skill',
      resubmitVersion: '2.0.0',
    })
  })

  it('returns undefined for absent and non-string values instead of defaulting', () => {
    expect(validate({})).toEqual({
      namespace: undefined,
      visibility: undefined,
      updateName: undefined,
      updateSkill: undefined,
      resubmitSkill: undefined,
      resubmitVersion: undefined,
    })
    expect(validate({ namespace: 42, updateSkill: '', resubmitVersion: true })).toEqual({
      namespace: undefined,
      visibility: undefined,
      updateName: undefined,
      updateSkill: undefined,
      resubmitSkill: undefined,
      resubmitVersion: undefined,
    })
  })

  it('keeps update and re-submit branch reads in publish.tsx', () => {
    const page = source('pages/dashboard/publish.tsx')
    for (const key of ['namespace', 'visibility', 'updateName', 'updateSkill', 'resubmitSkill', 'resubmitVersion']) {
      expect(page, `publish.tsx must still read ${key}`).toContain(key)
    }
    expect(page).toContain('resubmitVersion')
    expect(page).toMatch(/updateSkill|updateName/)
  })

  it('keeps plugin submission route independent from the publish route', () => {
    const children = (router.routeTree.children ?? []) as RouteNode[]
    const paths = children.map((child) => child.fullPath ?? '')
    expect(paths).toContain('/dashboard/publish')
    // T09 adds /dashboard/plugins/submit without modifying validateSearch above.
    expect(paths).not.toContain('/dashboard/plugins/submit')
  })
})

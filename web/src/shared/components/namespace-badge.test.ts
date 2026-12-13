import { describe, expect, it } from 'vitest'
import * as mod from './namespace-badge'

/**
 * NamespaceBadge is a React component that renders a styled badge for
 * GLOBAL or TEAM namespace types using cn() for conditional class merging.
 * `namespaceBadgeType` is the single source of truth for which one applies.
 */
describe('namespaceBadgeType', () => {
  it('maps the global namespace to the GLOBAL (green) variant', () => {
    expect(mod.namespaceBadgeType('global')).toBe('GLOBAL')
  })

  it('maps every team namespace to the TEAM (blue) variant', () => {
    expect(mod.namespaceBadgeType('team')).toBe('TEAM')
    expect(mod.namespaceBadgeType('research-starter')).toBe('TEAM')
    expect(mod.namespaceBadgeType('Global')).toBe('TEAM')
  })

  it('falls back to the TEAM variant for an unknown namespace slug', () => {
    expect(mod.namespaceBadgeType(undefined)).toBe('TEAM')
    expect(mod.namespaceBadgeType(null)).toBe('TEAM')
    expect(mod.namespaceBadgeType('')).toBe('TEAM')
  })
})

describe('namespace-badge module exports', () => {
  it('exports the NamespaceBadge component', () => {
    expect(mod.NamespaceBadge).toBeTypeOf('function')
    expect(mod.namespaceBadgeType).toBeTypeOf('function')
  })
})

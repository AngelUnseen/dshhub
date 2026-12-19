import { describe, expect, it } from 'vitest'
import { getMyPluginEmptyStateKey, getMyPluginFilters } from './my-plugin-filters'

describe('getMyPluginFilters', () => {
  it('returns lifecycle filters for regular users', () => {
    expect(getMyPluginFilters(false)).toEqual(['ALL', 'PENDING_REVIEW', 'PUBLISHED', 'REJECTED', 'ARCHIVED'])
  })

  it('adds hidden filter for super admins', () => {
    expect(getMyPluginFilters(true)).toEqual(['ALL', 'PUBLISHED', 'HIDDEN', 'ARCHIVED'])
  })

  it('returns default empty-state copy for all plugins', () => {
    expect(getMyPluginEmptyStateKey('ALL')).toEqual({
      title: 'myPlugins.emptyTitle',
      description: 'myPlugins.emptyDescription',
    })
  })

  it('returns filter-specific empty-state copy for scoped filters', () => {
    expect(getMyPluginEmptyStateKey('PENDING_REVIEW')).toEqual({
      title: 'myPlugins.emptyFilteredTitle',
      description: 'myPlugins.emptyFilteredDescription.PENDING_REVIEW',
    })
  })
})

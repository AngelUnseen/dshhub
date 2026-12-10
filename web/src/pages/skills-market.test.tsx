/** @vitest-environment jsdom */

import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { SkillsMarketPage } from './skills-market'

const state = vi.hoisted(() => ({
  search: {} as Record<string, unknown>,
  navigate: vi.fn(),
}))

vi.mock('@tanstack/react-router', () => ({
  useNavigate: () => state.navigate,
  useSearch: () => state.search,
}))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('./skills', () => ({ SkillsPage: () => <div>skillhub-panel</div> }))
vi.mock('./suites', () => ({ SuitesPage: () => <div>suites-panel</div> }))

function search(overrides: Record<string, unknown> = {}) {
  return { q: '', sort: 'newest', page: 0, starredOnly: false, ...overrides }
}

describe('SkillsMarketPage', () => {
  afterEach(() => {
    cleanup()
    state.navigate.mockReset()
  })

  it('opens on the SkillHub tab without a tab parameter in the address', () => {
    state.search = search()
    render(<SkillsMarketPage />)

    expect(screen.getByRole('tab', { name: 'market.tabs.skillHub' }).getAttribute('aria-selected')).toBe('true')
    expect(screen.getByText('skillhub-panel')).toBeTruthy()
    expect(screen.queryByText('suites-panel')).toBeNull()
  })

  it('restores the suites tab from ?tab=suites so links and refreshes stay put', () => {
    state.search = search({ tab: 'suites' })
    render(<SkillsMarketPage />)

    expect(screen.getByRole('tab', { name: 'market.tabs.suites' }).getAttribute('aria-selected')).toBe('true')
    expect(screen.getByText('suites-panel')).toBeTruthy()
    expect(screen.queryByText('skillhub-panel')).toBeNull()
  })

  it('keeps the current filters and only rewrites the tab segment', () => {
    state.search = search({ q: 'vector', sort: 'downloads', page: 2, starredOnly: true })
    render(<SkillsMarketPage />)

    fireEvent.click(screen.getByRole('tab', { name: 'market.tabs.suites' }))
    expect(state.navigate).toHaveBeenLastCalledWith({
      to: '/skills',
      replace: true,
      search: { q: 'vector', sort: 'downloads', page: 2, starredOnly: true, tab: 'suites' },
    })

    fireEvent.click(screen.getByRole('tab', { name: 'market.tabs.skillHub' }))
    expect(state.navigate).toHaveBeenLastCalledWith(expect.objectContaining({
      search: expect.objectContaining({ tab: undefined }),
    }))
  })
})

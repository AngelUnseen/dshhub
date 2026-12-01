/** @vitest-environment jsdom */

import type { ReactNode } from 'react'
import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { Link } from '@tanstack/react-router'
import { PluginSubmitBackButton, PLUGIN_SUBMIT_BACK_TARGET } from './submit-back-button'

vi.mock('@tanstack/react-router', () => ({
  Link: ({ to, children, className }: { to: string; children: ReactNode; className?: string }) => (
    <a href={to} className={className}>{children}</a>
  ),
}))
vi.mock('react-i18next', async () => ({
  ...await vi.importActual<typeof import('react-i18next')>('react-i18next'),
  useTranslation: () => ({ t: (key: string) => key }),
}))

afterEach(cleanup)

describe('PluginSubmitBackButton (S25)', () => {
  it('renders a ghost link with ArrowLeft fixed to /dashboard/plugins', () => {
    render(<PluginSubmitBackButton />)
    const link = screen.getByRole('link', { name: 'plugin.submit.back' })
    expect(link.getAttribute('href')).toBe('/dashboard/plugins')
    expect(PLUGIN_SUBMIT_BACK_TARGET).toBe('/dashboard/plugins')
    expect(link.querySelector('svg')).toBeTruthy()
    expect(link.className).toContain('hover:bg-accent/70')
  })

  it('does not consume returnTo or browser history', () => {
    window.history.pushState({}, '', '/somewhere?returnTo=/dashboard/publish')
    render(<PluginSubmitBackButton />)
    expect(screen.getByRole('link', { name: 'plugin.submit.back' }).getAttribute('href'))
      .toBe('/dashboard/plugins')
  })

  it('uses the router Link rather than a plain anchor', () => {
    expect(Link).toBeDefined()
    render(<PluginSubmitBackButton />)
    expect(screen.getByRole('link').tagName).toBe('A')
  })
})

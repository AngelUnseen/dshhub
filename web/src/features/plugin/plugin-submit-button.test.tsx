/** @vitest-environment jsdom */

import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { PluginSubmitButton } from './plugin-submit-button'

vi.mock('@tanstack/react-router', () => ({
  Link: ({ children, search }: { children: string; search?: { namespace?: string } }) => (
    <a href={`/dashboard/plugins/submit?namespace=${search?.namespace ?? ''}`}>{children}</a>
  ),
}))
vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: () => 'plugin.submit.title' }),
}))

afterEach(cleanup)

it('renders a plain submission link without any capability query or disabled state', () => {
  render(<PluginSubmitButton />)
  expect(screen.getByRole('link', { name: 'plugin.submit.title' })).toBeTruthy()
  expect(screen.queryByRole('button')).toBeNull()
})

it('keeps the namespace deep-link prefill for the namespace plugin tab', () => {
  render(<PluginSubmitButton namespace="team" />)
  expect(screen.getByRole('link', { name: 'plugin.submit.title' }).getAttribute('href'))
    .toBe('/dashboard/plugins/submit?namespace=team')
})

/** @vitest-environment jsdom */

import { render, screen } from '@testing-library/react'
import { expect, it, vi } from 'vitest'
import zh from '@/i18n/locales/zh.json'
import { PluginSubmitButton } from './plugin-submit-button'

vi.mock('@tanstack/react-router', () => ({
  Link: ({ children }: { children: string }) => <a href="/dashboard/plugins/submit">{children}</a>,
}))
vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string) => key === 'plugin.submit.capability.disabled.reviewNotReady'
      ? zh.plugin.submit.capability.disabled.reviewNotReady
      : key,
  }),
}))
vi.mock('./publish-settings', () => ({
  usePluginSubmitCapability: () => ({
    isPending: false,
    data: {
      available: true,
      namespaces: [
        { namespace: 'personal', available: true },
        { namespace: 'team', available: false, reasonCode: 'reviewNotReady' },
      ],
    },
  }),
}))

it('keeps the team submission entry visible and disabled while personal submission is open', () => {
  const { rerender } = render(<PluginSubmitButton namespace="team" />)
  const teamButton = screen.getByRole<HTMLButtonElement>('button', { name: 'plugin.submit.title' })
  expect(teamButton.disabled).toBe(true)
  const hint = screen.getByText('审核将在治理阶段开放')
  expect(teamButton.getAttribute('aria-describedby')).toBe(hint.id)

  rerender(<PluginSubmitButton namespace="personal" />)
  expect(screen.getByRole('link', { name: 'plugin.submit.title' }).getAttribute('href')).toBe('/dashboard/plugins/submit')
  expect(screen.queryByText('审核将在治理阶段开放')).toBeNull()
})

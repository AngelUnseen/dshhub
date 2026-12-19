/** @vitest-environment jsdom */

import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import type { ReactNode } from 'react'
import { PluginSubmitButton } from './plugin-submit-button'

vi.mock('@tanstack/react-router', () => ({
  Link: ({ children, search }: { children: ReactNode; search?: { namespace?: string } }) => (
    <a href={`/dashboard/plugins/publish?namespace=${search?.namespace ?? ''}`}>{children}</a>
  ),
}))
vi.mock('react-i18next', () => ({
  // 回显 key：用来分辨调用方传入的是哪一个文案键。
  useTranslation: () => ({ t: (key: string) => key }),
}))

afterEach(cleanup)

it('renders a plain submission link without any capability query or disabled state', () => {
  render(<PluginSubmitButton />)
  // 市场页入口只说"发布"：与技能市场同一个键，不出现"提交"这类内部措辞。
  expect(screen.getByRole('link', { name: 'nav.publish' })).toBeTruthy()
  expect(screen.queryByRole('button')).toBeNull()
})

it('keeps the namespace deep-link prefill for the namespace plugin tab', () => {
  render(<PluginSubmitButton namespace="team" />)
  expect(screen.getByRole('link', { name: 'nav.publish' }).getAttribute('href'))
    .toBe('/dashboard/plugins/publish?namespace=team')
})

it('lets the console header ask for its own wording', () => {
  render(<PluginSubmitButton labelKey="plugin.pages.publishNew" withIcon />)
  expect(screen.getByRole('link', { name: 'plugin.pages.publishNew' })).toBeTruthy()
})

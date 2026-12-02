// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import type { ReactNode } from 'react'
import { expect, it, vi } from 'vitest'
import { PluginVisibilityControl } from './plugin-visibility-control'

const fetchJson = vi.hoisted(() => vi.fn().mockResolvedValue({ visibility: 'PRIVATE' }))

vi.mock('@/api/client', () => ({ fetchJson, getCsrfHeaders: () => ({}), ApiError: Error }))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('@/shared/ui/select', () => ({
  Select: ({ children, value, onValueChange }: { children: ReactNode; value: string; onValueChange: (value: string) => void }) =>
    <select aria-label="visibility" value={value} onChange={event => onValueChange(event.target.value)}>{children}</select>,
  SelectTrigger: () => null,
  SelectValue: () => null,
  SelectContent: ({ children }: { children: ReactNode }) => children,
  SelectItem: ({ children, ...props }: { children: ReactNode; value: string; disabled: boolean }) =>
    <option {...props}>{children}</option>,
}))

it('blocks widening and sends a narrowing request only after confirmation', async () => {
  const client = new QueryClient()
  render(<QueryClientProvider client={client}>
    <PluginVisibilityControl namespace="team" slug="demo" name="Demo" visibility="NAMESPACE_ONLY" />
  </QueryClientProvider>)

  const select = screen.getByRole('combobox', { name: 'visibility' })
  expect((within(select).getByRole('option', { name: 'publish.visibilityOptions.public' }) as HTMLOptionElement).disabled).toBe(true)
  fireEvent.change(select, { target: { value: 'PRIVATE' } })
  fireEvent.click(screen.getByRole('button', { name: 'plugin.visibility.change.title' }))
  const dialog = screen.getByRole('dialog')
  expect(fetchJson).not.toHaveBeenCalled()
  fireEvent.click(within(dialog).getByRole('button', { name: 'dialog.cancel' }))
  expect(fetchJson).not.toHaveBeenCalled()

  fireEvent.click(screen.getByRole('button', { name: 'plugin.visibility.change.title' }))
  fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'dialog.confirm' }))
  await waitFor(() => expect(fetchJson).toHaveBeenCalledWith('/api/v1/plugins/team/demo/visibility',
    expect.objectContaining({ method: 'PATCH', body: '{"visibility":"PRIVATE"}' })))
})

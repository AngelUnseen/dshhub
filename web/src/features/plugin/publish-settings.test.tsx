/** @vitest-environment jsdom */

import type { ReactNode } from 'react'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { PluginSubmitCapabilities } from './plugin-submit-capability'
import { PluginPublishSettings } from './publish-settings'

const capabilities = vi.hoisted(() => vi.fn())

vi.mock('./plugin-submission-service', async (importOriginal) => ({
  ...await importOriginal<typeof import('./plugin-submission-service')>(),
  getSubmitCapabilities: (...args: unknown[]) => capabilities(...args),
}))
vi.mock('react-i18next', async () => ({
  ...await vi.importActual<typeof import('react-i18next')>('react-i18next'),
  useTranslation: () => ({ t: (key: string) => key }),
}))

interface FakeSelectProps {
  value?: string
  onValueChange?: (value: string) => void
  disabled?: boolean
  children?: ReactNode
}
interface FakeTriggerProps {
  children?: ReactNode
  id?: string
}
interface FakeItemProps {
  value: string
  disabled?: boolean
  children?: ReactNode
}

vi.mock('@/shared/ui/select', () => ({
  normalizeSelectValue: (value?: string | null) => (typeof value === 'string' && value.length > 0 ? value : undefined),
  Select: ({ value, onValueChange, disabled, children }: FakeSelectProps) => (
    <select value={value} disabled={disabled} onChange={(event) => onValueChange?.(event.target.value)}>
      {children}
    </select>
  ),
  SelectTrigger: ({ children }: FakeTriggerProps) => <>{children}</>,
  SelectContent: ({ children }: FakeTriggerProps) => <>{children}</>,
  SelectItem: ({ value, disabled, children }: FakeItemProps) => (
    <option value={value} disabled={disabled}>{children}</option>
  ),
  SelectValue: () => null,
}))

const available: PluginSubmitCapabilities = {
  available: true,
  reasonCode: null,
  namespaces: [
    { namespace: 'personal', kind: 'PERSONAL', available: true, reasonCode: null },
    { namespace: 'team-locked', kind: 'TEAM', available: false, reasonCode: 'reviewNotReady' },
  ],
}

function mount(namespace = 'personal', visibility: 'PUBLIC' | 'NAMESPACE_ONLY' | 'PRIVATE' = 'PUBLIC') {
  const onNamespaceChange = vi.fn()
  const onVisibilityChange = vi.fn()
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <QueryClientProvider client={client}>
      <PluginPublishSettings
        namespace={namespace}
        visibility={visibility}
        onNamespaceChange={onNamespaceChange}
        onVisibilityChange={onVisibilityChange}
      />
    </QueryClientProvider>,
  )
  return { onNamespaceChange, onVisibilityChange }
}

beforeEach(() => {
  capabilities.mockReset()
  capabilities.mockResolvedValue(available)
})
afterEach(cleanup)

describe('PluginPublishSettings (design §10.2)', () => {
  it('loads availability through TanStack Query and keeps disabled spaces visible', async () => {
    mount()
    await waitFor(() => expect(screen.getByText('team-locked')).toBeTruthy())
    const namespaceSelect = document.querySelectorAll('select')[0]
    const options = Array.from(namespaceSelect.querySelectorAll('option'))
    expect(options.map((option) => option.getAttribute('value'))).toEqual([
      '__select_plugin_namespace__', 'personal', 'team-locked',
    ])
    expect(options[2].hasAttribute('disabled')).toBe(true)
    expect(capabilities).toHaveBeenCalledTimes(1)
  })

  it('shows the per-space reason instead of hiding the disabled namespace', async () => {
    mount('team-locked')
    await waitFor(() => expect(screen.getByText('plugin.submit.capability.disabled.reviewNotReady')).toBeTruthy())
    const namespaceSelect = document.querySelectorAll('select')[0] as HTMLSelectElement
    expect(namespaceSelect.disabled).toBe(true)
  })

  it('uses publish.visibilityOptions labels and a required three-way visibility value', async () => {
    const { onVisibilityChange } = mount()
    await waitFor(() => expect(screen.getByText('publish.visibilityOptions.public')).toBeTruthy())
    expect(screen.getByText('publish.visibilityOptions.namespaceOnly')).toBeTruthy()
    expect(screen.getByText('publish.visibilityOptions.private')).toBeTruthy()
    await waitFor(() => expect(screen.getByText('personal')).toBeTruthy())
    const visibilitySelect = document.querySelectorAll('select')[1] as HTMLSelectElement
    expect(visibilitySelect.value).toBe('PUBLIC')
    fireEvent.change(visibilitySelect, { target: { value: 'NAMESPACE_ONLY' } })
    expect(onVisibilityChange).toHaveBeenCalledWith('NAMESPACE_ONLY')
  })

  it('switches the form hint immediately without caching a second visibility copy', async () => {
    mount('personal', 'NAMESPACE_ONLY')
    await waitFor(() => expect(screen.getByText('plugin.visibility.formHint.namespaceOnly')).toBeTruthy())
    expect(screen.getByText('plugin.visibility.formHint.namespaceOnly').className).toContain('text-amber-700')
    expect(screen.queryByText('plugin.visibility.formHint.public')).toBeNull()
  })
})

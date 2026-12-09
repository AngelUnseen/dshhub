/** @vitest-environment jsdom */

import type { ReactNode } from 'react'
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { PluginPublishSettings } from './publish-settings'

const namespacesMock = vi.hoisted(() => vi.fn())

vi.mock('@/shared/hooks/use-namespace-queries', () => ({
  useMyNamespaces: (...args: unknown[]) => namespacesMock(...args),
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

function mount(namespace = 'personal', visibility: 'PUBLIC' | 'NAMESPACE_ONLY' | 'PRIVATE' = 'PUBLIC') {
  const onNamespaceChange = vi.fn()
  const onVisibilityChange = vi.fn()
  render(
    <PluginPublishSettings
      namespace={namespace}
      visibility={visibility}
      onNamespaceChange={onNamespaceChange}
      onVisibilityChange={onVisibilityChange}
    />,
  )
  return { onNamespaceChange, onVisibilityChange }
}

beforeEach(() => {
  namespacesMock.mockReset()
  namespacesMock.mockReturnValue({
    data: [
      { slug: 'personal', displayName: 'Personal' },
      { slug: 'team', displayName: 'Team' },
    ],
    isPending: false,
    isError: false,
  })
})
afterEach(cleanup)

describe('PluginPublishSettings', () => {
  it('lists my namespaces with no capability-based disabled options', () => {
    mount()
    const namespaceSelect = document.querySelectorAll('select')[0]
    const options = Array.from(namespaceSelect.querySelectorAll('option'))
    expect(options.map((option) => option.getAttribute('value'))).toEqual([
      '__select_plugin_namespace__', 'personal', 'team',
    ])
    expect(options.every((option) => !option.hasAttribute('disabled') || option.value === '__select_plugin_namespace__')).toBe(true)
  })

  it('shows a load failure message when the namespace query fails', () => {
    namespacesMock.mockReturnValue({ data: undefined, isPending: false, isError: true })
    mount()
    expect(screen.getByRole('alert').textContent).toBe('plugin.submit.namespace.loadFailed')
  })

  it('uses publish.visibilityOptions labels and a required three-way visibility value', () => {
    const { onVisibilityChange } = mount()
    expect(screen.getByText('publish.visibilityOptions.public')).toBeTruthy()
    expect(screen.getByText('publish.visibilityOptions.namespaceOnly')).toBeTruthy()
    expect(screen.getByText('publish.visibilityOptions.private')).toBeTruthy()
    const visibilitySelect = document.querySelectorAll('select')[1] as HTMLSelectElement
    expect(visibilitySelect.value).toBe('PUBLIC')
    fireEvent.change(visibilitySelect, { target: { value: 'NAMESPACE_ONLY' } })
    expect(onVisibilityChange).toHaveBeenCalledWith('NAMESPACE_ONLY')
  })

  it('switches the form hint immediately without caching a second visibility copy', () => {
    mount('personal', 'NAMESPACE_ONLY')
    expect(screen.getByText('plugin.visibility.formHint.namespaceOnly').className).toContain('text-amber-700')
    expect(screen.queryByText('plugin.visibility.formHint.public')).toBeNull()
  })
})

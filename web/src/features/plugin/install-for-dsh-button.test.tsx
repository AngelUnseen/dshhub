/** @vitest-environment jsdom */

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { InstallForDshButton } from './install-for-dsh-button'

const copy = vi.fn()
const toastError = vi.hoisted(() => vi.fn())

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('@/shared/lib/toast', () => ({ toast: { error: toastError } }))

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  vi.clearAllMocks()
})

it('copies the prompt verbatim and switches to the copied state', async () => {
  vi.stubGlobal('navigator', { clipboard: { writeText: copy } })
  const onCopied = vi.fn()
  render(<InstallForDshButton value="Install demo@2.0.0" onCopied={onCopied} />)

  fireEvent.click(screen.getByRole('button', { name: 'plugin.detail.copyForDsh.button' }))

  await waitFor(() => expect(copy).toHaveBeenCalledExactlyOnceWith('Install demo@2.0.0'))
  await waitFor(() => expect(onCopied).toHaveBeenCalledOnce())
  expect(await screen.findByText('plugin.detail.copyForDsh.copied')).toBeTruthy()
})

it('resolves a lazy value before copying so a stale detail refreshes first', async () => {
  vi.stubGlobal('navigator', { clipboard: { writeText: copy } })
  const value = vi.fn().mockResolvedValue('Install demo@2.1.0')
  render(<InstallForDshButton value={value} />)

  fireEvent.click(screen.getByRole('button', { name: 'plugin.detail.copyForDsh.button' }))

  await waitFor(() => expect(copy).toHaveBeenCalledExactlyOnceWith('Install demo@2.1.0'))
  expect(value).toHaveBeenCalledOnce()
})

it('reports a failed copy instead of claiming success', async () => {
  vi.stubGlobal('navigator', { clipboard: { writeText: vi.fn().mockRejectedValue(new Error('denied')) } })
  render(<InstallForDshButton value="Install demo@2.0.0" />)

  fireEvent.click(screen.getByRole('button', { name: 'plugin.detail.copyForDsh.button' }))

  await waitFor(() => expect(toastError).toHaveBeenCalledWith('plugin.pages.copyFailed'))
  expect(screen.getByText('plugin.detail.copyForDsh.button')).toBeTruthy()
})

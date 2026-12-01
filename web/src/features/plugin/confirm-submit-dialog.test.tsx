/** @vitest-environment jsdom */

import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { ConfirmSubmitDialog, type ConfirmSubmitSummary } from './confirm-submit-dialog'

vi.mock('react-i18next', async () => ({
  ...await vi.importActual<typeof import('react-i18next')>('react-i18next'),
  useTranslation: () => ({ t: (key: string) => key }),
}))

const summary: ConfirmSubmitSummary = {
  displayName: 'Demo Plugin',
  namespace: 'team-a',
  packageName: '@team/demo',
  visibility: 'PUBLIC',
  version: null,
  summary: null,
}

afterEach(cleanup)

function mount(overrides: Partial<ConfirmSubmitSummary> = {}) {
  const onConfirm = vi.fn()
  const onOpenChange = vi.fn()
  render(
    <ConfirmSubmitDialog
      open
      onOpenChange={onOpenChange}
      summary={{ ...summary, ...overrides }}
      onConfirm={onConfirm}
    />,
  )
  return { onConfirm, onOpenChange }
}

describe('ConfirmSubmitDialog (S25)', () => {
  it('renders the same five rows as the skill publish confirmation', () => {
    mount()
    expect(screen.getByTestId('plugin-confirm-display-name').textContent).toContain('Demo Plugin')
    expect(screen.getByTestId('plugin-confirm-package-version').textContent)
      .toContain('@team/demo')
    expect(screen.getByTestId('plugin-confirm-visibility').textContent)
      .toContain('publish.visibilityOptions.public')
    expect(screen.getByTestId('plugin-confirm-summary').textContent)
      .toContain('plugin.submit.confirm.summaryPending')
    // 末行复用技能发布页已有的审核说明键，不新造同义文案。
    expect(screen.getByTestId('plugin-confirm-review-note').textContent)
      .toContain('publish.reviewNotice.description')
  })

  it('never fakes a version: unresolved versions show the server-resolution note', () => {
    mount()
    expect(screen.getByTestId('plugin-confirm-package-version').textContent)
      .toContain('plugin.submit.confirm.versionPending')
    expect(document.querySelector('input')).toBeNull()
  })

  it('syncs the visibility row immediately from the same DTO value', () => {
    const onConfirm = vi.fn()
    const onOpenChange = vi.fn()
    const view = render(
      <ConfirmSubmitDialog
        open
        onOpenChange={onOpenChange}
        summary={summary}
        onConfirm={onConfirm}
      />,
    )
    expect(screen.getByTestId('plugin-confirm-visibility').textContent)
      .toContain('publish.visibilityOptions.public')
    view.rerender(
      <ConfirmSubmitDialog
        open
        onOpenChange={onOpenChange}
        summary={{ ...summary, visibility: 'NAMESPACE_ONLY' }}
        onConfirm={onConfirm}
      />,
    )
    expect(screen.getByTestId('plugin-confirm-visibility').textContent)
      .toContain('publish.visibilityOptions.namespaceOnly')
    view.rerender(
      <ConfirmSubmitDialog
        open
        onOpenChange={onOpenChange}
        summary={{ ...summary, visibility: 'PRIVATE' }}
        onConfirm={onConfirm}
      />,
    )
    expect(screen.getByTestId('plugin-confirm-visibility').textContent)
      .toContain('publish.visibilityOptions.private')
  })

  it('treats back-to-edit and the top-right close as abandon, without confirming', () => {
    const { onConfirm, onOpenChange } = mount()
    fireEvent.click(screen.getByRole('button', { name: 'plugin.submit.confirm.backToEdit' }))
    expect(onOpenChange).toHaveBeenCalledWith(false)
    expect(onConfirm).not.toHaveBeenCalled()
    onOpenChange.mockClear()
    fireEvent.click(screen.getByRole('button', { name: 'Close' }))
    expect(onOpenChange).toHaveBeenCalledWith(false)
    expect(onConfirm).not.toHaveBeenCalled()
  })

  it('calls onConfirm once when the primary button is clicked', () => {
    const { onConfirm } = mount()
    fireEvent.click(screen.getByTestId('plugin-confirm-publish'))
    expect(onConfirm).toHaveBeenCalledTimes(1)
  })
})

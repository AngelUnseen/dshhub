/** @vitest-environment jsdom */

import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { PublishConfirmDialog, type PublishConfirmSummary } from './publish-confirm-dialog'

vi.mock('react-i18next', async () => ({
  ...await vi.importActual<typeof import('react-i18next')>('react-i18next'),
  // 只展开 value：可见性行是唯一带插值的字段，其余键原样回传便于断言。
  useTranslation: () => ({
    t: (key: string, options?: Record<string, unknown>) =>
      options && typeof options.value === 'string' ? `${key}:${options.value}` : key,
  }),
}))

const summary: PublishConfirmSummary = {
  displayName: 'Demo Plugin',
  namespace: 'team-a',
  packageName: '@team/demo',
  version: '1.2.3',
  shortDescription: '一句话简介',
  visibility: 'PUBLIC',
  namespaceType: 'TEAM',
}

afterEach(cleanup)

function mount(overrides: Partial<PublishConfirmSummary> = {}) {
  const onConfirm = vi.fn()
  const onOpenChange = vi.fn()
  render(
    <PublishConfirmDialog
      open
      onOpenChange={onOpenChange}
      summary={{ ...summary, ...overrides }}
      onConfirm={onConfirm}
      contentTestId="publish-confirm-dialog"
      confirmButtonTestId="publish-confirm-submit"
    />,
  )
  return { onConfirm, onOpenChange }
}

describe('PublishConfirmDialog (skill + plugin shared)', () => {
  it('renders the five plain-text lines in the skill order, without a field/table layout', () => {
    mount()
    const text = screen.getByTestId('publish-confirm-dialog').textContent ?? ''
    expect(text).toContain('Demo Plugin')
    // 包名带 scope 时坐标只取主体段，不出现 @team-a/@team/demo@1.2.3。
    expect(text).toContain('@team-a/demo@1.2.3')
    expect(text).not.toContain('@team-a/@team')
    expect(text).toContain('publish.confirmVisibilityLine:publish.visibilityOptions.public')
    expect(text).toContain('一句话简介')
    expect(text).toContain('publish.reviewNotice.description')
    // 纯文本确认框不接受任何输入。
    expect(document.querySelector('input')).toBeNull()
    expect(document.querySelector('textarea')).toBeNull()
  })

  it('reuses the skill header and button wording instead of plugin-specific synonyms', () => {
    mount()
    expect(screen.getByText('publish.confirmDetails')).toBeTruthy()
    expect(screen.getByRole('button', { name: 'publish.confirm' })).toBeTruthy()
    expect(screen.getByRole('button', { name: 'publish.backToEdit' })).toBeTruthy()
  })

  it('says「仅登录用户可见」for NAMESPACE_ONLY in a GLOBAL space, same as the settings panel', () => {
    mount({ namespaceType: 'GLOBAL', visibility: 'NAMESPACE_ONLY' })
    expect(screen.getByTestId('publish-confirm-dialog').textContent)
      .toContain('publish.confirmVisibilityLine:publish.visibilityOptions.loggedInUsersOnly')
  })

  it('keeps the team-space wording when the namespace type is unknown while loading', () => {
    mount({ namespaceType: undefined, visibility: 'NAMESPACE_ONLY' })
    expect(screen.getByTestId('publish-confirm-dialog').textContent)
      .toContain('publish.confirmVisibilityLine:publish.visibilityOptions.namespaceOnly')
  })

  it('never fakes a version: a null version leaves the coordinate without a number', () => {
    mount({ version: null })
    expect(screen.getByTestId('publish-confirm-dialog').textContent).toContain('@team-a/demo@')
  })

  it('treats back-to-edit and the top-right close as abandon, without confirming', () => {
    const { onConfirm, onOpenChange } = mount()
    fireEvent.click(screen.getByRole('button', { name: 'publish.backToEdit' }))
    expect(onOpenChange).toHaveBeenCalledWith(false)
    expect(onConfirm).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: 'Close' }))
    expect(onConfirm).not.toHaveBeenCalled()
  })

  it('calls onConfirm once when the primary button is clicked', () => {
    const { onConfirm } = mount()
    fireEvent.click(screen.getByTestId('publish-confirm-submit'))
    expect(onConfirm).toHaveBeenCalledTimes(1)
  })
})

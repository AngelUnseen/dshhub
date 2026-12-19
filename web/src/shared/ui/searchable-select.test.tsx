// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { SearchableSelect } from './searchable-select'

const groups = [
  {
    options: [
      { value: '', label: '全部', keywords: 'all 全部' },
      { value: 'HIDE_SKILL', label: '隐藏技能', keywords: 'HIDE_SKILL' },
    ],
  },
  {
    label: '插件版本与治理',
    options: [
      { value: 'CONFIRM_PLUGIN_PUBLISH', label: '确认发布插件', keywords: 'CONFIRM_PLUGIN_PUBLISH' },
      { value: 'HIDE_PLUGIN', label: '隐藏插件', keywords: 'HIDE_PLUGIN' },
    ],
  },
]

function renderSelect(value = '', onValueChange = vi.fn()) {
  render(
    <SearchableSelect
      value={value}
      onValueChange={onValueChange}
      groups={groups}
      placeholder="全部"
      searchPlaceholder="搜索操作名称或动作码"
      emptyText="没有匹配的操作"
      data-analytics-id="admin.audit.action.interact"
    />
  )
  return onValueChange
}

function openSelect() {
  fireEvent.click(screen.getByRole('combobox'))
}

function search(value: string) {
  fireEvent.change(screen.getByPlaceholderText('搜索操作名称或动作码'), { target: { value } })
}

beforeEach(() => {
  // jsdom 没有滚动实现；键盘导航断言不依赖真实滚动。
  Object.defineProperty(HTMLElement.prototype, 'scrollIntoView', { configurable: true, value: vi.fn() })
})

afterEach(() => {
  delete (HTMLElement.prototype as Partial<HTMLElement>).scrollIntoView
  cleanup()
  document.getElementById('dshhub-portals')?.remove()
})

describe('SearchableSelect', () => {
  it('filters options by label and keeps the group heading', () => {
    renderSelect()
    openSelect()

    expect(screen.getByRole('listbox')).toBeTruthy()
    expect(screen.getByText('插件版本与治理')).toBeTruthy()

    search('插件')

    expect(screen.queryByRole('option', { name: /隐藏技能/ })).toBeNull()
    expect(screen.getByRole('option', { name: /隐藏插件/ })).toBeTruthy()
    expect(screen.getByRole('option', { name: /确认发布插件/ })).toBeTruthy()
  })

  it('filters by the raw action code so operators can search by code', () => {
    renderSelect()
    openSelect()

    search('CONFIRM_PLUGIN')

    const options = screen.getAllByRole('option')
    expect(options).toHaveLength(1)
    expect(options[0].textContent).toContain('确认发布插件')
  })

  it('emits the selected value and closes the popover', () => {
    const onValueChange = renderSelect()
    openSelect()

    fireEvent.click(screen.getByRole('option', { name: /隐藏插件/ }))

    expect(onValueChange).toHaveBeenCalledWith('HIDE_PLUGIN')
    expect(screen.queryByRole('listbox')).toBeNull()
  })

  it('shows the empty state when nothing matches', () => {
    renderSelect()
    openSelect()

    search('zzz')

    expect(screen.getByText('没有匹配的操作')).toBeTruthy()
    expect(screen.queryAllByRole('option')).toHaveLength(0)
  })

  it('supports keyboard selection with arrow keys and enter', () => {
    const onValueChange = renderSelect()
    openSelect()

    search('隐藏')
    fireEvent.keyDown(screen.getByPlaceholderText('搜索操作名称或动作码'), { key: 'ArrowDown' })
    fireEvent.keyDown(screen.getByPlaceholderText('搜索操作名称或动作码'), { key: 'Enter' })

    expect(onValueChange).toHaveBeenCalledWith('HIDE_PLUGIN')
  })

  it('marks the current value as selected', () => {
    renderSelect('HIDE_PLUGIN')
    openSelect()

    expect(screen.getByRole('option', { name: /隐藏插件/ }).getAttribute('aria-selected')).toBe('true')
    expect(screen.getByRole('combobox').textContent).toContain('隐藏插件')
  })
})

/** @vitest-environment jsdom */
import { renderHook } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { clampOverflowPage, useClampOverflowPage } from './use-clamp-page'

describe('clampOverflowPage', () => {
  it('leaves a valid page untouched', () => {
    expect(clampOverflowPage(0, 3)).toBeNull()
    expect(clampOverflowPage(2, 3)).toBeNull()
  })

  it('snaps an overflowed page back to the last page', () => {
    expect(clampOverflowPage(3, 3)).toEqual({ page: 2 })
    expect(clampOverflowPage(9, 3)).toEqual({ page: 2 })
  })

  it('drops the page entirely when only one page exists', () => {
    expect(clampOverflowPage(0, 1)).toBeNull()
    expect(clampOverflowPage(3, 1)).toEqual({ page: undefined })
  })
})

describe('useClampOverflowPage', () => {
  it('does not correct before the data for the current page is ready', () => {
    const onOverflow = vi.fn()
    const { rerender } = renderHook(
      ({ ready }) => useClampOverflowPage({ page: 9, totalPages: 3, ready, onOverflow }),
      { initialProps: { ready: false } },
    )
    expect(onOverflow).not.toHaveBeenCalled()
    rerender({ ready: true })
    expect(onOverflow).toHaveBeenCalledWith(2)
  })

  it('stays quiet while the page exists', () => {
    const onOverflow = vi.fn()
    renderHook(() => useClampOverflowPage({ page: 1, totalPages: 3, ready: true, onOverflow }))
    expect(onOverflow).not.toHaveBeenCalled()
  })
})

// @vitest-environment jsdom
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { Tooltip } from './tooltip'

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}))

beforeEach(() => {
  vi.useFakeTimers()
})

afterEach(() => {
  cleanup()
  vi.useRealTimers()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

const advance = (ms: number) => {
  act(() => {
    vi.advanceTimersByTime(ms)
  })
}

describe('Tooltip', () => {
  it('opens on hover and renders the full content in a portal outside the trigger', () => {
    render(
      <Tooltip content='{"reason":"policy","version":"1.0.0"}'>
        <span>{'{"reason":"poli…"}'}</span>
      </Tooltip>
    )

    const trigger = screen.getByText('{"reason":"poli…"}').parentElement!
    expect(screen.queryByRole('tooltip')).toBeNull()

    fireEvent.mouseEnter(trigger)

    const tooltip = screen.getByRole('tooltip')
    expect(tooltip.textContent).toContain('{"reason":"policy","version":"1.0.0"}')
    expect(tooltip.parentElement).toBe(document.body)
    expect(trigger.contains(tooltip)).toBe(false)

    fireEvent.mouseLeave(trigger)
    expect(screen.queryByRole('tooltip')).not.toBeNull()

    advance(250)
    expect(screen.queryByRole('tooltip')).toBeNull()
  })

  it('stays open while the pointer moves from the trigger into the panel', () => {
    render(<Tooltip content="full value"><span>truncated</span></Tooltip>)

    const trigger = screen.getByText('truncated').parentElement!
    fireEvent.mouseEnter(trigger)
    const tooltip = screen.getByRole('tooltip')

    fireEvent.mouseLeave(trigger)
    fireEvent.mouseEnter(tooltip)
    advance(500)
    expect(screen.getByRole('tooltip')).toBeTruthy()

    fireEvent.mouseLeave(tooltip)
    advance(250)
    expect(screen.queryByRole('tooltip')).toBeNull()
  })

  it('is reachable by keyboard and copies the full value', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText },
    })

    render(<Tooltip content="full value"><span>truncated</span></Tooltip>)

    const trigger = screen.getByText('truncated').parentElement!
    expect(trigger.getAttribute('tabindex')).toBe('0')

    fireEvent.focus(trigger)
    expect(screen.getByRole('tooltip').textContent).toContain('full value')

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'copyButton.copy' }))
    })
    expect(writeText).toHaveBeenCalledWith('full value')
    expect(screen.getByRole('button', { name: 'copyButton.copied' })).toBeTruthy()
    expect(screen.getByRole('tooltip')).toBeTruthy()

    fireEvent.keyDown(trigger, { key: 'Escape' })
    expect(screen.queryByRole('tooltip')).toBeNull()
  })
})

// @vitest-environment jsdom
import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'
import { Tooltip } from './tooltip'

afterEach(cleanup)

describe('Tooltip', () => {
  it('renders the full content in a tooltip role while showing truncated children', () => {
    render(
      <Tooltip content='{"reason":"policy","version":"1.0.0"}'>
        <span>{'{"reason":"poli…"}'}</span>
      </Tooltip>
    )

    expect(screen.getByRole('tooltip').textContent).toContain('{"reason":"policy","version":"1.0.0"}')
    expect(screen.getByText('{"reason":"poli…"}')).toBeTruthy()
  })

  it('is reachable by keyboard so the truncated value stays readable', () => {
    render(<Tooltip content="full value"><span>truncated</span></Tooltip>)

    expect(screen.getByRole('tooltip').parentElement?.getAttribute('tabindex')).toBe('0')
  })
})

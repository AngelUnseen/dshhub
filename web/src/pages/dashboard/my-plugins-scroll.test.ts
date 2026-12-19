import { describe, expect, it } from 'vitest'
import { rememberMyPluginsScroll, takeMyPluginsScroll } from './my-plugins-scroll'

describe('My Plugins scroll context', () => {
  it('restores only the matching identity and filters once', () => {
    rememberMyPluginsScroll('user-a:page-2', 540)
    expect(takeMyPluginsScroll('user-b:page-2')).toBeUndefined()
    expect(takeMyPluginsScroll('user-a:page-1')).toBeUndefined()
    expect(takeMyPluginsScroll('user-a:page-2')).toBe(540)
    expect(takeMyPluginsScroll('user-a:page-2')).toBeUndefined()
  })

  it('keeps only the latest departure context', () => {
    rememberMyPluginsScroll('user-a:page-1', 100)
    rememberMyPluginsScroll('user-a:page-2', 600)
    expect(takeMyPluginsScroll('user-a:page-1')).toBeUndefined()
    expect(takeMyPluginsScroll('user-a:page-2')).toBe(600)
  })
})

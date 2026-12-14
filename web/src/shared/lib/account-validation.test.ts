import { describe, expect, it } from 'vitest'
import {
  countPasswordCharacterTypes,
  validateAccountEmail,
  validateAccountPassword,
  validateAccountUsername,
} from './account-validation'

describe('shared account validation', () => {
  it('requires a username that matches the backend pattern', () => {
    expect(validateAccountUsername('   ')).toBe('usernameRequired')
    expect(validateAccountUsername('ab')).toBe('usernameInvalid')
    expect(validateAccountUsername('alice@corp')).toBe('usernameInvalid')
    expect(validateAccountUsername(' alice_01 ')).toBeNull()
  })

  it('treats email as optional but rejects malformed values', () => {
    expect(validateAccountEmail('')).toBeNull()
    expect(validateAccountEmail('   ')).toBeNull()
    expect(validateAccountEmail('not-an-email')).toBe('emailInvalid')
    expect(validateAccountEmail(' Alice@Example.com ')).toBeNull()
  })

  it('enforces the password length and character diversity policy', () => {
    expect(validateAccountPassword('')).toBe('passwordRequired')
    expect(validateAccountPassword('Abc123!')).toBe('passwordTooShort')
    expect(validateAccountPassword('abcdefgh')).toBe('passwordTooWeak')
    expect(validateAccountPassword('Abcd123!')).toBeNull()
    expect(countPasswordCharacterTypes('Abcd123!')).toBe(4)
  })
})

/**
 * Shared local-account field rules used by self-registration and administrative
 * user provisioning. Keep these rules aligned with the backend username,
 * email and password policies; the server remains the authority.
 */

export const ACCOUNT_USERNAME_PATTERN = /^[A-Za-z0-9_]{3,64}$/
export const ACCOUNT_EMAIL_PATTERN = /^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/
export const ACCOUNT_PASSWORD_MIN_LENGTH = 8
export const ACCOUNT_PASSWORD_MIN_CHARACTER_TYPES = 3

export type AccountFieldIssue =
  | 'usernameRequired'
  | 'usernameInvalid'
  | 'emailInvalid'
  | 'passwordRequired'
  | 'passwordTooShort'
  | 'passwordTooWeak'

/** Counts lowercase, uppercase, digit and non-alphanumeric character groups. */
export function countPasswordCharacterTypes(password: string): number {
  let typeCount = 0
  if (/[a-z]/.test(password)) {
    typeCount += 1
  }
  if (/[A-Z]/.test(password)) {
    typeCount += 1
  }
  if (/\d/.test(password)) {
    typeCount += 1
  }
  if (/[^A-Za-z0-9]/.test(password)) {
    typeCount += 1
  }
  return typeCount
}

/** Returns the first issue with a required username field, or null when valid. */
export function validateAccountUsername(value: string): AccountFieldIssue | null {
  const trimmed = value.trim()
  if (!trimmed) {
    return 'usernameRequired'
  }
  if (!ACCOUNT_USERNAME_PATTERN.test(trimmed)) {
    return 'usernameInvalid'
  }
  return null
}

/** Email is optional: a blank value is valid, a supplied value needs a plausible format. */
export function validateAccountEmail(value: string): AccountFieldIssue | null {
  const trimmed = value.trim().toLowerCase()
  if (!trimmed) {
    return null
  }
  if (!ACCOUNT_EMAIL_PATTERN.test(trimmed)) {
    return 'emailInvalid'
  }
  return null
}

/** Returns the first password-policy issue, or null when the value is acceptable. */
export function validateAccountPassword(value: string): AccountFieldIssue | null {
  if (!value) {
    return 'passwordRequired'
  }
  if (value.length < ACCOUNT_PASSWORD_MIN_LENGTH) {
    return 'passwordTooShort'
  }
  if (countPasswordCharacterTypes(value) < ACCOUNT_PASSWORD_MIN_CHARACTER_TYPES) {
    return 'passwordTooWeak'
  }
  return null
}

/**
 * Form state and validation for the client-download backstage.
 *
 * <p>Platforms own their order server-side, so the platform form intentionally has no sort field:
 * ordering happens through explicit up/down moves on the list. The release form keeps the real
 * `File` (not just its name) because the upload is a multipart request.
 */
import { MAX_PACKAGE_BYTES } from './client-download'

export interface PlatformFormState {
  id: string
  label: string
  requirement: string
}

export interface ReleaseFormState {
  platformId: string
  version: string
  releaseNotes: string
  published: boolean
  file: File | null
}

const PLATFORM_ID_PATTERN = /^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$/
const VERSION_PATTERN = /^\d+\.\d+\.\d+(?:[-+][0-9A-Za-z.-]+)?$/

export const EMPTY_PLATFORM_FORM: PlatformFormState = { id: '', label: '', requirement: '' }

export const EMPTY_RELEASE_FORM: ReleaseFormState = {
  platformId: '',
  version: '',
  releaseNotes: '',
  published: true,
  file: null,
}

export function normalizePlatformForm(form: PlatformFormState): PlatformFormState {
  return {
    id: form.id.trim().toLowerCase(),
    label: form.label.trim(),
    requirement: form.requirement.trim(),
  }
}

/** Returns an i18n key for the first problem, or null when the form is usable. */
export function validatePlatformForm(form: PlatformFormState): string | null {
  if (!form.id) return 'adminDownloads.errorPlatformIdRequired'
  if (!PLATFORM_ID_PATTERN.test(form.id) || form.id.includes('--')) return 'adminDownloads.errorPlatformIdPattern'
  if (!form.label) return 'adminDownloads.errorPlatformLabelRequired'
  if (!form.requirement) return 'adminDownloads.errorPlatformRequirementRequired'
  return null
}

export function validateReleaseForm(form: ReleaseFormState): string | null {
  if (!form.platformId) return 'adminDownloads.errorReleasePlatformRequired'
  if (!VERSION_PATTERN.test(form.version.trim())) return 'adminDownloads.errorReleaseVersionPattern'
  if (!form.file) return 'adminDownloads.errorReleaseFileRequired'
  if (form.file.size === 0) return 'adminDownloads.errorReleaseFileEmpty'
  // Rejecting here saves a 500MB upload that the server would refuse anyway.
  if (form.file.size > MAX_PACKAGE_BYTES) return 'adminDownloads.errorReleaseFileTooLarge'
  return null
}

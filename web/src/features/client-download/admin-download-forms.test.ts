import { describe, expect, it } from 'vitest'
import { MAX_PACKAGE_BYTES } from './client-download'
import {
  normalizePlatformForm,
  validatePlatformForm,
  validateReleaseForm,
} from './admin-download-forms'

describe('platform form', () => {
  it('normalises the platform id and trims every field', () => {
    expect(normalizePlatformForm({ id: ' Windows7 ', label: ' Windows 7 ', requirement: ' Win7 ' })).toEqual({
      id: 'windows7',
      label: 'Windows 7',
      requirement: 'Win7',
    })
  })

  it('rejects ids that the API could not accept', () => {
    expect(validatePlatformForm({ id: 'Windows 7', label: 'x', requirement: 'y' }))
      .toBe('adminDownloads.errorPlatformIdPattern')
    expect(validatePlatformForm({ id: 'win--dows', label: 'x', requirement: 'y' }))
      .toBe('adminDownloads.errorPlatformIdPattern')
  })

  it('requires a display name and a requirement', () => {
    expect(validatePlatformForm({ id: 'windows', label: '', requirement: 'y' }))
      .toBe('adminDownloads.errorPlatformLabelRequired')
    expect(validatePlatformForm({ id: 'windows', label: 'x', requirement: '' }))
      .toBe('adminDownloads.errorPlatformRequirementRequired')
  })

  it('accepts a complete platform form', () => {
    expect(validatePlatformForm({ id: 'windows', label: 'Windows', requirement: 'Windows 10' })).toBeNull()
  })
})

describe('release form', () => {
  const fileOfSize = (size: number) => ({ name: 'a.exe', size } as File)
  const base = {
    platformId: 'windows',
    version: '1.2.0',
    releaseNotes: '',
    published: true,
    file: fileOfSize(10),
  }

  it('requires a platform, a semver version and a real file', () => {
    expect(validateReleaseForm({ ...base, platformId: '' })).toBe('adminDownloads.errorReleasePlatformRequired')
    expect(validateReleaseForm({ ...base, version: '1.2' })).toBe('adminDownloads.errorReleaseVersionPattern')
    expect(validateReleaseForm({ ...base, file: null })).toBe('adminDownloads.errorReleaseFileRequired')
    expect(validateReleaseForm({ ...base, file: fileOfSize(0) })).toBe('adminDownloads.errorReleaseFileEmpty')
    expect(validateReleaseForm(base)).toBeNull()
  })

  it('refuses an installer larger than the server accepts', () => {
    expect(validateReleaseForm({ ...base, file: fileOfSize(MAX_PACKAGE_BYTES + 1) }))
      .toBe('adminDownloads.errorReleaseFileTooLarge')
    expect(validateReleaseForm({ ...base, file: fileOfSize(MAX_PACKAGE_BYTES) })).toBeNull()
  })
})

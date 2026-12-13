/**
 * Client download API for the DSH desktop app.
 *
 * <p>Platforms are data, not a front-end enum: the backstage creates them and the landing
 * dropdown renders whatever the catalogue returns. Only the live package of each platform is
 * ever part of the public response, so the landing page cannot leak drafts or history.
 */
import { buildApiUrl, fetchJson, getCsrfHeaders } from './client'

export interface ClientPlatform {
  /** Stable identifier used by the API and storage keys; never localised. */
  id: string
  /** Display name shown in the landing dropdown, e.g. `Windows 7（64 位）`. */
  label: string
  /** System requirement shown under the label, e.g. `Windows 7 或更高版本`. */
  requirement: string
  sortOrder: number
}

export interface ClientDownloadRelease {
  id: number
  platformId: string
  version: string
  fileName: string
  sizeBytes: number
  sha256: string | null
  releasedAt: string
  releaseNotes: string
  published: boolean
  downloadCount: number
  /** Server path of the file endpoint; resolve it with `clientDownloadFileUrl`. */
  downloadUrl: string
}

/** Landing view: one entry per platform that actually has a live package. */
export interface ClientPlatformDownload {
  platform: ClientPlatform
  release: ClientDownloadRelease
}

export interface ClientDownloadCatalogue {
  downloads: ClientPlatformDownload[]
}

export interface AdminClientDownloadOverview {
  platforms: ClientPlatform[]
  releases: ClientDownloadRelease[]
}

/** Sort order is owned by the server: new platforms append, reordering uses explicit moves. */
export interface ClientPlatformInput {
  id: string
  label: string
  requirement: string
}

export type PlatformMoveDirection = 'up' | 'down'

/** Everything needed to upload one package; the file name and size come from `file` itself. */
export interface ClientReleaseInput {
  platformId: string
  version: string
  releaseNotes: string
  published: boolean
  file: File
}

/**
 * Publishing is exclusive per platform: going live retires the previous package, and
 * `replacedVersion` names what it displaced so the UI can say so.
 */
export interface ReleaseMutationResult {
  release: ClientDownloadRelease
  replacedVersion: string | null
}

const ADMIN_BASE = '/api/v1/admin/client-downloads'

function writeJson<T>(path: string, method: 'POST' | 'PUT' | 'DELETE', payload?: unknown): Promise<T> {
  return fetchJson<T>(path, {
    method,
    headers: getCsrfHeaders(payload === undefined ? undefined : { 'Content-Type': 'application/json' }),
    body: payload === undefined ? undefined : JSON.stringify(payload),
  })
}

export const clientDownloadsApi = {
  catalogue: () => fetchJson<ClientDownloadCatalogue>('/api/v1/client-downloads'),

  adminOverview: () => fetchJson<AdminClientDownloadOverview>(ADMIN_BASE),

  createPlatform: (input: ClientPlatformInput) =>
    writeJson<ClientPlatform>(`${ADMIN_BASE}/platforms`, 'POST', input),

  updatePlatform: (id: string, input: Omit<ClientPlatformInput, 'id'>) =>
    writeJson<ClientPlatform>(`${ADMIN_BASE}/platforms/${encodeURIComponent(id)}`, 'PUT', input),

  deletePlatform: (id: string) =>
    writeJson<void>(`${ADMIN_BASE}/platforms/${encodeURIComponent(id)}`, 'DELETE'),

  movePlatform: (id: string, direction: PlatformMoveDirection) =>
    writeJson<ClientPlatform[]>(`${ADMIN_BASE}/platforms/${encodeURIComponent(id)}/move`, 'POST', { direction }),

  uploadRelease: async (input: ClientReleaseInput) => {
    const body = new FormData()
    body.append('file', input.file)
    body.append('platformId', input.platformId)
    body.append('version', input.version)
    body.append('releaseNotes', input.releaseNotes)
    body.append('published', String(input.published))
    return fetchJson<ReleaseMutationResult>(`${ADMIN_BASE}/releases`, {
      method: 'POST',
      headers: getCsrfHeaders(),
      body,
    })
  },

  setPublication: (id: number, published: boolean) =>
    writeJson<ReleaseMutationResult>(`${ADMIN_BASE}/releases/${id}/publication`, 'PUT', { published }),

  deleteRelease: (id: number) =>
    writeJson<void>(`${ADMIN_BASE}/releases/${id}`, 'DELETE'),
}

/** The API returns a path so buckets or presigned hosts can change without touching rows. */
export function clientDownloadFileUrl(downloadUrl: string): string {
  return downloadUrl.startsWith('/') ? buildApiUrl(downloadUrl) : downloadUrl
}
